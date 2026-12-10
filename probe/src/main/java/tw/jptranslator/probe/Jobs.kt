package tw.jptranslator.probe

import android.content.Context
import android.os.Bundle
import android.os.Process
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 子行程寫結果的地方：每一行立刻寫進檔案（閃退也留得住），同時送回主畫面顯示。 */
class Out(private val file: File, private val send: (String) -> Unit) {
    private val stream = FileOutputStream(file, true)

    @Synchronized
    fun line(s: String = "") {
        stream.write((s + "\n").toByteArray())
        stream.flush()
        stream.fd.sync()
        if (s.isNotBlank()) send(s.lines().first())
    }

    fun block(s: String) = s.trimEnd().lines().forEach { line(it) }

    fun close() = runCatching { stream.close() }
}

/**
 * 在子行程（:worker）裡跑的各個測試。每個測試都是獨立的子行程，
 * 原生程式崩潰只會讓那一個測試失敗，主畫面會把原因記下來，接著跑下一個。
 */
object Jobs {

    // 每個測試回傳的結果（例如 CPU 測速最快的設定），給後面的測試用
    const val R_BEST_THREADS = "bestThreads"
    const val R_BEST_PIN = "bestPin"
    const val R_BEST_TG = "bestTg"

    fun run(context: Context, name: String, args: Bundle, out: Out): Bundle {
        val result = Bundle()
        when (name) {
            "sys" -> sys(context, out)
            "opencl-info" -> out.block(Native.text(Native.openclInfo()))
            "vulkan-info" -> out.block(Native.text(Native.vulkanInfo()))
            "cpu-bench" -> cpuBench(context, args, out, result)
            "sustained" -> sustained(context, args, out)
            "opencl-bench" -> openclBench(context, args, out)
            "nnapi-info" -> out.block(Native.text(Native.nnapiInfo()))
            "asr" -> asr(context, args, out)
            "qnn" -> qnn(context, args, out)
            else -> out.line("不認得的測試：$name")
        }
        return result
    }

    private fun libDir(context: Context) = context.applicationInfo.nativeLibraryDir

    private fun llamaInit(context: Context, out: Out, opencl: Boolean, abortFile: File) {
        val cache = File(context.cacheDir, "opencl-kernels").apply { mkdirs() }
        out.block(Native.text(Native.llamaInit(libDir(context), opencl, abortFile.path, cache.path)))
        flushLlamaLog(out, onlyProblems = true)
    }

    /** llama.cpp 的記錄：onlyProblems 時只留警告和錯誤（不然載入模型會印出幾百行）。 */
    private fun flushLlamaLog(out: Out, onlyProblems: Boolean, keyword: Regex? = null) {
        val log = Native.text(Native.takeLog())
        val lines = log.lines().filter { l ->
            l.isNotBlank() && (!onlyProblems || l.startsWith("[W]") || l.startsWith("[E]") ||
                (keyword != null && keyword.containsMatchIn(l)))
        }
        if (lines.isEmpty()) return
        out.line("  llama.cpp 記錄：")
        lines.takeLast(200).forEach { out.line("    $it") }
    }

    // ── 1. 系統資訊 ──────────────────────────────────────────

    private fun sys(context: Context, out: Out) {
        out.block(SysInfo.deviceReport())
        out.line()
        out.line("── CPU 指令集（getauxval，核心回報的）──")
        out.block(Native.text(Native.cpuFeatures()))
        out.line()
        out.line("── CPU 核心與頻率 ──")
        out.block(SysInfo.cpuReport())
        out.line("綁定核心時的順序（最快的在前）：${SysInfo.coresFastestFirst()}")
        out.line()
        out.line("── 記憶體 ──")
        out.block(SysInfo.memoryReport(context))
        out.line()
        out.line("── 電源與溫度 ──")
        out.line(SysInfo.powerReport(context))
        out.line()
        out.line("── llama.cpp（b13044）挑選的 CPU 後端 ──")
        llamaInit(context, out, opencl = false, abortFile = File(context.cacheDir, "abort-sys.txt"))
    }

