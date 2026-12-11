package tw.jptranslator.probe

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.Bundle
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 直接用 ONNX Runtime（QNN 版，Maven：com.microsoft.onnxruntime:onnxruntime-android-qnn）跑 SenseVoice，
 * 不經過 sherpa-onnx，才能選 QNN（NPU／GPU）、XNNPACK、NNAPI 等執行方式。
 * 前處理（fbank 80 維 → LFR 7/6 → CMVN）和 CTC 解碼在這裡自己做，結果應該和 sherpa-onnx 一樣。
 */
object OrtAsr {

    fun info(out: Out) {
        if (!BuildConfig.WITH_ORT_QNN) {
            out.line("這個 APK 建置時關閉了 ONNX Runtime（QNN 版），略過")
            return
        }
        val env = OrtEnvironment.getEnvironment()
        out.line("ONNX Runtime 版本：${env.version}（Maven ${BuildConfig.ORT_VERSION}）")
        out.line("編進去的執行方式：${OrtEnvironment.getAvailableProviders().joinToString()}")
        runCatching { env.epDevices }
            .onSuccess { l -> l.forEach { d -> out.line("  EP 裝置：${d.epName}（${d.epVendor}），${d.device.type} ${d.device.vendor} ${d.device.deviceId}") } }
            .onFailure { out.line("列出 EP 裝置失敗：$it") }
    }

