package tw.jptranslator.probe

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 使用者勾選的項目與參數。v3 預設只開「還沒有答案」的項目；v2 已經有結論的項目（診斷、GPU）預設關。 */
data class Options(
    val sys: Boolean = true,
    val diag: Boolean = false,
    val gpuInfo: Boolean = false,
    val cpuBench: Boolean = true,
    val kleidi: Boolean = true,
    val gpuBench: Boolean = false,
    val geniex: Boolean = true,
    val big: Boolean = true,
    val geniexHub: Boolean = true,
    val asr: Boolean = true,
    val qnn: Boolean = true,
    val sustained: Boolean = true,
    val top: Boolean = true,
    val pp: Int = 128,
    val tg: Int = 32,
    val reps: Int = 2,
    val cooldown: Int = 3,
    val maxThreads: Int = 8,
    val minutes: Int = 3,
    val npuMinutes: Int = 10,
    val rest: Int = 120,
)

/**
 * 主行程這一端：一個測試開一個子行程，等它做完（或閃退、逾時），把結果合成一個文字檔。
 */
class Runner(private val context: Context, private val onLine: (String) -> Unit) {

    private data class Job(
        val section: String, val title: String, val name: String, val args: Bundle, val timeoutMin: Int,
        val top: Boolean = false, val sustainedMode: Boolean = false,
    )

    private sealed class Ev {
        data class Connected(val messenger: Messenger) : Ev()
        data class Pid(val pid: Int) : Ev()
        data class Line(val text: String) : Ev()
        data class Done(val result: Bundle) : Ev()
        data object Died : Ev()
    }

    @Volatile private var stopped = false
    @Volatile private var workerPid = 0

    // 子行程畫面上的「停止」按鈕會留下這個檔案（主畫面那時被蓋住，按不到停止）
    private val stopFile = File(context.filesDir, WorkerActivity.STOP_FILE).apply { delete() }
    val cancelled: Boolean get() = stopped || stopFile.exists()

