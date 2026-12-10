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
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/** 使用者勾選的項目與參數。預設只開「還沒有答案」的項目；已有結論的項目（診斷、GPU）預設關。 */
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
    /** v0.7：SenseVoice 修正 LayerNorm 的兩種版本（各 900 MB）在 QNN NPU 上跑。 */
    val asrFix: Boolean = true,
    /** v0.8：手機內建的 AI：Android 語音辨識、ML Kit 語音辨識／語音翻譯／Gemini Nano、廠商 AI App 盤點。 */
    val systemAi: Boolean = true,
    /** v0.9：正式版的翻譯模型＋16 句，在 CPU、NPU、QAIRT、Gemini Nano、ML Kit、Android 翻譯上一句一句翻。 */
    val translate: Boolean = true,
    /** v0.9：4B 的翻譯模型（TranslateGemma、GalTransl；各約 2.5 GB）。 */
    val translateLarge: Boolean = false,
    /** v0.9：字幕模擬（每幾秒翻一句、連續幾分鐘）的長度與間隔。 */
    val subMinutes: Int = 5,
    val subInterval: Int = 3,
    val sustained: Boolean = true,
    val top: Boolean = true,
    /** v5：快速模式＝每組 1 次、掃描的設定變少、連續測試變短。 */
    val quick: Boolean = false,
    val pp: Int = 128,
    val tg: Int = 32,
    val reps: Int = 2,
    val cooldown: Int = 3,
    val maxThreads: Int = 8,
    val minutes: Int = 3,
    val npuMinutes: Int = 10,
    val rest: Int = 120,
)

/** v5：進度（主畫面、通知、子行程畫面都用這個）。fraction 是 0～1000。 */
data class Progress(
    val text: String, val fraction: Int, val bgOk: Boolean, val running: Boolean,
)

/**
 * 主行程這一端：一個測試開一個子行程，等它做完（或閃退、逾時），把結果合成一個文字檔。
 * v5：先「試跑」一次流程（不真的執行）列出全部項目和預估時間，算進度與剩餘時間；
 * 每一項有固定的代號（id），GitHub 上的測試計畫和遠端指令都用代號指定項目。
 */