    /**
     * args：provider（cpu／qnn-htp／qnn-gpu）、model、tokens、wav、threads、
     * freeze（true = 先把 x_length／language／text_norm 改成常數，讓整張圖形狀固定；見 OnnxStatic）。
     */
    fun run(context: Context, args: Bundle, out: Out) {
        if (!BuildConfig.WITH_ORT_QNN) {
            out.line("這個 APK 建置時關閉了 ONNX Runtime（QNN 版），略過")
            return
        }
        val provider = args.getString("provider")!!
        val model = args.getString("model")!!
        val tokensFile = args.getString("tokens")!!
        val wav = args.getString("wav")!!
        val threads = args.getInt("threads", 4)
        val freeze = args.getBoolean("freeze", false)
        for (f in listOf(model, tokensFile, wav)) if (!File(f).isFile) {
            out.line("找不到 $f（下載失敗或還沒下載）")
            return
        }
        val (samples, rate) = Jobs.readWav(File(wav))
        val audioSec = samples.size.toDouble() / rate
        out.line("模型 ${File(model).name}，執行方式 $provider，CPU 執行緒 $threads；ja.wav %.1f 秒".format(audioSec))

        var t0 = System.nanoTime()
        val fbank = fbank(samples)
        val lfr = lfr(fbank, 7, 6)
        val frames = lfr.size / 560
        out.line("前處理：%d 個 fbank 幀 → %d 個 LFR 幀（%.0f ms）".format(fbank.size / 80, frames, (System.nanoTime() - t0) / 1e6))

        var modelPath = model
        if (freeze) {
            t0 = System.nanoTime()
            val src = File(model)
            val meta = runCatching { OnnxStatic.metadata(src) }.getOrElse {
                out.line("讀模型 metadata 失敗：$it")
                return
            }
            val consts = mapOf(
                "x_length" to frames,
                "language" to (meta["lang_ja"]?.toIntOrNull() ?: 0),
                "text_norm" to (meta["with_itn"]?.toIntOrNull() ?: 14),
            )
            val dst = File(context.filesDir, "static/${src.nameWithoutExtension}-T$frames.onnx")
            if (!dst.isFile) {
                val removed = runCatching { OnnxStatic.freezeInputs(src, dst, consts) }.getOrElse {
                    dst.delete()
                    out.line("改寫模型失敗：$it")
                    return
                }
                if (removed.isEmpty()) {
                    out.line("模型裡沒有 x_length／language／text_norm 這些輸入，無法改寫")
                    return
                }
                out.line("改寫成固定形狀的模型：${removed.joinToString()} 改成常數 $consts，輸入長度固定 $frames 幀（%.1f 秒）".format((System.nanoTime() - t0) / 1e9))
            } else out.line("使用先前改寫好的固定形狀模型（輸入長度 $frames 幀）")
            out.line("  （實際使用時要把語音補到固定長度，例如每段 10 秒，一種長度一個模型）")
            modelPath = dst.path
        }

        // 記錄等級 INFO：QNN 會在 logcat 寫出「多少個節點跑在 NPU 上」
        val env = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_INFO, "probe")
        val lib = Jobs.libDir(context)
        val fp16 = args.getBoolean("fp16", true)
        // v3：HTP 第一次建立 session 要編譯 206 秒。用 QNN 的 context cache 把編好的圖存起來，第二次直接載入。
        val ctxFile = File("$modelPath.${provider}${if (fp16) "-fp16" else "-fp32"}.ctx.onnx")
        fun options(dumpCtx: Boolean): OrtSession.SessionOptions? {
            val opts = OrtSession.SessionOptions()
            opts.setIntraOpNumThreads(threads)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            opts.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_INFO)
            // QNN 需要固定的輸入形狀
            opts.setSymbolicDimensionValue("N", 1)
            opts.setSymbolicDimensionValue("T", frames.toLong())
            when (provider) {
                "cpu" -> {}
                "qnn-htp" -> {
                    android.system.Os.setenv("ADSP_LIBRARY_PATH", Jobs.adspPath(context), true)
                    opts.addQnn(
                        mapOf(
                            "backend_path" to "$lib/libQnnHtp.so",
                            "htp_performance_mode" to "burst",
                            "enable_htp_fp16_precision" to if (fp16) "1" else "0",
                            "htp_graph_finalization_optimization_mode" to "3",
                        )
                    )
                }
                "qnn-gpu" -> opts.addQnn(mapOf("backend_path" to "$lib/libQnnGpu.so"))
                else -> {
                    out.line("不認得的執行方式：$provider")
                    return null
                }
            }
            if (dumpCtx) {
                opts.addConfigEntry("ep.context_enable", "1")
                opts.addConfigEntry("ep.context_file_path", ctxFile.path)
            }
            return opts
        }
        val useCache = provider == "qnn-htp" && args.getBoolean("cache", true)
        val fromCache = useCache && ctxFile.isFile
        if (provider == "qnn-htp") out.line("HTP 精度：${if (fp16) "fp16（enable_htp_fp16_precision=1）" else "fp32（enable_htp_fp16_precision=0）"}")
        t0 = System.nanoTime()
        val session = try {
            val o = options(dumpCtx = useCache && !fromCache) ?: return
            env.createSession(if (fromCache) ctxFile.path else modelPath, o)
        } catch (e: Throwable) {
            out.line("建立 session 失敗：${e.message ?: e}")
            Jobs.appendLogcat(out, LOG_FILTER, maxLines = 60)
            return
        }
        out.line("建立 session%s：%.1f 秒".format(
            when {
                fromCache -> "（從先前存的編譯結果 ${ctxFile.name} 載入）"
                useCache -> "（含編譯圖，編好的結果存到 ${ctxFile.name}）"
                else -> "（含編譯圖）"
            }, (System.nanoTime() - t0) / 1e9))

        val meta = session.metadata.customMetadata
        val negMean = meta["neg_mean"]?.split(',')?.map { it.trim().toFloat() }
        val invStd = meta["inv_stddev"]?.split(',')?.map { it.trim().toFloat() }
        if (negMean == null || invStd == null || negMean.size != 560 || invStd.size != 560) {
            out.line("模型裡沒有 CMVN 參數（neg_mean／inv_stddev），不是 sherpa-onnx 匯出的 SenseVoice？")
            session.close()
            return
        }
        for (i in 0 until frames) for (j in 0 until 560) {
            val k = i * 560 + j
            lfr[k] = (lfr[k] + negMean[j]) * invStd[j]
        }
        val lang = meta["lang_ja"]?.toIntOrNull() ?: 0
        val itn = meta["with_itn"]?.toIntOrNull() ?: 14
        val vocab = File(tokensFile).readLines().associate { line ->
            val i = line.lastIndexOf(' ')
            line.substring(i + 1).toInt() to line.substring(0, i)
        }

        val times = mutableListOf<Double>()
        var text = ""
        var lastLogits: FloatArray? = null
        var vocabSize = 0
        try {
            repeat(4) { rep ->
                t0 = System.nanoTime()
                OnnxTensor.createTensor(env, FloatBuffer.wrap(lfr), longArrayOf(1, frames.toLong(), 560)).use { x ->
                    OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(frames)), longArrayOf(1)).use { xl ->
                        OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(lang)), longArrayOf(1)).use { l ->
                            OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(itn)), longArrayOf(1)).use { tn ->
                                val feed = mapOf("x" to x, "x_length" to xl, "language" to l, "text_norm" to tn)
                                    .filterKeys { it in session.inputNames }
                                session.run(feed).use { res ->
                                    val logits = res[0] as OnnxTensor
                                    text = ctcGreedy(logits, vocab)
                                    vocabSize = logits.info.shape[2].toInt()
                                    lastLogits = logits.floatBuffer.let { fb -> FloatArray(fb.remaining()).also { fb.get(it) } }
                                }
                            }
                        }
                    }
                }
                val sec = (System.nanoTime() - t0) / 1e9
                if (rep > 0) times += sec
                out.line("第 ${rep + 1} 次：%.3f 秒%s".format(sec, if (rep == 0) "（暖機，不列入平均）" else ""))
            }
            val avg = times.average()
            out.line("平均 %.3f 秒，RTF %.3f（10 秒語音約 %.2f 秒；不含前處理）".format(avg, avg / audioSec, avg / audioSec * 10))
            out.line("辨識結果：$text")
            lastLogits?.let { out.line("輸出數值：${stats(it)}") }
        } catch (e: Throwable) {
            out.line("推論失敗：${e.message ?: e}")
        }
        session.close()

        // 不是 CPU 時，用 CPU 跑同一個模型對答案，看 NPU／GPU 算出來的數字差多少（v3 的 HTP 輸出是空字串）
        val got = lastLogits
        if (provider != "cpu" && got != null) {
            runCatching {
                val o = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(threads)
                    setSymbolicDimensionValue("N", 1)
                    setSymbolicDimensionValue("T", frames.toLong())
                }
                env.createSession(modelPath, o).use { cpu ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(lfr), longArrayOf(1, frames.toLong(), 560)).use { x ->
                        OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(frames)), longArrayOf(1)).use { xl ->
                            OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(lang)), longArrayOf(1)).use { l ->
                                OnnxTensor.createTensor(env, IntBuffer.wrap(intArrayOf(itn)), longArrayOf(1)).use { tn ->
                                    val feed = mapOf("x" to x, "x_length" to xl, "language" to l, "text_norm" to tn)
                                        .filterKeys { it in cpu.inputNames }
                                    cpu.run(feed).use { res ->
                                        val t = res[0] as OnnxTensor
                                        val ref = t.floatBuffer.let { fb -> FloatArray(fb.remaining()).also { fb.get(it) } }
                                        out.line("和 CPU 對答案：${compare(got, ref, vocabSize)}")
                                    }
                                }
                            }
                        }
                    }
                }
            }.onFailure { out.line("和 CPU 對答案失敗：$it") }
        }

        // 剛編好並存了編譯結果：再載入一次，看實際 App 第二次啟動要等多久
        if (useCache && !fromCache && ctxFile.isFile) {
            runCatching {
                val o = options(dumpCtx = false) ?: return@runCatching
                t0 = System.nanoTime()
                env.createSession(ctxFile.path, o).use { }
                out.line("從存好的編譯結果重新載入：%.1f 秒（%s）".format((System.nanoTime() - t0) / 1e9, SysInfo.mib(ctxFile.length())))
            }.onFailure { out.line("從存好的編譯結果重新載入失敗：${it.message ?: it}") }
        }
        Jobs.appendLogcat(out, LOG_FILTER, maxLines = 60)
    }

    private val LOG_FILTER = Regex(
        "QNN|partition|supported|fallback|nnapi|xnnpack|execution provider|EP|HTP|error|fail",
        RegexOption.IGNORE_CASE,
    )

    private fun stats(a: FloatArray): String {
        var nan = 0; var inf = 0; var maxAbs = 0f
        for (v in a) when {
            v.isNaN() -> nan++
            v.isInfinite() -> inf++
            else -> if (kotlin.math.abs(v) > maxAbs) maxAbs = kotlin.math.abs(v)
        }
        return "共 ${a.size} 個，NaN $nan 個，無限大 $inf 個，最大絕對值 %.2f".format(maxAbs) +
            if (nan > 0) "（有 NaN：通常是 fp16 溢位）" else ""
    }

    private fun compare(got: FloatArray, ref: FloatArray, v: Int): String {
        if (got.size != ref.size || v <= 0) return "大小不同（${got.size} / ${ref.size}）"
        var maxDiff = 0.0
        for (i in got.indices) if (!got[i].isNaN()) maxDiff = maxOf(maxDiff, kotlin.math.abs((got[i] - ref[i]).toDouble()))
        val frames = got.size / v
        var same = 0
        for (f in 0 until frames) {
            fun arg(a: FloatArray): Int {
                var b = 0; var bv = Float.NEGATIVE_INFINITY
                for (k in 0 until v) { val x = a[f * v + k]; if (x > bv) { bv = x; b = k } }
                return b
            }
            if (arg(got) == arg(ref)) same++
        }
        return "最大差 %.3f（不算 NaN），每一幀選到的字和 CPU 相同的比例 %d / %d".format(maxDiff, same, frames)
    }

    private fun ctcGreedy(logits: OnnxTensor, vocab: Map<Int, String>): String {
        val shape = logits.info.shape // [1, T, V]
        val t = shape[1].toInt()
        val v = shape[2].toInt()
        val buf = logits.floatBuffer
        val ids = mutableListOf<Int>()
        var prev = -1
        for (i in 0 until t) {
            var best = 0
            var bestV = Float.NEGATIVE_INFINITY
            for (k in 0 until v) {
                val f = buf.get(i * v + k)
                if (f > bestV) { bestV = f; best = k }
            }
            if (best != prev && best != 0) ids += best
            prev = best
        }
        return ids.joinToString("") { vocab[it] ?: "<$it>" }.replace("▁", " ").trim()
    }

    // ── 前處理：和 kaldi／kaldi-native-fbank 相同的 80 維 fbank ─────────

    private const val FRAME = 400   // 25 ms
    private const val SHIFT = 160   // 10 ms
    private const val NFFT = 512
    private const val MELS = 80

    fun fbank(samples: FloatArray): FloatArray {
        val n = if (samples.size < FRAME) 0 else 1 + (samples.size - FRAME) / SHIFT
        val out = FloatArray(n * MELS)
        val window = DoubleArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1))).pow(0.85) }
        val bank = melBank()
        val re = DoubleArray(NFFT)
        val im = DoubleArray(NFFT)
        val frame = DoubleArray(FRAME)
        for (f in 0 until n) {
            var mean = 0.0
            for (i in 0 until FRAME) { frame[i] = samples[f * SHIFT + i] * 32768.0; mean += frame[i] }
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
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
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
            val wi = kotlin.math.sin(ang)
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
    fun lfr(feat: FloatArray, m: Int, n: Int): FloatArray {
        val t = feat.size / MELS
        val outT = if (t < m) 0 else (t - m) / n + 1
        val out = FloatArray(outT * m * MELS)
        for (i in 0 until outT) System.arraycopy(feat, i * n * MELS, out, i * m * MELS, m * MELS)
        return out
    }

    @Suppress("unused")
    private fun rms(a: FloatArray) = sqrt(a.fold(0.0) { s, x -> s + x * x } / a.size)
}
