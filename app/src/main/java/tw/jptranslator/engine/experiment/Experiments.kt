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
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

enum class Experiment(val title: String, val blurb: String) {
    BUSY(
        "手機同時在忙時，CPU 和 NPU 誰好",
        "平常用的時候影片、遊戲、語音辨識也在用 CPU。這裡放 3 條一直在算的執行緒假裝在忙，再比較 CPU 和 NPU 翻整頁，" +
            "也看翻譯會不會拖慢別的事，以及 NPU 兩種等待方式的差別。約 1～2 分鐘。",
    ),
    PERF_HINT("效能提示有沒有用", "CPU 翻譯，效能提示開、關輪流跑（關開開關），比較速度和溫度。約 2 分鐘，手機會變熱。"),
    TOGETHER("CPU＋NPU 一起翻整頁", "同一個模型在 CPU 和 NPU 各載一份，誰有空誰就翻下一句。約 1 分鐘，多用約 1.3 GB 記憶體。"),
    OCR_NPU("文字辨識改用 NPU", "把 PP-OCR 放到 NPU 上跑，比較速度、讀出來的字一不一樣，和會不會拖慢 NPU 翻譯。第一次要編譯，約 1～3 分鐘。"),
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

    /** 假裝手機在忙：[n] 條執行緒一直算，數得出來算了多少。 */
    private class Load(n: Int) {
        private val rounds = AtomicLong(0)

        @Volatile
        private var on = true
        private val since = System.nanoTime()

        init {
            repeat(n) {
                thread(name = "fake-load", isDaemon = true) {
                    var x = 1.0
                    while (on) {
                        repeat(20_000) { x = x * 1.0000001 + 0.0000001 }
                        if (x > 1e300) x = 1.0
                        rounds.incrementAndGet()
                    }
                }
            }
        }

        fun count() = rounds.get()
        fun rate(): Double = rounds.get() / ((System.nanoTime() - since) / 1e9)
        fun stop() {
            on = false
        }
    }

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
        // 只有假負載時它跑多快：拿來算翻譯把別的事拖慢多少
        step("量假負載本身的速度")
        val alone = Load(LOAD_THREADS).let { l ->
            Thread.sleep(3_000)
            l.rate().also { l.stop() }
        }

