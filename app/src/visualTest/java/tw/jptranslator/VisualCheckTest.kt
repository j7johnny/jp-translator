package tw.jptranslator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ThemeMode
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import tw.jptranslator.engine.llm.LlmPerf
import tw.jptranslator.engine.translate.BenchRow
import tw.jptranslator.engine.translate.BenchState
import tw.jptranslator.engine.video.PreviewLine
import tw.jptranslator.engine.video.SavedSubtitle
import tw.jptranslator.engine.video.SubtitleKind
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.subtitles.VideoTranscriptPage
import tw.jptranslator.ui.settings.SpeedTestSection
import tw.jptranslator.ui.screen.SpeedPanel
import tw.jptranslator.engine.asr.AsrStatus
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.models.ModelKind
import tw.jptranslator.service.BubbleProgress
import tw.jptranslator.service.ScreenBubble
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.ui.AppRoot
import tw.jptranslator.ui.camera.CameraUi
import tw.jptranslator.ui.camera.CameraViewModel
import tw.jptranslator.ui.engine.EngineSheetContent
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.ui.conversation.ConversationViewModel
import tw.jptranslator.ui.conversation.ListenMode
import tw.jptranslator.ui.conversation.ListenState
import tw.jptranslator.ui.conversation.Message
import tw.jptranslator.ui.models.ModelDetailScreen
import tw.jptranslator.ui.models.ModelLibraryScreen
import tw.jptranslator.ui.text.TextResult
import tw.jptranslator.ui.text.TextViewModel
import tw.jptranslator.ui.theme.AppTheme
import java.io.File
import java.io.RandomAccessFile

