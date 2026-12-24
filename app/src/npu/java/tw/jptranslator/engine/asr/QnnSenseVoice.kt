package tw.jptranslator.engine.asr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import tw.jptranslator.core.Lang
import java.io.File
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * SenseVoice 的固定形狀版（models-npu/sensevoice_static.py：LayerNorm 融合、輸入固定 15 秒）用 ONNX Runtime 的 QNN 版跑：
 *  - NPU：QNN HTP（fp16）。第一次要在手機上編譯圖（探測時約 2 分鐘），編好存成快取，之後載入不到 1 秒。
 *  - GPU：QNN GPU。
 *  - CPU：ONNX Runtime 的 CPU（fp32，比 sherpa-onnx 的 int8 慢，只當備援）。
 * 前處理（80 維 fbank → LFR 7/6 → CMVN）和 CTC 解碼照 sherpa-onnx 的做法在這裡自己做；
 * 探測時同一段錄音在 NPU、GPU、CPU 上結果和 sherpa-onnx 相同。
 *
 * 語音一律補靜音到 15 秒（更長的切成好幾段）：電腦上實測補到 15 秒的結果和原長度相同。
 * 只在 AsrEngine 的語音辨識執行緒上呼叫。
 */
class QnnSenseVoice(private val context: Context) : AccelAsr {

    private class Loaded(
        val model: File,
        /** 要求的（可能是自動）與實際用的。 */
        val want: AsrAccel,
        val accel: AsrAccel,
        val session: OrtSession,
        val frames: Int,
        val negMean: FloatArray,
        val invStd: FloatArray,
        val langIds: Map<Lang?, Int>,
        val vocab: Array<String>,
    )

    /** 即時預覽會從別的執行緒問 [isLoaded]。 */
    @Volatile
    private var loaded: Loaded? = null
    private val avoided = mutableSetOf<AsrAccel>()

    @Volatile
    override var loadErrors: String? = null
        private set

    @Synchronized
    override fun avoid(accel: AsrAccel) {
        avoided += accel
    }

    @Synchronized
    private fun autoOrder() = listOf(AsrAccel.NPU, AsrAccel.GPU, AsrAccel.CPU).filter { it == AsrAccel.CPU || it !in avoided }
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val libDir: String get() = context.applicationInfo.nativeLibraryDir

    override fun isLoaded(model: File, accel: AsrAccel): Boolean {
        val l = loaded ?: return false
        return l.model == model && (l.want == accel || l.accel == accel)
    }

    override fun load(model: File, tokens: File, accel: AsrAccel, threads: Int, onCompile: () -> Unit): AsrAccel {
        if (isLoaded(model, accel)) return loaded!!.accel
        release()
        val meta = metadata(model)
        val frames = meta["static_frames"]?.toIntOrNull() ?: throw AsrException("這不是固定形狀的 SenseVoice 模型，請刪除後重新下載")
        val negMean = meta["neg_mean"]?.split(',')?.map { it.trim().toFloat() }?.toFloatArray()
        val invStd = meta["inv_stddev"]?.split(',')?.map { it.trim().toFloat() }?.toFloatArray()
        if (negMean == null || invStd == null || negMean.size != DIM || invStd.size != DIM) {
            throw AsrException("模型裡沒有 CMVN 參數，請刪除後重新下載")
        }
        val langIds = mapOf(
            null to (meta["lang_auto"]?.toIntOrNull() ?: 0),
            Lang.JA to (meta["lang_ja"]?.toIntOrNull() ?: 11),
            Lang.ZH to (meta["lang_zh"]?.toIntOrNull() ?: 3),
        )
        val vocab = readTokens(tokens)

        val order = when (accel) {
            AsrAccel.AUTO -> autoOrder()
            else -> listOf(accel)
        }
        val errors = mutableListOf<String>()
        for (a in order) {
            val session = try {
                createSession(model, a, threads, onCompile)
            } catch (t: Throwable) {
                Log.w(TAG, "SenseVoice 在 ${a.label} 上載入失敗", t)
                errors += "${a.label}：${t.message ?: t}"
                continue
            }
            loadErrors = errors.joinToString("；").ifEmpty { null }
            loaded = Loaded(model, accel, a, session, frames, negMean, invStd, langIds, vocab)
            Log.i(TAG, "SenseVoice 用 ${a.label}（輸入固定 $frames 幀）")
            return a
        }
        throw AsrException("SenseVoice NPU 版無法載入（${errors.joinToString("；")}）")
    }

