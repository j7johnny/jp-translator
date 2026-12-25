package tw.jptranslator.engine.experiment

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
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.LlmPerf
import tw.jptranslator.engine.llm.LocalLlm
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
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Experiment(val title: String, val blurb: String) {
    BUSY(
        "手機同時在忙時，CPU 和 NPU 誰好",
        "平常用的時候影片、遊戲、語音辨識也在用 CPU。這裡放 3 條一直在算的執行緒假裝在忙，再比較 CPU 和 NPU 翻整頁，" +
            "也看翻譯會不會拖慢別的事，以及 NPU 兩種等待方式的差別。約 1～2 分鐘。",
    ),
    PERF_HINT("效能提示有沒有用", "CPU 翻譯，效能提示開、關輪流跑（關開開關），比較速度和溫度。約 2 分鐘，手機會變熱。"),
    TOGETHER("CPU＋NPU 一起翻整頁", "同一個模型在 CPU 和 NPU 各載一份，誰有空誰就翻下一句。約 1 分鐘，多用約 1.3 GB 記憶體。"),
    OCR_NPU(
        "文字辨識和翻譯搶不搶 NPU",
        "文字辨識已經改用 NPU，但 NPU 正在翻譯時先讓給翻譯、改用 CPU 辨識。這裡量兩個同時用 NPU 會不會更快、會不會出錯，" +
            "最後試編譯好的存檔能不能載回來。約 2 分鐘。",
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
) {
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

    fun start(e: Experiment) {
        if (job?.isActive == true) return
        _state.update { it.copy(running = e, step = "準備中", results = it.results - e) }
        job = scope.launch(Dispatchers.Default) {
            val out = Report(e)
            try {
                out.line("旅日翻譯 ${BuildConfig.VERSION_NAME} 實驗：${e.title}")
                out.line("${SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())}，開始時 ${heat()}")
                when (e) {
                    Experiment.BUSY -> busy(out)
                    Experiment.PERF_HINT -> perfHint(out)
                    Experiment.TOGETHER -> together(out)
                    Experiment.OCR_NPU -> ocrNpu(out)
                }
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

    fun report(): String = Experiment.entries.mapNotNull { _state.value.results[it] }.joinToString("\n\n──────────\n\n")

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

    private fun model(): ModelSpec = translator.localModel(UseCase.SCREEN, Lang.JA) ?: error("還沒有下載本地翻譯模型")

    /** 在 NPU 上翻一次整頁；其實沒在 NPU 上跑時丟例外。 */
    private suspend fun onNpu(): LlmPerf = translator.benchmark(settings.current.llmThreads, 1, LlmDevice.AUTO).also {
        check(it.device == LlmDevice.NPU) { "NPU 不能用（詳細原因在設定的「本地翻譯的執行位置」）" }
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

            // 和 App 平常一樣：編譯、存檔、一直開著。關掉再載回來會不會出錯，放到最後才試（出錯時 NPU 上的東西會一起失效）
            val tmp = File(app.cacheDir, "ocr-npu-test").apply { deleteRecursively() }
            val npuModels = LinkedHashMap<String, Pair<OcrModel, IntArray>>()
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
                    val m = npu.open(file, shape, strict = true, saveTo = saved(what), bestOnly = what.startsWith("rec"))
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    opened += m
                    npuModels[what] = m to shape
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

            // 一個一個：關掉、從存檔載回來、算一次。哪一步出錯就寫哪一步
            out.line("── 關掉再從存檔載回來 ──")
            for ((what, v) in npuModels) {
                currentJob()?.ensureActive()
                step("載回 $what")
                val (m, shape) = v
                var doing = "關掉"
                try {
                    NativeGuard.step("exp", "實驗：文字模型（$what）從存檔載回來") {
                        opened -= m
                        m.close()
                        doing = "載回"
                        val t0 = System.nanoTime()
                        val again = keep(npu.openSaved(saved(what)))
                        val ms = (System.nanoTime() - t0) / 1_000_000
                        doing = "載回後執行"
                        out.line("$what：載回 $ms ms，算一次 ${once(what, again, shape)} ms")
                    }
                } catch (t: Throwable) {
                    out.line("$what：${doing}時失敗（${t.message?.take(300)}）")
                    out.line("── NPU 相關記錄 ──\n${npuLog().takeLast(4_000)}")
                    delay(2_000)
                    break
                }
            }
            step("翻譯還能不能用 NPU")
            out.line(
                try {
                    "之後再翻譯（NPU）：正常，8 句 ${sec(onNpu().wallMs)}"
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    "之後再翻譯（NPU）：不能用（${t.message?.take(300)}）"
                },
            )
        } finally {
            opened.asReversed().forEach { runCatching { it.close() } }
        }
    }

    private suspend fun currentJob(): Job? = kotlin.coroutines.coroutineContext[Job]

    private companion object {
        const val END = "（完成）"
        const val STOPPED = "（中途停止）"
        const val CYCLES = 4
        const val ROUNDS = 3
        const val RUNS = 5
    }
}