    // ── 3. CPU 測速 ──────────────────────────────────────────

    private fun loadModel(out: Out, path: String, gpu: Boolean, pp: Int, tg: Int): Long {
        if (!File(path).isFile) {
            out.line("找不到模型檔：$path（下載失敗或還沒下載）")
            return 0
        }
        val h = Native.benchLoad(path, gpu, nCtx = maxOf(pp, tg) + 64, nBatch = maxOf(pp, 32))
        val msg = Native.text(Native.lastError())
        if (h == 0L) {
            out.line("載入失敗：$msg")
            flushLlamaLog(out, onlyProblems = true)
        } else {
            out.line("模型：$msg")
        }
        return h
    }

    private fun fmtRes(r: DoubleArray, pp: Boolean, tg: Boolean): String {
        val a = if (pp) "讀入提示 %6.1f t/s（%.1f–%.1f）".format(r[0], r[1], r[2]) else ""
        val b = if (tg) "生成 %5.1f t/s（%.1f–%.1f）".format(r[3], r[4], r[5]) else ""
        return listOf(a, b).filter { it.isNotEmpty() }.joinToString("｜")
    }

    private fun cpuBench(context: Context, args: Bundle, out: Out, result: Bundle) {
        val quant = args.getString("quant")!!
        val path = args.getString("model")!!
        val pp = args.getInt("pp")
        val tg = args.getInt("tg")
        val reps = args.getInt("reps")
        val cooldown = args.getInt("cooldown")
        val threadsList = args.getIntArray("threads")!!
        val abort = File(args.getString("partFile")!!)
        llamaInit(context, out, opencl = false, abortFile = abort)
        val cores = SysInfo.coresFastestFirst()
        out.line("量化格式：$quant；讀入提示 $pp tokens、生成 $tg tokens，每組 $reps 次取平均（另先暖機一次）；每組之間休息 $cooldown 秒")
        out.line("綁定核心 = 是：n 條執行緒固定在最快的 n 個核心（$cores 的前 n 個，strict）；否：由系統排程")
        val h = loadModel(out, path, gpu = false, pp, tg)
        if (h == 0L) return
        flushLlamaLog(out, onlyProblems = true, keyword = Regex("repack|CPU_REPACK|extra buffer", RegexOption.IGNORE_CASE))
        out.line()
        out.line("執行緒｜綁定｜結果｜開始時的狀態")
        var bestTg = 0.0
        for (t in threadsList) {
            for (pin in listOf(false, true)) {
                if (cooldown > 0) Thread.sleep(cooldown * 1000L)
                val state = SysInfo.thermalLine(context) + "，" + SysInfo.clusterFreqLine()
                val cpus = if (pin) cores.take(t).toIntArray() else null
                val r = Native.benchRun(h, t, cpus, pp, tg, reps, warmup = true)
                val label = "$quant  執行緒 $t｜綁定 ${if (pin) "是" else "否"}"
                if (r == null) {
                    out.line("$label｜失敗：${Native.text(Native.lastError())}")
                    flushLlamaLog(out, onlyProblems = true)
                    continue
                }
                out.line("$label｜${fmtRes(r, pp > 0, tg > 0)}｜$state")
                if (r[3] > bestTg) {
                    bestTg = r[3]
                    result.putInt(R_BEST_THREADS, t)
                    result.putBoolean(R_BEST_PIN, pin)
                    result.putDouble(R_BEST_TG, r[3])
                }
            }
        }
        flushLlamaLog(out, onlyProblems = true)
        Native.benchFree(h)
        if (bestTg > 0) {
            out.line("生成最快：執行緒 ${result.getInt(R_BEST_THREADS)}、綁定 ${if (result.getBoolean(R_BEST_PIN)) "是" else "否"}，%.1f t/s".format(bestTg))
        }
    }

