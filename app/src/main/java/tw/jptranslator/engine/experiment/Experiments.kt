package tw.jptranslator.engine.experiment

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.BuildConfig
import tw.jptranslator.core.Lang
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.core.NpuGate
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.engine.asr.AsrEngine
import tw.jptranslator.engine.asr.AudioFormat
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.LlmPerf
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.llm.NpuPlan
import tw.jptranslator.engine.ocr.AccelOcr
import tw.jptranslator.engine.ocr.NpuOcr
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.ocr.OrtNative
import tw.jptranslator.engine.ocr.paddle.FixedShapeRec
import tw.jptranslator.engine.ocr.paddle.OcrLine
import tw.jptranslator.engine.ocr.paddle.OcrModel
import tw.jptranslator.engine.ocr.paddle.OrtModel
import tw.jptranslator.engine.ocr.paddle.PaddleOcr
import tw.jptranslator.engine.ocr.paddle.Pixels
import tw.jptranslator.engine.selftest.SelfTestScenes
import tw.jptranslator.engine.translate.TranslationService
import tw.jptranslator.models.ModelChooser
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.QairtStore
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.isQairt
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Experiment(val title: String, val blurb: String) {
    HEAT(
        "溫度比較（哪種跑法最省熱）",
        "用影片字幕那樣的句子，每種跑法都從同一個基準溫度開始，各翻 3 分鐘，比較翻了幾句、升了幾度、用了多少電。中間會等手機回到基準溫度。可以分幾次測，結果會合在一起。" +
            "只量，不會改變平常翻譯的方式；電池到 43°C 會自動停。",
    ),
    QAIRT(
        "編譯版模型測試（和 GGUF 比譯文）",
        "同一批 40 句日文台詞，GGUF 用 CPU、GGUF 用 NPU、編譯版用 NPU 各翻一次，把譯文放在一起看，順便量載入和翻譯的時間。約 3～5 分鐘。",
    ),
    ASR_SPEED(
        "語音辨識速度（已下載的模型）",
        "同一段日文錄音，每個已下載的語音模型各跑三次：載入多久、短中長句各花多久、手機同時在忙時會慢多少，" +
            "順便列出辨識的結果。最後排出即時字幕跟不跟得上。一個模型約 10～20 秒。",
    ),
    BUSY(
        "手機同時在忙時，CPU 和 NPU 誰好",
        "平常用的時候影片、遊戲、語音辨識也在用 CPU。這裡放 3 條一直在算的執行緒假裝在忙，再比較 CPU 和 NPU 翻整頁，" +
            "也看翻譯會不會拖慢別的事，以及 NPU 兩種等待方式的差別。約 1～2 分鐘。",
    ),
    PERF_HINT("效能提示有沒有用", "CPU 翻譯，效能提示開、關輪流跑（關開開關），比較速度和溫度。約 2 分鐘，手機會變熱。"),
    TOGETHER("CPU＋NPU 一起翻整頁", "同一個模型在 CPU 和 NPU 各載一份，誰有空誰就翻下一句。約 1 分鐘，多用約 1.3 GB 記憶體。"),
    BIG_NPU(
        "大模型放 NPU",
        "已下載的 7B 以上翻譯模型（例如 Hy-MT3 7B、Sakura 14B NPU 版），分成幾個工作區放上 NPU，看放不放得下、載入多久、翻得多快、會不會熱。" +
            "一個模型約 2～5 分鐘。記憶體不夠時 App 可能會被系統關掉，重開後看得到做到哪裡；請先關掉其他 App。",
    ),
    OCR_NPU(
        "文字辨識和翻譯搶不搶 NPU",
        "文字辨識已經改用 NPU，但 NPU 正在翻譯時先讓給翻譯、改用 CPU 辨識。這裡量兩個同時用 NPU 會不會更快、會不會出錯，" +
            "最後看關掉之後翻譯還正不正常。約 1～2 分鐘。",
    ),
}

data class ExperimentState(
    val running: Experiment? = null,
    val step: String = "",
    /** 每一項最近一次的結果（文字，一行一行）。 */
    val results: Map<Experiment, String> = emptyMap(),
)

/**
 * 「設定 → 實驗」：在這支手機上量幾個還沒決定要不要用的做法，結果只是文字報告，不改任何設定。
 *
 * 每一項各自獨立：失敗就把原因寫進結果。結果邊跑邊寫進檔案（[dir]），跑到一半 App 被關掉也看得到做到哪裡。
 */