/**
 * 把各個畫面畫成 PNG（淺色、深色各一份，放在 app/build/visual），開發介面時用眼睛檢查。
 * 不是自動化測試：沒有比對，只負責產生圖片。
 *
 *   ./gradlew :app:testDebugUnitTest -PvisualCheck --tests '*VisualCheck*'
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualCheckTest(private val dark: Boolean) {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val out = File("build/visual").apply { mkdirs() }
    private val g get() = App.graph

    @After
    fun reset() {
        SubtitleBus._running.value = false
        SubtitleBus._status.value = ""
        SubtitleBus._partial.value = ""
        SubtitleBus._lines.value = emptyList()
        ScreenTranslateBus._running.value = false
        ScreenTranslateBus._status.value = ""
        ScreenTranslateBus.source.value = Lang.JA
    }

    // ── 準備假資料 ───────────────────────────────────────────────

    /** 假裝模型已經下載好（建立大小相同的空檔案），並把狀態設成「已載入」。 */
    private fun fakeModels(vararg ids: String, llmReady: Boolean = true) {
        for (id in ids) {
            val spec = g.models.spec(id) ?: error("沒有這個模型：$id")
            for (f in spec.files) {
                val file = g.models.fileOf(spec, f)
                file.parentFile?.mkdirs()
                RandomAccessFile(file, "rw").use { it.setLength(maxOf(f.size, 1L)) }
            }
        }
        g.models.refreshStates()
        // 背景會試著載入（沒有原生函式庫所以一定失敗），等它結束再蓋掉狀態
        Thread.sleep(1500)
        val llm = g.translator.localModel(UseCase.CONVERSATION)
        setField(g.llm, "_status", if (llm != null && llmReady) LlmStatus.Ready(llm.name, "", 3200, 1) else LlmStatus.Idle)
        // 對話用的模型「已經在記憶體裡」（狀態列顯示綠色）
        if (llm != null && llmReady) setLoaded(llm.name)
        setField(g.asr, "_status", AsrStatus.Idle)
    }

    /** 假裝這些翻譯模型已經載入（LocalLlm 用來回答 isReady 的快照也一起改）。 */
    private fun setLoaded(vararg names: String) {
        setField(g.llm, "_loaded", names.toList())
        val keys = names.mapNotNull { n -> g.models.models.value.firstOrNull { it.name == n } }
            .map { "${g.models.primaryFile(it).path}|${g.settings.current.llmContext}|${if (g.settings.current.llmGpu) 99 else 0}" }
            .toSet()
        g.llm.javaClass.getDeclaredField("readyKeys").apply { isAccessible = true }.set(g.llm, keys)
    }

    private fun nameOf(id: String) = g.models.models.value.first { it.id == id }.name

    @Suppress("UNCHECKED_CAST")
    private fun <T> setField(target: Any, name: String, value: T) {
        val field = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
        (field.get(target) as MutableStateFlow<T>).value = value
    }

    /**
     * 畫一個畫面。[onboarded]：已經走完第一次使用的導引（預設）；[whatsNew]：要不要跳「2.0 改了什麼」。
     */
    private fun shot(name: String, before: () -> Unit = {}, onboarded: Boolean = true, whatsNew: Boolean = false, content: @Composable () -> Unit) {
        val mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
        g.settings.update { it.copy(themeMode = mode, onboardingDone = onboarded, whatsNewSeen = !whatsNew) }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            AppTheme(mode) { Surface(Modifier.fillMaxSize()) { content() } }
        }
        rule.mainClock.advanceTimeBy(600)
        before()
        rule.mainClock.advanceTimeBy(600)
        rule.onRoot().captureRoboImage(File(out, "$name-${if (dark) "dark" else "light"}.png").path)
    }

    /** 整個 App（含下方導覽列），停在指定的分頁；「settings」「models」是推進去的頁面。 */
    private fun app(name: String, tab: String, before: () -> Unit = {}, onboarded: Boolean = true, whatsNew: Boolean = false) {
        // 「video」不是分頁，是字幕分頁裡的子頁：要像通知那樣用「指定分頁」打開；設定、模型也一樣
        val requested = tab.takeIf { it == "video" || it == "settings" || it == "models" }
        if (requested == null) g.settings.update { it.copy(lastTab = tab) }
        shot(name, before, onboarded, whatsNew) { AppRoot(MutableStateFlow(null), MutableStateFlow(requested), MutableStateFlow(null)) }
    }

    private fun signPhoto(): Bitmap {
        val bmp = Bitmap.createBitmap(1080, 1440, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(58, 52, 46))
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.rgb(240, 232, 214)
        c.drawRoundRect(90f, 160f, 990f, 1280f, 24f, 24f, p)
        p.color = Color.rgb(32, 30, 28)
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = 84f
        c.drawText("本日のおすすめ", 150f, 320f, p)
        p.typeface = Typeface.DEFAULT
        p.textSize = 60f
        c.drawText("天ぷら定食　1,200円", 150f, 520f, p)
        c.drawText("刺身盛り合わせ　1,800円", 150f, 680f, p)
        c.drawText("ラストオーダー 21:30", 150f, 1100f, p)
        return bmp
    }

    // ── 各個畫面 ─────────────────────────────────────────────────

    // ── 第一次使用 ───────────────────────────────────────────────

    @Test
    fun onboardingWelcome() {
        app("7-onboarding-1-welcome", "text", onboarded = false)
    }

    @Test
    fun onboardingFeatures() {
        app("7-onboarding-2-features", "text", onboarded = false, before = {
            rule.onNodeWithText("開始設定").performClick()
            rule.mainClock.advanceTimeBy(600)
        })
    }

    /** 從 1.x 升級上來：看一次「2.0 改了什麼」。 */
    @Test
    fun whatsNew() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("7-whats-new", "text", whatsNew = true)
    }

    // ── 文字 ─────────────────────────────────────────────────────

    @Test
    fun textEmpty() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("0-text", "text")
    }

    /** 還沒下載任何模型：準備卡。 */
    @Test
    fun textNoModel() {
        app("0-text-nomodel", "text")
    }

    @Test
    fun textResult() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val vm = ViewModelProvider(rule.activity)[TextViewModel::class.java]
        vm.input = "本日は臨時休業とさせていただきます。\nご迷惑をおかけして申し訳ございません。"
        setField<TextResult?>(
            vm, "_current",
            TextResult(3, Lang.JA, vm.input, "今天臨時公休。\n造成您的不便，非常抱歉。", "本機・Hy-MT3 1.8B・NPU", false),
        )
        setField(
            vm, "_history",
            listOf(
                TextResult(2, Lang.ZH, "請問可以刷卡嗎？", "カードは使えますか？", "本機・Hy-MT3 1.8B", false),
                TextResult(1, Lang.JA, "ラストオーダーは21時30分です。", "最後點餐時間是 21 點 30 分。", "本機・Hy-MT3 1.8B", false),
            ),
        )
        try {
            app("0-text-result", "text")
        } finally {
            vm.clear()
            vm.clearHistory()
        }
    }

    // ── 設定與模型 ───────────────────────────────────────────────

    @Test
    fun settingsHome() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("5-settings", "settings")
    }

    /** 設定 → 模型：有的功能已就緒、有的還缺；其中一個功能指定了模型。 */
    @Test
    fun settingsModels() {
        fakeModels("hy-mt3-1.8b", "galtransl-v4-4b", "plamo-3-translate-0.8b", "sensevoice", "haas-ja-v1.5", "pp-ocrv6-manga")
        g.settings.update { it.withPinned(UseCase.SCREEN, ModelSlot.LLM, "galtransl-v4-4b") }
        setLoaded(nameOf("hy-mt3-1.8b"), nameOf("galtransl-v4-4b"))
        try {
            app("5-models", "models")
        } finally {
            g.settings.update { it.resetToRecommended() }
        }
    }

    @Test
    fun settingsModelsEmpty() {
        app("5-models-empty", "models")
    }

    @Test
    fun modelLibraryLlm() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-2b", "galtransl-v4-4b", "sensevoice")
        shot("5-models-library-llm") { ModelLibraryScreen(ModelKind.LLM) }
    }

    @Test
    fun modelLibraryAsr() {
        fakeModels("hy-mt3-1.8b", "sensevoice", "haas-ja-v1.5")
        shot("5-models-library-asr") { ModelLibraryScreen(ModelKind.ASR) }
    }

    @Test
    fun modelLibraryOcr() {
        fakeModels("hy-mt3-1.8b", "sensevoice", "pp-ocrv6-manga")
        shot("5-models-library-ocr") { ModelLibraryScreen(ModelKind.OCR) }
    }

    @Test
    fun modelDetailInstalled() {
        fakeModels("hy-mt3-1.8b", "galtransl-v4-4b", "sensevoice")
        g.settings.update { it.withPinned(UseCase.SCREEN, ModelSlot.LLM, "galtransl-v4-4b") }
        try {
            shot("5-model-detail") { ModelDetailScreen("galtransl-v4-4b") }
        } finally {
            g.settings.update { it.resetToRecommended() }
        }
    }

    @Test
    fun modelDetailNotInstalled() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("5-model-detail-download") { ModelDetailScreen("gemma-4-e4b") }
    }

    @Test
    fun settingsEngine() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("5-settings-engine") { tw.jptranslator.ui.settings.EngineSettingsScreen() }
    }

    @Test
    fun settingsLanguage() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val before = g.glossary.lists.value
        g.glossary.update {
            listOf(
                tw.jptranslator.core.Glossary("a", "轉生史萊姆", true, "リムル=利姆路 #主角\nテンペスト=坦派斯特\nヴェルドラ=維爾德拉"),
                tw.jptranslator.core.Glossary("b", "鬼滅之刃", false, "炭治郎=炭治郎\n禰豆子=禰豆子"),
            )
        }
        try {
            shot("5-settings-language") { tw.jptranslator.ui.settings.LanguageSettingsScreen() }
        } finally {
            g.glossary.update { before }
        }
    }

    @Test
    fun settingsTts() {
        shot("5-settings-tts") { tw.jptranslator.ui.settings.SpeechSettingsScreen() }
    }

    @Test
    fun settingsAppearance() {
        shot("5-settings-appearance") { tw.jptranslator.ui.settings.AppearanceScreen() }
    }

    @Test
    fun settingsPerformance() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("5-settings-performance") { tw.jptranslator.ui.settings.PerformanceScreen() }
    }

    @Test
    fun settingsDiagnostics() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("5-settings-diagnostics") { tw.jptranslator.ui.settings.DiagnosticsScreen() }
    }

    @Test
    fun settingsAbout() {
        shot("5-settings-about") { tw.jptranslator.ui.settings.AboutScreen() }
    }

    // ── 引擎面板 ─────────────────────────────────────────────────

    /** 即時字幕的引擎：摘要。 */
    @Test
    fun engineSheetLive() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-0.8b", "sensevoice", "parakeet-tdt-ctc-0.6b-ja")
        shot("6-engine-sheet-live") { EngineSheetContent(UseCase.LIVE_SUBTITLE, onDismiss = {}) }
    }

    /** 選翻譯模型：自動、已下載的、可以下載的、運算位置。 */
    @Test
    fun engineSheetPicker() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-2b", "sensevoice", "parakeet-tdt-ctc-0.6b-ja")
        check(g.models.installedModels(ModelKind.LLM).size == 2)
        shot("6-engine-sheet-picker") { EngineSheetContent(UseCase.CONVERSATION, onDismiss = {}, initialLevel = ModelSlot.LLM.name) }
    }

    @Test
    fun engineSheetPickerAsr() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("6-engine-sheet-picker-asr") { EngineSheetContent(UseCase.CONVERSATION, onDismiss = {}, initialLevel = ModelSlot.ASR_JA.name) }
    }

    @Test
    fun engineSheetMode() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("6-engine-sheet-mode") { EngineSheetContent(UseCase.CONVERSATION, onDismiss = {}, initialLevel = "MODE") }
    }

    /** 螢幕翻譯：最適合的 GalTransl 在背景載入，這段時間先用已經載入的 Hy-MT3 翻。 */
    @Test
    fun engineSheetBackgroundLoad() {
        fakeModels("hy-mt3-1.8b", "galtransl-v4-4b", "sensevoice", "pp-ocrv6-manga")
        setLoaded(nameOf("hy-mt3-1.8b"))
        setField(g.llm, "_status", LlmStatus.Loading(nameOf("galtransl-v4-4b"), nameOf("hy-mt3-1.8b"), System.currentTimeMillis() - 2300, background = true))
        shot("6-engine-sheet-screen") { EngineSheetContent(UseCase.SCREEN, onDismiss = {}) }
    }

    // ── 功能頁 ───────────────────────────────────────────────────

    @Test
    fun camera() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("1-camera", "camera")
    }

    @Test
    fun cameraPhoto() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val vm = ViewModelProvider(rule.activity)[CameraViewModel::class.java]
        val blocks = listOf(
            OcrBlock("本日のおすすめ", Rect(150, 240, 760, 340), emptyList(), true),
            OcrBlock("天ぷら定食　1,200円", Rect(150, 460, 800, 540), emptyList(), true),
            OcrBlock("刺身盛り合わせ　1,800円", Rect(150, 620, 880, 700), emptyList(), true),
            OcrBlock("ラストオーダー 21:30", Rect(150, 1040, 780, 1120), emptyList(), true),
        )
        setField(
            vm, "_ui",
            CameraUi(
                frozen = signPhoto(),
                frozenBlocks = blocks,
                translations = mapOf(
                    "本日のおすすめ" to "今日推薦",
                    "天ぷら定食　1,200円" to "天婦羅定食　1,200 日圓",
                    "刺身盛り合わせ　1,800円" to "綜合生魚片　1,800 日圓",
                    "ラストオーダー 21:30" to "最後點餐 21:30",
                ),
            ),
        )
        app("1-camera-photo", "camera")
    }

    @Test
    fun screenIdle() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("2-screen", "screen")
    }

    @Test
    fun screenRunning() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        g.settings.update { it.copy(holdToTranslate = true) }
        ScreenTranslateBus._running.value = true
        app("2-screen-running", "screen")
    }

    /** 螢幕頁最下面的「速度」展開後的樣子（直接畫這一塊：停住時鐘時在整頁裡捲動、點開會卡住）。 */
    @Test
    fun screenSpeed() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        ScreenTranslateBus._timing.value = ScreenTranslateBus.Timing(lookMs = 38, ocrMs = 212, blocks = 14, translated = 14, firstMs = 640, totalMs = 3900)
        setField<LlmPerf?>(g.llm, "_perf", LlmPerf(230, 310, 3700, 3900, 70, 4, 14))
        try {
            shot("2-screen-speed") { SpeedPanel(running = true) }
        } finally {
            ScreenTranslateBus._timing.value = ScreenTranslateBus.Timing()
            setField<LlmPerf?>(g.llm, "_perf", null)
        }
    }

    /** 螢幕頁的「浮動按鈕「譯」」設定（直接畫這一塊）。 */
    @Test
    fun screenBubbleLook() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("2-screen-bubble") { tw.jptranslator.ui.screen.BubbleLookPanel() }
    }

    @Test
    fun screenHelp() {
        shot("2-screen-help") { tw.jptranslator.ui.screen.ScreenHelpContent() }
    }

    /** 設定裡新加的兩塊：名詞表、自我測試（假的結果）。 */
    @Test
    fun settingsGlossaryAndSelfTest() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val before = g.glossary.lists.value
        g.glossary.update {
            listOf(
                tw.jptranslator.core.Glossary("a", "轉生史萊姆", true, "リムル=利姆路 #主角\nテンペスト=坦派斯特\nヴェルドラ=維爾德拉"),
                tw.jptranslator.core.Glossary("b", "鬼滅之刃", false, "炭治郎=炭治郎\n禰豆子=禰豆子"),
            )
        }
        val sel = g.selfTest
        val stateField = sel.javaClass.getDeclaredField("_state").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(sel) as MutableStateFlow<tw.jptranslator.engine.selftest.SelfTestState>
        val old = flow.value
        fun case(id: String, acc: Float, ocr: Long, tr: Long, n: Int) = tw.jptranslator.engine.selftest.SelfTestCase(
            id, tw.jptranslator.engine.selftest.SelfTestScenes.title(id), ocr, n, acc,
            listOf(tw.jptranslator.engine.selftest.SelfTestBlock("本当に？嘘でしょ…", "本当に？嘘でしょ・", 0.9f)),
            listOf(tw.jptranslator.engine.selftest.SelfTestLine("本日休業", "本日公休", 520)), tr, 520,
        )
        val latest = tw.jptranslator.engine.selftest.SelfTestRun(
            1_765_400_000_000, "1.7.0", "PP-OCRv6 漫畫版", "本機・Hy-MT3 1.8B", 2100,
            listOf(case("app", 1f, 402, 3900, 10), case("manga", 1f, 280, 2600, 4), case("signs", 1f, 173, 2100, 5), case("subtitle", 1f, 126, 900, 2)),
        )
        val prev = latest.copy(at = 1_765_300_000_000, version = "1.6.2", cases = latest.cases.map { it.copy(ocrMs = it.ocrMs + 60, accuracy = 0.94f) })
        flow.value = tw.jptranslator.engine.selftest.SelfTestState(latest = latest, previous = prev, history = listOf(prev, latest))
        try {
            shot("5-settings-glossary-selftest") {
                androidx.compose.foundation.layout.Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
                ) {
                    tw.jptranslator.ui.settings.GlossarySection()
                    tw.jptranslator.ui.settings.SelfTestSection()
                }
            }
        } finally {
            flow.value = old
            g.glossary.update { before }
        }
    }

    /** 設定裡的「實驗」：一項有結果、一項正在跑（假的）。 */
    @Test
    fun settingsExperiments() = experiments("5-settings-experiments", 0)

    /** 捲到最下面：每一項測試和語音辨識的運作時間。 */
    @Test
    fun settingsExperimentsEnd() = experiments("5-settings-experiments-end", 100_000)

    private fun experiments(name: String, scroll: Int) {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val ex = g.experiments
        @Suppress("UNCHECKED_CAST")
        val flow = ex.javaClass.getDeclaredField("_state").apply { isAccessible = true }
            .get(ex) as MutableStateFlow<tw.jptranslator.engine.experiment.ExperimentState>
        val old = flow.value
        val busy = tw.jptranslator.engine.experiment.Experiment.BUSY
        flow.value = tw.jptranslator.engine.experiment.ExperimentState(
            tw.jptranslator.engine.experiment.Experiment.PERF_HINT, "第 3／16 組：開",
            mapOf(busy to "2.0.0 實驗：${busy.title}\n12-25 12:00，開始時 電池 33.0°C\n── 手機同時在忙（3 條執行緒）──\nCPU：整頁 4.4 秒，第一句 1.5 秒，別的事慢了 38%\nNPU（睡著等，預設）：整頁 3.7 秒，第一句 1.0 秒，別的事慢了 2%\n（完成）"),
        )
        fakeModels("hy-mt3-1.8b", "sensevoice", "haas-ja-v1.5")
        g.asr.times.loaded("haas-ja-v1.5", tw.jptranslator.models.UseCase.LIVE_SUBTITLE, 1200)
        repeat(3) { g.asr.times.sentence("haas-ja-v1.5", tw.jptranslator.models.UseCase.LIVE_SUBTITLE, 4_200, 180L + it * 40) }
        try {
            shot(name) {
                androidx.compose.foundation.layout.Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState(scroll)).padding(vertical = 16.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
                ) { tw.jptranslator.ui.settings.ExperimentSection() }
            }
        } finally {
            flow.value = old
            g.asr.times.clear()
        }
    }

    @Test
    fun subtitlesIdle() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("3-subtitles", "subtitles")
    }

    @Test
    fun subtitlesRunning() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        SubtitleBus._running.value = true
        SubtitleBus._status.value = "正在聽手機播放的聲音…"
        SubtitleBus._lines.value = listOf(
            SubtitleLine(1, Lang.JA, "まもなく、3番線に電車が参ります。", "三號月台的列車即將進站。", true, false),
            SubtitleLine(2, Lang.JA, "危ないですから、黄色い線の内側までお下がりください。", "為了安全，請退到黃線內側。", true, false),
            SubtitleLine(3, Lang.JA, "この電車は、新宿・渋谷方面行きです。", "", false, false),
        )
        SubtitleBus._partial.value = "次は、原宿"
        app("3-subtitles-running", "subtitles")
    }

    @Test
    fun videoEmpty() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("3-video-empty", "video")
    }

    @Test
    fun videoJobs() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val store = VideoSubtitleBus.store
        store.jobs.value.forEach { store.remove(it.id) }
        store.add(
            VideoJob(
                id = "a", uri = "content://x/1", displayName = "孤独のグルメ 第3話.mp4", phase = VideoJobPhase.DONE,
                durationMs = 24 * 60_000L, recognitionProgress = 1f, translationProgress = 1f, recognizedCount = 312, totalCues = 318,
                translatedCues = 318, failedCues = 2, elapsedMs = 9 * 60_000L, maxBatteryC = 40.8f, restMs = 95_000, asrModelName = "SenseVoice",
                outputs = listOf(SavedSubtitle(SubtitleKind.ZH, "孤独のグルメ 第3話.srt", "/x", "content://y", "內部儲存空間/Movies/孤独のグルメ 第3話.srt", true)),
                createdAt = 1, finishedAt = 2,
            ),
        )
        store.add(
            VideoJob(
                id = "b", uri = "content://x/2", displayName = "旅番組_京都の朝ごはん.mkv", phase = VideoJobPhase.RECOGNIZING,
                durationMs = 47 * 60_000L, recognitionProgress = 0.45f, translationProgress = 0.43f, recognizedCount = 262, totalCues = 266,
                heat = "電池 39.4°C・有點熱，稍微放慢", maxBatteryC = 39.4f, restMs = 70_000,
                translatedCues = 254, elapsedMs = 11 * 60_000L, etaMs = 8 * 60_000L, asrModelName = "SenseVoice",
                translatorName = "Hy-MT3 7B・CPU", translatingTogether = false,
                preview = listOf(
                    PreviewLine(754_000, "こちらが名物のだし巻き卵です。", "這是招牌的高湯蛋捲。"),
                    PreviewLine(758_500, "ふわふわで、出汁の香りがすごい。", "口感鬆軟，高湯的香氣很濃。"),
                    PreviewLine(763_000, "朝からこんな贅沢していいんでしょうか。", ""),
                ),
                createdAt = 3,
            ),
        )
        store.add(VideoJob(id = "c", uri = "content://x/3", displayName = "NHKニュース 12月10日.mp4", phase = VideoJobPhase.QUEUED, createdAt = 4))
        VideoSubtitleBus._running.value = true
        try {
            app("3-video-jobs", "video")
        } finally {
            VideoSubtitleBus._running.value = false
            store.jobs.value.forEach { store.remove(it.id) }
        }
    }

    private fun oneVideo(phase: VideoJobPhase) = VideoJob(
        id = "v", uri = "content://x/2", displayName = "旅番組_京都の朝ごはん.mkv", phase = phase,
        durationMs = 47 * 60_000L, recognitionProgress = 0.45f, translationProgress = 0.43f, recognizedCount = 30, totalCues = 30,
        translatedCues = 24, elapsedMs = 11 * 60_000L, etaMs = 8 * 60_000L, asrModelName = "Whisper large-v3-turbo",
        heat = "電池 42.1°C・偏熱，做一半休息一半", maxBatteryC = 42.1f, restMs = 95_000, createdAt = 3,
    )

    /** 處理影片時，其他功能那一頁。 */
    @Test
    fun videoBusy() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val store = VideoSubtitleBus.store
        store.add(oneVideo(VideoJobPhase.RECOGNIZING))
        VideoSubtitleBus._running.value = true
        try {
            app("3-video-busy", "screen")
        } finally {
            VideoSubtitleBus._running.value = false
            store.jobs.value.forEach { store.remove(it.id) }
        }
    }

    /** 模型頁也鎖住（換模型會打斷正在處理的影片）。 */
    @Test
    fun videoBusySettings() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val store = VideoSubtitleBus.store
        store.add(oneVideo(VideoJobPhase.TRANSLATING))
        VideoSubtitleBus._running.value = true
        try {
            app("3-video-busy-models", "models")
        } finally {
            VideoSubtitleBus._running.value = false
            store.jobs.value.forEach { store.remove(it.id) }
        }
    }

    @Test
    fun videoPaused() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val store = VideoSubtitleBus.store
        store.add(oneVideo(VideoJobPhase.PAUSED).copy(heat = null, etaMs = null))
        try {
            app("3-video-paused", "video")
        } finally {
            store.jobs.value.forEach { store.remove(it.id) }
        }
    }

    /** 看全部內容：翻好的和等著翻的。 */
    @Test
    fun videoTranscript() = transcript(0)

    /** 換模型重翻：選模型的面板。 */
    @Test
    fun videoRetranslate() = transcript(1)

    /** 匯出字幕：選組合。 */
    @Test
    fun videoExport() = transcript(3)

    /** 重翻之後和舊的對照。 */
    @Test
    fun videoCompare() = transcript(2)

    private fun transcript(step: Int) {
        val store = VideoSubtitleBus.store
        val job = oneVideo(VideoJobPhase.RECOGNIZING)
        store.add(job)
        val lines = listOf(
            "今日は京都の嵐山に来ています" to "今天來到京都的嵐山", "すごい人ですね" to "人真多呢", "平日なのに" to "明明是平日",
            "まずは竹林の小径を" to "首先走竹林小徑", "こちらが名物のだし巻き卵です。" to "這是招牌的高湯蛋捲。", "ふわふわで、出汁の香りがすごい。" to "口感鬆軟，高湯的香氣很濃。",
        )
        repeat(30) { i ->
            val (ja, zh) = lines[i % lines.size]
            store.appendSegment("v", tw.jptranslator.engine.video.RecognizedSegment(i * 4000L, i * 4000L + 3000, ja))
            if (i < 27) store.appendTranslation("v", tw.jptranslator.engine.video.TranslatedLine(i + 1, ja, zh))
        }
        try {
            if (step == 0) {
                shot("3-video-transcript", before = { Thread.sleep(500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500) }) {
                    VideoTranscriptPage(job) {}
                }
                return
            }
            fakeModels("hy-mt3-1.8b", "hy-mt3-7b", "galtransl-v4-4b", "sakura-14b-v2", "sensevoice", "haas-ja-v1.5")
            store.add(job)
            store.update("v") { it.copy(phase = VideoJobPhase.PAUSED, recognizedCount = 30, totalCues = 30, translatedCues = 27, translatorName = "Hy-MT3 7B・CPU") }
            if (step == 1) return shot("3-video-retranslate") { tw.jptranslator.ui.subtitles.RetranslateContent(store.get("v")!!) {} }
            val again = store.retranslate("v", "galtransl-v4-4b", null, all = true)!!
            repeat(20) { i ->
                val (ja, zh) = lines[i % lines.size]
                store.appendTranslation("v", tw.jptranslator.engine.video.TranslatedLine(i + 1, ja, if (i % 3 == 0) zh else "$zh（新）"))
            }
            store.update("v") { it.copy(phase = VideoJobPhase.PAUSED, translatedCues = 20, translatorName = "GalTransl v4 4B・NPU") }
            if (step == 3) {
                store.update("v") {
                    it.copy(
                        phase = VideoJobPhase.DONE, recognitionProgress = 1f,
                        options = it.options.copy(outputMode = tw.jptranslator.engine.video.SrtMode.SOURCE_FIRST),
                        outputs = listOf(
                            SavedSubtitle(SubtitleKind.BILINGUAL, "旅番組_京都の朝ごはん.srt", "/x", "content://y", "內部儲存空間/Movies/a.srt", true, "日文＋GalTransl v4 4B"),
                            SavedSubtitle(SubtitleKind.ZH, "旅番組_京都の朝ごはん.Hy-MT3 7B.srt", "/x", "content://z", "內部儲存空間/Movies/b.srt", true, "Hy-MT3 7B", extra = true),
                        ),
                    )
                }
                return shot("3-video-export", before = { Thread.sleep(500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500) }) {
                    tw.jptranslator.ui.subtitles.ExportContent(store.get("v")!!)
                }
            }
            shot("3-video-compare", before = { Thread.sleep(500); rule.waitForIdle(); rule.mainClock.advanceTimeBy(500) }) {
                VideoTranscriptPage(store.get("v")!!, compareWith = again.versions.single().id) {}
            }
        } finally {
            store.jobs.value.forEach { store.remove(it.id) }
        }
    }

    @Test
    fun speedTest() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        fun perf(gen: Int, ms: Long) = LlmPerf(199, gen, ms - 80, ms, 60, 4, 8)
        val rows = listOf(
            BenchRow(4, 1, perf(300, 9100)), BenchRow(4, 4, perf(300, 4700)), BenchRow(4, 8, perf(300, 4100)),
            BenchRow(6, 1, perf(300, 7800)), BenchRow(6, 4, perf(300, 3600)), BenchRow(6, 8, perf(300, 3300)),
            BenchRow(8, 1, perf(300, 8900)), BenchRow(8, 4, perf(300, 4400)), BenchRow(8, 8, null, "記憶體不足"),
        )
        setField(g.benchmark, "_state", BenchState(false, "Hy-MT3 1.8B", rows, null, 9, page = tw.jptranslator.engine.translate.PageCompare(8, 6, 8, 2400, 900, 3000, 400)))
        try {
            shot("5-speed-test") {
                androidx.compose.foundation.layout.Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp),
                ) { SpeedTestSection() }
            }
        } finally {
            setField(g.benchmark, "_state", BenchState())
        }
    }

    @Test
    fun subtitlesNoModel() {
        app("3-subtitles-nomodel", "subtitles")
    }

    @Test
    fun conversationEmpty() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("4-conversation", "conversation")
    }

    /** 只會日翻中的模型：左上角要看得出來它只會一個方向。 */
    @Test
    fun conversationOneWayModel() {
        fakeModels("galtransl-v4-4b", "sensevoice")
        app("4-conversation-oneway", "conversation")
    }

    @Test
    fun conversationTalking() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        val vm = ViewModelProvider(rule.activity)[ConversationViewModel::class.java]
        setField(
            vm, "_messages",
            listOf(
                Message(1, Lang.ZH, "請問這附近有推薦的拉麵店嗎？", "この近くにおすすめのラーメン屋はありますか？", "本機・Hy-MT3 1.8B", false),
                Message(2, Lang.JA, "駅の向かいにある店が人気ですよ。", "車站對面那家店很受歡迎喔。", "本機・Hy-MT3 1.8B", false),
                Message(3, Lang.ZH, "謝謝，走路大概要多久？", "", "", true),
            ),
        )
        setField(vm, "_listen", ListenState(ListenMode.JA, true, "歩いて五分くらい", 0.06f, "聆聽中…"))
        app("4-conversation-talking", "conversation")
    }

    /** 還沒下載任何模型時的相機頁：準備卡。 */
    @Test
    fun cameraNoModel() {
        app("1-camera-nomodel", "camera")
    }

    /** 畫一顆浮動按鈕：[cx]、[cy] 是圓心；靠邊時（[docked]）圓心離螢幕邊 dockDp，有一塊在畫面外面被切掉。 */
    private fun drawSeal(
        c: Canvas, screenW: Int, style: tw.jptranslator.service.BubbleStyle, right: Boolean, cy: Float,
        progress: BubbleProgress = BubbleProgress(), paused: Boolean = false, pressed: Boolean = false, cx: Float? = null,
    ) {
        val ctx = rule.activity
        val density = ctx.resources.displayMetrics.density
        val v = ScreenBubble.SealView(ctx, density)
        v.style = style
        v.paused = paused
        v.pressedNow = pressed
        v.setProgress(progress)
        // 轉圈的動畫停在固定的位置，截圖才會一樣
        v.spin.cancel()
        v.phase = 120f
        val x = cx ?: if (right) screenW - style.dockDp * density else style.dockDp * density
        v.setEdge(right, if (right) screenW - x else x)
        val size = (style.windowDp * density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, size, size)
        c.save()
        c.clipRect(0, 0, screenW, c.height)
        c.translate(x - size / 2f, cy - size / 2f)
        v.draw(c)
        c.restore()
    }

    /** 浮動按鈕的各種樣子（大小、靠邊的方式、底座、待命、暫停、找字中、翻譯中、拖曳中），和捷徑、快速設定方塊的圖示。 */
    @Test
    fun bubbleAndIcons() {
        if (dark) return
        val ctx = rule.activity
        val bmp = Bitmap.createBitmap(1080, 1560, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // 像一般 App 的畫面：上半淺色、下半深色，看按鈕在兩種畫面上都清楚
        c.drawColor(Color.rgb(246, 246, 248))
        val line = Paint().apply { color = Color.rgb(214, 216, 222) }
        for (y in 30 until 500 step 44) c.drawRect(60f, y.toFloat(), 1020f, y + 18f, line)
        c.drawRect(0f, 520f, 1080f, 1020f, Paint().apply { color = Color.rgb(28, 30, 38) })
        line.color = Color.rgb(70, 74, 86)
        for (y in 550 until 1000 step 44) c.drawRect(60f, y.toFloat(), 1020f, y + 18f, line)

        val std = tw.jptranslator.service.BubbleStyle()
        val holder = std.copy(tuck = tw.jptranslator.core.BubbleTuck.NONE, holder = true)
        // 淺色畫面（預設：中、吃進一點、沒有底座）：右邊閒著、左邊翻譯中（剩 5 句）；暫停、辨識文字中；有底座的兩種
        drawSeal(c, 1080, std, right = true, cy = 90f)
        drawSeal(c, 1080, std, right = false, cy = 90f, progress = BubbleProgress(done = 3, total = 8))
        drawSeal(c, 1080, std, right = true, cy = 250f, paused = true)
        drawSeal(c, 1080, std, right = false, cy = 250f, progress = BubbleProgress(ocr = true))
        drawSeal(c, 1080, holder, right = true, cy = 420f)
        drawSeal(c, 1080, std.copy(holder = true), right = false, cy = 420f, progress = BubbleProgress(done = 5, total = 8))
        drawSeal(c, 1080, std, right = true, cy = 250f, pressed = true, cx = 540f)
        // 深色畫面：預設、小＋吃進多一點、大＋整顆露出、有底座＋吃進多一點
        drawSeal(c, 1080, std, right = false, cy = 600f)
        drawSeal(c, 1080, std, right = true, cy = 600f, progress = BubbleProgress(done = 6, total = 8))
        drawSeal(c, 1080, std.copy(sealDp = 50f, tuck = tw.jptranslator.core.BubbleTuck.MORE), right = false, cy = 770f)
        drawSeal(c, 1080, std.copy(sealDp = 70f, tuck = tw.jptranslator.core.BubbleTuck.NONE), right = true, cy = 770f)
        drawSeal(c, 1080, std.copy(tuck = tw.jptranslator.core.BubbleTuck.MORE, holder = true), right = false, cy = 930f)
        drawSeal(c, 1080, std, right = true, cy = 930f, pressed = true)
        drawSeal(c, 1080, std, right = false, cy = 770f, progress = BubbleProgress(ocr = true), cx = 540f)
        var x = 60f
        val icons = listOf(
            R.drawable.ic_shortcut_screen, R.drawable.ic_shortcut_subtitles, R.drawable.ic_shortcut_camera,
            R.drawable.ic_shortcut_conversation, R.drawable.ic_tile_screen, R.drawable.ic_tile_subtitles,
        )
        for (id in icons) {
            val d = ctx.getDrawable(id)!!
            d.setBounds(x.toInt(), 1080, x.toInt() + 144, 1224)
            d.draw(c)
            x += 170f
        }
        // App 圖示：背景和前景疊起來（實際上桌面還會再裁成圓形或圓角方形）
        for (id in listOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground)) {
            val d = ctx.getDrawable(id)!!
            d.setBounds(60, 1300, 60 + 200, 1300 + 200)
            d.draw(c)
        }
        File(out, "8-bubble-icons.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * 拖曳浮動按鈕時的提示：從右邊往內拉出來（還不夠遠、夠遠了放開就開選單、有底座時、不顯示文字時）、
     * 拉過中間（會吸到左邊）、拖到 ✕ 上面；以及選單。
     */
    @Test
    fun bubbleDragAndMenu() {
        if (dark) return
        val ctx = rule.activity
        val density = ctx.resources.displayMetrics.density
        val w = 1080
        val h = 2340
        val panels = 8
        val bmp = Bitmap.createBitmap(w * panels + 30 * (panels - 1), h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(128, 128, 128))
        val style = tw.jptranslator.service.BubbleStyle()
        val safe = Rect(0, 80, w, h - 130)
        val closeY = h - 130 - 64 * density
        fun app(left: Float) {
            c.save()
            c.translate(left, 0f)
            c.clipRect(0, 0, w, h)
            c.drawColor(Color.rgb(246, 246, 248))
            val bar = Paint().apply { color = Color.rgb(33, 45, 78) }
            c.drawRect(0f, 0f, w.toFloat(), 220f, bar)
            val line = Paint().apply { color = Color.rgb(214, 216, 222) }
            for (y in 300 until h - 200 step 70) c.drawRect(60f, y.toFloat(), (w - 60 - (y * 7) % 300).toFloat(), y + 26f, line)
            c.restore()
        }
        val dockX = w - style.dockDp * density
        val dockY = 1100f
        // 每一格：按鈕在哪、拉出來的狀態、要吸到哪一邊、是不是在 ✕ 上面、樣子
        data class Frame(
            val cx: Float, val cy: Float, val tether: ScreenBubble.DragLayerView.Tether?, val right: Boolean, val hot: Boolean,
            val style: tw.jptranslator.service.BubbleStyle,
        )
        val pulling = ScreenBubble.DragLayerView.Tether(fromRight = true, armed = false)
        val armed = ScreenBubble.DragLayerView.Tether(fromRight = true, armed = true)
        val frames = listOf(
            Frame(dockX - 40 * density, dockY + 10f, pulling, true, false, style),
            Frame(dockX - 120 * density, dockY + 60f, armed, true, false, style),
            Frame(dockX - 120 * density, dockY + 60f, armed, true, false, style.copy(holder = true)),
            Frame(dockX - 120 * density, dockY + 60f, armed, true, false, style.copy(hints = false)),
            Frame(380f, 1400f, null, false, false, style),
            Frame(w / 2f, closeY, null, false, true, style),
        )
        for ((i, f) in frames.withIndex()) {
            val left = i * (w + 30f)
            app(left)
            val layer = ScreenBubble.DragLayerView(ctx, density)
            layer.style = f.style
            layer.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            layer.layout(0, 0, w, h)
            layer.set(safe, f.cx, f.cy, f.right, f.tether, closeX = w / 2f, closeY = closeY, hot = f.hot)
            c.save()
            c.translate(left, 0f)
            c.clipRect(0, 0, w, h)
            // 真的視窗最多 80% 不透明
            c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), 204)
            layer.draw(c)
            c.restore()
            drawSeal(c, w, f.style, right = f.right, cy = f.cy, pressed = true, cx = f.cx)
            c.restore()
        }
        // 選單：靠在右邊的按鈕，拉出來放開（或長按）叫出來
        run {
            val left = 6 * (w + 30f)
            app(left)
            c.save()
            c.translate(left, 0f)
            c.clipRect(0, 0, w, h)
            drawSeal(c, w, style, right = true, cy = dockY)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { color = Color.argb(70, 0, 0, 0) })
            val card = ScreenBubble.menuCard(ctx, density, tw.jptranslator.core.ScreenMode.TAP_HOLD) {}
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val gap = 8 * density
            val sealR = style.windowDp * density / 2f
            c.translate(dockX - sealR - gap - card.measuredWidth, dockY - card.measuredHeight / 2f)
            card.draw(c)
            c.restore()
        }
        // 手機變熱的提醒：靠在右邊的按鈕旁邊
        run {
            val left = 7 * (w + 30f)
            app(left)
            c.save()
            c.translate(left, 0f)
            c.clipRect(0, 0, w, h)
            drawSeal(c, w, style, right = true, cy = dockY, paused = true)
            val card = ScreenBubble.noticeCard(
                ctx, density, "手機很熱", "即時翻譯先暫停了，降溫後會自動繼續。建議先結束螢幕翻譯，讓手機降溫。", "結束螢幕翻譯",
                onAction = {}, onClose = {},
            )
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val gap = 8 * density
            val sealR = style.windowDp * density / 2f
            c.translate(dockX - sealR - gap - card.measuredWidth, dockY - card.measuredHeight / 2f)
            card.draw(c)
            c.restore()
        }
        File(out, "8b-bubble-drag-menu.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * 譯文的樣子：左邊是原本的畫面；中間是即時／點一下翻譯（最多 80% 不透明，底下隱約看得到原文）；
     * 右邊是按住翻譯（暫停的畫面，完全蓋住）。譯文用原文的底色和字色。
     */
    @Test
    fun translationLooksLikeTheOriginal() {
        if (dark) return
        val ctx = rule.activity
        val w = 1080
        val h = 1400
        val screen = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(screen)
        c.drawColor(Color.WHITE)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT }
        class Found(val box: Rect, val lines: List<Rect>, val translation: String)
        val boxes = ArrayList<Found>()
        fun write(lines: List<String>, x: Float, y: Float, size: Float, color: Int, translation: String) {
            text.textSize = size
            text.color = color
            val all = Rect()
            val each = ArrayList<Rect>()
            lines.forEachIndexed { i, s ->
                val by = y + i * size * 1.35f
                c.drawText(s, x, by, text)
                val r = Rect()
                text.getTextBounds(s, 0, s.length, r)
                r.offset(x.toInt(), by.toInt())
                // 文字辨識找到的框比字大一點點
                each += Rect(r).apply { inset(-4, -4) }
                if (i == 0) all.set(r) else all.union(r)
            }
            all.inset(-4, -4)
            boxes += Found(all, each, translation)
        }
        // 上方的標題列（深底白字）
        c.drawRect(0f, 0f, w.toFloat(), 170f, Paint().apply { color = Color.rgb(31, 42, 68) })
        write(listOf("おすすめの観光地"), 48f, 110f, 54f, Color.WHITE, "推薦的觀光景點")
        // 聊天的對話框（淺灰底黑字、綠底黑字）
        val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
        bubble.color = Color.rgb(236, 236, 236)
        c.drawRoundRect(40f, 220f, 800f, 420f, 36f, 36f, bubble)
        // 兩行的原文、譯文比較短：字不會放得比原文大
        write(listOf("明日の朝9時に駅で", "待ち合わせしましょう"), 76f, 300f, 46f, Color.rgb(20, 20, 20), "明早9點車站見")
        bubble.color = Color.rgb(141, 224, 138)
        c.drawRoundRect(420f, 460f, 1040f, 580f, 36f, 36f, bubble)
        write(listOf("了解です！楽しみ！"), 456f, 538f, 46f, Color.rgb(20, 20, 20), "了解！好期待！")
        // 黃色的按鈕（咖啡色字）
        bubble.color = Color.rgb(246, 196, 69)
        c.drawRoundRect(40f, 640f, 560f, 760f, 60f, 60f, bubble)
        write(listOf("今すぐ予約する"), 110f, 718f, 48f, Color.rgb(90, 58, 0), "立即預約")
        // 照片上的白字（字幕）
        val photo = Paint().apply {
            shader = android.graphics.LinearGradient(0f, 820f, w.toFloat(), 1400f, Color.rgb(40, 70, 140), Color.rgb(120, 50, 110), android.graphics.Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 820f, w.toFloat(), 1400f, photo)
        // 照片裡的東西：光點、柱子（看得出背景有沒有跟著霧化）
        val deco = Paint(Paint.ANTI_ALIAS_FLAG)
        for (k in 0 until 9) {
            deco.color = Color.argb(150, 90 + k * 12, 60 + k * 9, 60)
            c.drawCircle(80f + k * 120f, 1010f + (k * 53 % 270), 46f + k * 5, deco)
        }
        deco.color = Color.rgb(28, 40, 60)
        for (k in 0 until 5) c.drawRect(90f + k * 210f, 1130f, 130f + k * 210f, 1400f, deco)
        write(listOf("ここから先は立入禁止です"), 150f, 1250f, 56f, Color.WHITE, "前方禁止進入")
        write(listOf("夏の終わりの花火大会"), 120f, 940f, 62f, Color.rgb(255, 236, 150), "夏末的煙火大會")

        // 和服務裡用同一支取樣
        fun inkOf(f: Found) = tw.jptranslator.engine.vision.InkSampler.sample(
            screen, tw.jptranslator.engine.ocr.OcrBlock("", f.box, f.lines, true),
        )
        val items = boxes.map { f -> tw.jptranslator.service.OverlayItem(f.box, f.translation, inkOf(f)) }

        val outBmp = Bitmap.createBitmap(w * 3 + 60, h, Bitmap.Config.ARGB_8888)
        val o = Canvas(outBmp)
        o.drawColor(Color.rgb(128, 128, 128))
        o.drawBitmap(screen, 0f, 0f, null)
        val view = tw.jptranslator.service.ScreenOverlayView(ctx)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        // 中間：原本的畫面上蓋一層 80% 不透明的譯文
        view.setContent(null, items)
        o.save()
        o.translate(w + 30f, 0f)
        o.drawBitmap(screen, 0f, 0f, null)
        o.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), 204)
        view.draw(o)
        o.restore()
        o.restore()
        // 右邊：按住翻譯，暫停的畫面上直接畫
        view.setContent(screen, items)
        o.save()
        o.translate(2 * (w + 30f), 0f)
        view.draw(o)
        o.restore()
        File(out, "9-translation-look.png").outputStream().use { outBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 漫畫的直排對話框：左邊是原本的樣子，右邊是譯文也直排蓋上去（按住翻譯的樣子）。 */
    @Test
    fun mangaVerticalTranslation() {
        if (dark) return
        val ctx = rule.activity
        val w = 1080
        val h = 1300
        val page = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(page)
        // 網點背景、粗框的格子，像漫畫的一頁
        c.drawColor(Color.rgb(250, 250, 250))
        val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(190, 190, 190) }
        for (y in 0 until h step 14) for (x in (if (y / 14 % 2 == 0) 0 else 7) until w step 14) c.drawCircle(x.toFloat(), y.toFloat(), 2.2f, dots)
        val frame = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 8f; color = Color.BLACK }
        c.drawRect(20f, 20f, 1060f, 640f, frame)
        c.drawRect(20f, 660f, 520f, 1280f, frame)
        c.drawRect(540f, 660f, 1060f, 1280f, frame)
        val bubbleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val bubbleLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.BLACK }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(15, 15, 15); textAlign = Paint.Align.CENTER }
        class Found(val box: Rect, val lines: List<Rect>, val translation: String)
        val found = ArrayList<Found>()
        /** 一個對話框：直排的欄由右往左寫。 */
        fun bubble(cx: Float, cy: Float, rx: Float, ry: Float, columns: List<String>, size: Float, translation: String) {
            c.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, bubbleFill)
            c.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, bubbleLine)
            text.textSize = size
            val gap = size * 0.35f
            val total = columns.size * size + (columns.size - 1) * gap
            val longest = columns.maxOf { it.length }
            val top = cy - longest * size * 1.05f / 2f
            val lines = ArrayList<Rect>()
            columns.forEachIndexed { i, col ->
                val x = cx + total / 2f - size / 2f - i * (size + gap)
                col.forEachIndexed { j, ch ->
                    val y = top + j * size * 1.05f + size * 0.88f
                    c.drawText(tw.jptranslator.engine.vision.VerticalText.vertical(ch.toString()), x, y, text)
                }
                // 文字辨識找到的一欄：比字大一點點
                lines += Rect((x - size / 2f - 4).toInt(), (top - 4).toInt(), (x + size / 2f + 4).toInt(), (top + col.length * size * 1.05f + 4).toInt())
            }
            val all = Rect(lines[0]).apply { lines.forEach { union(it) } }
            found += Found(all, lines, translation)
        }
        bubble(300f, 300f, 170f, 230f, listOf("明日の朝", "駅で待ち", "合わせね！"), 44f, "明天早上在車站碰面喔！")
        bubble(800f, 260f, 150f, 190f, listOf("本当に？", "嘘でしょ…"), 48f, "真的嗎？騙人的吧…")
        bubble(270f, 960f, 190f, 250f, listOf("この先は", "危ないから", "気をつけて", "行くんだぞ"), 40f, "前面很危險，要小心走喔。")
        bubble(800f, 960f, 150f, 200f, listOf("９時に", "来てね"), 52f, "9點來喔")

        val items = found.map { f ->
            val block = tw.jptranslator.engine.ocr.OcrBlock("", f.box, f.lines, true)
            tw.jptranslator.service.OverlayItem(f.box, f.translation, tw.jptranslator.engine.vision.InkSampler.sample(page, block))
        }
        val out = Bitmap.createBitmap(w * 2 + 30, h, Bitmap.Config.ARGB_8888)
        val o = Canvas(out)
        o.drawColor(Color.rgb(128, 128, 128))
        o.drawBitmap(page, 0f, 0f, null)
        val view = tw.jptranslator.service.ScreenOverlayView(ctx)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        view.setContent(page, items)
        o.save()
        o.translate(w + 30f, 0f)
        view.draw(o)
        o.restore()
        File(out.let { this.out }, "9b-manga-vertical.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 自我測試的四張畫面（給人看、也給電腦上的文字辨識測試用：同時存下每一塊字的位置和內容）。 */
    @Test
    fun selfTestScenes() {
        if (dark) return
        val meta = StringBuilder()
        for (id in tw.jptranslator.engine.selftest.SelfTestScenes.ids) {
            val scene = tw.jptranslator.engine.selftest.SelfTestScenes.render(id)
            File(out, "10-selftest-$id.png").outputStream().use { scene.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            for (e in scene.expected) {
                meta.append(id).append('\t').append(e.box.left).append('\t').append(e.box.top).append('\t')
                    .append(e.box.right).append('\t').append(e.box.bottom).append('\t').append(e.vertical).append('\t').append(e.text).append('\n')
            }
        }
        File(out, "10-selftest-expected.tsv").writeText(meta.toString())
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}