        for (loaded in listOf(false, true)) {
            out.line(if (loaded) "── 手機同時在忙（$LOAD_THREADS 條執行緒）──" else "── 手機沒有別的事 ──")
            val wall = usable.associateWith { ArrayList<Long>() }
            val first = usable.associateWith { ArrayList<Long>() }
            val cores = usable.associateWith { ArrayList<Double>() }
            val slowed = usable.associateWith { ArrayList<Double>() }
            repeat(2) { round ->
                for (w in if (round == 0) usable else usable.asReversed()) {
                    step("${if (loaded) "在忙" else "沒在忙"}：${w.label}，第 ${round + 1}／2 次")
                    setBusyWait(w.busyWait)
                    val load = if (loaded) Load(LOAD_THREADS) else null
                    try {
                        val c0 = Process.getElapsedCpuTime()
                        val t0 = System.nanoTime()
                        val n0 = load?.count() ?: 0
                        val p = w.run()
                        val ms = (System.nanoTime() - t0) / 1e6
                        wall.getValue(w) += p.wallMs
                        first.getValue(w) += p.firstDoneMs
                        if (load == null) {
                            cores.getValue(w) += (Process.getElapsedCpuTime() - c0) / ms
                        } else {
                            slowed.getValue(w) += 1 - (load.count() - n0) / (ms / 1000) / alone
                        }
                    } finally {
                        load?.stop()
                    }
                    currentJob()?.ensureActive()
                }
            }
            for (w in usable) {
                out.line(
                    "${w.label}：整頁 ${sec(wall.getValue(w).avg())}，第一句 ${sec(first.getValue(w).avg())}" +
                        if (loaded) "，別的事慢了 ${"%.0f".format((slowed.getValue(w).mean() * 100).coerceAtLeast(0.0))}%"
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
        // 同樣設定每一組之間本來就會差多少：差別比這個小就看不出來
        val noise = listOf(on, off).maxOf { l -> (l.max() - l.min()) / l.mean() * 100 }
        out.line("（同一種設定，每一組之間本來就會差 ${"%.0f".format(noise)}%）")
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

            /** 先要求整個模型都在 NPU 上；不行再讓放不上去的部分用 CPU。 */
            fun open(what: String, file: File, shape: IntArray): OcrModel {
                fun once(strict: Boolean) = NativeGuard.step("exp", "實驗：OCR 模型（$what）放到 NPU") {
                    val t0 = System.nanoTime()
                    val m = npu.open(file, shape, strict)
                    out.line("$what：編譯 ${sec((System.nanoTime() - t0) / 1_000_000)}${if (strict) "" else "（有一部分用 CPU 算）"}")
                    m
                }
                step("編譯 $what")
                return keep(
                    try {
                        once(true)
                    } catch (t: Throwable) {
                        out.line("$what：不能整個放上 NPU（${t.message?.take(300)}）")
                        once(false)
                    },
                )
            }

            val (w, h) = PaddleOcr.detSize(image.width, image.height, f.params.detMaxSide, f.params.stripBudget)
            val det = try {
                open("找字 ${w}×$h", f.det, intArrayOf(1, 3, h, w))
            } catch (t: Throwable) {
                out.line("找字：失敗（${t.message?.take(300)}）")
                null
            }
            val rec = try {
                FixedShapeRec(REC_WIDTHS.associateWith { open("讀字 寬 $it", f.rec, intArrayOf(1, 3, 48, it)) }, cpuRec)
            } catch (t: Throwable) {
                out.line("讀字：失敗（${t.message?.take(300)}）")
                null
            }
            if (det == null && rec == null) {
                out.line("── NPU 相關記錄 ──\n${npuLog().takeLast(4_000)}")
                return@withContext
            }

            step("NPU")
            val cpuDet = opened[1]
            val mixed = PaddleOcr(det ?: cpuDet, rec ?: cpuRec, f.keys, f.params)
            val (npuLines, npuTime) = NativeGuard.step("exp", "實驗：OCR 在 NPU 上執行") { measure(mixed) }
            show("NPU${if (det == null) "（找字用 CPU）" else if (rec == null) "（讀字用 CPU）" else ""}", npuTime)
            val a = cpuLines.map { it.text }
            val b = npuLines.map { it.text }
            out.line("讀出來的字：CPU ${a.size} 行、NPU ${b.size} 行，一樣的 ${a.count { it in b }} 行")
            for (t in (a - b.toSet()).take(5)) out.line("　只有 CPU 讀到：$t")
            for (t in (b - a.toSet()).take(5)) out.line("　只有 NPU 讀到：$t")

            // 之前語音辨識放 NPU 會把 NPU 翻譯拖慢四倍：文字辨識會不會也這樣
            step("NPU 翻譯：文字辨識也在 NPU 上時")
            try {
                val with = List(2) { onNpu().wallMs }.avg()
                val again = NativeGuard.step("exp", "實驗：OCR 在 NPU 上執行") { measure(mixed) }.second
                show("翻譯之後再辨識一次", again)
                opened.asReversed().forEach { runCatching { it.close() } }
                opened.clear()
                step("NPU 翻譯：文字辨識關掉後")
                val without = List(2) { onNpu().wallMs }.avg()
                out.line("NPU 翻 8 句：文字辨識也載在 NPU 上 ${sec(with)}，關掉後 ${sec(without)}")
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                out.line("NPU 翻譯的比較：失敗（${t.message}）")
                out.line("── NPU 相關記錄 ──\n${npuLog().takeLast(4_000)}")
            }
        } finally {
            opened.asReversed().forEach { runCatching { it.close() } }
        }
    }

    private suspend fun currentJob(): Job? = kotlin.coroutines.coroutineContext[Job]

    private companion object {
        const val END = "（完成）"
        const val STOPPED = "（中途停止）"
        const val LOAD_THREADS = 3
        const val CYCLES = 4
        const val ROUNDS = 3
        const val RUNS = 5

        /** 讀字的模型固定成這幾種寬度；一行字通常在 640 以內。 */
        val REC_WIDTHS = listOf(320, 640, 1280)
    }
}
