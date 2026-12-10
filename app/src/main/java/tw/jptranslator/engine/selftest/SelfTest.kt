package tw.jptranslator.engine.selftest

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import tw.jptranslator.BuildConfig
import tw.jptranslator.core.Lang
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.translate.TranslationService
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.InkSampler
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.OverlayItem
import tw.jptranslator.service.ScreenOverlayView
import java.io.File

/** 一塊字：原本寫的、讀成的、正確率。 */
@Serializable
data class SelfTestBlock(val expected: String, val read: String, val accuracy: Float)

/** 一句翻譯：原文、譯文、花了幾毫秒（失敗時 [error] 是原因）。 */
@Serializable
data class SelfTestLine(val source: String, val target: String, val ms: Long, val error: String? = null)

/** 一張測試畫面的結果。 */
@Serializable
data class SelfTestCase(
    val id: String,
    val title: String,
    val ocrMs: Long,
    val blocks: Int,
    val accuracy: Float,
    val matches: List<SelfTestBlock>,
    val lines: List<SelfTestLine>,
    val translateMs: Long,
    val firstMs: Long,
    val error: String? = null,
)

/** 一次自我測試：什麼時候、哪一版、用哪個辨識引擎和翻譯模型、每張畫面的結果。 */
@Serializable
data class SelfTestRun(
    val at: Long,
    val version: String,
    val ocrEngine: String,
    val translator: String,
    /** 第一次翻譯（載入模型、暖機）花的時間，不算在各張畫面裡。 */
    val warmupMs: Long,
    val cases: List<SelfTestCase>,
) {
    val ocrMs: Long get() = cases.sumOf { it.ocrMs }
    val translateMs: Long get() = cases.sumOf { it.translateMs }
    val sentences: Int get() = cases.sumOf { it.lines.size }
    val failures: Int get() = cases.sumOf { c -> c.lines.count { it.error != null } }

    /** 整體的辨識正確率（每張畫面平均）。 */
    val accuracy: Float get() = if (cases.isEmpty()) 0f else cases.map { it.accuracy }.average().toFloat()
}

data class SelfTestState(
    val running: Boolean = false,
    val step: String = "",
    val done: Int = 0,
    val total: Int = 0,
    /** 最近一次、再前一次的結果（拿來比較）。 */
    val latest: SelfTestRun? = null,
    val previous: SelfTestRun? = null,
    val history: List<SelfTestRun> = emptyList(),
    /** 最近一次每張測試畫面翻好的樣子（只留在記憶體裡）。 */
    val images: Map<String, Bitmap> = emptyMap(),
    val error: String? = null,
)

/**
 * 自我測試：用 App 自己畫的幾張固定畫面（[SelfTestScenes]），跑一次目前的文字辨識和翻譯，
 * 記下正確率和每個階段的時間，和之前的結果比較。結果存在 App 自己的資料夾（最近 [KEEP] 次）。
 */