    // ── 3b. 連續 N 分鐘（看降頻）────────────────────────────────

    private fun sustained(context: Context, args: Bundle, out: Out) {
        val quant = args.getString("quant")!!
        val path = args.getString("model")!!
        val threads = args.getInt("threads")
        val pin = args.getBoolean("pin")
        val minutes = args.getInt("minutes")
        val pp = args.getInt("pp")
        val tg = args.getInt("tg")
        llamaInit(context, out, opencl = false, abortFile = File(args.getString("partFile")!!))
        out.line("設定：$quant、執行緒 $threads、綁定 ${if (pin) "是" else "否"}，連續 $minutes 分鐘，每一輪＝讀入提示 $pp + 生成 $tg tokens，中間不休息")
        val h = loadModel(out, path, gpu = false, pp, tg)
        if (h == 0L) return
        val cpus = if (pin) SysInfo.coresFastestFirst().take(threads).toIntArray() else null
        out.line("開始前：${SysInfo.thermalLine(context)}，${SysInfo.clusterFreqLine()}")
        out.line("經過時間｜讀入提示 t/s｜生成 t/s｜目前頻率｜溫度")
        val start = System.nanoTime()
        val endNs = start + minutes * 60_000_000_000L
        val samples = mutableListOf<Triple<Double, Double, Double>>() // 秒, pp, tg
        while (System.nanoTime() < endNs) {
            val r = Native.benchRun(h, threads, cpus, pp, tg, 1, warmup = false)
            val sec = (System.nanoTime() - start) / 1e9
            if (r == null) {
                out.line("%5.0f 秒｜失敗：%s".format(sec, Native.text(Native.lastError())))
                break
            }
            samples += Triple(sec, r[0], r[3])
            out.line("%5.0f 秒｜%6.1f｜%5.1f｜%s｜%s".format(sec, r[0], r[3], SysInfo.clusterFreqLine(), SysInfo.thermalLine(context)))
        }
        Native.benchFree(h)
        if (samples.size >= 2) {
            val firstMin = samples.filter { it.first <= 60 }.ifEmpty { samples.take(1) }
            val lastMin = samples.filter { it.first >= samples.last().first - 60 }
            fun avg(l: List<Triple<Double, Double, Double>>, f: (Triple<Double, Double, Double>) -> Double) = l.map(f).average()
            val pp0 = avg(firstMin) { it.second }
            val pp1 = avg(lastMin) { it.second }
            val tg0 = avg(firstMin) { it.third }
            val tg1 = avg(lastMin) { it.third }
            out.line("摘要：第一分鐘平均 讀入提示 %.1f、生成 %.1f t/s；最後一分鐘平均 讀入提示 %.1f、生成 %.1f t/s".format(pp0, tg0, pp1, tg1))
            out.line("掉了：讀入提示 %.0f%%、生成 %.0f%%".format((1 - pp1 / pp0) * 100, (1 - tg1 / tg0) * 100))
        }
    }

    // ── 4. llama.cpp OpenCL 後端 ────────────────────────────────

