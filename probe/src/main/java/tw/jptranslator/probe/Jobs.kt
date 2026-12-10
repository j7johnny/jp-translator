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

    // 測試參數：子行程的畫面要不要放到最上層（Runner 和 ProbeService 都看這個）
    const val A_TOP = "top"

    // 每個測試回傳的結果（例如 CPU 測速最快的設定），給後面的測試用
    const val R_BEST_THREADS = "bestThreads"
    const val R_BEST_PIN = "bestPin"
    const val R_BEST_POLL = "bestPoll"
    const val R_BEST_TG = "bestTg"
    const val R_BEST_PP = "bestPp"
    const val R_ALL_CORES = "allCores"
    const val R_OK = "ok"
    const val R_MODEL = "model"
    const val R_MODEL_DIR = "modelDir"
    const val R_LEFT_SCREEN = "leftScreen"
    const val R_TOKENIZER = "tokenizer"
    const val R_NAME = "name"
    const val R_CHIPSET = "chipset"

    fun run(context: Context, name: String, args: Bundle, out: Out): Bundle {
        val result = Bundle()
        when (name) {
            "sys" -> sys(context, out)
            "diag" -> diag(context, out, result)
            "opencl-info" -> out.block(Native.text(Native.openclInfo()))
            "vulkan-info" -> out.block(Native.text(Native.vulkanInfo()))
            "llama-bench" -> llamaBench(context, args, out, result)
            "sustained" -> sustained(context, args, out)
            "nnapi-info" -> out.block(Native.text(Native.nnapiInfo()))
            "asr" -> asr(context, args, out)
            "qnn" -> qnn(context, args, out)
            "geniex-info" -> GenieXJobs.info(context, out, result)
            "geniex-pull" -> GenieXJobs.pull(context, args, out, result)
            "geniex-llm" -> GenieXJobs.llm(context, args, out, result)
            "ort-info" -> OrtAsr.info(out)
            "ort-asr" -> OrtAsr.run(context, args, out)
            "android-asr" -> MlKitJobs.platformAsr(context, args, out, result)
            "mlkit-asr" -> MlKitJobs.asr(context, args, out, result)
            "mlkit-speech-translate" -> MlKitJobs.speechTranslate(context, args, out, result)
            "mlkit-prompt" -> MlKitJobs.prompt(context, args, out, result)
            "vendor-ai" -> MlKitJobs.vendorAi(context, args, out, result)
            "live-caption" -> MlKitJobs.liveCaption(context, args, out, result)
            "tr-cpu" -> TranslateJobs.cpu(context, args, out, result)
            "tr-geniex" -> TranslateJobs.geniex(context, args, out, result)
            "tr-mlkit" -> MlKitJobs.translateClassic(context, args, out, result)
            "tr-android" -> MlKitJobs.translateAndroid(context, args, out, result)
            "power-idle" -> powerIdle(context, args, out)
            "fetch" -> fetch(context, args, out, result)
            else -> out.line("不認得的測試：$name")
        }
        return result
    }

    /**
     * v0.9：遠端用 `/probe try fetch url=… name=… size=… [sha256=…]` 下載一個檔案到模型資料夾，之後的測試可以只寫檔名。
     * 只接受 Hugging Face 和 GitHub 的網址；大小一定要給（用來檢查下載完整）。
     */
    private fun fetch(context: Context, args: Bundle, out: Out, result: Bundle) {
        val url = args.getString("url").orEmpty()
        val name = args.getString("name").orEmpty()
        val size = when (val v = args.get("size")) { is Int -> v.toLong(); is Double -> v.toLong(); is String -> v.toLongOrNull() ?: 0L; else -> 0L }
        val host = runCatching { java.net.URL(url).host }.getOrDefault("")
        when {
            !url.startsWith("https://") || host !in setOf("huggingface.co", "github.com") -> { out.line("!! 只接受 https://huggingface.co 或 https://github.com 的網址：$url"); return }
            name.isEmpty() || name.contains('/') || name.startsWith(".") -> { out.line("!! 檔名不對：$name"); return }
            size <= 0 -> { out.line("!! 要給檔案大小（size=位元組數）"); return }
        }
        val m = ModelFile(name, url, size, args.getString("sha256"))
        out.line("下載 $url → 模型資料夾/$name（${size shr 20} MiB）")
        var last = 0L
        val err = Models.download(context, m, { msg ->
            if (System.currentTimeMillis() - last > 15_000) { last = System.currentTimeMillis(); out.line("  $msg") }
        }, { false })
        out.line(if (err == null) "完成：$name" else "!! 失敗：$err")
        if (err == null) result.putBoolean(R_OK, true)
    }

    /** v0.9：什麼都不跑、量 seconds 秒的耗電（當基準）。 */
    private fun powerIdle(context: Context, args: Bundle, out: Out) {
        val sec = args.getInt("seconds", 20)
        out.line("閒置 $sec 秒（畫面亮著、什麼都不跑）：${SysInfo.thermalLine(context)}")
        val m = Power.Meter(context)
        Thread.sleep(sec * 1000L)
        out.line("耗電：${m.stop()}")
    }

    // ── 核心使用權診斷 ─────────────────────────────────────────

    /** 這個行程能不能用到全部核心（尤其是 2 顆最快的）。主行程也會直接呼叫。 */
    fun diag(context: Context, out: Out, result: Bundle) {
        out.block(SysInfo.processReport(context))
        val text = Native.text(Native.coreDiag(400, SysInfo.cpuCount(), 2000))
        out.block(text)
        val n = SysInfo.cpuCount()
        val allowed = Regex("sched_getaffinity.*：([0-9,]+)").find(text)?.groupValues?.get(1)
            ?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
        result.putBoolean(R_ALL_CORES, allowed.size == n)
        out.line(if (allowed.size == n) "結論：這個位置可以用全部 $n 個核心" else "結論：這個位置只能用 ${allowed.joinToString(",")}（共 $n 個核心）")
    }

    fun libDir(context: Context) = context.applicationInfo.nativeLibraryDir

    fun llamaInit(context: Context, out: Out, abortFile: File, cpuLib: String = "", gpuLib: String = "") {
        val cache = File(context.cacheDir, "opencl-kernels").apply { mkdirs() }
        out.block(Native.text(Native.llamaInit(libDir(context), cpuLib, gpuLib, abortFile.path, cache.path)))
        flushLlamaLog(out, onlyProblems = gpuLib.isEmpty())
    }

    /** llama.cpp 的記錄：onlyProblems 時只留警告和錯誤（不然載入模型會印出幾百行）。 */
    fun flushLlamaLog(out: Out, onlyProblems: Boolean, keyword: Regex? = null) {
        val log = Native.text(Native.takeLog())
        val lines = log.lines().filter { l ->
            l.isNotBlank() && (!onlyProblems || l.startsWith("[W]") || l.startsWith("[E]") ||
                (keyword != null && keyword.containsMatchIn(l)))
        }
        val kept = squeeze(lines.filterNot { NOISE.containsMatchIn(it) })
        if (kept.isEmpty()) return
        out.line("  llama.cpp 記錄：")
        kept.takeLast(200).forEach { out.line("    $it") }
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
        llamaInit(context, out, abortFile = File(context.cacheDir, "abort-sys.txt"))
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

    /**
     * llama.cpp 測速（CPU 或 GPU 後端）。要跑的設定用四個平行陣列給：
     * cfgThreads、cfgPoll（-1 = ggml 預設 50、0 = 不忙等）、cfgPin（1 = 綁在最快的 n 個核心）、cfgPrio。
     */
    private fun llamaBench(context: Context, args: Bundle, out: Out, result: Bundle) {
        val quant = args.getString("quant")!!
        val path = args.getString("model")!!
        val pp = args.getInt("pp")
        val tg = args.getInt("tg")
        val reps = args.getInt("reps")
        val cooldown = args.getInt("cooldown")
        val cpuLib = args.getString("cpuLib").orEmpty()
        val gpuLib = args.getString("gpuLib").orEmpty()
        val threads = args.getIntArray("cfgThreads")!!
        val polls = args.getIntArray("cfgPoll")!!
        val pins = args.getIntArray("cfgPin")!!
        val prios = args.getIntArray("cfgPrio")!!
        val gpu = gpuLib.isNotEmpty()
        val abort = File(args.getString("partFile")!!)
        out.block(SysInfo.processReport(context).lines().take(2).joinToString("\n"))
        llamaInit(context, out, abort, cpuLib, gpuLib)
        val cores = SysInfo.coresFastestFirst()
        out.line("量化格式：$quant；讀入提示 $pp tokens、生成 $tg tokens，每組 $reps 次取平均（另先暖機一次）；每組之間休息 $cooldown 秒")
        if (!gpu) out.line("綁定 = 是：n 條執行緒固定在最快的 n 個核心（$cores 的前 n 個，strict）；poll = 執行緒等工作時忙等的程度（預設 50，0 = 直接睡）")
        else out.line("全部層放到 GPU（n_gpu_layers=999）；第一次載入要編譯 GPU kernel，會比較久；CPU 執行緒只負責排程與少數運算")
        val h = loadModel(out, path, gpu, pp, tg)
        flushLlamaLog(out, onlyProblems = true,
            keyword = Regex("repack|CPU_REPACK|KLEIDI|extra buffer|offload|OpenCL|Vulkan|Adreno|buffer size|graph splits", RegexOption.IGNORE_CASE))
        if (h == 0L) return
        out.line()
        out.line("設定｜結果｜開始時的狀態")
        var bestTg = 0.0
        for (i in threads.indices) {
            if (cooldown > 0 && i > 0) Thread.sleep(cooldown * 1000L)
            val t = threads[i]
            val pin = pins[i] == 1
            val state = SysInfo.thermalLine(context) + "，" + SysInfo.clusterFreqLine()
            val cpus = if (pin) cores.take(t).toIntArray() else null
            val r = Native.benchRun(h, t, cpus, polls[i], prios[i], pp, tg, reps, warmup = true)
            val label = "$quant 執行緒 $t｜綁定 ${if (pin) "是" else "否"}｜poll ${if (polls[i] < 0) "50" else polls[i]}" +
                if (prios[i] != Native.PRIO_NORMAL) "｜優先權 ${prios[i]}" else ""
            if (r == null) {
                out.line("$label｜失敗：${Native.text(Native.lastError())}")
                flushLlamaLog(out, onlyProblems = true)
                continue
            }
            out.line("$label｜${fmtRes(r, pp > 0, tg > 0)}｜$state")
            flushLlamaLog(out, onlyProblems = true)
            if (r[3] > bestTg) {
                bestTg = r[3]
                result.putInt(R_BEST_THREADS, t)
                result.putBoolean(R_BEST_PIN, pin)
                result.putInt(R_BEST_POLL, polls[i])
                result.putDouble(R_BEST_TG, r[3])
                result.putDouble(R_BEST_PP, r[0])
            }
        }
        Native.benchFree(h)
        if (bestTg > 0) {
            out.line("生成最快：執行緒 ${result.getInt(R_BEST_THREADS)}、綁定 ${if (result.getBoolean(R_BEST_PIN)) "是" else "否"}、" +
                "poll ${result.getInt(R_BEST_POLL).let { if (it < 0) 50 else it }}，%.1f t/s".format(bestTg))
        }
    }

    // ── 連續 N 分鐘（看降頻）──────────────────────────────────

    private fun sustained(context: Context, args: Bundle, out: Out) {
        val quant = args.getString("quant")!!
        val path = args.getString("model")!!
        val threads = args.getInt("threads")
        val pin = args.getBoolean("pin")
        val poll = args.getInt("poll")
        val minutes = args.getInt("minutes")
        val pp = args.getInt("pp")
        val tg = args.getInt("tg")
        val adpf = args.getBoolean("adpf")
        val cpuLib = args.getString("cpuLib").orEmpty()
        llamaInit(context, out, File(args.getString("partFile")!!), cpuLib)
        out.line("設定：$quant、執行緒 $threads、綁定 ${if (pin) "是" else "否"}、poll ${if (poll < 0) 50 else poll}，連續 $minutes 分鐘，" +
            "每一輪＝讀入提示 $pp + 生成 $tg tokens，中間不休息")
        val h = loadModel(out, path, gpu = false, pp, tg)
        if (h == 0L) return
        val cpus = if (pin) SysInfo.coresFastestFirst().take(threads).toIntArray() else null
        // threadpool 一直掛著：ADPF 要拿到執行緒 id，而且每一輪不用重建
        val before = tids()
        if (!Native.benchAttach(h, threads, cpus, poll, Native.PRIO_NORMAL)) {
            out.line("建立 threadpool 失敗：${Native.text(Native.lastError())}")
            Native.benchFree(h)
            return
        }
        val workers = tids() - before
        var hint: Adpf? = null
        if (adpf) {
            hint = Adpf.create(context, (workers + Process.myTid()).toIntArray(), out)
            out.line("ADPF（PerformanceHintManager）：${hint?.describe ?: "無法建立 hint session"}；ggml 執行緒 id：$workers＋${Process.myTid()}")
        }
        out.line("開始前：${SysInfo.thermalLine(context)}，${SysInfo.clusterFreqLine()}")
        out.line("經過時間｜讀入提示 t/s｜生成 t/s｜目前頻率｜溫度｜耗電（沒充電時）")
        val start = System.nanoTime()
        val endNs = start + minutes * 60_000_000_000L
        val samples = mutableListOf<Triple<Double, Double, Double>>() // 秒, pp, tg
        while (System.nanoTime() < endNs) {
            val t0 = System.nanoTime()
            val r = Native.benchRun(h, threads, cpus, poll, Native.PRIO_NORMAL, pp, tg, 1, warmup = false)
            val took = System.nanoTime() - t0
            val sec = (System.nanoTime() - start) / 1e9
            if (r == null) {
                out.line("%5.0f 秒｜失敗：%s".format(sec, Native.text(Native.lastError())))
                break
            }
            hint?.report(took)
            samples += Triple(sec, r[0], r[3])
            out.line("%5.0f 秒｜%6.1f｜%5.1f｜%s｜%s%s".format(sec, r[0], r[3], SysInfo.clusterFreqLine(), SysInfo.thermalLine(context),
                Power.watts(context)?.takeUnless { Power.charging(context) }?.let { "｜%.2f W".format(it) } ?: ""))
        }
        hint?.close()
        Native.benchDetach(h)
        Native.benchFree(h)
        summarize(samples, out)
    }

    fun summarize(samples: List<Triple<Double, Double, Double>>, out: Out) {
        if (samples.size < 2) return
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

    /** 這個行程目前所有執行緒的 id。 */
    private fun tids(): Set<Int> =
        File("/proc/self/task").list()?.mapNotNull { it.toIntOrNull() }?.toSet().orEmpty()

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
            appendLogcat(out, Regex("sherpa|onnx|nnapi|qnn|xnnpack|provider", RegexOption.IGNORE_CASE), exclude = CONFIG_DUMP)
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
        appendLogcat(out, Regex("sherpa|onnx|nnapi|qnn|xnnpack|provider|fallback|execution", RegexOption.IGNORE_CASE), exclude = CONFIG_DUMP)
    }

    // sherpa-onnx debug=true 時會把整份設定印出來，篩選關鍵字時會把真正的訊息擠掉
    private val CONFIG_DUMP = Regex("Config\\(|config=|=\"\"|feat_config|model_config", RegexOption.IGNORE_CASE)

    /** 16-bit PCM 單聲道 WAV（sherpa 的測試檔就是這種格式）。 */
    fun readWav(f: File): Pair<FloatArray, Int> {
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
        out.line("APK 內的 QNN 函式庫（${BuildConfig.QNN_VERSION}，來自 Maven Central）：" +
            if (bundled.isEmpty()) "沒有（建置時用 -PprobeQnn=false 關掉了）" else bundled.joinToString())
        val vendor = listOf("/vendor/lib64", "/system/lib64", "/odm/lib64").flatMap { d ->
            (File(d).listFiles()?.map { it.name } ?: emptyList()).filter { it.contains("Qnn", true) || it == "libcdsprpc.so" }.map { "$d/$it" }
        }
        out.line("系統內建的 QNN / FastRPC 函式庫：" + vendor.ifEmpty { listOf("（沒有，或沒有權限列出）") }.joinToString())
        if (bundled.isEmpty()) {
            out.line("結論：沒有 QNN 函式庫可以測（需要 QNN SDK 或 qnn-runtime）")
            return
        }
        out.block(Native.text(Native.qnnProbe("$dir/$lib", adspPath(context))))
        appendLogcat(out, Regex("qnn|htp|fastrpc|adsprpc|cdsp|dsp", RegexOption.IGNORE_CASE))
    }

    /** HTP 的 skel（libQnnHtpV79Skel.so 等）是由 NPU 那一端透過 FastRPC 讀取的，用 ADSP_LIBRARY_PATH 指定位置。 */
    fun adspPath(context: Context) =
        listOf(libDir(context), "/vendor/lib/rfsa/adsp", "/vendor/dsp/cdsp", "/system/lib/rfsa/adsp", "/dsp").joinToString(";")

    // ── 共用：這個行程的 logcat ──────────────────────────────────

    /** 讀這個子行程自己的 logcat（不需要權限：App 只看得到自己 UID 的記錄）。 */
    /** 每次都會出現、沒有資訊量的記錄（v2 結果檔裡占了大半）。 */
    val NOISE = Regex(
        "llama_graph_n_input_tensors|CPU_Mapped model buffer size|ADPFLog|asus_leak_detect|Settings key|" +
            "Uncaught exception thrown by finalizer|Waiting for a blocking GC|WaitForGcToComplete|" +
            "BinderInternal|Daemons\\$|Settings\\$|ActivityThread\\$6|java\\.lang\\.Thread\\.run",
    )

    /** 連續重複的記錄（去掉時間和 pid 後內容一樣）只留一行，後面註明重複幾次。 */
    fun squeeze(lines: List<String>): List<String> {
        val out = mutableListOf<String>()
        var prevKey: String? = null
        var dup = 0
        fun key(l: String) = l.replace(Regex("^\\d\\d-\\d\\d [\\d:.]+ "), "").replace(Regex("\\(\\s*\\d+\\)"), "").trim()
        for (l in lines) {
            val k = key(l)
            if (k == prevKey) { dup++; continue }
            if (dup > 0) out += "      （上一行又重複 $dup 次）"
            dup = 0
            prevKey = k
            out += l
        }
        if (dup > 0) out += "      （上一行又重複 $dup 次）"
        return out
    }

    fun appendLogcat(out: Out, filter: Regex? = null, maxLines: Int = 80, exclude: Regex? = null) {
        val lines = squeeze(ownLogcat(Process.myPid())
            .filter { (filter == null || filter.containsMatchIn(it)) && (exclude == null || !exclude.containsMatchIn(it)) }
            .filterNot { NOISE.containsMatchIn(it) })
            .map { if (it.length > 400) it.take(400) + "…" else it }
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