class Experiments(
    private val app: Context,
    private val scope: CoroutineScope,
    private val translator: TranslationService,
    private val llm: LocalLlm,
    private val settings: SettingsStore,
    private val ocr: OcrEngine,
    private val chooser: ModelChooser,
    private val accelOcr: AccelOcr?,
    /** 暫時改 NPU 的等待方式；null 是恢復照設定。 */
    private val setBusyWait: (Boolean?) -> Unit,
    private val npuLog: () -> String,
    /** NPU 最近一次失敗的原因。 */
    private val npuError: () -> String?,
    private val gate: NpuGate,
    private val asr: AsrEngine,
    private val models: ModelManager,
    /** 暫時改 NPU 的供電模式（下次載入模型時生效）；null 是恢復預設。 */
    private val setPowerMode: (String?) -> Unit,
    /** NPU 那邊的紀錄裡，最近一次開工作區用的是哪種供電模式；看不到是 null。 */
    private val powerModeSeen: () -> String?,
    /** NPU 現在不能換供電模式來測的原因；可以是 null。參數是 true：要載的是編譯版，只因為這次測過編譯版而不能用的不算。 */
    private val npuTrouble: (Boolean) -> String?,
    /** 重新開啟 App，回到這一項的頁面。 */
    private val restart: (Experiment) -> Unit,
    /** 自己匯入的編譯版模型。 */
    private val qairt: QairtStore,
    /** 編譯版載入失敗的原因（從系統紀錄挑出來的）。 */
    private val qairtLog: () -> String,
) {
    private val heatPlans = HeatPlanFile(File(app.filesDir, "experiments/heat-plan.json"))
    private val heatHistory = HeatHistory(File(app.filesDir, "experiments/heat-runs-2.json"))

    private val dir = File(app.filesDir, "experiments")
    private fun fileOf(e: Experiment) = File(dir, "${e.name.lowercase()}.txt")

    private val _state = MutableStateFlow(ExperimentState())
    val state: StateFlow<ExperimentState> = _state.asStateFlow()
    private var job: Job? = null

    init {
        scope.launch(Dispatchers.IO) {
            val old = Experiment.entries.mapNotNull { e ->
                val text = runCatching { fileOf(e).takeIf { it.isFile }?.readText()?.trim() }.getOrNull() ?: return@mapNotNull null
                e to if (text.endsWith(END) || text.endsWith(STOPPED)) text else "$text\n（跑到這裡時 App 被關閉了）"
            }
            _state.update { it.copy(results = old.toMap() + it.results) }
        }
    }

    /** 「溫度比較」可以選的模型：已下載、會日翻中的翻譯模型。沒選過時測第一個，所以影片轉字幕現在用的排最前面。 */
    fun heatModels(): List<ModelSpec> {
        val now = translator.localModel(UseCase.VIDEO_SUBTITLE, Lang.JA)
        // 編譯版一定要在最後面：載過它之後，GGUF 這次開 App 就不能再放上 NPU（見 RoutingLlmBackend）
        return listOfNotNull(now) + translator.localModels(Lang.JA).filter { it.id != now?.id } + qairt.installed
    }

    /** 上次選的模型和跑法。 */
    fun heatPlan(): HeatPlan = heatPlans.read()

    /** 測 [plan] 之前要先重新開啟 App 的原因（[startHeat] 會自己處理）；不用是 null。 */
    fun heatNeedsRestart(plan: HeatPlan): String? = npuTrouble(false).takeIf { plan.ways.any { it.npu } }

    /** 開始「溫度比較」。NPU 要從乾淨的狀態開始的話，先重新開啟 App，打開後自動接著測（見 [resumeHeat]）。 */
    fun startHeat(plan: HeatPlan) {
        if (job?.isActive == true) return
        if (heatNeedsRestart(plan) != null) {
            heatPlans.write(plan.copy(restartedAt = System.currentTimeMillis()))
            restart(Experiment.HEAT)
        } else {
            runHeat(plan)
        }
    }

    /** 剛剛為了測試重新開啟 App 的話，接著開始。只有一次；這次還是不行就把原因寫進結果，不會一直重開。 */
    fun resumeHeat() {
        val plan = heatPlans.read()
        if (plan.restartedAt == 0L) return
        val go = plan.waiting(System.currentTimeMillis())
        heatPlans.write(plan.copy(restartedAt = 0))
        if (go) runHeat(plan)
    }

    /** 為了比較譯文重新開啟 App 的時間；沒有這個檔案就是沒有在等。 */
    private val qairtRestart = File(app.filesDir, "experiments/qairt-restart")

    /** 測之前要先重新開啟 App。 */
    fun qairtNeedsRestart(): Boolean = npuTrouble(false) != null

    /** 開始比較譯文。和 [startHeat] 一樣，NPU 不乾淨時先重新開啟 App，打開後接著測（見 [resumeQairt]）。 */
    fun startQairt() {
        if (job?.isActive == true) return
        if (qairtNeedsRestart()) {
            qairtRestart.parentFile?.mkdirs()
            qairtRestart.writeText("${System.currentTimeMillis()}")
            restart(Experiment.QAIRT)
        } else {
            start(Experiment.QAIRT)
        }
    }

    fun resumeQairt() {
        val at = runCatching { qairtRestart.readText().toLong() }.getOrNull() ?: return
        qairtRestart.delete()
        if (System.currentTimeMillis() - at in 0..HeatPlan.RESTART_MS) start(Experiment.QAIRT)
    }

    private fun runHeat(plan: HeatPlan) {
        heatPlans.write(plan.copy(restartedAt = 0))
        start(Experiment.HEAT) { out -> heat(out, plan) }
    }

    fun start(e: Experiment) = start(e) { out ->
        when (e) {
            Experiment.HEAT -> heat(out, heatPlan())
            Experiment.QAIRT -> qairtCompare(out)
            Experiment.ASR_SPEED -> asrSpeed(out)
            Experiment.BUSY -> busy(out)
            Experiment.PERF_HINT -> perfHint(out)
            Experiment.TOGETHER -> together(out)
            Experiment.BIG_NPU -> bigNpu(out)
            Experiment.OCR_NPU -> ocrNpu(out)
        }
    }

    private fun start(e: Experiment, body: suspend (Report) -> Unit) {
        if (job?.isActive == true) return
        _state.update { it.copy(running = e, step = "準備中", results = it.results - e) }
        job = scope.launch(Dispatchers.Default) {
            val out = Report(e)
            try {
                out.line("$TITLE${BuildConfig.VERSION_NAME} 實驗：${e.title}")
                out.line("${SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())}，開始時 ${heat()}")
                body(out)
                out.line("結束時 ${heat()}")
                out.line(END)
            } catch (c: CancellationException) {
                out.line(STOPPED)
                throw c
            } catch (t: Throwable) {
                out.line("失敗：${t.message ?: t.javaClass.simpleName}")
                out.line(END)
            } finally {
                setBusyWait(null)
                _state.update { it.copy(running = null, step = "") }
            }
        }
    }

    /** 停止（正在跑的那一步跑完才會停）。 */
    fun cancel() {
        job?.cancel()
    }

    /** 這一版測的全部結果（以前版本留下來的不算，免得新舊混在一起）。 */
    fun report(): String = currentOnly(_state.value.results.values, BuildConfig.VERSION_NAME).joinToString(SEPARATOR)

    private inner class Report(private val e: Experiment) {
        private val sb = StringBuilder()

        init {
            runCatching {
                dir.mkdirs()
                fileOf(e).delete()
            }
        }

        fun line(s: String) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(s)
            runCatching { fileOf(e).appendText(s + "\n") }
            _state.update { it.copy(results = it.results + (e to sb.toString())) }
        }
    }

    private fun step(s: String) = _state.update { it.copy(step = s) }

    private fun heat(): String {
        val battery = runCatching {
            app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
        }.getOrNull()?.takeIf { it > 0 }?.let { "電池 ${"%.1f".format(it / 10.0)}°C" }
        val power = app.getSystemService(PowerManager::class.java)
        val head = runCatching { power.getThermalHeadroom(0) }.getOrNull()?.takeIf { it > 0 }?.let { "發熱指數 ${"%.2f".format(it)}（1 開始降速）" }
        return listOfNotNull(battery, head).joinToString("、").ifEmpty { "溫度讀不到" }
    }

    private fun sec(ms: Long) = "%.1f 秒".format(ms / 1000.0)
    private fun List<Long>.avg(): Long = if (isEmpty()) 0 else sum() / size
    private fun List<Double>.mean(): Double = if (isEmpty()) 0.0 else average()

    private fun model(): ModelSpec = translator.localModel(UseCase.SCREEN, Lang.JA) ?: error("還沒有下載本機翻譯模型")

    /** 在 NPU 上翻一次整頁；其實沒在 NPU 上跑時丟例外。 */
    private suspend fun onNpu(): LlmPerf = translator.benchmark(settings.current.llmThreads, 1, LlmDevice.AUTO).also {
        check(it.device == LlmDevice.NPU) { "NPU 不能用（詳細原因在「設定 → 翻譯引擎」）" }
    }

    // ── 溫度比較 ─────────────────────────────────────────────────

    /** 現在接著電源。 */
    fun plugged(): Boolean = phone().plugged

    /** 發熱指數系統不給問太勤，最多每 10 秒問一次。 */
    private var headroomAt = Long.MIN_VALUE / 2
    private var headroomLast: Float? = null

    @Synchronized
    private fun headroom(): Float? {
        val t = System.nanoTime() / 1_000_000
        if (t - headroomAt >= 10_000) {
            headroomAt = t
            headroomLast = runCatching { app.getSystemService(PowerManager::class.java).getThermalHeadroom(0) }.getOrNull()?.takeIf { it > 0 } ?: headroomLast
        }
        return headroomLast
    }

    private fun readNumber(f: File): Long? = runCatching { f.readText().trim().toLong() }.getOrNull()

    /** 讀得到的晶片溫度檔（大部分手機不給 App 讀，就是空的）。 */
    private val chipZones by lazy {
        val want = Regex("cpu|nsp|gpu|soc", RegexOption.IGNORE_CASE)
        runCatching { File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }.orEmpty().toList() }.getOrDefault(emptyList())
            .filter { z -> runCatching { File(z, "type").readText() }.getOrNull()?.let(want::containsMatchIn) == true }
            .map { File(it, "temp") }.filter { readNumber(it) != null }
    }

    /** 最快和最慢的那一群核心的時脈檔。 */
    private val clocks: Pair<File, File>? by lazy {
        val cpus = (0 until Runtime.getRuntime().availableProcessors()).map { File("/sys/devices/system/cpu/cpu$it/cpufreq") }
        val max = cpus.mapNotNull { d -> readNumber(File(d, "cpuinfo_max_freq"))?.let { d to it } }
        val fast = max.maxByOrNull { it.second } ?: return@lazy null
        File(fast.first, "scaling_cur_freq") to File(max.minBy { it.second }.first, "scaling_cur_freq")
    }

    private fun phone(): PhoneSample {
        val i = runCatching { app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()
        val bm = app.getSystemService(BatteryManager::class.java)
        val now = runCatching { bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }.getOrDefault(0)
        return PhoneSample(
            batteryC = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)?.takeIf { it > 0 }?.let { it / 10f },
            watts = HeatTrial.watts(now, i?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1),
            plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0 || runCatching { bm.isCharging }.getOrDefault(false),
            status = runCatching { app.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(0),
        )
    }

    /** [phone] 再加上晶片溫度、時脈、發熱指數（記錄用）。 */
    private fun phoneInDetail(): PhoneSample = phone().copy(
        headroom = headroom(),
        // 有的是千分之一度，有的是度
        chipC = chipZones.mapNotNull(::readNumber).map { if (it > 1000) it / 1000f else it.toFloat() }.filter { it in 1f..130f }.maxOrNull(),
        fastGhz = clocks?.first?.let(::readNumber)?.let { it / 1e6f },
        slowGhz = clocks?.second?.let(::readNumber)?.let { it / 1e6f },
    )

    private val heatTraceFile = File(app.filesDir, "experiments/heat-trace.csv")

    /** 「溫度比較」要回報的結果，舊的在前面。 */
    fun heatToReport(): List<HeatRun> = heatHistory.toReport()

    fun heatReported(runs: List<HeatRun>) = heatHistory.markReported(runs)

    /** 分享成檔案的內容：結果的文字，加上最近一次從頭到尾每 2 秒一筆的紀錄。 */
    fun heatExport(): String = listOfNotNull(
        _state.value.results[Experiment.HEAT],
        runCatching { heatTraceFile.readText() }.getOrNull(),
    ).joinToString(SEPARATOR)

    /** 這一輪的基準溫度；自動的話，第一次載好模型時決定。 */
    private class Base(var c: Int?)

    private suspend fun heat(out: Report, plan: HeatPlan) {
        val all = heatModels()
        val specs = all.filter { it.id in plan.models }.ifEmpty { all.take(1) }
        val ways = plan.ways.distinct().sorted()
        check(specs.isNotEmpty()) { "還沒有下載本機翻譯模型" }
        check(ways.isNotEmpty()) { "沒有選要測哪些跑法" }
        out.line("散熱條件：${plan.env.label}")
        val base = Base(plan.baseC.takeIf { it != HeatTrial.AUTO })
        val trace = HeatTrace(heatTraceFile) { System.nanoTime() / 1_000_000 }
        coroutineScope {
            val meter = launch(Dispatchers.IO) {
                while (true) {
                    trace.add(phoneInDetail())
                    delay(HeatTrace.SAMPLE_MS)
                }
            }
            try {
                for ((i, spec) in specs.withIndex()) {
                    val usable = waysFor(spec, ways)
                    if (usable.isEmpty()) {
                        out.line("═ ${spec.name} ═")
                        out.line("編譯版只能在 NPU 上跑，選的跑法都不適用，跳過")
                        continue
                    }
                    if (!heat(out, spec, usable, base, plan.env, trace, if (specs.size > 1) "模型 ${i + 1}／${specs.size}・" else "")) break
                }
                val runs = specs.flatMap { heatHistory.of(it.id, plan.env) }.filter { it.way in ways }
                HeatReport.acrossModels(runs).takeIf { it.isNotEmpty() }?.let { lines ->
                    out.line("═ 同一種跑法，各模型比較 ═")
                    lines.forEach(out::line)
                }
            } finally {
                meter.cancel()
            }
        }
    }

    /** [spec] 能測的跑法：編譯版只能放 NPU。 */
    private fun waysFor(spec: ModelSpec, ways: List<HeatWay>) = if (spec.isQairt) ways.filter { !it.cpu } else ways

    /** @return false：手機到不了基準溫度，後面的模型也不用測了 */
    private suspend fun heat(out: Report, spec: ModelSpec, ways: List<HeatWay>, base: Base, env: HeatEnv, trace: HeatTrace, prefix: String): Boolean {
        var reachable = true
        val threads = settings.current.llmThreads
        val few = (threads / 2).coerceAtLeast(2)
        val big = NpuPlan.isBig(models.primaryFile(spec).length())
        val trial = HeatTrial(::phone, { System.nanoTime() / 1_000_000 })
        out.line("═ ${spec.name} ═")
        base.c?.let { out.line("基準溫度 $it°C：每一種都從這個溫度開始量") }
        out.line("一組 $BENCH_LINES 句、帶前文；CPU 用 $threads 條執行緒，「少用幾顆核心」用 $few 條")
        heatHistory.of(spec.id, env).filter { it.way !in ways }.takeIf { it.isNotEmpty() }?.let { old ->
            out.line("（同樣的散熱條件之前測過：${old.joinToString("、") { "${it.way.label} ${it.at}" }}，最後一起比較）")
        }
        try {
            for ((i, way) in ways.withIndex()) {
                trace.begin(spec.id, way)
                val name = "$prefix${way.label}（${i + 1}／${ways.size}）"
                out.line("── ${way.label} ──")
                try {
                    if (way.npu) npuTrouble(spec.isQairt)?.let { error(it) }
                    if (way == HeatWay.BOTH) check(!big) { "這個模型太大，CPU 和 NPU 各放一份記憶體不夠" }
                    val run = heatRun(out, trial, spec, way, name, if (way == HeatWay.CPU_FEW) few else threads, base, env, trace)
                    heatHistory.put(run)
                    HeatReport.lines(run).forEach(out::line)
                    out.line("　準備：${trace.preparation()}")
                    HeatReport.curve(run.points).forEach(out::line)
                } catch (c: CancellationException) {
                    // 沒測完的也留下已經量到的
                    trace.preparation().takeIf { it.isNotEmpty() }?.let { out.line("　沒測完。準備：$it") }
                    HeatReport.curve(trace.points()).forEach(out::line)
                    throw c
                } catch (t: HeatTrial.CannotReach) {
                    out.line("停止：${t.message}")
                    out.line("　準備：${trace.preparation()}")
                    reachable = false
                    break
                } catch (t: Throwable) {
                    out.line("失敗：${t.message ?: t.javaClass.simpleName}")
                    if (spec.isQairt) logQairtFailure(out)
                }
            }
        } finally {
            setPowerMode(null)
            // 卸掉這次載入的，之後正常使用時會用預設的模式重新載入
            withContext(NonCancellable) { llm.unload() }
        }
        val runs = heatHistory.of(spec.id, env)
        HeatReport.compare(runs).takeIf { it.isNotEmpty() }?.let { lines ->
            out.line("── 比較 ──")
            lines.forEach(out::line)
            if (runs.any { it.way !in ways }) {
                out.line("── 之前測的 ──")
                runs.filter { it.way !in ways }.flatMap { HeatReport.lines(it) + HeatReport.curve(it.points) }.forEach(out::line)
            }
        }
        return reachable
    }

    private suspend fun heatRun(out: Report, trial: HeatTrial, spec: ModelSpec, way: HeatWay, name: String, threads: Int, base: Base, env: HeatEnv, trace: HeatTrace): HeatRun {
        val device = if (way.npu) LlmDevice.NPU else LlmDevice.CPU
        /** 翻一組（一起翻的是翻到 [stop]），回傳幾句。 */
        suspend fun round(n: Int, stop: () -> Boolean): Int {
            currentJob()?.ensureActive()
            if (way == HeatWay.BOTH) {
                val job = currentJob()
                val t = translator.benchmarkTogetherVideo(spec, threads) { stop() || job?.isActive == false }
                return (t.onCpu + t.onNpu) * BENCH_LINES
            }
            val p = translator.benchmark(threads, 1, device, spec = spec, videoRounds = 1, videoFrom = n)
            check(p.device == device) { "沒有在 ${device.label} 上跑" }
            return BENCH_LINES
        }

        var idleWatts: Double?
        // 載好模型之後要降溫卻一直降不下去時，下一次涼這麼多再載
        var extra = 0f
        while (true) {
            // 全部卸載，NPU 的工作區才會收掉，下次載入才會用新的模式
            trace.phase(HeatTrace.Phase.COOL)
            llm.unload()
            val before = base.c?.let { it - extra }
            idleWatts = trial.ready(before) { s, w ->
                val now = "現在 ${s.batteryC ?: "？"}°C"
                step(
                    "$name：" + when (w) {
                        HeatTrial.Waiting.PLUGGED -> "請拔掉充電線，拔掉後會自動開始"
                        HeatTrial.Waiting.COOLING -> "等手機降到 ${before?.let { "%.1f".format(it) }}°C，$now"
                        HeatTrial.Waiting.IDLE -> "量沒在翻譯時的耗電，$now"
                    },
                )
            }
            trace.phase(HeatTrace.Phase.LOAD)
            setPowerMode(way.powerMode)
            step("$name：載入模型")
            // 載入和第一組不算
            var asked = 0
            round(0) { asked++ >= 2 }
            // 確認真的換了：看 NPU 那邊自己的紀錄
            if (spec.isQairt) {
                // 編譯版的紀錄寫法不同；上面看到的可能是之前 GGUF 留下的，不能拿來核對
                out.line("　要求的供電模式：${way.powerMode}（有沒有生效請比較速度和耗電）")
            } else if (way.npu) powerModeSeen().let {
                check(it == null || it == way.powerMode) { "NPU 紀錄的供電模式是 $it，不是要測的 ${way.powerMode}，不算" }
                out.line(if (it != null) "　NPU 紀錄的供電模式：$it" else "　要求的供電模式：${way.powerMode}（手機的紀錄裡看不到有沒有生效，請比較速度和耗電）")
            }
            trace.phase(HeatTrace.Phase.BASE)
            val loaded = phone().batteryC ?: throw HeatTrial.CannotReach("讀不到電池溫度，沒辦法從同一個溫度開始")
            val target = base.c ?: HeatTrial.autoBase(loaded).also {
                base.c = it
                out.line("　基準溫度自動定為 $it°C（載好模型時 ${"%.1f".format(loaded)}°C），這一輪都從這裡開始量")
            }
            if (loaded > target) {
                val lowest = trial.coolTo(target - HeatTrial.UNDER_C, HeatTrial.LOADED_STUCK_MS) {
                    step("$name：模型載好了，等手機降到 ${"%.1f".format(target - HeatTrial.UNDER_C)}°C，現在 ${it.batteryC}°C")
                }
                if (lowest != null) {
                    if (extra > 0) throw HeatTrial.CannotReach("模型載著時手機停在 ${"%.1f".format(lowest)}°C 降不下去。基準溫度改選「自動」，或 ${lowest.toInt() + 1}°C 以上")
                    extra = (loaded - target).coerceAtLeast(1f)
                    out.line("　模型載著時降不下去，先卸載、涼一點再載")
                    continue
                }
            }
            step("$name：翻到 $target°C 就開始計算")
            var load: BusyLoad? = null
            trial.warmTo(
                target.toFloat(),
                boost = { on ->
                    if (on && load == null) load = BusyLoad(BOOST_THREADS)
                    if (!on) {
                        load?.close()
                        load = null
                    }
                },
            ) { n, stop ->
                step("$name：${if (load != null) "手機比基準冷，CPU 一起跑，加快升溫" else "翻到 $target°C 就開始計算"}，現在 ${phone().batteryC ?: "？"}°C")
                round(n + 1, stop)
            }
            break
        }
        trace.phase(HeatTrace.Phase.RUN)
        step("$name：開始翻，共 ${HeatTrial.RUN_MS / 60_000} 分鐘")
        val m = trial.measure(
            HeatTrial.RUN_MS,
            onRound = { s, rounds ->
                val total = rounds.sumOf { it.sentences }
                trace.translated(total)
                step("$name：${rounds.last().endMs / 1000} 秒，翻了 $total 句，${s.batteryC ?: "？"}°C")
            },
        ) { n, stop -> round(n + 1, stop) }
        trace.phase(HeatTrace.Phase.AFTER)
        llm.unload()
        step("$name：翻完了，再看一下餘熱")
        val at = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
        val settled = trial.settle()
        return HeatTrial.summarize(spec.id, way, at, checkNotNull(base.c), m, settled, idleWatts).copy(env = env, name = spec.shortName, points = trace.points(), reported = false)
    }

    // ── 編譯版模型測試 ───────────────────────────────────────────

    /** 手機上看不到原因時唯一的線索：把 NPU 相關的系統紀錄附在結果裡。 */
    private fun logQairtFailure(out: Report) {
        out.line("── NPU 相關紀錄 ──")
        out.line(qairtLog())
    }

    private suspend fun qairtCompare(out: Report) {
        val bundles = qairt.installed
        check(bundles.isNotEmpty()) { "還沒有匯入編譯版模型" }
        // 對照組：同一個模型的 GGUF。沒下載就只測編譯版
        val gguf = models.spec(QAIRT_BASE)?.takeIf { s -> models.isInstalled(s) && bundles.any { it.promptStyle == s.promptStyle } }
        if (gguf == null) out.line("沒有下載 GalTransl v4 4B（GGUF），這次只測編譯版，沒有東西可以對照")
        if (gguf != null) {
            out.line("對照的 GGUF：${models.primaryFile(gguf).name}")
            out.line("壓縮程度和編譯版不同的話（例如 5-bit 和 4-bit），譯文不一樣有一部分是壓縮造成的，不全是編譯的影響")
        }
        // GGUF 要在編譯版前面，原因見 heatModels
        val plan = listOfNotNull(gguf?.let { Triple("GGUF・CPU", it, LlmDevice.CPU) }, gguf?.let { Triple("GGUF・NPU", it, LlmDevice.NPU) }) +
            bundles.map { Triple(if (bundles.size > 1) it.shortName else QairtStore.NAME, it, LlmDevice.NPU) }
        val sides = ArrayList<QairtCompare.Side>()
        try {
            setPowerMode(HeatWay.NPU_BURST.powerMode)
            for ((i, p) in plan.withIndex()) {
                val (label, spec, device) = p
                val name = "$label（${i + 1}／${plan.size}）"
                out.line("── $label：${spec.name} ──")
                try {
                    if (device == LlmDevice.NPU) npuTrouble(spec.isQairt)?.let { error(it) }
                    step("$name：載入模型")
                    llm.unload()
                    val t0 = System.nanoTime()
                    llm.ensureLoaded(LlmModel(models.primaryFile(spec), spec.name, device))
                    val loadMs = (System.nanoTime() - t0) / 1_000_000
                    // 第一句比較慢，不算
                    translator.translateForCompare(spec, device, QairtCompare.LINES.take(1))
                    currentJob()?.ensureActive()
                    step("$name：翻 ${QairtCompare.LINES.size} 句")
                    val perf = translator.translateForCompare(spec, device, QairtCompare.LINES)
                    currentJob()?.ensureActive()
                    check(perf.device == device) { "沒有在 ${device.label} 上跑" }
                    val side = QairtCompare.Side(label, perf.texts, loadMs, perf.wallMs, perf.promptTokens, perf.genTokens, perf.texts.count { it.isBlank() })
                    sides += side
                    out.line(QairtCompare.summary(side))
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    out.line("失敗：${t.message ?: t.javaClass.simpleName}")
                    if (spec.isQairt) logQairtFailure(out)
                }
            }
        } finally {
            setPowerMode(null)
            withContext(NonCancellable) { llm.unload() }
        }
        if (sides.isEmpty()) return
        out.line("── 譯文 ──")
        // 編譯版和同樣在 NPU 上的 GGUF 比；NPU 那次失敗就和 CPU 的比
        val base = sides.firstOrNull { it.label == "GGUF・NPU" } ?: sides.first()
        QairtCompare.lines(QairtCompare.LINES, base, sides).forEach(out::line)
    }

    // ── 語音辨識速度 ─────────────────────────────────────────────

    /** 內建的測試錄音（Mozilla Common Voice 日文，CC0）：短、中、長各一段。 */
    private fun testSpeech(): List<FloatArray> = listOf("short", "middle", "long").map { n ->
        val bytes = app.assets.open("asr_test_$n.wav").use { it.readBytes() }
        val pcm = java.nio.ByteBuffer.wrap(bytes, WAV_HEADER, bytes.size - WAV_HEADER).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }
    }

    private suspend fun asrSpeed(out: Report) {
        val clips = testSpeech()
        val seconds = clips.map { it.size.toDouble() / AudioFormat.SAMPLE_RATE }
        val specs = models.models.value.filter { m ->
            m.kind == ModelKind.ASR && !m.retired && !m.bundled && Lang.JA in m.languages && models.isInstalled(m)
        }
        check(specs.isNotEmpty()) { "還沒有下載會日文的語音模型" }
        out.line("${settings.current.asrThreads} 條執行緒；錄音 ${seconds.joinToString("、") { "%.1f".format(it) }} 秒，各跑 3 次取中位數")
        val rank = ArrayList<Pair<String, Double>>()
        for (spec in specs) {
            out.line("── ${spec.shortName} ──")
            try {
                step("${spec.shortName}：載入")
                val load = asr.load(spec)
                out.line(if (load < 50) "載入：本來就載好了" else "載入 ${"%.1f".format(load / 1000.0)} 秒")
                asr.transcribeWith(spec, clips.first(), Lang.JA) // 暖機
                suspend fun measure(clip: FloatArray): Pair<Long, String> {
                    var text = ""
                    val ms = List(3) { asr.transcribeWith(spec, clip, Lang.JA).also { r -> text = r.text }.decodeMs }.sorted()[1]
                    return ms to text
                }
                step("${spec.shortName}：手機沒有別的事")
                val idle = clips.map { measure(it) }
                out.line("手機閒著：${idle.joinToString("、") { "%.2f".format(it.first / 1000.0) }} 秒")
                step("${spec.shortName}：手機同時在忙")
                val busy = BusyLoad().use { clips.map { measure(it) } }
                out.line("同時在忙：${busy.joinToString("、") { "%.2f".format(it.first / 1000.0) }} 秒")
                rank += spec.shortName to busy.sumOf { it.first } / 1000.0 / seconds.sum()
                out.line("辨識：${idle.joinToString("／") { it.second }}")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                out.line("失敗：${t.message ?: t.javaClass.simpleName}")
            }
            out.line("現在 ${heat()}")
        }
        if (rank.isNotEmpty()) {
            out.line("── 手機在忙時，一秒聲音要算幾秒（即時字幕要 $LIVE_OK 以下才順）──")
            for ((name, x) in rank.sortedBy { it.second }) out.line("$name：${"%.2f".format(x)}${if (x <= LIVE_OK) "" else "（偏慢）"}")
        }
    }

    // ── 手機同時在忙 ─────────────────────────────────────────────

    private suspend fun busy(out: Report) {
        val s = settings.current
        out.line("模型 ${model().name}，8 句；CPU 用 ${s.llmThreads} 條執行緒、同時 ${s.llmParallel} 句")

        class Way(val label: String, val busyWait: Boolean?, val run: suspend () -> LlmPerf)

        val ways = listOf(
            Way("CPU", null) { translator.benchmark(s.llmThreads, s.llmParallel, LlmDevice.CPU) },
            Way("NPU（睡著等，預設）", false) { onNpu() },
            Way("NPU（空轉等）", true) { onNpu() },
        )
        // 先各跑一次：載入模型、暖機，不算在結果裡
        val usable = ways.filter { w ->
            step("暖機：${w.label}")
            setBusyWait(w.busyWait)
            try {
                w.run()
                true
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                out.line("${w.label}：不能測（${t.message}）")
                false
            }
        }
        /** 只有假負載時它跑多快：拿來算翻譯把別的事拖慢多少。先跑一下，讓它編譯好、CPU 加速到穩定再量。 */
        suspend fun alone(load: BusyLoad): Double {
            step("量假負載本身的速度")
            delay(1_500)
            return load.during { delay(2_000) }.second
        }

        for (loaded in listOf(false, true)) {
            out.line(if (loaded) "── 手機同時在忙（${BusyLoad.THREADS} 條執行緒）──" else "── 手機沒有別的事 ──")
            val wall = usable.associateWith { ArrayList<Long>() }
            val first = usable.associateWith { ArrayList<Long>() }
            val cores = usable.associateWith { ArrayList<Double>() }
            val kept = usable.associateWith { ArrayList<Double>() }
            repeat(2) { round ->
                for (w in if (round == 0) usable else usable.asReversed()) {
                    val load = if (loaded) BusyLoad() else null
                    try {
                        // 手機越跑越熱：每一次都和緊接在前面量的比
                        val base = load?.let { alone(it) }
                        step("${if (loaded) "在忙" else "沒在忙"}：${w.label}，第 ${round + 1}／2 次")
                        setBusyWait(w.busyWait)
                        val c0 = Process.getElapsedCpuTime()
                        val t0 = System.nanoTime()
                        val p = if (load == null) w.run() else load.during { w.run() }.let { (p, rate) ->
                            kept.getValue(w) += rate / base!!
                            p
                        }
                        wall.getValue(w) += p.wallMs
                        first.getValue(w) += p.firstDoneMs
                        cores.getValue(w) += (Process.getElapsedCpuTime() - c0) / ((System.nanoTime() - t0) / 1e6)
                    } finally {
                        load?.close()
                    }
                    currentJob()?.ensureActive()
                }
            }
            for (w in usable) {
                out.line(
                    "${w.label}：整頁 ${sec(wall.getValue(w).avg())}，第一句 ${sec(first.getValue(w).avg())}" +
                        if (loaded) "，別的事剩下 ${"%.0f".format(kept.getValue(w).mean() * 100)}% 的速度"
                        else "，平均佔 ${"%.1f".format(cores.getValue(w).mean())} 顆核心",
                )
            }
        }
    }

    // ── 效能提示 ────────────────────────────────────────────────

    private suspend fun perfHint(out: Report) {
        val s = settings.current
        out.line("模型 ${model().name}，CPU ${s.llmThreads} 條執行緒、同時 ${s.llmParallel} 句，每一組翻 8 句兩次")
        step("暖機")
        translator.benchmark(s.llmThreads, s.llmParallel, LlmDevice.CPU, perfHint = true)
        out.line("效能提示：${llm.perfHintInfo.ifEmpty { "查不到狀態" }}")
        val on = ArrayList<Double>()
        val off = ArrayList<Double>()
        val order = List(CYCLES) { listOf(false, true, true, false) }.flatten()
        for ((i, hint) in order.withIndex()) {
            step("第 ${i + 1}／${order.size} 組：${if (hint) "開" else "關"}")
            val v = List(2) { translator.benchmark(s.llmThreads, s.llmParallel, LlmDevice.CPU, perfHint = hint).genPerSec }.mean()
            (if (hint) on else off) += v
            if (i % 4 == 3) {
                out.line("第 ${i / 4 + 1} 輪：關 ${"%.1f".format(off.takeLast(2).mean())}、開 ${"%.1f".format(on.takeLast(2).mean())} tok/s（${heat()}）")
            }
        }
        val gain = (on.mean() / off.mean() - 1) * 100
        out.line("平均：關 ${"%.1f".format(off.mean())}、開 ${"%.1f".format(on.mean())} tok/s，開著${if (gain >= 0) "快" else "慢"} ${"%.0f".format(kotlin.math.abs(gain))}%")
        // 手機越跑越熱，速度會慢慢變：同一輪裡互相比才公平
        val each = off.chunked(2).zip(on.chunked(2)) { a, b -> (b.mean() / a.mean() - 1) * 100 }
        out.line("每一輪開比關快：${each.joinToString("、") { "%.0f".format(it) + "%" }}${if (each.all { it > 3 }) "（每一輪都比較快）" else "（不是每一輪都比較快，差別可能只是誤差）"}")
    }

    // ── CPU＋NPU 一起 ────────────────────────────────────────────

    private suspend fun together(out: Report) {
        val s = settings.current
        val spec = model()
        out.line("模型 ${spec.name}，8 句")
        step("暖機")
        translator.benchmark(s.llmThreads, s.llmParallel, LlmDevice.CPU)
        onNpu()
        // CPU 少用幾條執行緒，留給 NPU 那邊餵資料：兩種都試
        val threads = listOf(s.llmThreads, (s.llmThreads - 2).coerceAtLeast(2)).distinct()
        val cpu = ArrayList<LlmPerf>()
        val npu = ArrayList<LlmPerf>()
        val both = threads.associateWith { ArrayList<tw.jptranslator.engine.llm.TogetherPerf>() }
        repeat(ROUNDS) { r ->
            step("第 ${r + 1}／$ROUNDS 輪：各自翻")
            cpu += translator.benchmark(s.llmThreads, s.llmParallel, LlmDevice.CPU)
            npu += onNpu()
            for (t in threads) {
                step("第 ${r + 1}／$ROUNDS 輪：一起翻（CPU $t 條執行緒）")
                both.getValue(t) += translator.benchmarkTogether(spec, t, s.llmParallel)
            }
        }
        out.line("只用 CPU：整頁 ${sec(cpu.map { it.wallMs }.avg())}，第一句 ${sec(cpu.map { it.firstDoneMs }.avg())}")
        out.line("只用 NPU：整頁 ${sec(npu.map { it.wallMs }.avg())}，第一句 ${sec(npu.map { it.firstDoneMs }.avg())}")
        for ((t, l) in both) {
            out.line(
                "一起（CPU $t 條執行緒）：整頁 ${sec(l.map { it.wallMs }.avg())}，第一句 ${sec(l.map { it.firstDoneMs }.avg())}" +
                    "，CPU 翻 ${l.last().onCpu} 句、NPU 翻 ${l.last().onNpu} 句",
            )
        }
    }

    // ── 大模型放 NPU ────────────────────────────────────────────

    private fun memory(): String = runCatching {
        val m = ActivityManager.MemoryInfo().also { app.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        "可用記憶體 ${"%.1f".format(m.availMem / 1e9)}／${"%.1f".format(m.totalMem / 1e9)} GB"
    }.getOrDefault("記憶體讀不到")

    private suspend fun bigNpu(out: Report) {
        val big = models.models.value.filter { m ->
            m.kind == ModelKind.LLM && !m.retired && models.isInstalled(m) && NpuPlan.isBig(models.primaryFile(m).length())
        }
        check(big.isNotEmpty()) { "還沒有下載 7B 以上的翻譯模型。想試 Sakura 14B 的話，請下載「Sakura 14B v2.0 beta1 NPU 版」" }
        // 小的先試：大的把 App 擠掉時，前面的結果已經有了
        for (spec in big.sortedBy { it.totalBytes }) {
            val file = models.primaryFile(spec)
            out.line("── ${spec.shortName}（${"%.1f".format(file.length() / 1e9)} GB）──")
            val format = ModelFacts.npuUnsupported(spec)
            if (format != null) {
                out.line("跳過：壓縮格式 $format NPU 不支援")
                continue
            }
            try {
                // 先把記憶體裡的模型都卸掉，量到的才是它自己要多少
                llm.unload()
                out.line("載入前：${memory()}，${heat()}")
                step("${spec.shortName}：載入（可能要一兩分鐘）")
                val first = translator.benchmark(settings.current.llmThreads, 1, LlmDevice.NPU, spec = spec)
                val ready = llm.status.value as? LlmStatus.Ready
                out.line("載入 ${sec(ready?.loadMs ?: 0)}：${ready?.info.orEmpty()}")
                out.line("載入後：${memory()}")
                step("${spec.shortName}：翻 8 句")
                val second = translator.benchmark(settings.current.llmThreads, 1, LlmDevice.NPU, spec = spec)
                for ((n, p) in listOf("第一次" to first, "第二次" to second)) {
                    out.line("$n：8 句 ${sec(p.wallMs)}，第一句 ${sec(p.firstDoneMs)}，共 ${p.genTokens} 個 token，每秒 ${"%.1f".format(p.genPerSec)} 個")
                }
                // 兩次翻的句子一樣，時間差很多就是其中一次多寫了：把譯文列出來才看得到是哪一句
                for ((i, t) in second.texts.withIndex()) {
                    val before = first.texts.getOrNull(i)
                    out.line("${i + 1}. $t" + if (before != null && before != t) "（第一次：$before）" else "")
                }
                val each = (first.wallMs + second.wallMs) / 2 / BENCH_LINES
                out.line("一句約 ${sec(each)}：1000 句的影片光翻譯約 ${each * 1000 / 60_000} 分鐘（不含降溫休息）")
                // 影片一次翻好幾句又帶前文，讀入的多得多：短句沒事的，這裡才會出事（beta8 就是這樣當掉的）
                step("${spec.shortName}：像影片那樣一次翻 $BENCH_LINES 句")
                out.line("像影片那樣一次翻 $BENCH_LINES 句，連續 $VIDEO_ROUNDS 組…（如果紀錄停在這裡，就是 App 在這一步被關掉）")
                val video = translator.benchmark(settings.current.llmThreads, 1, LlmDevice.NPU, spec = spec, videoRounds = VIDEO_ROUNDS)
                out.line("完成：${sec(video.wallMs)}，平均一句 ${sec(video.wallMs / VIDEO_ROUNDS / BENCH_LINES)}，讀入 ${video.promptTokens} 個 token、寫出 ${video.genTokens} 個")
                out.line("最後一組的譯文：\n${video.texts.lastOrNull().orEmpty()}")
                out.line("之後：${memory()}")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                out.line("失敗：${npuError() ?: t.message ?: t.javaClass.simpleName}")
                out.line("現在 ${memory()}")
                out.line("── NPU 相關記錄 ──\n${npuLog().takeLast(4_000)}")
            }
            out.line("現在 ${heat()}")
        }
        // 大模型不留在記憶體裡
        llm.unload()
    }

    // ── 文字辨識 NPU ─────────────────────────────────────────────

    /** 一張和手機螢幕一樣大（1080×2400）的測試畫面：把自我測試的畫面由上到下排在一起。 */
    private fun page(): Pixels {
        val b = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val c = Canvas(b).apply { drawColor(Color.WHITE) }
        var y = 0
        for (id in listOf("app", "signs")) {
            val scene = SelfTestScenes.render(id).bitmap
            c.drawBitmap(scene, 0f, y.toFloat(), null)
            y += scene.height
            scene.recycle()
        }
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return Pixels(b.width, b.height, px).also { b.recycle() }
    }

    private suspend fun ocrNpu(out: Report) = withContext(Dispatchers.IO) {
        val npu = accelOcr ?: error("這個版本沒有 NPU 執行環境")
        val spec = chooser.choose(UseCase.SCREEN, ModelSlot.OCR).spec?.takeIf { !it.bundled } ?: error("要先下載 PP-OCRv6 文字辨識模型")
        OrtNative.load()
        val f = ocr.files(spec)
        val image = page()
        val opened = ArrayList<OcrModel>()
        fun <T : OcrModel> keep(m: T): T = m.also { opened += it }
        fun measure(o: PaddleOcr): Pair<List<OcrLine>, PaddleOcr.Timing> {
            o.recognize(image)
            var lines = emptyList<OcrLine>()
            val t = List(RUNS) {
                lines = o.recognize(image)
                o.lastTiming!!
            }
            return lines to t.sortedBy { it.detMs + it.recMs }[RUNS / 2]
        }
        fun show(name: String, t: PaddleOcr.Timing) =
            out.line("$name：${t.detMs + t.recMs} ms（找字 ${t.detMs}＋讀字 ${t.recMs}，${t.boxes} 塊）")

        try {
            step("CPU")
            val cpuRec = keep(OrtModel(f.rec.path, OcrEngine.THREADS))
            val (cpuLines, cpuTime) = measure(PaddleOcr(keep(OrtModel(f.det.path, OcrEngine.THREADS)), cpuRec, f.keys, f.params))
            out.line("${spec.shortName}，1080×2400 的畫面")
            show("CPU（${OcrEngine.THREADS} 條執行緒）", cpuTime)
            out.line("開始前已載入的翻譯模型：${llm.placements.value.entries.joinToString { (k, v) -> "$k（${v.joinToString("＋") { it.label }}）" }.ifEmpty { "沒有" }}")

            out.line("App 裡文字辨識的 NPU：${ocr.npu?.status?.value?.text}")

            ocr.npu?.history?.takeIf { it.isNotEmpty() }?.let { out.line("App 裡的紀錄：\n　" + it.joinToString("\n　")) }

            // 和 App 平常一樣：編譯、存檔、一直開著
            val tmp = File(app.cacheDir, "ocr-npu-test").apply { deleteRecursively() }
            val npuModels = ArrayList<OcrModel>()

            /** 編譯、關閉時不要和 App 裡正在用 NPU 的撞在一起。 */
            fun <T> gated(what: String, block: () -> T): T {
                val mine = gate.enter("實驗：$what", 20_000)
                try {
                    return block()
                } finally {
                    if (mine) gate.leave()
                }
            }
            fun saved(what: String) = File(tmp, "$what/m.onnx")
            /** 空白的影像算一次，回傳毫秒。 */
            fun once(what: String, m: OcrModel, shape: IntArray): Long {
                val x = FloatArray(shape.fold(1, Int::times))
                val t0 = System.nanoTime()
                if (what.startsWith("rec")) m.runArgmax(x, shape) else m.run(x, shape)
                return (System.nanoTime() - t0) / 1_000_000
            }
            fun open(what: String, file: File, shape: IntArray): OcrModel {
                step("編譯 $what")
                saved(what).parentFile?.mkdirs()
                return NativeGuard.step("exp", "實驗：文字模型（$what）放到 NPU") {
                    val t0 = System.nanoTime()
                    val m = gated("編譯 $what") { npu.open(file, shape, strict = true, saveTo = saved(what), bestOnly = what.startsWith("rec")) }
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    opened += m
                    npuModels += m
                    val mb = saved(what).parentFile?.listFiles().orEmpty().sumOf { it.length() } / 1e6
                    out.line("$what：編譯 ${sec(ms)}，存檔 ${"%.0f".format(mb)} MB")
                    once(what, m, shape)
                    out.line("$what：算一次 ${once(what, m, shape)} ms")
                    m
                }
            }

            val (w, h) = PaddleOcr.detSize(image.width, image.height, f.params.detMaxSide, f.params.stripBudget)
            val mixed = try {
                val det = open("det-${w}x$h", f.det, intArrayOf(1, 3, h, w))
                val rec = FixedShapeRec(NpuOcr.REC_WIDTHS.associateWith { open("rec-$it", f.rec, intArrayOf(1, 3, 48, it)) }, cpuRec)
                PaddleOcr(det, rec, f.keys, f.params)
            } catch (t: Throwable) {
                out.line("NPU 不能用：${t.message?.take(300)}")
                out.line("── NPU 相關記錄 ──\n${npuLog().takeLast(4_000)}")
                return@withContext
            }
            val cpuOcr = PaddleOcr(opened[1], cpuRec, f.keys, f.params)

            step("NPU")
            val (npuLines, npuTime) = NativeGuard.step("exp", "實驗：文字模型在 NPU 上執行") { measure(mixed) }
            show("NPU", npuTime)
            val a = cpuLines.map { it.text }
            val b = npuLines.map { it.text }
            out.line("讀出來的字：CPU ${a.size} 行、NPU ${b.size} 行，一樣的 ${a.count { it in b }} 行")
            for (t in (a - b.toSet()).take(5)) out.line("　只有 CPU 讀到：$t")
            for (t in (b - a.toSet()).take(5)) out.line("　只有 NPU 讀到：$t")

            // 即時翻譯時兩個會同時跑：一邊翻、一邊一直辨識
            suspend fun together(o: PaddleOcr): Pair<Long, List<Long>> = coroutineScope {
                val times = ArrayList<Long>()
                val translating = async { List(2) { onNpu().wallMs }.avg() }
                delay(200)
                while (translating.isActive) {
                    val lines = NativeGuard.step("exp", "實驗：文字模型和翻譯同時執行") { o.recognize(image) }
                    check(lines.isNotEmpty()) { "同時執行時辨識不到字" }
                    if (translating.isActive) times += o.lastTiming!!.let { it.detMs + it.recMs }
                }
                translating.await() to times
            }
            step("只翻譯")
            onNpu()
            out.line("只翻譯（NPU）：8 句 ${sec(List(2) { onNpu().wallMs }.avg())}")
            for ((name, o) in listOf("CPU" to cpuOcr, "NPU" to mixed)) {
                step("NPU 翻譯，同時用 $name 辨識")
                try {
                    val (page, times) = together(o)
                    out.line("NPU 翻譯，同時用 $name 辨識：8 句 ${sec(page)}，辨識一次 ${times.avg()} ms（${times.size} 次，最慢 ${times.maxOrNull() ?: 0} ms）")
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    out.line("NPU 翻譯，同時用 $name 辨識：失敗（${t.message?.take(300)}）")
                    out.line("── NPU 相關記錄 ──\n${npuLog().takeLast(4_000)}")
                }
            }

            // 上次（beta2）關掉之後 NPU 中斷過：關完再翻一次，看翻譯有沒有受影響
            step("關掉後再翻譯")
            gated("關掉實驗的文字模型") { npuModels.forEach { m -> runCatching { m.close() }.also { opened -= m } } }
            out.line(
                try {
                    "關掉文字模型後再翻譯（NPU）：正常，8 句 ${sec(onNpu().wallMs)}"
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    "關掉文字模型後再翻譯（NPU）：不能用（${t.message?.take(300)}）。請把 App 完全關掉再打開"
                },
            )
            out.line("── 誰用過 NPU ──\n${gate.report()}")
        } finally {
            opened.asReversed().forEach { runCatching { it.close() } }
        }
    }

    private suspend fun currentJob(): Job? = kotlin.coroutines.coroutineContext[Job]

    companion object {
        private const val WAV_HEADER = 44

        /** 測速一次翻幾句（TranslationService 裡固定的那幾句）。 */
        /** 編譯版模型的對照組：同一個模型的 GGUF。 */
        const val QAIRT_BASE = "galtransl-v4-4b"
        private const val BENCH_LINES = 8
        private const val VIDEO_ROUNDS = 3

        /**
         * 即時字幕除了整句，說話途中每 0.9 秒還會把目前的聲音從頭辨識一次（最長 6 秒），
         * 一秒聲音超過 0.15 秒就會跟不上預覽。
         */
        private const val LIVE_OK = 0.15
        const val END = "（完成）"
        const val STOPPED = "（中途停止）"
        const val SEPARATOR = "\n\n──────────\n\n"
        private const val TITLE = "翻譯飯糰 "

        /** 改名之前存下來的結果，第一行是舊的名字（2.0 預覽版、1.x）。 */
        private val OLD_TITLES = listOf("離線蒟蒻 ", "旅日翻譯 ")

        /** 這份結果是哪一版測的（第一行「翻譯飯糰 2.0.0 實驗：…」）；看不出來是 null。 */
        fun versionOf(result: String): String? {
            val first = result.lineSequence().first()
            val title = (listOf(TITLE) + OLD_TITLES).firstOrNull { first.startsWith(it) } ?: return null
            return first.removePrefix(title).substringBefore(' ').ifEmpty { null }
        }

        fun currentOnly(results: Collection<String>, version: String): List<String> = results.filter { versionOf(it) == version }

        /** 「溫度比較」加快升溫時，CPU 用幾條執行緒。 */
        private const val BOOST_THREADS = 6
        const val CYCLES = 4
        const val ROUNDS = 3
        const val RUNS = 5
    }
}