    private fun openclBench(context: Context, args: Bundle, out: Out) {
        val quant = args.getString("quant")!!
        val path = args.getString("model")!!
        val pp = args.getInt("pp")
        val tg = args.getInt("tg")
        val reps = args.getInt("reps")
        if (!BuildConfig.WITH_OPENCL) {
            out.line("這個 APK 建置時關閉了 OpenCL 後端（-PprobeOpencl=false），略過")
            return
        }
        llamaInit(context, out, opencl = true, abortFile = File(args.getString("partFile")!!))
        out.line("── OpenCL 後端初始化的記錄 ──")
        flushLlamaLog(out, onlyProblems = false)
        out.line("量化格式：$quant；全部層放到 GPU（n_gpu_layers=999）；第一次載入要編譯 OpenCL kernel，會比較久")
        val h = loadModel(out, path, gpu = true, pp, tg)
        flushLlamaLog(out, onlyProblems = true, keyword = Regex("offload|OpenCL|Adreno|buffer size|graph splits", RegexOption.IGNORE_CASE))
        if (h == 0L) return
        out.line("CPU 執行緒｜結果｜開始時的狀態")
        for (t in listOf(1, 4, 8)) {
            val state = SysInfo.thermalLine(context)
            val r = Native.benchRun(h, t, null, pp, tg, reps, warmup = true)
            if (r == null) {
                out.line("$quant OpenCL 執行緒 $t｜失敗：${Native.text(Native.lastError())}")
                flushLlamaLog(out, onlyProblems = true)
                continue
            }
            out.line("$quant OpenCL 執行緒 $t｜${fmtRes(r, pp > 0, tg > 0)}｜$state")
        }
        flushLlamaLog(out, onlyProblems = true)
        Native.benchFree(h)
    }

    // ── 5. sherpa-onnx：SenseVoice 用不同的執行方式 ─────────────────