class Runner(
    private val context: Context,
    private val onLine: (String) -> Unit,
    private val onProgress: (Progress) -> Unit = {},
) {

    private data class Job(
        val id: String, val section: String, val title: String, val name: String, val args: Bundle, val timeoutMin: Int,
        val top: Boolean = false, val sustainedMode: Boolean = false,
    ) {
        /** 可以在背景跑的項目（NPU、語音辨識、QNN、下載）：CPU 測速和連續 CPU 測試要 top-app，不行。 */
        val bgOk get() = name in BG_JOBS
    }

    private data class Planned(val id: String, val title: String, val est: Int, val counted: Boolean = true)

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
    private val bgFile = File(context.filesDir, WorkerActivity.BG_FILE).apply { delete() }
    val cancelled: Boolean get() = stopped || stopFile.exists()

    private val resultsDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "results").apply { mkdirs() }
    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    private val partsDir = File(resultsDir, "parts-$stamp").apply { mkdirs() }
    private val summary = Collections.synchronizedList(mutableListOf<String>())
    private var partIndex = 0
    private val parts = mutableListOf<File>()

    // ── v5：試跑、進度、遠端控制 ──
    private var planning = false
    private val planned = mutableListOf<Planned>()
    private val doneIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private var restCounter = 0
    private var runStart = 0L
    @Volatile private var currentId: String? = null
    @Volatile private var currentTitle = ""
    @Volatile private var currentStart = 0L
    @Volatile private var currentEst = 0
    @Volatile private var currentBgOk = false
    @Volatile private var resting = false
    /** 使用者按了「縮到背景」：之後能在背景跑的項目不開子行程的畫面。使用者回到主畫面時清掉。 */
    @Volatile var bgMode = false
    @Volatile private var paused = false
    @Volatile private var skipCurrent = false
    @Volatile private var skipRest = false
    @Volatile var plan: Remote.Plan? = null
    /** v0.7：使用者寫的測試環境（例如拆殼、外接風扇、接電源）：寫進結果檔、貼到 GitHub。 */
    @Volatile var envNote: String = ""
    private var planErr: String? = null
    private val extraSkip: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** 要插隊跑的項目：代號＋額外參數（/probe rerun、/probe try）。 */
    private val rerunQueue = ConcurrentLinkedQueue<Pair<String, org.json.JSONObject?>>()
    private val executed = ConcurrentHashMap<String, Job>()
    /** 試跑時列出的全部項目（還沒輪到的也能用 /probe try 先跑）。 */
    private val plannedJobs = ConcurrentHashMap<String, Job>()
    private fun lookup(id: String) = executed[id] ?: plannedJobs[id] ?: when (id) {
        // 不在流程裡、只給 /probe try 用的項目
        "fetch" -> Job("fetch", "X", "下載檔案到模型資料夾", "fetch", Bundle(), 120)
        else -> null
    }
    private var rerunCount = 0

    fun stop() {
        stopped = true
        paused = false
        workerPid.takeIf { it > 0 }?.let { Process.killProcess(it) }
    }

    /**
     * v0.6：只跑指定的幾項（/probe try、/probe run 在閒置時）：先試跑流程取得每一項的設定，再依序跑，跑完寫結果檔。
     * requests：代號＋額外參數。
     */
    suspend fun runOnly(o: Options, requests: List<Pair<String, org.json.JSONObject?>>): File {
        planning = true
        restCounter = 0
        runCatching { body(o, Models.dir(context)) }.onFailure { onLine("!! 試跑流程時發生例外：$it") }
        planning = false
        planned.clear()
        runStart = System.currentTimeMillis()
        KeepAliveService.start(context)
        try {
            for ((id, p) in requests) {
                val job = lookup(id)
                if (job == null) { Remote.important("不認得的代號：$id"); continue }
                planned += Planned("$id#t", job.title, estimate(job))
            }
            for ((id, p) in requests) {
                if (cancelled) break
                val job = lookup(id) ?: continue
                runOne(job.copy(id = "$id#t", title = job.title + if (p != null) "（試跑）" else ""), force = true, extra = p)
                drainReruns()
            }
        } finally {
            KeepAliveService.stop(context)
        }
        val f = writeReport(o, started = runStart)
        Remote.important("指定項目跑完（${requests.joinToString { it.first }}，共 ${fmtDur(((System.currentTimeMillis() - runStart) / 1000).toInt())}）；結果檔：${f.name}")
        return f
    }

    /** 跑完回傳結果檔。 */
    suspend fun runAll(o0: Options): File {
        val o = if (o0.quick) o0.copy(
            reps = 1, minutes = minOf(o0.minutes, 1), npuMinutes = minOf(o0.npuMinutes, 3), rest = minOf(o0.rest, 60),
        ) else o0
        val models = Models.dir(context)
        // 試跑：不執行，只列出會跑的項目與預估時間
        planning = true
        restCounter = 0
        runCatching { body(o, models) }.onFailure { onLine("!! 試跑流程時發生例外（進度可能不準）：$it") }
        planning = false
        restCounter = 0
        runStart = System.currentTimeMillis()
        KeepAliveService.start(context)
        try {
            val p = progress()
            val list = planned.filter { it.counted && allowed(it.id) }
                .joinToString("\n") { "${it.id}｜${it.title}｜約 ${fmtDur(it.est)}" }
            onLine("▶ 開始：${p.text}")
            Remote.important("開始測試（${BuildConfig.VERSION_NAME}）：${p.text}\n參數：$o" +
                (if (envNote.isNotBlank()) "\n測試環境：$envNote" else "") +
                (plan?.let { "\nGitHub 測試計畫：${it.describe()}" } ?: ""))
            Remote.routine("項目清單（代號｜項目｜預估）：\n```\n$list\n```")
            body(o, models)
            drainReruns()
        } finally {
            KeepAliveService.stop(context)
        }
        val f = writeReport(o, started = runStart)
        val head = if (cancelled) "測試已停止" else "全部跑完"
        Remote.important("$head（共 ${fmtDur(((System.currentTimeMillis() - runStart) / 1000).toInt())}）。摘要：\n" +
            Remote.excerpt(synchronized(summary) { summary.joinToString("\n") }, head = 200, tail = 200, maxChars = 50_000) +
            "\n完整結果檔在手機：${f.name}")
        return f
    }

    private fun say(s: String) { if (!planning) onLine(s) }
    private fun note(s: String) { if (!planning) summary += s }

    private suspend fun body(o: Options, models: File) {
        if (o.sys) run(Job("sys", "1", "CPU 指令集、各核心頻率、記憶體", "sys", Bundle(), 3))
        // v0.9：耗電的基準（畫面亮著、什麼都不跑）；之後每一項都會寫平均耗電
        run(Job("power-idle", "1", "耗電基準：閒置 20 秒", "power-idle", Bundle().apply { putInt("seconds", 20) }, 2))

        // ── A. 核心使用權：服務方式只能用 0～5 號核心、要 top-app 才能用全部（v2 已確認）
        val useTop = o.top
        if (o.diag) {
            if (planning) planned += Planned("diag-main", "核心使用權：主行程", 3)
            else if (allowed("diag-main")) {
                val part = newPart("A", "核心使用權：主行程（畫面在最上層＋前景服務）")
                onLine("▶ [A] 核心使用權：主行程")
                withContext(Dispatchers.IO) {
                    val out = Out(part) { onLineMain("  $it") }
                    runCatching { Jobs.diag(context, out, Bundle()) }.onFailure { out.line("!! 例外：$it") }
                    out.close()
                }
                summary += "[A] 核心使用權：主行程：完成"
                doneIds += "diag-main"
            }
            run(Job("diag-svc", "A", "核心使用權：子行程（被綁定的服務，v1 的方式）", "diag", Bundle(), 3))
            val r = run(Job("diag-top", "A", "核心使用權：子行程（它的畫面在最上層）", "diag", Bundle(), 3, top = true))
            if (o.top && r != null && !r.getBoolean(Jobs.R_ALL_CORES)) say("子行程畫面在最上層時仍然不能用全部核心")
        }
        val place = if (useTop) "子行程畫面在最上層" else "子行程服務"

        if (o.gpuInfo) {
            run(Job("opencl-info", "2", "OpenCL（直接呼叫手機的 libOpenCL.so）", "opencl-info", Bundle(), 3))
            run(Job("vulkan-info", "2", "Vulkan", "vulkan-info", Bundle(), 3))
        }

        // 需要模型的項目：先下載
        val needGguf = o.cpuBench || o.gpuBench || o.kleidi || o.geniex || (o.sustained && !o.translate)
        val ggufErr = mutableMapOf<String, String>()
        var asrErr: String? = null
        var fp32Err: String? = null
        val fixErr = mutableMapOf<String, String>()
        val trErr = mutableMapOf<String, String>()
        var bigErr: String? = null
        val needBig = o.big && (o.kleidi || o.geniex)
        if (needGguf || o.asr || needBig || o.systemAi || o.translate) {
            val wanted = buildList {
                if (needGguf) Models.QUANTS.forEach { add(Models.gguf.getValue(it)) }
                if (needBig) add(Models.gguf4b)
                if (o.asr) { addAll(Models.senseVoice); if (BuildConfig.WITH_ORT_QNN) add(Models.senseVoiceFp32) }
                if (o.asr && o.asrFix && BuildConfig.WITH_ORT_QNN) { add(Models.senseVoiceLn); add(Models.senseVoiceScaled) }
                if (o.systemAi && !o.asr) add(Models.senseVoice[2])
                if (o.translate) {
                    TranslateSet.MODELS.filter { !it.large || o.translateLarge }.forEach { add(it.file) }
                    if (!needGguf) add(Models.gguf.getValue("Q4_0"))
                }
            }
            if (planning) {
                val missing = wanted.filterNot { Models.ready(context, it) }.sumOf { it.size }
                planned += Planned("download", "模型下載", (missing / 8_000_000L).toInt() + 3, counted = missing > 0)
            } else {
                currentId = "download"; currentTitle = "模型下載"; currentStart = System.currentTimeMillis()
                currentBgOk = true
                currentEst = planned.firstOrNull { it.id == "download" }?.est ?: 10
                progress()
                val part = newPart("0", "模型下載")
                val lines = StringBuilder()
                fun line(s: String) {
                    synchronized(lines) { lines.appendLine(s) }
                    onLineMain(s)
                }
                line("模型資料夾：${models.path}（也可以自己用 adb push 把同名檔案放進來）")
                withContext(Dispatchers.IO) {
                    for (m in wanted) {
                        val err = Models.download(context, m, ::onLineMain, { cancelled })
                        when {
                            m === Models.gguf4b -> bigErr = err
                            m === Models.senseVoiceFp32 -> fp32Err = err
                            m === Models.senseVoiceLn || m === Models.senseVoiceScaled -> if (err != null) fixErr[m.name] = err
                            TranslateSet.MODELS.any { it.file === m } -> if (err != null) trErr[m.name] = err
                            m in Models.senseVoice -> if (err != null) asrErr = "${m.name}：$err"
                            else -> Models.QUANTS.firstOrNull { Models.gguf.getValue(it) === m }?.let { q -> if (err != null) ggufErr[q] = err }
                        }
                        line("${m.name}：${err ?: "就緒"}")
                    }
                }
                part.appendText(lines.toString())
                doneIds += "download"
                currentId = null
                val bad = listOfNotNull(bigErr, fp32Err, asrErr) + ggufErr.values
                if (bad.isNotEmpty() && !cancelled) Remote.important("[download] 模型下載有失敗：\n" + Remote.excerpt(lines.toString()))
            }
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
        // v3：沒綁定的設定排在綁定之後，速度崩到 0.1～0.2 t/s、整項逾時（呼叫端執行緒的綁定沒有清掉，v4 已修）
        var best = Bundle().apply {
            putInt(Jobs.R_BEST_THREADS, 6); putInt(Jobs.R_BEST_POLL, -1); putBoolean(Jobs.R_BEST_PIN, false)
        }
        var bestQuant = "Q4_0"
        var bestTg = 0.0
        if (o.cpuBench) for (q in if (o.quick) listOf("Q4_0") else Models.QUANTS) {
            val id = "cpu-$q"
            if (ggufErr[q] != null) {
                skip(id, "3", "llama.cpp CPU 測速：$q", "模型下載失敗：${ggufErr[q]}")
                continue
            }
            val list = when {
                o.quick -> listOf(4, 5, 6, 8).filter { it <= maxT }.flatMap { t -> listOf(cfg(t, -1, 0), cfg(t, -1, 1)) }
                q == "Q4_0" -> (1..maxT).flatMap { t -> listOf(cfg(t, -1, 0), cfg(t, 0, 0), cfg(t, -1, 1), cfg(t, 0, 1)) } +
                    mid.map { cfg(it, -1, 0, Native.PRIO_HIGH) }
                else -> mid.flatMap { t -> listOf(cfg(t, -1, 0), cfg(t, 0, 0)) }
            }
            val r = run(Job(id, "3", "llama.cpp CPU 測速：$q（$place；執行緒 × poll × 綁定）", "llama-bench", benchArgs(q, list), 90, top = useTop))
            if (r != null && r.getDouble(Jobs.R_BEST_TG) > bestTg) {
                bestTg = r.getDouble(Jobs.R_BEST_TG)
                best = r
                bestQuant = q
            }
        }

        // ── 3c. KleidiAI 版 CPU 後端（目前 CPU 最快）：掃綁定與優先權，另外測 4B ──
        var kleidiBest: Bundle? = null
        val kleidiOk = BuildConfig.WITH_KLEIDIAI
        if (o.kleidi) {
            if (!kleidiOk) skip("kleidi-Q4_0", "3c", "llama.cpp CPU（KleidiAI）", "這個 APK 沒有編入（-PprobeKleidiai=false）")
            else if (ggufErr["Q4_0"] != null) skip("kleidi-Q4_0", "3c", "llama.cpp CPU（KleidiAI）", "模型下載失敗")
            else {
                val list = if (o.quick) mid.flatMap { t -> listOf(cfg(t, -1, 0), cfg(t, -1, 1)) }
                else mid.flatMap { t -> listOf(cfg(t, -1, 0), cfg(t, 0, 0), cfg(t, -1, 1), cfg(t, 0, 1)) } +
                    mid.map { cfg(it, -1, 0, Native.PRIO_HIGH) }
                kleidiBest = run(Job("kleidi-Q4_0", "3c", "llama.cpp CPU（KleidiAI 版 armv8.6）：Q4_0（$place）", "llama-bench",
                    benchArgs("Q4_0", list, cpuLib = Native.KLEIDI_LIB), 60, top = useTop))
                if (o.big) {
                    if (bigErr != null) skip("kleidi-4b", "3c", "llama.cpp CPU（KleidiAI）：Qwen3 4B Q4_0", "模型下載失敗：$bigErr")
                    else run(Job("kleidi-4b", "3c", "llama.cpp CPU（KleidiAI 版）：Qwen3 4B Q4_0（$place）", "llama-bench",
                        bench4b(listOf(cfg(4, -1, 0), cfg(6, -1, 0), cfg(8, -1, 0)).filter { it[0] <= maxT }, Native.KLEIDI_LIB), 40, top = useTop))
                }
            }
        }

        // ── 4. GPU 後端（v2：生成只有 CPU 的一半以下，預設不測）──
        if (o.gpuBench) for ((name, lib, on) in listOf(
            Triple("OpenCL", Native.OPENCL_LIB, BuildConfig.WITH_OPENCL),
            Triple("Vulkan", Native.VULKAN_LIB, BuildConfig.WITH_VULKAN),
        )) for (q in Models.QUANTS) {
            val id = "gpu-${name.lowercase()}-$q"
            val title = "llama.cpp $name 後端：$q"
            if (!on) { skip(id, "4", title, "這個 APK 沒有編入"); continue }
            if (ggufErr[q] != null) { skip(id, "4", title, "模型下載失敗"); continue }
            val list = listOf(cfg(2, -1, 0), cfg(6, -1, 0))
            run(Job(id, "4", "$title（$place）", "llama-bench", benchArgs(q, list, gpuLib = lib), 40, top = useTop))
        }

        // ── E. GenieX（Qualcomm）llama.cpp：NPU ──
        val npuThreads = best.getInt(Jobs.R_BEST_THREADS, 6)
        var npuWorks = false
        var chipset: String? = null
        if (o.geniex || o.geniexHub) {
            val info = run(Job("geniex-info", "E", "GenieX：SDK 與 AI Hub 模型清單", "geniex-info", Bundle(), 5, top = useTop))
            chipset = info?.getString(Jobs.R_CHIPSET)
        }
        fun npuArgs(path: String, minutes: Int = 0) = Bundle().apply {
            putString("runtime", "llama_cpp"); putString("device", "npu"); putString("model", path)
            putInt("threads", npuThreads); putInt("reps", 3); putInt("maxTokens", o.tg * 2); putInt("minutes", minutes)
        }
        if (o.geniex) {
            for (q in Models.QUANTS) {
                val id = "npu-$q"
                val title = "GenieX llama.cpp：npu，Qwen3 1.7B $q"
                if (ggufErr[q] != null) { skip(id, "E", title, "模型下載失敗"); continue }
                val r = run(Job(id, "E", "$title（$place）", "geniex-llm", npuArgs(gguf(q)), 25, top = useTop))
                if (r?.getBoolean(Jobs.R_OK) == true) npuWorks = true
                // v5 對照：同一個模型改用子行程服務（不是 top-app，相當於「縮到背景」），看 NPU 速度會不會變
                if (q == "Q4_0" && useTop) {
                    run(Job("npu-Q4_0-svc", "E", "$title（對照：子行程服務，不是 top-app；相當於在背景跑）", "geniex-llm", npuArgs(gguf(q)), 25))
                }
            }
            if (o.big) {
                val title = "GenieX llama.cpp：npu，Qwen3 4B Q4_0"
                if (bigErr != null) skip("npu-4b", "E", title, "模型下載失敗：$bigErr")
                else run(Job("npu-4b", "E", "$title（$place）", "geniex-llm", npuArgs(big4b), 25, top = useTop))
            }
        }

        // ── E2. AI Hub 預編譯模型（QAIRT，只能跑 NPU）──
        // v3：仍然「Parameter not supported」＝ ModelConfig() 預設 nCtx=2048、nGpuLayers=-1，v4 改成明確給 0
        val hubOk = mutableListOf<Bundle>()
        if (o.geniexHub) {
            for (name in listOf("qualcomm/Qwen3-1.7B", "qualcomm/Qwen3-4B")) {
                val short = name.substringAfter('/')
                val pulled = run(Job("hub-pull-$short", "E2", "GenieX：下載 AI Hub 模型 $short", "geniex-pull",
                    Bundle().apply { putString("chipset", chipset); putString("name", name) }, 120))
                if (pulled?.getString(Jobs.R_MODEL) == null) {
                    note("[E2] GenieX QAIRT $short：沒有模型可以測（見上一項）")
                    continue
                }
                val a = hubArgs(pulled, npuThreads, o.tg * 2, 0)
                val r = run(Job("hub-$short", "E2", "GenieX QAIRT：$short（NPU）", "geniex-llm", a, 25, top = useTop))
                if (r?.getBoolean(Jobs.R_OK) == true) hubOk += pulled
                if (o.translate) run(Job("tr-qairt-$short", "T", "翻譯 16 句：AI Hub $short（QAIRT NPU，通用模型＋正式版系統提示）", "tr-geniex",
                    Bundle(hubArgs(pulled, npuThreads, 128, 0)).apply { putInt("maxTokens", 128) }, 15, top = useTop))
            }
        }

        // ── T. 翻譯（v0.9）：正式版的翻譯模型、提示格式、16 句旅遊對話，一句一句翻 ──
        // CPU＝探測 App 的 llama.cpp（和正式版同一版、同樣的斷詞與取樣）＝正式版現在在手機上的速度；
        // NPU＝GenieX 內附的 llama.cpp（Hexagon）。一律 greedy，兩邊譯文應該一樣。
        val qwen3 = TranslateSet.AppModel("qwen3", "Qwen3 1.7B Q4_0（通用；和 QAIRT、Gemini Nano 對照）", Models.gguf.getValue("Q4_0"), TranslateSet.Style.QWEN3_CHAT)
        fun trArgs(m: TranslateSet.AppModel, device: String?, minutes: Int = 0) = Bundle().apply {
            putString("model", Models.file(context, m.file).path); putString("style", m.style.name)
            putInt("threads", if (device == null) 6 else npuThreads); putBoolean("pin", true); putInt("maxTokens", 128)
            putInt("minutes", minutes); putDouble("interval", o.subInterval.toDouble())
            if (device != null) { putString("runtime", "llama_cpp"); putString("device", device) }
        }
        if (o.translate) {
            for (m in TranslateSet.MODELS.filter { !it.large || o.translateLarge } + qwen3) {
                val err = trErr[m.file.name] ?: ggufErr["Q4_0"].takeIf { m === qwen3 }
                if (err != null) { skip("tr-cpu-${m.id}", "T", "翻譯 16 句：${m.name}", "模型下載失敗：$err"); continue }
                run(Job("tr-cpu-${m.id}", "T", "翻譯 16 句：${m.name}（CPU；探測 App 的 llama.cpp＝正式版的引擎）", "tr-cpu", trArgs(m, null), 10, top = useTop))
                if (BuildConfig.WITH_GENIEX) run(Job("tr-npu-${m.id}", "T", "翻譯 16 句：${m.name}（GenieX llama.cpp NPU）", "tr-geniex", trArgs(m, "npu"), 8, top = useTop))
            }
            val wavLess = Bundle()
            run(Job("tr-mlkit", "T", "翻譯 16 句：ML Kit 翻譯（經典版，裝置上的翻譯模型）", "tr-mlkit", wavLess, 15, top = useTop))
            run(Job("tr-android", "T", "翻譯 16 句：Android 系統的裝置上翻譯（TranslationManager）", "tr-android", wavLess, 10, top = useTop))
        }

        // ── 5. 語音辨識（SenseVoice）──
        if (o.asr) {
            if (asrErr != null) skip("asr-sherpa", "5", "SenseVoice", "模型下載失敗：$asrErr")
            else {
                val int8 = Models.file(context, Models.senseVoice[0]).path
                val tokens = Models.file(context, Models.senseVoice[1]).path
                val wav = Models.file(context, Models.senseVoice[2]).path
                val sherpa = Bundle().apply {
                    putString("provider", "cpu"); putString("model", int8); putString("tokens", tokens); putString("wav", wav)
                }
                run(Job("asr-sherpa", "5", "sherpa-onnx SenseVoice int8：cpu（基準；改用 ONNX Runtime ${BuildConfig.ORT_VERSION}）", "asr", sherpa, 5, top = useTop))
                if (BuildConfig.WITH_ORT_QNN) {
                    run(Job("ort-info", "5", "ONNX Runtime（QNN 版）資訊", "ort-info", Bundle(), 2))
                    val fp32 = Models.file(context, Models.senseVoiceFp32).path
                    // 固定形狀＝把 x_length／language／text_norm 改成常數（v2 的 QNN HTP 就是卡在這些動態形狀）
                    // v3：HTP 全部 3663 個節點都上 NPU、52 ms，但輸出是空的（多半是 fp16 溢位出 NaN）。
                    // v4：加 fp32 精度、和 CPU 對答案、存編譯結果；GPU 結果正確（0.18 秒），照跑
                    data class R(val id: String, val prec: String, val p: String, val freeze: Boolean, val fp16: Boolean = true)
                    val runs = listOfNotNull(
                        R("asr-int8-cpu", "int8", "cpu", false),
                        R("asr-fp32-cpu", "fp32", "cpu", true).takeUnless { o.quick },
                        R("asr-htp-fp16", "fp32", "qnn-htp", true, fp16 = true).takeUnless { o.quick },
                        R("asr-htp-fp32", "fp32", "qnn-htp", true, fp16 = false),
                        R("asr-gpu", "fp32", "qnn-gpu", true),
                    )
                    for ((id, prec, p, freeze, fp16) in runs) {
                        val title = "ONNX Runtime SenseVoice $prec${if (freeze) "（固定形狀）" else ""}：$p" +
                            if (p == "qnn-htp") (if (fp16) "，fp16" else "，fp32") else ""
                        if (prec == "fp32" && fp32Err != null) { skip(id, "5", title, "fp32 模型下載失敗：$fp32Err"); continue }
                        val args = Bundle().apply {
                            putString("provider", p); putString("model", if (prec == "int8") int8 else fp32)
                            putString("tokens", tokens); putString("wav", wav); putInt("threads", 4); putBoolean("freeze", freeze)
                            putBoolean("fp16", fp16)
                        }
                        run(Job(id, "5", title, "ort-asr", args, 20, top = useTop))
                    }
                    // v0.7：v5 查到 NPU 輸出空白的原因＝LayerNorm 拆成 Pow 等小運算，142 處有 137 處平方後超過 fp16 上限。
                    // 兩種修正版：ln＝融合成 LayerNormalization；scaled＝Pow 前先除以 2 的次方。CPU 先對答案，再上 NPU、GPU。
                    if (o.asrFix) for ((tag, m) in listOf("ln" to Models.senseVoiceLn, "scaled" to Models.senseVoiceScaled)) {
                        for (p in listOf("cpu", "qnn-htp", "qnn-gpu")) {
                            if (p == "qnn-gpu" && o.quick) continue
                            val id = "asr-$tag-${p.removePrefix("qnn-")}"
                            val title = "ONNX Runtime SenseVoice 修正版（${if (tag == "ln") "融合 LayerNorm" else "Pow 前縮放"}，固定形狀）：$p"
                            fixErr[m.name]?.let { skip(id, "5", title, "模型下載失敗：$it") } ?: run(Job(id, "5", title, "ort-asr", Bundle().apply {
                                putString("provider", p); putString("model", Models.file(context, m).path)
                                putString("tokens", tokens); putString("wav", wav); putInt("threads", 4); putBoolean("freeze", true)
                                putBoolean("fp16", true)
                            }, 20, top = useTop))
                        }
                    }
                }
            }
        }

        // ── 5c. 手機內建的 AI（v0.8）：能不能從 App 調用、日文效果與速度 ──
        if (o.systemAi) {
            val wavArgs = Bundle().apply { putString("wav", Models.file(context, Models.senseVoice[2]).path) }
            run(Job("vendor-ai", "5c", "手機上的 AI 相關 App 盤點（ASUS／Google／Qualcomm；只讀）", "vendor-ai", Bundle(), 5))
            run(Job("android-asr", "5c", "Android 系統語音辨識（SpeechRecognizer，餵測試錄音）", "android-asr", wavArgs, 5))
            run(Job("mlkit-asr", "5c", "ML Kit GenAI 語音辨識：基本／進階（Gemini Nano）", "mlkit-asr", wavArgs, 40))
            run(Job("mlkit-speech-translate", "5c", "ML Kit GenAI 語音翻譯（alpha）：日語語音 → 中文", "mlkit-speech-translate", wavArgs, 40))
            run(Job("mlkit-prompt", "5c", "ML Kit Prompt API（AICore Gemini Nano）：日翻中", "mlkit-prompt", Bundle(), 40))
            // 對照組（優先度低）：用無障礙服務讀即時字幕畫面上的文字
            run(Job("live-caption", "5c", "Android 即時字幕（System Intelligence）：用無障礙服務讀字幕文字", "live-caption", wavArgs, 3, top = useTop))
        }

        if (o.qnn) {
            run(Job("qnn", "6", "Qualcomm QNN：HTP（NPU）後端", "qnn", Bundle().apply { putString("lib", "libQnnHtp.so") }, 3))
        }

        // ── 放最後：連續跑會讓手機變熱，放前面會影響其他項目的數字 ──
        if (o.sustained) {
            if (!planning) SysInfo.powerWarning(context)?.let {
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
            data class V(val id: String, val title: String, val args: () -> Bundle, val sus: Boolean = false)
            val variants = mutableListOf<V>()
            if (ggufErr[q] == null) {
                variants += V("s-cpu", "CPU 一般版（$place，${desc(q, t, pin, poll)}）", { sArgs(q, t, pin, poll, false) })
                if (!o.quick) variants += V("s-cpu-adpf", "CPU 一般版＋ADPF 效能提示（${desc(q, t, pin, poll)}）", { sArgs(q, t, pin, poll, true) })
            }
            if (kleidiOk && ggufErr["Q4_0"] == null) {
                variants += V("s-kleidi", "CPU KleidiAI 版（${desc("Q4_0", kt, kpin, kpoll)}）", { sArgs("Q4_0", kt, kpin, kpoll, false, Native.KLEIDI_LIB) })
                if (!o.quick) variants += V("s-kleidi-adpf", "CPU KleidiAI 版＋ADPF 效能提示（${desc("Q4_0", kt, kpin, kpoll)}）",
                    { sArgs("Q4_0", kt, kpin, kpoll, true, Native.KLEIDI_LIB) })
            }
            if (useTop && pm.isSustainedPerformanceModeSupported && ggufErr[q] == null) {
                variants += V("s-sus", "CPU＋持續效能模式（${desc(q, t, pin, poll)}）", { sArgs(q, t, pin, poll, false) }, true)
            }
            if (!pm.isSustainedPerformanceModeSupported) note("[S] 持續效能模式：這支手機回報不支援，略過")
            var first = true
            for (v in variants) {
                rest(if (first) 0 else o.rest)
                first = false
                run(Job(v.id, "S", "連續 ${o.minutes} 分鐘：${v.title}", "sustained", v.args(), o.minutes + 15, top = useTop, sustainedMode = v.sus))
            }
            if (npuWorks && ggufErr["Q4_0"] == null) {
                if (!first) rest(o.rest)
                first = false
                run(Job("s-npu", "S", "連續 ${o.npuMinutes} 分鐘：GenieX NPU（Qwen3 1.7B Q4_0）", "geniex-llm",
                    npuArgs(gguf("Q4_0"), o.npuMinutes), o.npuMinutes + 15, top = useTop))
            }
            // v0.9：v5 的 QAIRT 連續 3 分鐘完全不降速、電池只升 0.2°C，這次跑和 NPU 一樣的 10 分鐘
            hubOk.firstOrNull()?.let { hm ->
                if (!first) rest(o.rest)
                first = false
                run(Job("s-qairt", "S", "連續 ${o.npuMinutes} 分鐘：GenieX QAIRT ${hm.getString(Jobs.R_NAME)}（NPU）", "geniex-llm",
                    hubArgs(hm, npuThreads, o.tg * 2, o.npuMinutes), o.npuMinutes + 15, top = useTop))
            }
            // v0.9：字幕模擬（實際使用的節奏）：每 subInterval 秒翻一句日文，連續 subMinutes 分鐘，看延遲、溫度、耗電
            if (o.translate) {
                val hy = TranslateSet.MODELS.first()
                val subs = buildList {
                    if (trErr[hy.file.name] == null) {
                        add(Triple("sub-cpu", "${hy.name}（CPU）", Job("sub-cpu", "S", "", "tr-cpu", trArgs(hy, null, o.subMinutes), o.subMinutes + 10, top = useTop)))
                        if (BuildConfig.WITH_GENIEX) add(Triple("sub-npu", "${hy.name}（GenieX NPU）", Job("sub-npu", "S", "", "tr-geniex", trArgs(hy, "npu", o.subMinutes), o.subMinutes + 10, top = useTop)))
                    }
                    hubOk.firstOrNull()?.let { hm ->
                        add(Triple("sub-qairt", "AI Hub ${hm.getString(Jobs.R_NAME)}（QAIRT NPU）", Job("sub-qairt", "S", "", "tr-geniex",
                            Bundle(hubArgs(hm, npuThreads, 128, 0)).apply { putInt("maxTokens", 128); putInt("minutes", o.subMinutes); putDouble("interval", o.subInterval.toDouble()) },
                            o.subMinutes + 10, top = useTop)))
                    }
                }
                for ((_, label, job) in subs) {
                    if (!first) rest(o.rest)
                    first = false
                    run(job.copy(title = "字幕模擬 ${o.subMinutes} 分鐘（每 ${o.subInterval} 秒一句）：$label"))
                }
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
        val id = "rest#${restCounter++}"
        if (planning) { planned += Planned(id, "休息降溫", sec + 60, counted = false); return }
        if (sec < 0 || cancelled) return
        resting = true
        skipRest = false
        val before = SysInfo.thermalLine(context)
        onLine("休息 $sec 秒讓手機降溫（$before）")
        var left = sec
        while (left > 0 && !cancelled && !skipRest) { delay(1000); left--; if (left % 5 == 0) progress("休息降溫") }
        // v3：跑了 3 個多小時又在充電，NPU 連續測試開始時電池已 44.5°C、最後到 55°C（溫控「嚴重」），
        // 後面幾項的數字主要反映「手機已經很熱」。所以再多等到電池降到 $COOL_C°C 以下（最多 10 分鐘）。
        var waited = 0
        while (!cancelled && !skipRest && waited < 600 && (SysInfo.batteryTempC(context) ?: 0.0) > COOL_C) {
            if (waited % 60 == 0) onLine("等手機降溫到電池 $COOL_C°C 以下（目前 ${SysInfo.batteryTemp(context)}）")
            delay(5000); waited += 5
            progress("等手機降溫")
        }
        val extra = (if (waited > 0) "，另外等降溫 $waited 秒" else "") + (if (skipRest) "，遠端指令提早結束休息" else "")
        summary += "    （休息 $sec 秒$extra：休息前 $before；休息後 ${SysInfo.thermalLine(context)}）"
        doneIds += id
        resting = false
    }

    private companion object {
        const val COOL_C = 38.0
        val BG_JOBS = setOf("geniex-llm", "geniex-info", "geniex-pull", "asr", "ort-asr", "ort-info", "qnn",
            "vendor-ai", "android-asr", "mlkit-asr", "mlkit-speech-translate", "mlkit-prompt", "power-idle",
            "tr-geniex", "tr-mlkit", "tr-android", "fetch", "live-caption")
        const val HELP = "指令（在 issue 或草稿 PR 留言，開頭是 /probe）：\n" +
            "- `/probe status`：目前進度\n" +
            "- `/probe stop`：停止全部測試（會寫出結果檔）\n" +
            "- `/probe skip`：略過正在跑的這一項（休息中＝提早結束休息）；`/probe skip <代號…>`：之後略過這些項目（可用 * 結尾）\n" +
            "- `/probe unskip <代號…>`\n" +
            "- `/probe pause`：這一項做完後暫停；`/probe resume`：繼續\n" +
            "- `/probe reload`：馬上重讀 GitHub 上的測試計畫（平常每一項開始前都會重讀）\n" +
            "- `/probe rerun <代號…>`：在下一項之前重跑（套用測試計畫裡最新的個別參數；還沒輪到、被略過的項目也可以）\n" +
            "- `/probe try <代號> 參數=值 …`：用指定參數插隊跑一次，例如 `/probe try cpu-Q4_0 cfgThreads=5,6 cfgPoll=-1,-1 cfgPin=1,1 cfgPrio=0,0`；閒置時也可以（要允許遠端開始）\n" +
            "- `/probe info freq|thermal|mem|cpu|process|models|logcat [行數]|last|part <代號>`：查手機狀態或上一個結果檔\n" +
            "- `/probe try fetch url=… name=… size=…`：下載 Hugging Face／GitHub 上的檔案到模型資料夾，之後 `/probe try tr-npu-hymt3 model=檔名` 就能測\n" +
            "- `/probe live on|off`：即時通知 Claude（重要事件貼到草稿 PR）\n" +
            "- `/probe start`：App 閒置時開始測試（要在 App 裡允許）"
    }

    // ── 進度 ──

    private fun allowed(id: String): Boolean {
        val base = id.substringBefore('#')
        if (extraSkip.any { if (it.endsWith("*")) base.startsWith(it.dropLast(1)) else it == base }) return false
        return plan?.allowed(id) ?: true
    }

    private fun progress(state: String? = null): Progress {
        if (planning) return Progress("", 0, false, true)
        val now = System.currentTimeMillis()
        val cur = currentId
        val elapsedCur = if (cur != null) ((now - currentStart) / 1000).toInt() else 0
        val items = planned.filter { (it.id in doneIds) || allowed(it.id) }
        val counted = items.filter { it.counted }
        val done = counted.count { it.id in doneIds }
        var remaining = items.filter { it.id !in doneIds }.sumOf {
            if (it.id == cur) maxOf(it.est - elapsedCur, 5) else it.est
        }
        if (cur != null && planned.none { it.id == cur }) remaining += maxOf(currentEst - elapsedCur, 5)
        remaining += rerunQueue.sumOf { (id, _) -> lookup(id)?.let { estimate(it) } ?: 0 }
        val elapsed = ((now - runStart) / 1000).toInt()
        val fraction = if (elapsed + remaining <= 0) 0 else (1000L * elapsed / (elapsed + remaining)).toInt()
        val finish = SimpleDateFormat("HH:mm", Locale.US).format(Date(now + remaining * 1000L))
        val what = when {
            state != null -> state
            cur != null -> currentTitle
            else -> ""
        }
        val flags = listOfNotNull("暫停中".takeIf { paused }, "背景模式".takeIf { bgMode }).joinToString("、")
        val text = "第 ${minOf(done + 1, maxOf(counted.size, 1))}/${counted.size} 項｜已跑 ${fmtDur(elapsed)}｜" +
            "預估還要約 ${fmtDur(remaining)}（約 $finish 完成）" + (if (flags.isNotEmpty()) "｜$flags" else "") +
            (if (what.isNotEmpty()) "\n$what" else "")
        val p = Progress(text, fraction, currentBgOk && cur != null, true)
        onProgress(p)
        KeepAliveService.update(context, text, 1000, fraction)
        return p
    }

    private fun fmtDur(sec: Int): String = when {
        sec < 60 -> "$sec 秒"
        sec < 3600 -> "${(sec + 30) / 60} 分鐘"
        else -> "%d 小時 %d 分".format(sec / 3600, (sec % 3600) / 60)
    }

    /** 每一項的預估秒數（依 v3／v4 實測的速度粗估）。 */
    private fun estimate(job: Job): Int {
        val a = job.args
        return when (job.name) {
            "sys" -> 3
            "diag" -> 8
            "opencl-info", "vulkan-info" -> 3
            "geniex-info" -> 6
            "geniex-pull" -> 90
            "qnn" -> 4
            "asr" -> 6
            "ort-info" -> 2
            "vendor-ai" -> 20
            "power-idle" -> a.getInt("seconds", 20) + 2
            "tr-cpu", "tr-geniex" -> a.getInt("minutes").let { if (it > 0) it * 60 + 30 else if (job.args.getString("runtime") == "qairt") 60 else 45 }
            "tr-mlkit" -> 60
            "fetch" -> 120
            "live-caption" -> 35
            "tr-android" -> 30
            "android-asr" -> 40
            "mlkit-asr", "mlkit-speech-translate", "mlkit-prompt" -> 120
            "ort-asr" -> when (a.getString("provider")) { "qnn-htp" -> 230; "qnn-gpu" -> 30; else -> 10 }
            "geniex-llm" -> a.getInt("minutes").let { m ->
                if (m > 0) m * 60 + 20 else if (a.getString("runtime") == "qairt" || a.getString("model").orEmpty().contains("4B")) 30 else 15
            }
            "sustained" -> a.getInt("minutes") * 60 + 10
            "llama-bench" -> {
                val th = a.getIntArray("cfgThreads") ?: intArrayOf()
                val reps = a.getInt("reps") + 1
                val pp = a.getInt("pp").toDouble(); val tg = a.getInt("tg").toDouble()
                val gpu = a.getString("gpuLib").orEmpty().isNotEmpty()
                val scale = if (a.getString("model").orEmpty().contains("4B")) 2.5 else 1.0
                (8 + th.sumOf { t ->
                    val eff = minOf(t, 6).coerceAtLeast(1)
                    val per = if (gpu) pp / 150 + tg / 17 else (pp / (35.0 * eff) + tg / (8.0 * eff)) * scale
                    per * reps + a.getInt("cooldown")
                }).toInt()
            }
            else -> 30
        }
    }

    // ── 遠端指令（在背景執行緒呼叫）──

    fun command(cmd: String, args: List<String>): String = when (cmd) {
        "status" -> statusText()
        "stop" -> { stop(); "停止全部測試，會寫出結果檔" }
        "skip" -> if (args.isNotEmpty()) {
            extraSkip += args
            "之後略過：${args.joinToString()}"
        } else when {
            currentId != null -> {
                skipCurrent = true
                workerPid.takeIf { it > 0 }?.let { Process.killProcess(it) }
                "略過正在跑的 ${currentId}"
            }
            resting -> { skipRest = true; "提早結束休息" }
            else -> "目前沒有正在跑的項目"
        }
        "unskip" -> { extraSkip -= args.toSet(); "不再略過：${args.joinToString()}" }
        "pause" -> { paused = true; "目前這一項做完後暫停（/probe resume 繼續）" }
        "resume" -> { paused = false; "繼續" }
        "reload" -> {
            val (p, err) = Remote.fetchPlan()
            if (p != null) { plan = p; planErr = null; "已重讀測試計畫：${p.describe()}" } else "重讀失敗：$err（沿用原本的計畫）"
        }
        "rerun", "run" -> {
            val known = args.filter { lookup(it) != null }
            val unknown = args - known.toSet()
            known.forEach { rerunQueue += it to null }
            (if (known.isNotEmpty()) "下一項之前會跑：${known.joinToString()}" else "") +
                (if (unknown.isNotEmpty()) "；不認得的代號：${unknown.joinToString()}" else "")
        }
        "try" -> {
            val id = args.firstOrNull()
            val p = parseParams(args.drop(1))
            when {
                id == null -> "用法：/probe try <代號> 參數=值 …"
                lookup(id) == null -> "不認得的代號：$id"
                else -> { rerunQueue += id to p; "下一項之前會跑 $id，參數：$p" }
            }
        }
        "help" -> HELP
        else -> "不認得的指令「$cmd」。\n$HELP"
    }

    private fun statusText(): String {
        val p = progress()
        val cur = currentId?.let { "正在跑：$it（已 ${(System.currentTimeMillis() - currentStart) / 1000} 秒）" } ?: if (resting) "休息降溫中" else "兩項之間"
        val last = synchronized(summary) { summary.takeLast(5).joinToString("\n") }
        return "${p.text}\n$cur\n${SysInfo.thermalLine(context)}\n" +
            (if (paused) "暫停中\n" else "") +
            (if (extraSkip.isNotEmpty()) "額外略過：${extraSkip.joinToString()}\n" else "") +
            "測試計畫：${plan?.describe() ?: planErr ?: "沒有"}\n最近完成：\n```\n${Remote.redact(last)}\n```"
    }

    private suspend fun refreshPlan() {
        val s = Remote.settings
        if (!s.ok || !s.usePlan) return
        val (p, err) = withContext(Dispatchers.IO) { Remote.fetchPlan() }
        if (p != null) {
            if (plan?.json?.toString() != p.json.toString()) {
                if (plan != null) onLine("GitHub 測試計畫有更新：${p.describe()}")
                plan = p
            }
            planErr = null
        } else if (err != planErr) {
            planErr = err
            onLine("GitHub 測試計畫：$err（沿用原本的計畫）")
        }
    }

    private suspend fun waitWhilePaused() {
        if (!paused) return
        onLine("暫停中（/probe resume 或按停止）")
        Remote.important("已暫停，等 `/probe resume`")
        while (paused && !cancelled) { delay(1000); progress("暫停中") }
    }

    private suspend fun drainReruns() {
        while (!cancelled) {
            val (id, extra) = rerunQueue.poll() ?: break
            val job = lookup(id) ?: continue
            rerunCount++
            val tag = if (extra != null) "試跑" else "重跑"
            runOne(job.copy(id = "$id#r$rerunCount", title = "${job.title}（$tag #$rerunCount）"), force = true, extra = extra)
        }
    }

    private fun fakeResult(job: Job) = Bundle().apply {
        putBoolean(Jobs.R_OK, true); putBoolean(Jobs.R_ALL_CORES, true)
        putString(Jobs.R_MODEL, "plan"); putString(Jobs.R_MODEL_DIR, "plan"); putString(Jobs.R_TOKENIZER, "")
        putString(Jobs.R_NAME, job.args.getString("name")?.substringAfter('/') ?: job.id)
        putInt(Jobs.R_BEST_THREADS, 6); putBoolean(Jobs.R_BEST_PIN, false); putInt(Jobs.R_BEST_POLL, -1); putDouble(Jobs.R_BEST_TG, 1.0)
    }

    private fun onLineMain(s: String) = Handler(Looper.getMainLooper()).post { onLine(s) }

    private fun newPart(section: String, title: String): File {
        val f = File(partsDir, "%02d.txt".format(partIndex++))
        f.writeText("\n=== [$section] $title ===\n")
        parts += f
        return f
    }

    private fun skip(id: String, section: String, title: String, why: String) {
        if (planning) return
        newPart(section, title).appendText("略過：$why\n")
        summary += "[$section] $title：略過（$why）"
        onLine("略過 $title：$why")
        doneIds += id
        // 使用者按了停止之後，剩下的項目都會因為「已取消」被略過：不算重要事件（不然 PR 會被洗版）
        if (cancelled) Remote.routine("[$id] $title：略過（$why）") else Remote.important("[$id] $title：略過（$why）")
    }

    /** 跑一個測試。正常結束回傳它的結果；閃退、逾時、取消、略過回傳 null。 */
    private suspend fun run(job: Job): Bundle? {
        if (planning) {
            planned += Planned(job.id, job.title, estimate(job))
            plannedJobs[job.id] = job
            return fakeResult(job)
        }
        drainReruns()
        return runOne(job, force = false)
    }

    private suspend fun runOne(job0: Job, force: Boolean, extra: org.json.JSONObject? = null): Bundle? {
        refreshPlan()
        waitWhilePaused()
        executed.putIfAbsent(job0.id.substringBefore('#'), job0)
        if (!force && !allowed(job0.id)) {
            newPart(job0.section, job0.title).appendText("略過：測試計畫／遠端指令排除（代號 ${job0.id}）\n")
            summary += "[${job0.section}] ${job0.title}：略過（計畫排除，代號 ${job0.id}）"
            doneIds += job0.id
            progress()
            return null
        }
        val args = Bundle(job0.args)
        var override = plan?.params(job0.id)
        if (extra != null && extra.length() > 0) {
            override = (override ?: org.json.JSONObject()).also { o -> extra.keys().forEach { o.put(it, extra.get(it)) } }
        }
        if (override != null) Remote.applyParams(args, override)
        val job = job0.copy(args = args)
        currentId = job.id
        currentTitle = job.title
        currentStart = System.currentTimeMillis()
        currentEst = estimate(job)
        currentBgOk = job.bgOk
        skipCurrent = false
        try {
            return exec(job, override?.toString())
        } finally {
            doneIds += job.id
            currentId = null
            currentBgOk = false
            progress()
        }
    }

    private fun checkBg() {
        if (bgFile.exists()) {
            bgFile.delete()
            bgMode = true
        }
    }

    private suspend fun exec(job: Job, override: String?): Bundle? {
        val part = newPart(job.section, job.title)
        part.appendText("代號：${job.id}\n")
        if (override != null) part.appendText("測試計畫的個別參數：$override\n")
        if (cancelled) {
            part.appendText("略過：使用者停止了測試\n")
            summary += "[${job.section}] ${job.title}：略過（已停止）"
            return null
        }
        onLine("▶ [${job.id}] ${job.title}")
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
        val notes = mutableListOf<String>()
        checkBg()
        if (top && bgMode && job.bgOk) {
            top = false
            notes += "使用者縮到背景，這項在背景跑（不是 top-app）"
            part.appendText("（使用者按了「縮到背景」：這一項用子行程服務的方式在背景跑）\n")
        }
        if (top) {
            // 子行程的畫面只能從看得到的主畫面開（背景不能開畫面）：等上一個子行程的畫面關掉、主畫面回到前面
            var ok = withTimeoutOrNull(20_000) { while (!MainActivity.visible) delay(100); true } == true
            if (!ok) {
                val waitMin = if (bgMode) 60 else 5
                val msg = "下一項「${job.title}」要在前景跑（畫面在最上層），請回到探測 App，測試會自動繼續（最多等 $waitMin 分鐘，之後改用服務方式跑）"
                onLine("!! $msg")
                KeepAliveService.alert(context, msg)
                Remote.important("[${job.id}] 等使用者回到 App：$msg")
                var waited = 0
                ok = withTimeoutOrNull(waitMin * 60_000L) {
                    while (!MainActivity.visible && !cancelled) {
                        delay(1000)
                        if (++waited % 5 == 0) progress("等使用者回到 App")
                    }
                    MainActivity.visible
                } == true
                KeepAliveService.clearAlert(context)
                if (ok) part.appendText("（等使用者回到 App 才開始，等了 $waited 秒）\n")
            }
            val act = MainActivity.current
            if (!ok || act == null) {
                part.appendText("!! 主畫面一直不在螢幕上（使用者切到別的 App 或鎖螢幕），這一項改用子行程服務的方式跑，數字不能和其他項目比\n")
                top = false
                notes += "!! 改用服務方式跑"
            } else {
                val p = progress()
                val after = maxOf(0, remainingAfterCurrent())
                act.startActivity(Intent(act, WorkerActivity::class.java)
                    .putExtra(WorkerActivity.EXTRA_SUSTAINED, job.sustainedMode)
                    .putExtra(WorkerActivity.EXTRA_BG_OK, job.bgOk)
                    .putExtra(WorkerActivity.EXTRA_HEAD, p.text.substringBefore('\n').substringBefore("｜已跑"))
                    .putExtra(WorkerActivity.EXTRA_TITLE, "[${job.id}] ${job.title}")
                    .putExtra(WorkerActivity.EXTRA_EST, currentEst)
                    .putExtra(WorkerActivity.EXTRA_AFTER, after)
                    .putExtra(WorkerActivity.EXTRA_ELAPSED, ((System.currentTimeMillis() - runStart) / 1000).toInt()))
            }
        }
        progress()
        if (!context.bindService(Intent(context, ProbeService::class.java), conn, Context.BIND_AUTO_CREATE)) {
            part.appendText("!! 無法啟動子行程（bindService 失敗）\n")
            summary += "[${job.section}] ${job.title}：無法啟動子行程"
            Remote.important("[${job.id}] ${job.title}：無法啟動子行程")
            return null
        }
        val alerts = mutableListOf<String>()
        val bgAtStart = bgMode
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
                var tick = 0L
                loop@ while (true) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) break
                    val e = withTimeoutOrNull(minOf(left, 1000)) { ch.receive() }
                    if (System.currentTimeMillis() - tick > 5000) { tick = System.currentTimeMillis(); checkBg(); progress() }
                    if (skipCurrent && e == null) { status = "遠端指令略過"; break }
                    if (cancelled && e == null) { status = "使用者停止"; break }
                    when (e) {
                        is Ev.Pid -> { pid = e.pid; workerPid = pid }
                        is Ev.Line -> {
                            onLine("  " + e.text)
                            if (e.text.contains("!!") && alerts.size < 8) alerts += e.text.trim()
                        }
                        is Ev.Done -> { result = e.result; status = "完成"; break@loop }
                        is Ev.Died -> {
                            died = true
                            status = when { skipCurrent -> "遠端指令略過"; cancelled -> "使用者停止"; else -> "子行程閃退" }
                            break@loop
                        }
                        else -> {}
                    }
                }
                if (status != "完成") {
                    part.appendText("\n!! $status\n")
                    if (pid > 0 && status != "子行程閃退") Process.killProcess(pid)
                    if (pid > 0 && status != "遠端指令略過" && status != "使用者停止") crashReport(pid, part)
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
        checkBg()
        val sec = (System.currentTimeMillis() - t0) / 1000
        if (top && bgMode && !bgAtStart) notes += "!! 途中使用者縮到背景（之後不是 top-app）"
        else if (result?.getBoolean(Jobs.R_LEFT_SCREEN) == true) notes += "!! 途中畫面被切走"
        listOfNotNull(powerAtStart, SysInfo.powerWarning(context)).distinct().forEach { notes += "!! $it" }
        val note = if (notes.isEmpty()) "" else "（${notes.joinToString("；")}）"
        val line = "[${job.section}] ${job.title}：$status（${sec} 秒）$note"
        summary += line
        onLine("■ ${job.title}：$status（${sec} 秒）")
        // 回報到 GitHub：失敗、閃退、逾時、有「!!」警告的是重要事件
        val report = "[${job.id}] ${job.title}：$status（${sec} 秒）$note\n" +
            Remote.excerpt(runCatching { part.readText() }.getOrDefault(""))
        if (status != "完成" || alerts.isNotEmpty() || job.id.contains('#')) Remote.important(report) else Remote.routine(report)
        return result
    }

    /** 目前這一項之後還要多久（給子行程畫面自己倒數）。 */
    private fun remainingAfterCurrent(): Int {
        val cur = currentId
        return planned.filter { it.id != cur && it.id !in doneIds && allowed(it.id) }.sumOf { it.est } +
            rerunQueue.sumOf { (id, _) -> lookup(id)?.let { estimate(it) } ?: 0 }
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
        if (envNote.isNotBlank()) sb.appendLine("測試環境備註：$envNote")
        plan?.let { sb.appendLine("GitHub 測試計畫：${it.describe()}") }
        if (extraSkip.isNotEmpty()) sb.appendLine("遠端指令略過：${extraSkip.joinToString()}")
        if (cancelled) sb.appendLine("※ 使用者中途停止了測試")
        sb.appendLine()
        sb.appendLine("=== 摘要（每一項的狀態）===")
        synchronized(summary) { summary.forEach { sb.appendLine(it) } }
        out.writeText(sb.toString())
        parts.forEach { out.appendText(runCatching { it.readText() }.getOrElse { e -> "（讀不到 ${it.name}：$e）\n" }) }
        return out
    }
}

/** 「參數=值」轉成 JSON：整數、小數、true/false、逗號分隔的整數陣列，其他當字串。 */
fun parseParams(words: List<String>): org.json.JSONObject? {
    if (words.isEmpty()) return null
    val o = org.json.JSONObject()
    for (w in words) {
        val k = w.substringBefore('=', "").trim()
        val v = w.substringAfter('=', "").trim()
        if (k.isEmpty()) continue
        when {
            v.toIntOrNull() != null -> o.put(k, v.toInt())
            v.toDoubleOrNull() != null -> o.put(k, v.toDouble())
            v == "true" || v == "false" -> o.put(k, v == "true")
            v.contains(',') && v.split(',').all { it.trim().toIntOrNull() != null } ->
                o.put(k, org.json.JSONArray(v.split(',').map { it.trim().toInt() }))
            else -> o.put(k, v)
        }
    }
    return o
}