class SelfTest(
    private val app: Context,
    private val scope: CoroutineScope,
    private val ocr: OcrEngine,
    private val translator: TranslationService,
    private val settings: SettingsStore,
) {
    private val file = File(app.filesDir, "selftest.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(SelfTestRun.serializer())

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<SelfTestState> = _state.asStateFlow()
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        val total = SelfTestScenes.ids.size + 1
        // 上一次的圖收掉：這次失敗的畫面才不會配著上次的圖
        _state.update { it.copy(running = true, step = "準備中", done = 0, total = total, error = null, images = emptyMap()) }
        job = scope.launch {
            val me = coroutineContext[Job]
            try {
                val run = run()
                val history = (_state.value.history + run).takeLast(KEEP)
                withContext(Dispatchers.IO) {
                    runCatching { file.writeText(json.encodeToString(serializer, history)) }
                }
                _state.update {
                    it.copy(running = false, step = "", latest = run, previous = it.latest, history = history)
                }
            } catch (e: CancellationException) {
                // 停掉之後馬上又開始了新的一次：不要把新的那次標成沒在跑
                if (job == null || job === me) _state.update { it.copy(running = false, step = "") }
                throw e
            } catch (e: Throwable) {
                _state.update { it.copy(running = false, step = "", error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    private fun step(text: String, done: Int) = _state.update { it.copy(step = text, done = done) }

    private suspend fun run(): SelfTestRun {
        val ocrEngine = ocr.active(UseCase.SCREEN).shortName
        // 先翻一句很短的：載入模型、暖機的時間另外算，各張畫面的時間才比得出版本間的差別
        step("載入翻譯模型、暖機", 0)
        val w0 = SystemClock.elapsedRealtime()
        val warm = runCatching {
            translator.translate("テスト", Lang.JA, Lang.ZH, purpose = Purpose.SCREEN, useCase = UseCase.SCREEN, useCache = false)
        }
        if (warm.exceptionOrNull() is CancellationException) throw warm.exceptionOrNull()!!
        val warmupMs = SystemClock.elapsedRealtime() - w0
        val translatorLabel = warm.getOrNull()?.engineLabel ?: "無法翻譯（${warm.exceptionOrNull()?.message}）"

        val cases = ArrayList<SelfTestCase>()
        val images = HashMap<String, Bitmap>()
        for ((i, id) in SelfTestScenes.ids.withIndex()) {
            val title = SelfTestScenes.title(id)
            step("$title：辨識文字", i + 1)
            val scene = withContext(Dispatchers.Default) { SelfTestScenes.render(id) }
            // 辨識途中被停掉時不回收：ML Kit 可能還在讀這張圖，交給 GC
            var recycle = true
            try {
                val t0 = SystemClock.elapsedRealtime()
                val blocks = ocr.recognize(scene.bitmap, Lang.JA, UseCase.SCREEN, settings.current.mergeVertical, thorough = true)
                val ocrMs = SystemClock.elapsedRealtime() - t0
                val found = blocks.map { SelfTestScore.Found(Box(it.box.left, it.box.top, it.box.right, it.box.bottom), it.text) }
                val matches = SelfTestScore.match(scene.expected, found)
                val lines = ArrayList<SelfTestLine>()
                val toTranslate = blocks.filter { it.translatable }
                for ((k, b) in toTranslate.withIndex()) {
                    step("$title：翻譯 ${k + 1}/${toTranslate.size}", i + 1)
                    val t1 = SystemClock.elapsedRealtime()
                    lines += try {
                        val r = translator.translate(b.text, Lang.JA, Lang.ZH, purpose = Purpose.SCREEN, useCase = UseCase.SCREEN, useCache = false)
                        SelfTestLine(b.text, r.text, SystemClock.elapsedRealtime() - t1)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        SelfTestLine(b.text, "", SystemClock.elapsedRealtime() - t1, e.message ?: "翻譯失敗")
                    }
                }
                // 翻好的樣子：和螢幕翻譯一樣，用原文的顏色、大小蓋上去（直排的也直排）
                val items = toTranslate.zip(lines).filter { it.second.error == null && it.second.target.isNotBlank() }.map { (b, l) ->
                    OverlayItem(Rect(b.box), l.target, InkSampler.sample(scene.bitmap, b))
                }
                images[id] = withContext(Dispatchers.Main) { drawResult(scene.bitmap, items) }
                cases += SelfTestCase(
                    id, title, ocrMs, blocks.size, SelfTestScore.overall(matches),
                    matches.map { SelfTestBlock(it.expected, it.read, it.accuracy) },
                    lines, lines.sumOf { it.ms }, lines.firstOrNull()?.ms ?: 0,
                )
            } catch (e: CancellationException) {
                recycle = false
                throw e
            } catch (e: Throwable) {
                cases += SelfTestCase(id, title, 0, 0, 0f, emptyList(), emptyList(), 0, 0, e.message ?: e.javaClass.simpleName)
            } finally {
                if (recycle) scene.bitmap.recycle()
            }
            _state.update { it.copy(images = it.images + images) }
        }
        return SelfTestRun(System.currentTimeMillis(), BuildConfig.VERSION_NAME, ocrEngine, translatorLabel, warmupMs, cases)
    }

    /** 測試畫面上蓋好譯文的樣子（縮成一半大，只拿來看）。 */
    private fun drawResult(screen: Bitmap, items: List<OverlayItem>): Bitmap {
        val full = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
        val view = ScreenOverlayView(app)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(screen.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screen.height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, screen.width, screen.height)
        view.setContent(screen, items)
        view.draw(Canvas(full))
        val small = Bitmap.createScaledBitmap(full, screen.width / 2, screen.height / 2, true)
        if (small !== full) full.recycle()
        return small
    }

    private fun loadState(): SelfTestState {
        val history = runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList())
        return SelfTestState(latest = history.lastOrNull(), previous = history.getOrNull(history.size - 2), history = history)
    }

    companion object {
        /** 留最近幾次的結果。 */
        const val KEEP = 10

        /** 整理成一段文字（「複製結果」用）：這一次的結果，和 [previous] 比。 */
        fun report(run: SelfTestRun, previous: SelfTestRun?): String = buildString {
            append("旅日翻譯 自我測試 v${run.version}\n")
            append("文字辨識：${run.ocrEngine}・翻譯：${run.translator}\n")
            append("暖機 ${run.warmupMs} 毫秒\n")
            append("辨識正確率 ${pct(run.accuracy)}・辨識共 ${run.ocrMs} 毫秒・翻譯 ${run.sentences} 句共 ${run.translateMs} 毫秒")
            if (run.failures > 0) append("（${run.failures} 句失敗）")
            append('\n')
            if (previous != null) {
                append("上次 v${previous.version}：辨識正確率 ${pct(previous.accuracy)}・辨識共 ${previous.ocrMs} 毫秒・翻譯 ${previous.sentences} 句共 ${previous.translateMs} 毫秒\n")
            }
            for (c in run.cases) {
                append("\n【${c.title}】")
                if (c.error != null) {
                    append("失敗：${c.error}\n")
                    continue
                }
                append("辨識 ${c.ocrMs} 毫秒・${c.blocks} 塊・正確率 ${pct(c.accuracy)}・翻譯 ${c.lines.size} 句 ${c.translateMs} 毫秒\n")
                for (m in c.matches) if (m.accuracy < 1f) append("  讀錯：${m.expected} → ${m.read.ifEmpty { "（沒讀到）" }}\n")
                for (l in c.lines) append("  ${l.source} → ${l.error?.let { "（失敗：$it）" } ?: l.target}（${l.ms} 毫秒）\n")
            }
        }

        fun pct(f: Float): String = "${(f * 100).toInt()}%"
    }
}