    private fun asr(context: Context, args: Bundle, out: Out) {
        val provider = args.getString("provider")!!
        val model = args.getString("model")!!
        val tokens = args.getString("tokens")!!
        val wav = args.getString("wav")!!
        for (f in listOf(model, tokens, wav)) if (!File(f).isFile) {
            out.line("找不到 $f（下載失敗或還沒下載）")
            return
        }
        val (samples, rate) = readWav(File(wav))
        out.line("執行方式（provider）：$provider；測試錄音 ja.wav：%.1f 秒、%d Hz".format(samples.size.toDouble() / rate, rate))
        if (provider == "qnn") {
            // QNN 的 HTP skel 要從這裡讀
            runCatching { OfflineRecognizer.prependAdspLibraryPath(libDir(context)) }
                .onFailure { out.line("prependAdspLibraryPath 失敗：$it") }
        }
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(model = model, language = "", useInverseTextNormalization = true),
                tokens = tokens,
                numThreads = 4,
                debug = true,
                provider = provider,
            ),
        )
        var t0 = System.nanoTime()
        val rec = try {
            OfflineRecognizer(null, config)
        } catch (e: Throwable) {
            out.line("載入失敗：$e")
            appendLogcat(out, Regex("sherpa|onnx|nnapi|qnn|xnnpack|provider", RegexOption.IGNORE_CASE))
            return
        }
        out.line("載入：%.2f 秒".format((System.nanoTime() - t0) / 1e9))
        val times = mutableListOf<Double>()
        var text = ""
        repeat(4) { i ->
            t0 = System.nanoTime()
            val s = rec.createStream()
            s.acceptWaveform(samples, rate)
            rec.decode(s)
            val r = rec.getResult(s)
            s.release()
            val sec = (System.nanoTime() - t0) / 1e9
            if (i > 0) times += sec // 第一次含暖機，不算
            text = "${r.text}（語言 ${r.lang}）"
            out.line("第 ${i + 1} 次辨識：%.3f 秒%s".format(sec, if (i == 0) "（暖機，不列入平均）" else ""))
        }
        rec.release()
        val avg = times.average()
        out.line("平均 %.3f 秒，即時倍率 RTF %.3f（10 秒語音約 %.2f 秒）".format(avg, avg / (samples.size.toDouble() / rate), avg / (samples.size.toDouble() / rate) * 10))
        out.line("辨識結果：$text")
        out.line("注意：sherpa-onnx 遇到不支援的 provider 常會自動改用 CPU，要看下面的記錄才知道實際用了什麼")
        appendLogcat(out, Regex("sherpa|onnx|nnapi|qnn|xnnpack|provider|fallback|execution", RegexOption.IGNORE_CASE))
    }

    /** 16-bit PCM 單聲道 WAV（sherpa 的測試檔就是這種格式）。 */
    private fun readWav(f: File): Pair<FloatArray, Int> {
        RandomAccessFile(f, "r").use { raf ->
            val bytes = ByteArray(raf.length().toInt())
            raf.readFully(bytes)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var pos = 12
            var rate = 16000
            var channels = 1
            var bits = 16
            while (pos + 8 <= bytes.size) {
                val id = String(bytes, pos, 4, Charsets.US_ASCII)
                val size = bb.getInt(pos + 4)
                if (id == "fmt ") {
                    channels = bb.getShort(pos + 10).toInt()
                    rate = bb.getInt(pos + 12)
                    bits = bb.getShort(pos + 22).toInt()
                } else if (id == "data") {
                    require(bits == 16) { "只支援 16-bit WAV（這個是 $bits-bit）" }
                    val n = minOf(size, bytes.size - pos - 8) / 2 / channels
                    val out = FloatArray(n)
                    for (i in 0 until n) out[i] = bb.getShort(pos + 8 + i * 2 * channels) / 32768f
                    return out to rate
                }
                pos += 8 + size + (size and 1)
            }
            error("WAV 裡沒有 data 區塊")
        }
    }

    // ── 6. Qualcomm QNN ──────────────────────────────────────

    private fun qnn(context: Context, args: Bundle, out: Out) {
        val lib = args.getString("lib")!!
        val dir = libDir(context)
        val bundled = File(dir).listFiles()?.map { it.name }?.filter { it.startsWith("libQnn") }?.sorted().orEmpty()
        out.line("APK 內的 QNN 函式庫（qnn-runtime ${BuildConfig.QNN_VERSION}，來自 Maven Central）：" +
            if (bundled.isEmpty()) "沒有（建置時用 -PprobeQnn=false 關掉了）" else bundled.joinToString())
        val vendor = listOf("/vendor/lib64", "/system/lib64", "/odm/lib64").flatMap { d ->
            (File(d).listFiles()?.map { it.name } ?: emptyList()).filter { it.contains("Qnn", true) || it == "libcdsprpc.so" }.map { "$d/$it" }
        }
        out.line("系統內建的 QNN / FastRPC 函式庫：" + vendor.ifEmpty { listOf("（沒有，或沒有權限列出）") }.joinToString())
        if (bundled.isEmpty()) {
            out.line("結論：沒有 QNN 函式庫可以測（需要 QNN SDK 或 qnn-runtime）")
            return
        }
        // HTP 的 skel（libQnnHtpV79Skel.so）是由 NPU 那一端透過 FastRPC 讀取的，用 ADSP_LIBRARY_PATH 指定位置
        val adsp = listOf(dir, "/vendor/lib/rfsa/adsp", "/vendor/dsp/cdsp", "/system/lib/rfsa/adsp", "/dsp").joinToString(";")
        out.block(Native.text(Native.qnnProbe("$dir/$lib", adsp)))
        appendLogcat(out, Regex("qnn|htp|fastrpc|adsprpc|cdsp|dsp", RegexOption.IGNORE_CASE))
    }

    // ── 共用：這個行程的 logcat ──────────────────────────────────

    /** 讀這個子行程自己的 logcat（不需要權限：App 只看得到自己 UID 的記錄）。 */
    fun appendLogcat(out: Out, filter: Regex? = null, maxLines: Int = 80) {
        val lines = ownLogcat(Process.myPid()).filter { filter == null || filter.containsMatchIn(it) }
        out.line("  logcat（這個子行程，${if (filter != null) "篩選相關的、" else ""}最後 $maxLines 行）：")
        if (lines.isEmpty()) out.line("    （沒有）")
        lines.takeLast(maxLines).forEach { out.line("    $it") }
    }

    fun ownLogcat(pid: Int): List<String> = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "time", "--pid=$pid", "-t", "3000").redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text.lines().filter { it.isNotBlank() && !it.startsWith("-----") }
    }.getOrElse { listOf("（無法讀取 logcat：$it）") }
}
