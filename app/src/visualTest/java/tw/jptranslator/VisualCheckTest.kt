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
import androidx.compose.ui.test.onRoot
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
import tw.jptranslator.engine.asr.AsrStatus
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.models.ModelKind
import tw.jptranslator.service.ScreenBubble
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.ui.AppRoot
import tw.jptranslator.ui.camera.CameraUi
import tw.jptranslator.ui.camera.CameraViewModel
import tw.jptranslator.ui.common.EngineSheetContent
import tw.jptranslator.ui.conversation.ConversationViewModel
import tw.jptranslator.ui.conversation.ListenMode
import tw.jptranslator.ui.conversation.ListenState
import tw.jptranslator.ui.conversation.Message
import tw.jptranslator.ui.settings.SettingsPage
import tw.jptranslator.ui.settings.SettingsTab
import tw.jptranslator.ui.theme.JpTranslatorTheme
import java.io.File
import java.io.RandomAccessFile

/**
 * 把各個畫面畫成 PNG（淺色、深色各一份），開發介面時用眼睛檢查。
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
        val llm = g.translator.localModel()
        setField(g.llm, "_status", if (llm != null && llmReady) LlmStatus.Ready(llm.name, "", 3200, 1) else LlmStatus.Idle)
        setField(g.asr, "_status", AsrStatus.Idle)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setField(target: Any, name: String, value: T) {
        val field = target.javaClass.getDeclaredField(name).apply { isAccessible = true }
        (field.get(target) as MutableStateFlow<T>).value = value
    }

    private fun shot(name: String, content: @Composable () -> Unit) {
        val mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
        g.settings.update { it.copy(themeMode = mode) }
        rule.mainClock.autoAdvance = false
        rule.setContent { JpTranslatorTheme(mode) { Surface(Modifier.fillMaxSize()) { content() } } }
        rule.mainClock.advanceTimeBy(600)
        rule.onRoot().captureRoboImage(File(out, "$name-${if (dark) "dark" else "light"}.png").path)
    }

    /** 整個 App（含下方分頁列），停在指定的分頁。 */
    private fun app(name: String, tab: String) {
        g.settings.update { it.copy(lastTab = tab) }
        shot(name) { AppRoot(MutableStateFlow(null), MutableStateFlow(null), MutableStateFlow(null)) }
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
    fun subtitlesNoModel() {
        app("3-subtitles-nomodel", "subtitles")
    }

    @Test
    fun conversationEmpty() {
        fakeModels("hy-mt3-1.8b", "sensevoice")
        app("4-conversation", "conversation")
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

    @Test
    fun settingsModels() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-2b", "sensevoice")
        app("5-settings-models", "settings")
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

    @Test
    fun engineSheet() {
        fakeModels("hy-mt3-1.8b", "plamo-3-translate-2b", "sensevoice", "parakeet-tdt-ctc-0.6b-ja")
        check(g.models.installedModels(ModelKind.LLM).size == 2)
        shot("6-engine-sheet") { EngineSheetContent {} }
    }

    @Test
    fun noModels() {
        app("7-first-run", "camera")
    }

    /** 浮動按鈕的三種樣子（按住／即時／暫停）和捷徑、快速設定方塊的圖示。 */
    @Test
    fun bubbleAndIcons() {
        if (dark) return
        val ctx = rule.activity
        val bmp = Bitmap.createBitmap(1080, 900, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(70, 90, 120))
        var x = 60f
        for ((hold, paused) in listOf(true to false, false to false, false to true)) {
            val b = ScreenBubble(ctx, {}, {}, {}, {}, {})
            b.setMode(hold)
            b.setPaused(paused)
            val root = b.javaClass.getDeclaredField("root").apply { isAccessible = true }.get(b) as View
            root.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            c.save()
            c.translate(x, 60f)
            root.draw(c)
            c.restore()
            x += root.measuredWidth + 80f
        }
        x = 60f
        val icons = listOf(
            R.drawable.ic_shortcut_screen, R.drawable.ic_shortcut_subtitles, R.drawable.ic_shortcut_camera,
            R.drawable.ic_shortcut_conversation, R.drawable.ic_tile_screen, R.drawable.ic_tile_subtitles,
        )
        for (id in icons) {
            val d = ctx.getDrawable(id)!!
            d.setBounds(x.toInt(), 560, x.toInt() + 144, 704)
            d.draw(c)
            x += 170f
        }
        File(out, "8-bubble-icons.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}