    private val resultsDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "results").apply { mkdirs() }
    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    private val partsDir = File(resultsDir, "parts-$stamp").apply { mkdirs() }
    private val summary = mutableListOf<String>()
    private var partIndex = 0
    private val parts = mutableListOf<File>()

    fun stop() {
        stopped = true
        workerPid.takeIf { it > 0 }?.let { Process.killProcess(it) }
    }

    /** 跑完回傳結果檔。 */
    suspend fun runAll(o: Options): File {
        val started = System.currentTimeMillis()
        val models = Models.dir(context)
        KeepAliveService.start(context)
        try {
            body(o, models)
        } finally {
            KeepAliveService.stop(context)
        }
        return writeReport(o, started)
    }

    private suspend fun body(o: Options, models: File) {
        if (o.sys) run(Job("1", "CPU 指令集、各核心頻率、記憶體", "sys", Bundle(), 3))

        // ── A. 核心使用權：v1 發現 2 顆最快的核心一直停在 1 GHz、7～8 條執行緒時速度崩潰，
        //    懷疑是子行程不在 top-app 的 CPU 群組。這裡比較三種執行位置。
        val useTop = o.top
        if (o.diag) {
            val part = newPart("A", "核心使用權：主行程（畫面在最上層＋前景服務）")
            onLine("▶ [A] 核心使用權：主行程")
            withContext(Dispatchers.IO) {
                val out = Out(part) { onLineMain("  $it") }
                runCatching { Jobs.diag(context, out, Bundle()) }.onFailure { out.line("!! 例外：$it") }
                out.close()
            }
            summary += "[A] 核心使用權：主行程：完成"
            run(Job("A", "核心使用權：子行程（被綁定的服務，v1 的方式）", "diag", Bundle(), 3))
            val r = run(Job("A", "核心使用權：子行程（它的畫面在最上層）", "diag", Bundle(), 3, top = true))
            if (o.top && r != null && !r.getBoolean(Jobs.R_ALL_CORES)) {
                onLine("子行程畫面在最上層時仍然不能用全部核心")
            }
        }
        val place = if (useTop) "子行程畫面在最上層" else "子行程服務"

        if (o.gpuInfo) {
            run(Job("2", "OpenCL（直接呼叫手機的 libOpenCL.so）", "opencl-info", Bundle(), 3))
            run(Job("2", "Vulkan", "vulkan-info", Bundle(), 3))
        }

        // 需要模型的項目：先下載
        val needGguf = o.cpuBench || o.sustained || o.gpuBench || o.kleidi || o.geniex
        val ggufErr = mutableMapOf<String, String>()
        var asrErr: String? = null
        var fp32Err: String? = null
        var bigErr: String? = null
        val needBig = o.big && (o.kleidi || o.geniex)
        if (needGguf || o.asr || needBig) {
            val part = newPart("0", "模型下載")
            val lines = StringBuilder()
            fun note(s: String) {
                synchronized(lines) { lines.appendLine(s) }
                onLineMain(s)
            }
            note("模型資料夾：${models.path}（也可以自己用 adb push 把同名檔案放進來）")
            withContext(Dispatchers.IO) {
                if (needGguf) for (q in Models.QUANTS) {
                    val m = Models.gguf.getValue(q)
                    val err = Models.download(context, m, ::onLineMain, { cancelled })
                    if (err != null) ggufErr[q] = err
                    note("${m.name}：${err ?: "就緒"}")
                }
                if (needBig) {
                    val m = Models.gguf4b
                    bigErr = Models.download(context, m, ::onLineMain, { cancelled })
                    note("${m.name}：${bigErr ?: "就緒"}")
                }
                if (o.asr) {
                    for (m in Models.senseVoice) {
                        val err = Models.download(context, m, ::onLineMain, { cancelled })
                        if (err != null) asrErr = "${m.name}：$err"
                        note("${m.name}：${err ?: "就緒"}")
                    }
                    if (BuildConfig.WITH_ORT_QNN) {
                        val m = Models.senseVoiceFp32
                        fp32Err = Models.download(context, m, ::onLineMain, { cancelled })
                        note("${m.name}（fp32）：${fp32Err ?: "就緒"}")
                    }
                }
            }
            part.appendText(lines.toString())
        }
        fun gguf(q: String) = Models.file(context, Models.gguf.getValue(q)).path
        fun benchArgs(q: String, cfg: List<IntArray>, cpuLib: String = "", gpuLib: String = "") = Bundle().apply {
            putString("quant", q); putString("model", gguf(q))
            putInt("pp", o.pp); putInt("tg", o.tg); putInt("reps", o.reps); putInt("cooldown", o.cooldown)
            putString("cpuLib", cpuLib); putString("gpuLib", gpuLib)
            putIntArray("cfgThreads", cfg.map { it[0] }.toIntArray())
            putIntArray("cfgPoll", cfg.map { it[1] }.toIntArray())
            putIntArray("cfgPin", cfg.map { it[2] }.toIntArray())
            putIntArray("cfgPrio", cfg.map { it.getOrElse(3) { Native.PRIO_NORMAL } }.toIntArray())
        }
        val big4b = Models.file(context, Models.gguf4b).path
        fun bench4b(cfg: List<IntArray>, cpuLib: String) = Bundle(benchArgs("Q4_0", cfg, cpuLib = cpuLib)).apply {
            putString("quant", "Q4_0（Qwen3 4B）"); putString("model", big4b)
        }
        // 設定：[執行緒, poll(-1=預設50, 0=不忙等), 綁定(0/1), 優先權]
        fun cfg(t: Int, poll: Int, pin: Int, prio: Int = Native.PRIO_NORMAL) = intArrayOf(t, poll, pin, prio)
        val maxT = o.maxThreads.coerceIn(1, 16)
        val mid = listOf(4, 6, 8).filter { it <= maxT }

        // ── 3. llama.cpp CPU（一般版）──
        // v2：Q4_0 完整掃描在單執行緒那組閃退（程式 bug，已修），這次重跑
        var best = Bundle().apply {
            putInt(Jobs.R_BEST_THREADS, 6); putInt(Jobs.R_BEST_POLL, -1); putBoolean(Jobs.R_BEST_PIN, false)
        }
        var bestQuant = "Q4_0"
        var bestTg = 0.0
        if (o.cpuBench) for (q in Models.QUANTS) {
            if (ggufErr[q] != null) {
                skip("3", "llama.cpp CPU 測速：$q", "模型下載失敗：${ggufErr[q]}")
                continue
            }
            val list = if (q == "Q4_0") {
                (1..maxT).flatMap { t -> listOf(cfg(t, -1, 0), cfg(t, 0, 0), cfg(t, -1, 1), cfg(t, 0, 1)) } +
                    mid.map { cfg(it, -1, 0, Native.PRIO_HIGH) }
            } else {
                mid.flatMap { t -> listOf(cfg(t, -1, 0), cfg(t, 0, 0)) }
            }
            val r = run(Job("3", "llama.cpp CPU 測速：$q（$place；執行緒 × poll × 綁定）", "llama-bench", benchArgs(q, list), 90, top = useTop))
            if (r != null && r.getDouble(Jobs.R_BEST_TG) > bestTg) {
                bestTg = r.getDouble(Jobs.R_BEST_TG)
                best = r
                bestQuant = q
            }
        }

        // ── 3c. KleidiAI 版 CPU 後端（v2 的 CPU 最快）：這次也掃綁定與優先權，另外測 4B ──
        var kleidiBest: Bundle? = null
        val kleidiOk = BuildConfig.WITH_KLEIDIAI
        if (o.kleidi) {
            if (!kleidiOk) skip("3c", "llama.cpp CPU（KleidiAI）", "這個 APK 沒有編入（-PprobeKleidiai=false）")
            else if (ggufErr["Q4_0"] != null) skip("3c", "llama.cpp CPU（KleidiAI）", "模型下載失敗")
            else {
                val list = mid.flatMap { t -> listOf(cfg(t, -1, 0), cfg(t, 0, 0), cfg(t, -1, 1), cfg(t, 0, 1)) } +
                    mid.map { cfg(it, -1, 0, Native.PRIO_HIGH) }
                kleidiBest = run(Job("3c", "llama.cpp CPU（KleidiAI 版 armv8.6）：Q4_0（$place）", "llama-bench",
                    benchArgs("Q4_0", list, cpuLib = Native.KLEIDI_LIB), 60, top = useTop))
                if (o.big) {
                    if (bigErr != null) skip("3c", "llama.cpp CPU（KleidiAI）：Qwen3 4B Q4_0", "模型下載失敗：$bigErr")
                    else run(Job("3c", "llama.cpp CPU（KleidiAI 版）：Qwen3 4B Q4_0（$place）", "llama-bench",
                        bench4b(listOf(cfg(4, -1, 0), cfg(6, -1, 0), cfg(8, -1, 0)), Native.KLEIDI_LIB), 40, top = useTop))
                }
            }
        }

        // ── 4. GPU 後端（v2：生成只有 CPU 的一半以下，預設不測）──
        if (o.gpuBench) for ((name, lib, on) in listOf(
            Triple("OpenCL", Native.OPENCL_LIB, BuildConfig.WITH_OPENCL),
            Triple("Vulkan", Native.VULKAN_LIB, BuildConfig.WITH_VULKAN),
        )) for (q in Models.QUANTS) {
            val title = "llama.cpp $name 後端：$q"
            if (!on) { skip("4", title, "這個 APK 沒有編入"); continue }
            if (ggufErr[q] != null) { skip("4", title, "模型下載失敗"); continue }
            val list = listOf(cfg(2, -1, 0), cfg(6, -1, 0))
            run(Job("4", "$title（$place）", "llama-bench", benchArgs(q, list, gpuLib = lib), 40, top = useTop))
        }

        // ── E. GenieX（Qualcomm）llama.cpp：NPU ──
        val npuThreads = best.getInt(Jobs.R_BEST_THREADS, 6)
        var npuWorks = false
        var chipset: String? = null
        if (o.geniex || o.geniexHub) {
            val info = run(Job("E", "GenieX：SDK 與 AI Hub 模型清單", "geniex-info", Bundle(), 5, top = useTop))
            chipset = info?.getString(Jobs.R_CHIPSET)
        }
        fun npuArgs(path: String, minutes: Int = 0) = Bundle().apply {
            putString("runtime", "llama_cpp"); putString("device", "npu"); putString("model", path)
            putInt("threads", npuThreads); putInt("reps", 3); putInt("maxTokens", o.tg * 2); putInt("minutes", minutes)
        }
        if (o.geniex) {
            for (q in Models.QUANTS) {
                val title = "GenieX llama.cpp：npu，Qwen3 1.7B $q"
                if (ggufErr[q] != null) { skip("E", title, "模型下載失敗"); continue }
                val r = run(Job("E", "$title（$place）", "geniex-llm", npuArgs(gguf(q)), 25, top = useTop))
                if (r?.getBoolean(Jobs.R_OK) == true) npuWorks = true
            }
            if (o.big) {
                val title = "GenieX llama.cpp：npu，Qwen3 4B Q4_0"
                if (bigErr != null) skip("E", title, "模型下載失敗：$bigErr")
                else run(Job("E", "$title（$place）", "geniex-llm", npuArgs(big4b), 25, top = useTop))
            }
        }

        // ── E2. AI Hub 預編譯模型（QAIRT，只能跑 NPU）──
        // v2：建立失敗「Parameter not supported by this plugin」＝ qairt 外掛不收 n_ctx／n_gpu_layers，已修
        val hubOk = mutableListOf<Bundle>()
        if (o.geniexHub) {
            // v3：ELYZA-JP-8B 因授權限制 AI Hub 沒有預編譯檔，拿掉
            val names = listOf("qualcomm/Qwen3-1.7B", "qualcomm/Qwen3-4B")
            for (name in names) {
                val short = name.substringAfter('/')
                val pulled = run(Job("E2", "GenieX：下載 AI Hub 模型 $short", "geniex-pull",
                    Bundle().apply { putString("chipset", chipset); putString("name", name) }, 120))
                if (pulled?.getString(Jobs.R_MODEL) == null) {
                    summary += "[E2] GenieX QAIRT $short：沒有模型可以測（見上一項）"
                    continue
                }
                val a = hubArgs(pulled, npuThreads, o.tg * 2, 0)
                val r = run(Job("E2", "GenieX QAIRT：$short（NPU）", "geniex-llm", a, 25, top = useTop))
                if (r?.getBoolean(Jobs.R_OK) == true) hubOk += pulled
            }
        }

        // ── 5. 語音辨識（SenseVoice）──
        if (o.asr) {
            if (asrErr != null) skip("5", "SenseVoice", "模型下載失敗：$asrErr")
            else {
                val int8 = Models.file(context, Models.senseVoice[0]).path
                val tokens = Models.file(context, Models.senseVoice[1]).path
                val wav = Models.file(context, Models.senseVoice[2]).path
                val sherpa = Bundle().apply {
                    putString("provider", "cpu"); putString("model", int8); putString("tokens", tokens); putString("wav", wav)
                }
                run(Job("5", "sherpa-onnx SenseVoice int8：cpu（基準；改用 ONNX Runtime ${BuildConfig.ORT_VERSION}）", "asr", sherpa, 5, top = useTop))
                if (BuildConfig.WITH_ORT_QNN) {
                    run(Job("5", "ONNX Runtime（QNN 版）資訊", "ort-info", Bundle(), 2))
                    val fp32 = Models.file(context, Models.senseVoiceFp32).path
                    // 固定形狀＝把 x_length／language／text_norm 改成常數（v2 的 QNN HTP 就是卡在這些動態形狀）
                    // v3：HTP 全部 3663 個節點都上 NPU、52 ms，但輸出是空的（多半是 fp16 溢位出 NaN）。
                    // 這次加 fp32 精度、和 CPU 對答案、存編譯結果；GPU 結果正確（0.18 秒），照跑
                    data class R(val prec: String, val p: String, val freeze: Boolean, val fp16: Boolean = true)
                    val runs = listOf(
                        R("int8", "cpu", false), R("fp32", "cpu", true),
                        R("fp32", "qnn-htp", true, fp16 = true), R("fp32", "qnn-htp", true, fp16 = false),
                        R("fp32", "qnn-gpu", true),
                    )
                    for ((prec, p, freeze, fp16) in runs) {
                        val title = "ONNX Runtime SenseVoice $prec${if (freeze) "（固定形狀）" else ""}：$p" +
                            if (p == "qnn-htp") (if (fp16) "，fp16" else "，fp32") else ""
                        if (prec == "fp32" && fp32Err != null) { skip("5", title, "fp32 模型下載失敗：$fp32Err"); continue }
                        val args = Bundle().apply {
                            putString("provider", p); putString("model", if (prec == "int8") int8 else fp32)
                            putString("tokens", tokens); putString("wav", wav); putInt("threads", 4); putBoolean("freeze", freeze)
                            putBoolean("fp16", fp16)
                        }
                        run(Job("5", title, "ort-asr", args, 20, top = useTop))
                    }
                }
            }
        }

        if (o.qnn) {
            run(Job("6", "Qualcomm QNN：HTP（NPU）後端", "qnn", Bundle().apply { putString("lib", "libQnnHtp.so") }, 3))
        }

        // ── 放最後：連續跑會讓手機變熱，放前面會影響其他項目的數字 ──
        if (o.sustained) {
            SysInfo.powerWarning(context)?.let {
                onLine("!! 連續測試前：$it（建議接上電源、關掉省電模式）")
                summary += "[S] !! 連續測試開始前：$it"
            }
            val q = bestQuant
            val t = best.getInt(Jobs.R_BEST_THREADS, 6)
            val pin = best.getBoolean(Jobs.R_BEST_PIN, false)
            val poll = best.getInt(Jobs.R_BEST_POLL, -1)
            val kb = kleidiBest
            val kt = kb?.getInt(Jobs.R_BEST_THREADS, 6) ?: 6
            val kpin = kb?.getBoolean(Jobs.R_BEST_PIN, false) ?: false
            val kpoll = kb?.getInt(Jobs.R_BEST_POLL, -1) ?: -1
            fun sArgs(quant: String, th: Int, pn: Boolean, pl: Int, adpf: Boolean, lib: String = "") = Bundle().apply {
                putString("quant", quant); putString("model", gguf(quant)); putString("cpuLib", lib)
                putInt("threads", th); putBoolean("pin", pn); putInt("poll", pl); putInt("minutes", o.minutes)
                putInt("pp", o.pp); putInt("tg", o.tg); putBoolean("adpf", adpf)
            }
            fun desc(quant: String, th: Int, pn: Boolean, pl: Int) =
                "$quant、執行緒 $th、綁定 ${if (pn) "是" else "否"}、poll ${if (pl < 0) 50 else pl}"
            val pm = context.getSystemService(android.os.PowerManager::class.java)
            val variants = mutableListOf<Triple<String, () -> Bundle, Boolean>>()
            if (ggufErr[q] == null) {
                variants += Triple("CPU 一般版（$place，${desc(q, t, pin, poll)}）", { sArgs(q, t, pin, poll, false) }, false)
                variants += Triple("CPU 一般版＋ADPF 效能提示（${desc(q, t, pin, poll)}）", { sArgs(q, t, pin, poll, true) }, false)
            }
            if (kleidiOk && ggufErr["Q4_0"] == null) {
                variants += Triple("CPU KleidiAI 版（${desc("Q4_0", kt, kpin, kpoll)}）", { sArgs("Q4_0", kt, kpin, kpoll, false, Native.KLEIDI_LIB) }, false)
                variants += Triple("CPU KleidiAI 版＋ADPF 效能提示（${desc("Q4_0", kt, kpin, kpoll)}）", { sArgs("Q4_0", kt, kpin, kpoll, true, Native.KLEIDI_LIB) }, false)
            }
            if (useTop && pm.isSustainedPerformanceModeSupported && ggufErr[q] == null) {
                variants += Triple("CPU＋持續效能模式（${desc(q, t, pin, poll)}）", { sArgs(q, t, pin, poll, false) }, true)
            }
            if (!pm.isSustainedPerformanceModeSupported) summary += "[S] 持續效能模式：這支手機回報不支援，略過"
            var first = true
            for ((title, args, sus) in variants) {
                rest(if (first) 0 else o.rest)
                first = false
                run(Job("S", "連續 ${o.minutes} 分鐘：$title", "sustained", args(), o.minutes + 15, top = useTop, sustainedMode = sus))
            }
            if (npuWorks && ggufErr["Q4_0"] == null) {
                if (!first) rest(o.rest)
                first = false
                run(Job("S", "連續 ${o.npuMinutes} 分鐘：GenieX NPU（Qwen3 1.7B Q4_0）", "geniex-llm",
                    npuArgs(gguf("Q4_0"), o.npuMinutes), o.npuMinutes + 15, top = useTop))
            }
            hubOk.firstOrNull()?.let { hm ->
                if (!first) rest(o.rest)
                run(Job("S", "連續 ${o.minutes} 分鐘：GenieX QAIRT ${hm.getString(Jobs.R_NAME)}（NPU）", "geniex-llm",
                    hubArgs(hm, npuThreads, o.tg * 2, o.minutes), o.minutes + 15, top = useTop))
            }
        }
    }

    private fun hubArgs(pulled: Bundle, threads: Int, maxTokens: Int, minutes: Int) = Bundle().apply {
        putString("runtime", "qairt"); putString("device", "npu")
        putString("model", pulled.getString(Jobs.R_MODEL)); putString("modelDir", pulled.getString(Jobs.R_MODEL_DIR))
        putString("tokenizer", pulled.getString(Jobs.R_TOKENIZER))
        putInt("threads", threads); putInt("reps", 3); putInt("maxTokens", maxTokens); putInt("minutes", minutes)
    }

    /** 連續測試之間休息，讓手機降溫（記錄休息前後的溫度）。 */
    private suspend fun rest(sec: Int) {
        if (sec < 0 || cancelled) return
        val before = SysInfo.thermalLine(context)
        onLine("休息 $sec 秒讓手機降溫（$before）")
        var left = sec
        while (left > 0 && !cancelled) { delay(1000); left-- }
        // v3：跑了 3 個多小時又在充電，NPU 連續測試開始時電池已 44.5°C、最後到 55°C（溫控「嚴重」），
        // 後面幾項的數字主要反映「手機已經很熱」。這次再多等到電池降到 $COOL_C°C 以下（最多 10 分鐘）。
        var waited = 0
        while (!cancelled && waited < 600 && (SysInfo.batteryTempC(context) ?: 0.0) > COOL_C) {
            if (waited % 60 == 0) onLine("等手機降溫到電池 $COOL_C°C 以下（目前 ${SysInfo.batteryTemp(context)}）")
            delay(5000); waited += 5
        }
        val extra = if (waited > 0) "，另外等降溫 $waited 秒" else ""
        summary += "    （休息 $sec 秒$extra：休息前 $before；休息後 ${SysInfo.thermalLine(context)}）"
    }

    private companion object { const val COOL_C = 38.0 }

    private fun onLineMain(s: String) = Handler(Looper.getMainLooper()).post { onLine(s) }

    private fun newPart(section: String, title: String): File {
        val f = File(partsDir, "%02d.txt".format(partIndex++))
        f.writeText("\n=== [$section] $title ===\n")
        parts += f
        return f
    }

    private fun skip(section: String, title: String, why: String) {
        newPart(section, title).appendText("略過：$why\n")
        summary += "[$section] $title：略過（$why）"
        onLine("略過 $title：$why")
    }

    /** 跑一個測試。正常結束回傳它的結果；閃退、逾時、取消回傳 null。 */
    private suspend fun run(job: Job): Bundle? {
        val part = newPart(job.section, job.title)
        if (cancelled) {
            part.appendText("略過：使用者停止了測試\n")
            summary += "[${job.section}] ${job.title}：略過（已停止）"
            return null
        }
        onLine("▶ [${job.section}] ${job.title}")
        val t0 = System.currentTimeMillis()
        val powerAtStart = SysInfo.powerWarning(context)
        val ch = Channel<Ev>(Channel.UNLIMITED)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder) {
                runCatching { binder.linkToDeath({ ch.trySend(Ev.Died) }, 0) }.onFailure { ch.trySend(Ev.Died) }
                ch.trySend(Ev.Connected(Messenger(binder)))
            }
            override fun onServiceDisconnected(name: ComponentName?) { ch.trySend(Ev.Died) }
            override fun onBindingDied(name: ComponentName?) { ch.trySend(Ev.Died) }
            override fun onNullBinding(name: ComponentName?) { ch.trySend(Ev.Died) }
        }
        val replyTo = Messenger(Handler(Looper.getMainLooper()) { msg ->
            val d = msg.data
            when (msg.what) {
                ProbeService.MSG_PID -> ch.trySend(Ev.Pid(d.getInt(ProbeService.K_TEXT)))
                ProbeService.MSG_LINE -> ch.trySend(Ev.Line(d.getString(ProbeService.K_TEXT).orEmpty()))
                ProbeService.MSG_DONE -> ch.trySend(Ev.Done(d.getBundle(ProbeService.K_RESULT) ?: Bundle()))
            }
            true
        })

        var status: String
        var result: Bundle? = null
        var pid = 0
        var died = false
        var top = job.top
        if (top) {
            // 子行程的畫面只能從看得到的主畫面開（背景不能開畫面）：等上一個子行程的畫面關掉、主畫面回到前面
            // v3：先等 20 秒；還沒回來就提示，最多再等 5 分鐘（v2 是直接改用服務方式，後面的數字都不能比）
            var ok = withTimeoutOrNull(20_000) { while (!MainActivity.visible) delay(100); true } == true
            if (!ok) {
                onLine("!! 探測 App 的主畫面不在螢幕上（被切走或鎖螢幕？）。請回到這個 App，測試會自動繼續（最多等 5 分鐘）")
                ok = withTimeoutOrNull(300_000) { while (!MainActivity.visible && !cancelled) delay(200); MainActivity.visible } == true
                if (ok) part.appendText("（等使用者回到 App 才開始）\n")
            }
            val act = MainActivity.current
            if (!ok || act == null) {
                part.appendText("!! 主畫面 5 分鐘都不在螢幕上（使用者切到別的 App 或鎖螢幕），這一項改用子行程服務的方式跑，數字不能和其他項目比\n")
                top = false
            } else {
                act.startActivity(Intent(act, WorkerActivity::class.java).putExtra(WorkerActivity.EXTRA_SUSTAINED, job.sustainedMode))
            }
        }
        if (!context.bindService(Intent(context, ProbeService::class.java), conn, Context.BIND_AUTO_CREATE)) {
            part.appendText("!! 無法啟動子行程（bindService 失敗）\n")
            summary += "[${job.section}] ${job.title}：無法啟動子行程"
            return null
        }
        try {
            val connected = withTimeoutOrNull(30_000) {
                var m: Messenger? = null
                while (m == null) {
                    when (val e = ch.receive()) {
                        is Ev.Connected -> m = e.messenger
                        is Ev.Died -> { died = true; break }
                        else -> {}
                    }
                }
                m
            }
            if (connected == null) {
                status = "無法連上子行程"
                part.appendText("!! $status\n")
            } else {
                val args = Bundle(job.args).apply { putString("partFile", part.path); putBoolean(Jobs.A_TOP, top) }
                connected.send(Message.obtain(null, ProbeService.MSG_RUN).apply {
                    this.replyTo = replyTo
                    data = Bundle().apply {
                        putString(ProbeService.K_JOB, job.name)
                        putBundle(ProbeService.K_ARGS, args)
                        putString(ProbeService.K_PART, part.path)
                    }
                })
                val deadline = System.currentTimeMillis() + job.timeoutMin * 60_000L
                status = "逾時（超過 ${job.timeoutMin} 分鐘，已強制結束）"
                loop@ while (true) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) break
                    val e = withTimeoutOrNull(minOf(left, 1000)) { ch.receive() }
                    if (cancelled && e == null) { status = "使用者停止"; break }
                    when (e) {
                        is Ev.Pid -> { pid = e.pid; workerPid = pid }
                        is Ev.Line -> onLine("  " + e.text)
                        is Ev.Done -> { result = e.result; status = "完成"; break@loop }
                        is Ev.Died -> { died = true; status = if (cancelled) "使用者停止" else "子行程閃退"; break@loop }
                        else -> {}
                    }
                }
                if (status != "完成") {
                    part.appendText("\n!! $status\n")
                    if (pid > 0 && status != "子行程閃退") Process.killProcess(pid)
                    if (pid > 0) crashReport(pid, part)
                }
            }
        } finally {
            runCatching { context.unbindService(conn) }
            if (pid > 0) {
                Process.killProcess(pid)
                if (!died) withTimeoutOrNull(5_000) { while (ch.receive() != Ev.Died) {} }
            }
            workerPid = 0
        }
        val sec = (System.currentTimeMillis() - t0) / 1000
        val notes = mutableListOf<String>()
        if (job.top && !top) notes += "!! 改用服務方式跑"
        if (result?.getBoolean(Jobs.R_LEFT_SCREEN) == true) notes += "!! 途中畫面被切走"
        listOfNotNull(powerAtStart, SysInfo.powerWarning(context)).distinct().forEach { notes += "!! $it" }
        val note = if (notes.isEmpty()) "" else "（${notes.joinToString("；")}）"
        summary += "[${job.section}] ${job.title}：$status（${sec} 秒）$note"
        onLine("■ ${job.title}：$status（${sec} 秒）")
        return result
    }

    /** 子行程不正常結束：查系統記錄的結束原因，並附上它的 logcat。 */
    private suspend fun crashReport(pid: Int, part: File) {
        delay(1500) // 等系統把結束原因記下來
        val sb = StringBuilder()
        val am = context.getSystemService(ActivityManager::class.java)
        val info = runCatching { am.getHistoricalProcessExitReasons(context.packageName, pid, 1).firstOrNull() }.getOrNull()
        if (info == null) {
            sb.appendLine("系統沒有這個子行程（pid $pid）的結束紀錄")
        } else {
            sb.appendLine("結束原因：${reasonName(info.reason)}（${info.reason}），status ${info.status}，描述：${info.description}")
            if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                sb.appendLine("（原生程式崩潰：status 是 signal 編號，例如 11 = SIGSEGV、6 = SIGABRT、4 = SIGILL）")
            }
        }
        sb.appendLine("logcat（這個子行程的最後 150 行）：")
        withContext(Dispatchers.IO) { Jobs.squeeze(Jobs.ownLogcat(pid).filterNot { Jobs.NOISE.containsMatchIn(it) }) }
            .takeLast(150).forEach { sb.appendLine("    ${if (it.length > 400) it.take(400) + "…" else it}") }
        part.appendText(sb.toString())
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生程式崩潰"
        ApplicationExitInfo.REASON_CRASH -> "Java 例外"
        ApplicationExitInfo.REASON_ANR -> "沒有回應"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "記憶體不足被系統結束"
        ApplicationExitInfo.REASON_SIGNALED -> "收到 signal"
        ApplicationExitInfo.REASON_EXIT_SELF -> "自己結束"
        ApplicationExitInfo.REASON_OTHER -> "其他"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "資源用量過高"
        ApplicationExitInfo.REASON_FREEZER -> "被凍結"
        else -> "代碼 $r"
    }

    private fun writeReport(o: Options, started: Long): File {
        val out = File(resultsDir, "probe-result-$stamp.txt")
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        val sb = StringBuilder()
        sb.appendLine("旅日翻譯 推論探測結果")
        sb.appendLine("探測 App ${pkg.versionName}（${context.packageName}），llama.cpp b13044，sherpa-onnx 2.0.3")
        sb.appendLine("編入：OpenCL ${BuildConfig.WITH_OPENCL}、Vulkan ${BuildConfig.WITH_VULKAN}、KleidiAI ${BuildConfig.WITH_KLEIDIAI}、" +
            "GenieX ${if (BuildConfig.WITH_GENIEX) BuildConfig.GENIEX_VERSION else "否"}、" +
            "ONNX Runtime QNN 版 ${if (BuildConfig.WITH_ORT_QNN) BuildConfig.ORT_VERSION else "否"}；QNN：${BuildConfig.QNN_VERSION}")
        sb.appendLine("裝置：${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}），${Build.DISPLAY}")
        sb.appendLine("開始：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(started))}，共 ${(System.currentTimeMillis() - started) / 1000} 秒")
        sb.appendLine("參數：$o")
        if (cancelled) sb.appendLine("※ 使用者中途停止了測試")
        sb.appendLine()
        sb.appendLine("=== 摘要（每一項的狀態）===")
        summary.forEach { sb.appendLine(it) }
        out.writeText(sb.toString())
        parts.forEach { out.appendText(runCatching { it.readText() }.getOrElse { e -> "（讀不到 ${it.name}：$e）\n" }) }
        return out
    }
}
