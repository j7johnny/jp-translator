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
import androidx.compose.runtime.CompositionLocalProvider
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
import tw.jptranslator.ui.theme.pageGround
import tw.jptranslator.core.AppStyle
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
import tw.jptranslator.ui.common.EngineSheetContent
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.ui.conversation.ConversationViewModel
import tw.jptranslator.ui.conversation.ListenMode
import tw.jptranslator.ui.conversation.ListenState
import tw.jptranslator.ui.conversation.Message
import tw.jptranslator.ui.settings.SettingsPage
import tw.jptranslator.ui.settings.SettingsTab
import tw.jptranslator.ui.theme.JpTranslatorTheme
import tw.jptranslator.ui.theme.LocalPageIndex
import java.io.File
import java.io.RandomAccessFile

/**
 * 把各個畫面畫成 PNG（淺色、深色各一份；風格用 -PvisualStyle 指定），開發介面時用眼睛檢查。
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

    /** 要畫哪一種風格：-PvisualStyle=STATION（沒指定就是和風）。每種風格的圖放在自己的資料夾。 */
    private val style = AppStyle.valueOf(System.getProperty("visualStyle") ?: "WAFU")
    private val out = File(if (style == AppStyle.WAFU) "build/visual" else "build/visual-${style.name.lowercase()}").apply { mkdirs() }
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

    private fun shot(name: String, before: () -> Unit = {}, content: @Composable () -> Unit) {
        val mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
        g.settings.update { it.copy(themeMode = mode, style = style) }
        rule.mainClock.autoAdvance = false
        rule.setContent {
            JpTranslatorTheme(mode, style) {
                // 單獨畫的頁面（不是整個 App）大多是設定分頁裡的，分頁的編號給設定那一頁的
                CompositionLocalProvider(LocalPageIndex provides 4) { Surface(Modifier.fillMaxSize()) { content() } }
            }
        }
        rule.mainClock.advanceTimeBy(600)
        before()
        rule.mainClock.advanceTimeBy(600)
        rule.onRoot().captureRoboImage(File(out, "$name-${if (dark) "dark" else "light"}.png").path)
    }

    /** 整個 App（含下方分頁列），停在指定的分頁。 */
    private fun app(name: String, tab: String, before: () -> Unit = {}) {
        // 「video」不是分頁，是字幕分頁裡的子頁：要像通知那樣用「指定分頁」打開
        val requested = if (tab == "video") "video" else null
        g.settings.update { it.copy(lastTab = if (tab == "video") "subtitles" else tab) }
        shot(name, before) { AppRoot(MutableStateFlow(null), MutableStateFlow(requested), MutableStateFlow(null)) }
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
            shot("2-screen-speed") {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().pageGround().padding(16.dp)) {
                    SpeedPanel(open = true, onToggle = {}, running = true)
                }
            }
        } finally {
            ScreenTranslateBus._timing.value = ScreenTranslateBus.Timing()
            setField<LlmPerf?>(g.llm, "_perf", null)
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
                translatedCues = 318, failedCues = 2, elapsedMs = 9 * 60_000L, asrModelName = "SenseVoice",
                outputs = listOf(SavedSubtitle(SubtitleKind.ZH, "孤独のグルメ 第3話.srt", "/x", "content://y", "內部儲存空間/Movies/孤独のグルメ 第3話.srt", true)),
                createdAt = 1, finishedAt = 2,
            ),
        )
        store.add(
            VideoJob(
                id = "b", uri = "content://x/2", displayName = "旅番組_京都の朝ごはん.mkv", phase = VideoJobPhase.TRANSLATING,
                durationMs = 47 * 60_000L, recognitionProgress = 1f, translationProgress = 0.42f, recognizedCount = 590, totalCues = 604,
                translatedCues = 254, elapsedMs = 11 * 60_000L, etaMs = 8 * 60_000L, asrModelName = "SenseVoice",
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

    @Test
    fun speedTest() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        fun perf(gen: Int, ms: Long) = LlmPerf(199, gen, ms - 80, ms, 60, 4, 8)
        val rows = listOf(
            BenchRow(4, 1, perf(300, 9100)), BenchRow(4, 4, perf(300, 4700)), BenchRow(4, 8, perf(300, 4100)),
            BenchRow(6, 1, perf(300, 7800)), BenchRow(6, 4, perf(300, 3600)), BenchRow(6, 8, perf(300, 3300)),
            BenchRow(8, 1, perf(300, 8900)), BenchRow(8, 4, perf(300, 4400)), BenchRow(8, 8, null, "記憶體不足"),
        )
        setField(g.benchmark, "_state", BenchState(false, "Hy-MT3 1.8B", rows, null, 9))
        try {
            shot("5-speed-test") {
                androidx.compose.foundation.layout.Column(
                    Modifier.pageGround().padding(16.dp).verticalScroll(rememberScrollState()),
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
                Message(1, Lang.ZH, "請問這附近有推薦的拉麵店嗎？", "この近くにおすすめのラーメン屋はありますか？", "本地・Hy-MT3 1.8B", false),
                Message(2, Lang.JA, "駅の向かいにある店が人気ですよ。", "車站對面那家店很受歡迎喔。", "本地・Hy-MT3 1.8B", false),
                Message(3, Lang.ZH, "謝謝，走路大概要多久？", "", "", true),
            ),
        )
        setField(vm, "_listen", ListenState(ListenMode.JA, true, "歩いて五分くらい", 0.06f, "聆聽中…"))
        app("4-conversation-talking", "conversation")
    }

    /** 設定 → 用途：每種用法自動挑到的模型，有的已經在記憶體裡、有的建議下載。 */
    @Test
    fun settingsUses() {
        fakeModels("hy-mt3-1.8b", "galtransl-v4-4b", "plamo-3-translate-0.8b", "sensevoice", "parakeet-tdt-ctc-0.6b-ja")
        g.settings.update { it.withPinned(UseCase.CAMERA, ModelSlot.LLM, "plamo-3-translate-0.8b") }
        setLoaded(nameOf("hy-mt3-1.8b"), nameOf("galtransl-v4-4b"))
        app("5-settings-uses", "settings")
    }

    @Test
    fun settingsModels() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-2b", "galtransl-v4-4b", "sensevoice")
        shot("5-settings-models") { SettingsTab(SettingsPage.TRANSLATE_MODELS) {} }
    }

    @Test
    fun settingsSpeech() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("5-settings-speech") { SettingsTab(SettingsPage.SPEECH_MODELS) {} }
    }

    @Test
    fun settingsGeneral() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("5-settings-general") { SettingsTab(SettingsPage.GENERAL) {} }
    }

    /** 文字辨識引擎：PP-OCRv6 已下載並選用。 */
    @Test
    fun settingsOcr() {
        fakeModels("hy-mt3-1.8b", "sensevoice", "pp-ocrv6-manga")
        shot("5-settings-ocr") { SettingsTab(SettingsPage.OCR_MODELS) {} }
    }

    /** 文字辨識引擎：還沒下載 PP-OCRv6，用內建的。 */
    @Test
    fun settingsOcrBuiltIn() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        shot("5-settings-ocr-builtin") { SettingsTab(SettingsPage.OCR_MODELS) {} }
    }

    @Test
    fun engineSheet() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-2b", "sensevoice", "parakeet-tdt-ctc-0.6b-ja")
        check(g.models.installedModels(ModelKind.LLM).size == 2)
        shot("6-engine-sheet") { EngineSheetContent(UseCase.CONVERSATION) {} }
    }

    /** 螢幕翻譯：最適合的 GalTransl 在背景載入，這段時間先用已經載入的 Hy-MT3 翻。 */
    @Test
    fun engineSheetBackgroundLoad() {
        fakeModels("hy-mt3-1.8b", "galtransl-v4-4b", "sensevoice", "pp-ocrv6-manga")
        setLoaded(nameOf("hy-mt3-1.8b"))
        setField(g.llm, "_status", LlmStatus.Loading(nameOf("galtransl-v4-4b"), nameOf("hy-mt3-1.8b"), System.currentTimeMillis() - 2300, background = true))
        shot("6-engine-sheet-screen") { EngineSheetContent(UseCase.SCREEN) {} }
    }

    @Test
    fun noModels() {
        app("7-first-run", "camera")
    }

    /** 浮動按鈕的各種樣子（待命、暫停、找字中、翻譯中、靠左）、拖曳時的目標，和捷徑、快速設定方塊的圖示。 */
    @Test
    fun bubbleAndIcons() {
        if (dark) return
        val ctx = rule.activity
        val density = ctx.resources.displayMetrics.density
        val bmp = Bitmap.createBitmap(1080, 1560, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // 像一般 App 的畫面：上半淺色、下半深色，看底座在兩種畫面上都清楚
        c.drawColor(Color.rgb(246, 246, 248))
        val line = Paint().apply { color = Color.rgb(214, 216, 222) }
        for (y in 30 until 500 step 44) c.drawRect(60f, y.toFloat(), 1020f, y + 18f, line)
        c.drawRect(0f, 520f, 1080f, 1020f, Paint().apply { color = Color.rgb(28, 30, 38) })
        line.color = Color.rgb(70, 74, 86)
        for (y in 550 until 1000 step 44) c.drawRect(60f, y.toFloat(), 1020f, y + 18f, line)

        fun seal(right: Boolean, top: Float, progress: BubbleProgress = BubbleProgress(), paused: Boolean = false, docked: Boolean = true, pressed: Boolean = false, left: Float? = null) {
            val v = ScreenBubble.SealView(ctx, density)
            v.onRight = right
            v.paused = paused
            v.docked = docked
            v.pressedNow = pressed
            v.setProgress(progress)
            // 轉圈的動畫停在固定的位置，截圖才會一樣
            v.spin.cancel()
            v.phase = 120f
            val size = (ScreenBubble.SealView.WIDTH_DP * density).toInt()
            v.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, size, size)
            c.save()
            c.translate(left ?: if (right) 1080f - size else 0f, top)
            v.draw(c)
            c.restore()
        }
        // 淺色畫面：右邊閒著、左邊翻譯中（剩 5 句）；暫停、辨識文字中；拖曳中（離開底座）
        seal(right = true, top = 30f)
        seal(right = false, top = 30f, progress = BubbleProgress(done = 3, total = 8))
        seal(right = true, top = 280f, paused = true)
        seal(right = false, top = 280f, progress = BubbleProgress(ocr = true))
        seal(right = true, top = 150f, docked = false, pressed = true, left = 430f)
        // 深色畫面
        seal(right = false, top = 550f)
        seal(right = true, top = 550f, progress = BubbleProgress(done = 6, total = 8))
        seal(right = false, top = 790f, pressed = true)
        seal(right = true, top = 790f, docked = false, left = 640f)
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

    /** 拖曳浮動按鈕時：兩邊會吸過去的底座、下方的 ✕（左：還沒碰到，右：拖到 ✕ 上面）；以及選單。 */
    @Test
    fun bubbleDragAndMenu() {
        if (dark) return
        val ctx = rule.activity
        val density = ctx.resources.displayMetrics.density
        val w = 1080
        val h = 2340
        val bmp = Bitmap.createBitmap(w * 3 + 60, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(128, 128, 128))
        val size = (ScreenBubble.SealView.WIDTH_DP * density).toInt()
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
        fun seal(left: Float, x: Float, y: Float, right: Boolean, docked: Boolean, pressed: Boolean) {
            val v = ScreenBubble.SealView(ctx, density)
            v.onRight = right
            v.docked = docked
            v.pressedNow = pressed
            v.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, size, size)
            c.save()
            c.translate(left + x, y)
            v.draw(c)
            c.restore()
        }
        val safe = Rect(0, 80, w, h - 130)
        for ((i, hot) in listOf(false, true).withIndex()) {
            val left = i * (w + 30f)
            app(left)
            val sealX = if (hot) w / 2f - size / 2f else 640f
            val sealY = if (hot) h - 130 - 64 * density - size / 2f else 1100f
            val layer = ScreenBubble.DragLayerView(ctx, density)
            layer.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            layer.layout(0, 0, w, h)
            layer.set(safe, sealY + size / 2f, nearRight = sealX + size / 2 > w / 2, closeX = w / 2f, closeY = h - 130 - 64 * density, hot = hot)
            c.save()
            c.translate(left, 0f)
            c.clipRect(0, 0, w, h)
            // 真的視窗最多 80% 不透明
            c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), 204)
            layer.draw(c)
            c.restore()
            c.restore()
            seal(left, sealX, sealY, right = true, docked = false, pressed = true)
        }
        // 選單：坐在右邊底座上的按鈕，往內側甩一下（或長按）叫出來
        run {
            val left = 2 * (w + 30f)
            app(left)
            val sealY = 1250f
            c.save()
            c.translate(left, 0f)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { color = Color.argb(70, 0, 0, 0) })
            val card = ScreenBubble.menuCard(ctx, density, tw.jptranslator.core.ScreenMode.TAP_HOLD) {}
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val gap = 8 * density
            c.translate(w - size - gap - card.measuredWidth, (sealY + size / 2f - card.measuredHeight / 2f))
            card.draw(c)
            c.restore()
            seal(left, (w - size).toFloat(), sealY, right = true, docked = true, pressed = false)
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
        val boxes = ArrayList<Pair<Rect, String>>()
        fun write(lines: List<String>, x: Float, y: Float, size: Float, color: Int, translation: String) {
            text.textSize = size
            text.color = color
            val all = Rect()
            lines.forEachIndexed { i, s ->
                val by = y + i * size * 1.35f
                c.drawText(s, x, by, text)
                val r = Rect()
                text.getTextBounds(s, 0, s.length, r)
                r.offset(x.toInt(), by.toInt())
                if (i == 0) all.set(r) else all.union(r)
            }
            // 文字辨識找到的框比字大一點點
            all.inset(-4, -4)
            boxes += all to translation
        }
        // 上方的標題列（深底白字）
        c.drawRect(0f, 0f, w.toFloat(), 170f, Paint().apply { color = Color.rgb(31, 42, 68) })
        write(listOf("おすすめの観光地"), 48f, 110f, 54f, Color.WHITE, "推薦的觀光景點")
        // 聊天的對話框（淺灰底黑字、綠底黑字）
        val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
        bubble.color = Color.rgb(236, 236, 236)
        c.drawRoundRect(40f, 220f, 800f, 420f, 36f, 36f, bubble)
        write(listOf("明日の朝9時に駅で", "待ち合わせしましょう"), 76f, 300f, 46f, Color.rgb(20, 20, 20), "明天早上9點在車站碰面吧")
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
        write(listOf("ここから先は立入禁止です"), 150f, 1250f, 56f, Color.WHITE, "前方禁止進入")

        // 和服務裡一樣：框外面一圈當底色、框裡的筆畫當字色
        fun inkOf(r: Rect): tw.jptranslator.engine.vision.TextInk? {
            val box = tw.jptranslator.engine.vision.Box(r.left, r.top, r.right, r.bottom)
            val region = box.inflate(6).clip(w, h)
            val px = IntArray(region.width * region.height)
            screen.getPixels(px, 0, region.width, region.left, region.top, region.width, region.height)
            return tw.jptranslator.engine.vision.TextInk.sample(
                px, region.width,
                tw.jptranslator.engine.vision.Box(box.left - region.left, box.top - region.top, box.right - region.left, box.bottom - region.top),
            )
        }
        val items = boxes.map { (r, t) -> tw.jptranslator.service.OverlayItem(r, t, inkOf(r)) }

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

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}