    /** HTP 編好的圖存在這裡（模型檔名＋QNN 版本相關的檔名；換版本編不出來時刪掉重編）。 */
    private fun cacheFile(model: File): File =
        File(context.filesDir, "qnn-cache/${model.nameWithoutExtension}.htp.ctx.onnx").apply { parentFile?.mkdirs() }

    private fun createSession(model: File, accel: AsrAccel, threads: Int, onCompile: () -> Unit): OrtSession {
        fun options(dumpTo: File?): OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            when (accel) {
                AsrAccel.NPU -> {
                    // HTP 的 skel 從 App 的函式庫資料夾讀（FastRPC 用 ADSP_LIBRARY_PATH 找）
                    android.system.Os.setenv("ADSP_LIBRARY_PATH", adspPath(), true)
                    addQnn(
                        mapOf(
                            "backend_path" to "$libDir/libQnnHtp.so",
                            "htp_performance_mode" to "burst",
                            "enable_htp_fp16_precision" to "1",
                            "htp_graph_finalization_optimization_mode" to "3",
                        ),
                    )
                }
                AsrAccel.GPU -> addQnn(mapOf("backend_path" to "$libDir/libQnnGpu.so"))
                AsrAccel.CPU, AsrAccel.AUTO -> {}
            }
            if (dumpTo != null) {
                addConfigEntry("ep.context_enable", "1")
                addConfigEntry("ep.context_file_path", dumpTo.path)
            }
        }
        if (accel != AsrAccel.NPU) return env.createSession(model.path, options(null))
        val cache = cacheFile(model)
        if (cache.isFile) {
            try {
                return env.createSession(cache.path, options(null))
            } catch (t: Throwable) {
                // App 更新後 QNN 版本不同、或檔案壞了：刪掉重新編譯
                Log.w(TAG, "NPU 編譯快取不能用，重新編譯", t)
                cache.delete()
            }
        }
        onCompile()
        val t0 = System.currentTimeMillis()
        val session = env.createSession(model.path, options(cache))
        Log.i(TAG, "NPU 編譯 SenseVoice 花了 ${(System.currentTimeMillis() - t0) / 1000} 秒，快取 ${cache.length() / 1_000_000} MB")
        return session
    }

    private fun adspPath(): String =
        listOf(libDir, "/vendor/lib/rfsa/adsp", "/vendor/dsp/cdsp", "/system/lib/rfsa/adsp", "/dsp").joinToString(";")

    override fun transcribe(samples: FloatArray, lang: Lang?): Pair<String, Lang?> {
        val l = loaded ?: throw AsrException("SenseVoice NPU 版還沒載入")
        val chunk = samplesFor(l.frames)
        val texts = StringBuilder()
        var detected: Lang? = null
        var start = 0
        do {
            val end = minOf(samples.size, start + chunk)
            // 補靜音到固定長度
            val piece = FloatArray(chunk)
            System.arraycopy(samples, start, piece, 0, end - start)
            val (text, l2) = runOnce(l, piece, lang)
            if (detected == null) detected = l2
            if (text.isNotBlank()) texts.append(text)
            start = end
        } while (start < samples.size)
        return texts.toString() to detected
    }

    private fun runOnce(l: Loaded, samples: FloatArray, lang: Lang?): Pair<String, Lang?> {
        val feat = lfr(fbank(samples))
        val t = feat.size / DIM
        // 固定形狀：幀數一定要剛好（取樣數照 frames 算好的，正常一定相等）
        val x = FloatArray(l.frames * DIM)
        System.arraycopy(feat, 0, x, 0, minOf(feat.size, x.size))
        for (i in 0 until minOf(t, l.frames)) for (j in 0 until DIM) {
            val k = i * DIM + j
            x[k] = (x[k] + l.negMean[j]) * l.invStd[j]
        }
        val langId = l.langIds[lang] ?: 0
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, l.frames.toLong(), DIM.toLong())).use { xt ->
            OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(langId)), longArrayOf(1)).use { lt ->
                val feed = mapOf("x" to xt, "language" to lt).filterKeys { it in l.session.inputNames }
                l.session.run(feed).use { res ->
                    val logits = res[0] as OnnxTensor
                    return decode(logits, l.vocab)
                }
            }
        }
    }

    /** CTC greedy；前面的 <|ja|><|NEUTRAL|><|Speech|><|withitn|> 這類標記拿來判斷語言，然後去掉。 */
    private fun decode(logits: OnnxTensor, vocab: Array<String>): Pair<String, Lang?> {
        val shape = logits.info.shape
        val t = shape[1].toInt()
        val v = shape[2].toInt()
        val buf = logits.floatBuffer
        val sb = StringBuilder()
        var prev = -1
        var lang: Lang? = null
        for (i in 0 until t) {
            var best = 0
            var bestV = Float.NEGATIVE_INFINITY
            val base = i * v
            for (k in 0 until v) {
                val f = buf.get(base + k)
                if (f > bestV) {
                    bestV = f
                    best = k
                }
            }
            if (best != prev && best != 0) {
                val tok = vocab.getOrNull(best).orEmpty()
                if (tok.startsWith("<|") && tok.endsWith("|>")) {
                    when (tok) {
                        "<|ja|>" -> lang = Lang.JA
                        "<|zh|>", "<|yue|>" -> lang = Lang.ZH
                    }
                } else sb.append(tok)
            }
            prev = best
        }
        return sb.toString().replace("▁", " ").trim() to lang
    }

    override fun release() {
        loaded?.let { runCatching { it.session.close() } }
        loaded = null
    }

    companion object {
        private const val TAG = "QnnSenseVoice"
        private const val DIM = 560
        private const val MELS = 80
        private const val FRAME = 400
        private const val SHIFT = 160
        private const val NFFT = 512

        /** [frames] 個 LFR 幀剛好需要多少取樣（15 秒 → 249 幀 → 240000）。 */
        private fun samplesFor(frames: Int): Int {
            // LFR 幀數 = (fbank − 7) / 6 + 1；fbank = 1 + (n − 400) / 160
            val fbankFrames = (frames - 1) * 6 + 7
            val n = (fbankFrames - 1) * SHIFT + FRAME
            // 取到下一個 0.1 秒的整數倍（多出來的不夠再一幀，不影響幀數）
            return (n + 1599) / 1600 * 1600
        }

        private fun readTokens(f: File): Array<String> {
            val map = HashMap<Int, String>()
            f.forEachLine { line ->
                val i = line.lastIndexOf(' ')
                if (i > 0) line.substring(i + 1).toIntOrNull()?.let { map[it] = line.substring(0, i) }
            }
            val n = (map.keys.maxOrNull() ?: -1) + 1
            return Array(n) { map[it].orEmpty() }
        }

        // ── 讀 ONNX 檔的 metadata_props（protobuf 第 14 欄），不讀權重 ──

        fun metadata(src: File): Map<String, String> {
            val meta = mutableMapOf<String, String>()
            RandomAccessFile(src, "r").use { raf ->
                fun varint(): Long {
                    var shift = 0
                    var result = 0L
                    while (true) {
                        val b = raf.read()
                        if (b < 0) error("模型檔提早結束")
                        result = result or ((b and 0x7f).toLong() shl shift)
                        if (b and 0x80 == 0) return result
                        shift += 7
                    }
                }
                while (raf.filePointer < raf.length()) {
                    val key = varint()
                    val field = (key ushr 3).toInt()
                    when ((key and 7).toInt()) {
                        0 -> varint()
                        1 -> raf.seek(raf.filePointer + 8)
                        2 -> {
                            val n = varint()
                            if (field == 14) {
                                val b = ByteArray(n.toInt()).also { raf.readFully(it) }
                                parseKv(b)?.let { (k, v) -> meta[k] = v }
                            } else raf.seek(raf.filePointer + n)
                        }
                        5 -> raf.seek(raf.filePointer + 4)
                        else -> error("模型檔格式不對")
                    }
                }
            }
            return meta
        }

        private fun parseKv(b: ByteArray): Pair<String, String>? {
            var i = 0
            var k: String? = null
            var v = ""
            fun vr(): Long {
                var s = 0
                var r = 0L
                while (true) {
                    val x = b[i++].toInt() and 0xff
                    r = r or ((x and 0x7f).toLong() shl s)
                    if (x and 0x80 == 0) return r
                    s += 7
                }
            }
            while (i < b.size) {
                val key = vr()
                val f = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> vr()
                    2 -> {
                        val n = vr().toInt()
                        val s = String(b, i, n)
                        i += n
                        if (f == 1) k = s else if (f == 2) v = s
                    }
                    1 -> i += 8
                    5 -> i += 4
                    else -> return null
                }
            }
            return k?.let { it to v }
        }

        // ── 前處理：和 kaldi-native-fbank（sherpa-onnx）相同的 80 維 fbank ──

        private val window = DoubleArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1))).pow(0.85) }
        private val bank: List<Pair<Int, DoubleArray>> by lazy { melBank() }

        fun fbank(samples: FloatArray): FloatArray {
            val n = if (samples.size < FRAME) 0 else 1 + (samples.size - FRAME) / SHIFT
            val out = FloatArray(n * MELS)
            val re = DoubleArray(NFFT)
            val im = DoubleArray(NFFT)
            val frame = DoubleArray(FRAME)
            for (f in 0 until n) {
                var mean = 0.0
                for (i in 0 until FRAME) {
                    frame[i] = samples[f * SHIFT + i] * 32768.0
                    mean += frame[i]
                }
                mean /= FRAME
                for (i in 0 until FRAME) frame[i] -= mean
                for (i in FRAME - 1 downTo 1) frame[i] -= 0.97 * frame[i - 1]
                frame[0] -= 0.97 * frame[0]
                java.util.Arrays.fill(re, 0.0)
                java.util.Arrays.fill(im, 0.0)
                for (i in 0 until FRAME) re[i] = frame[i] * window[i]
                fft(re, im)
                for (m in 0 until MELS) {
                    var e = 0.0
                    val (start, w) = bank[m]
                    for (k in w.indices) {
                        val b = start + k
                        e += w[k] * (re[b] * re[b] + im[b] * im[b])
                    }
                    out[f * MELS + m] = ln(max(e, 1.1920929e-7)).toFloat()
                }
            }
            return out
        }

        private fun melBank(): List<Pair<Int, DoubleArray>> {
            fun mel(f: Double) = 1127.0 * ln(1 + f / 700.0)
            val low = mel(20.0)
            val high = mel(8000.0)
            val delta = (high - low) / (MELS + 1)
            val bins = NFFT / 2
            return (0 until MELS).map { m ->
                val l = low + m * delta
                val c = low + (m + 1) * delta
                val r = low + (m + 2) * delta
                val w = DoubleArray(bins) { k ->
                    val mk = mel(16000.0 * k / NFFT)
                    when {
                        mk > l && mk <= c -> (mk - l) / (c - l)
                        mk > c && mk < r -> (r - mk) / (r - c)
                        else -> 0.0
                    }
                }
                val first = w.indexOfFirst { it > 0 }.coerceAtLeast(0)
                val last = w.indexOfLast { it > 0 }.coerceAtLeast(first)
                first to w.copyOfRange(first, last + 1)
            }
        }

        /** 原地 radix-2 FFT。 */
        private fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wr = cos(ang)
                val wi = sin(ang)
                var i = 0
                while (i < n) {
                    var cr = 1.0
                    var ci = 0.0
                    for (k in 0 until len / 2) {
                        val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                        val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                        re[i + k + len / 2] = re[i + k] - ar
                        im[i + k + len / 2] = im[i + k] - ai
                        re[i + k] += ar
                        im[i + k] += ai
                        val ncr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr
                        cr = ncr
                    }
                    i += len
                }
                len = len shl 1
            }
        }

        /** LFR：每 6 幀取一次，把連續 7 幀接成一個 560 維的向量（和 sherpa-onnx 相同）。 */
        fun lfr(feat: FloatArray): FloatArray {
            val t = feat.size / MELS
            val outT = if (t < 7) 0 else (t - 7) / 6 + 1
            val out = FloatArray(outT * 7 * MELS)
            for (i in 0 until outT) System.arraycopy(feat, i * 6 * MELS, out, i * 7 * MELS, 7 * MELS)
            return out
        }
    }
}
