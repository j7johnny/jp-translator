package tw.jptranslator

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSettings
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.engine.cloud.SignItem
import tw.jptranslator.engine.cloud.SignResult
import tw.jptranslator.engine.llm.LlmPerf
import tw.jptranslator.engine.ocr.OcrTiming
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.service.BubbleStyle
import tw.jptranslator.service.ScreenBubble
import tw.jptranslator.service.OverlayRenderer
import tw.jptranslator.service.ScreenOverlayView
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.ui.camera.CameraActions
import tw.jptranslator.ui.camera.CameraDebug
import tw.jptranslator.ui.camera.CameraListContent
import tw.jptranslator.ui.camera.CameraNote
import tw.jptranslator.ui.camera.CameraPage
import tw.jptranslator.ui.camera.CameraUi
import tw.jptranslator.ui.camera.CameraViewModel
import tw.jptranslator.ui.camera.CameraHelpContent
import tw.jptranslator.ui.camera.CloudKeyHelpContent
import tw.jptranslator.ui.camera.CloudPhoto
import tw.jptranslator.ui.camera.Sentence
import tw.jptranslator.ui.camera.SentenceDialog
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.nav.Tab
import tw.jptranslator.ui.screen.BubbleLook
import tw.jptranslator.ui.screen.BubbleLookContent
import tw.jptranslator.ui.screen.PreviewBackdrop
import tw.jptranslator.ui.screen.ScreenHelpContent
import tw.jptranslator.ui.screen.ScreenPage
import tw.jptranslator.ui.screen.ScreenPageState
import tw.jptranslator.ui.screen.ScreenPermissionPage
import tw.jptranslator.ui.screen.SpeedPanel
import tw.jptranslator.ui.screen.StartStep
import tw.jptranslator.ui.screen.TrialState
import tw.jptranslator.ui.screen.lookSummary
import tw.jptranslator.ui.screen.screenPermissionNeeds

/** S3 相機、S4 螢幕（含浮動按鈕的選單、譯文疊圖）。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualCameraScreenTest(dark: Boolean) : VisualBase(dark) {

    // ── S3 相機 ──────────────────────────────────────────────────

    /** 相機頁在底部導覽上面那一塊的大小（1080×2100）：即時模式的座標就是畫面上的像素。 */
    private val liveH = 2100

    private fun liveUi(scene: Scene) = CameraUi(liveItems = scene.liveItems(), liveInks = scene.inks(), translations = scene.translations())

    /** 即時畫面：相機開不起來，用一張假的畫面當底（[CameraPage] 的 backdrop）。 */
    private fun live(
        name: String,
        scene: Scene,
        holdMode: Boolean = false,
        cloudReady: Boolean = false,
        debug: CameraDebug = CameraDebug(),
        ui: CameraUi = liveUi(scene),
        note: CameraNote? = null,
    ) = shell(name, Tab.CAMERA) {
        CameraPage(ui, holdMode = holdMode, cloudReady = cloudReady, actions = CameraActions(), debug = debug, backdrop = scene.bitmap, note = note)
    }

    @Test
    fun cameraLive() {
        standardModels()
        live("S3-camera-live", Scene.menu(1080, liveH))
    }

    /** 深底淺字：譯文要跟著用淺色的字。 */
    @Test
    fun cameraLiveNight() {
        standardModels()
        live("S3-camera-live-night", Scene.night(1080, liveH))
    }

    /** 背景很花：霧要蓋得住原文。 */
    @Test
    fun cameraLiveBusy() {
        standardModels()
        live("S3-camera-live-busy", Scene.busy(1080, liveH), cloudReady = true)
    }

    /** 「按住才翻」：還沒按，畫面上沒有譯文。 */
    @Test
    fun cameraLiveHold() {
        standardModels()
        val scene = Scene.menu(1080, liveH)
        live("S3-camera-live-hold", scene, holdMode = true, ui = CameraUi())
    }

    /** 暫時的訊息在左上角，不蓋住下面的快門那一排。 */
    @Test
    fun cameraNote() {
        standardModels()
        val scene = Scene.menu(1080, liveH)
        live(
            "S3-camera-note", scene, holdMode = true, ui = CameraUi(),
            note = CameraNote("改成按住才翻：按住快門才辨識和翻譯，比較省電"),
        )
    }

    /** 專業模式加上訊息：引擎、除錯資訊、訊息都縮在左上角。 */
    @Test
    fun cameraProNote() {
        standardModels()
        pro()
        live(
            "S3-camera-pro-note", Scene.menu(1080, liveH),
            debug = CameraDebug(
                ocr = OcrTiming("PP-OCRv6 漫畫版・CPU", 212, 88, 124, 5),
                round = BlockTranslator.Round(5, 640, 2100),
                translator = "Hy-MT3 1.8B・CPU",
                overlayMs = 6.4f,
                overlayCount = 5,
                counts = TranslationMemory.Counts(2, 3, 0),
            ),
            note = CameraNote("已存到相簿", "查看") {},
        )
    }

    /** 還沒下載模型：浮在畫面上的提示。 */
    @Test
    fun cameraNoModel() = live("S3-camera-nomodel", Scene.menu(1080, liveH), ui = CameraUi())

    /** 專業模式：語言晶片下面多一塊除錯資訊，右上有引擎晶片。 */
    @Test
    fun cameraPro() {
        standardModels()
        pro()
        live(
            "S3-camera-pro", Scene.menu(1080, liveH),
            debug = CameraDebug(
                ocr = OcrTiming("PP-OCRv6 漫畫版・CPU", 212, 88, 124, 5),
                round = BlockTranslator.Round(5, 640, 2100),
                translator = "Hy-MT3 1.8B・CPU",
                overlayMs = 6.4f,
                overlayCount = 5,
                counts = TranslationMemory.Counts(2, 3, 0),
            ),
        )
    }

    private val cameraVm get() = ViewModelProvider(rule.activity)[CameraViewModel::class.java]

    private fun frozenUi(scene: Scene, analyzing: Boolean = false, translated: Int = Int.MAX_VALUE) = CameraUi(
        frozen = scene.bitmap,
        frozenBlocks = scene.blocks(),
        frozenInks = scene.inks(),
        translations = scene.translations().entries.take(translated).associate { it.key to it.value },
        analyzing = analyzing,
    )

    /** 定格（拍下來或從相簿選的）：整個 App 一起畫，下面是「存成圖片、回到即時、雲端精翻」。 */
    private fun frozen(name: String, scene: Scene, ui: CameraUi = frozenUi(scene)) {
        setField(cameraVm, "_ui", ui)
        try {
            app(name, "camera")
        } finally {
            setField(cameraVm, "_ui", CameraUi())
        }
    }

    @Test
    fun cameraFrozen() {
        standardModels()
        frozen("S3-camera-frozen", Scene.menu())
    }

    @Test
    fun cameraFrozenNight() {
        standardModels()
        frozen("S3-camera-frozen-night", Scene.night())
    }

    @Test
    fun cameraFrozenBusy() {
        standardModels()
        frozen("S3-camera-frozen-busy", Scene.busy())
    }

    /** 直排的漫畫：譯文也要直排。 */
    @Test
    fun cameraFrozenManga() {
        standardModels()
        frozen("S3-camera-frozen-manga", Scene.manga())
    }

    /** 還在翻：只翻好前兩句。 */
    @Test
    fun cameraFrozenTranslating() {
        standardModels()
        val scene = Scene.menu()
        frozen("S3-camera-frozen-translating", scene, frozenUi(scene, analyzing = true, translated = 2))
    }

    /** 逐句清單。 */
    @Test
    fun cameraList() {
        val scene = Scene.menu()
        val copied = mutableListOf<String>()
        sheet("S3-camera-list") { CameraListContent(frozenUi(scene, translated = 4), onPick = {}, onCopy = copied::add, onCopyAll = copied::add, onRetry = {}) }
        // 複製的是原文和譯文一起
        rule.onAllNodesWithContentDescription("複製這一句的原文和譯文")[0].performClick()
        rule.onNodeWithContentDescription("複製全部原文和譯文").performClick()
        assertEquals(2, copied[0].lines().size)
        assertEquals(4, copied[1].split("\n\n").size)
        assertTrue(copied[1].startsWith(copied[0] + "\n\n"))
    }

    /** 放大一句：右上角可以複製（原文和譯文一起）、朗讀。 */
    @Test
    fun cameraSentence() {
        var copied = ""
        shot("S3-camera-sentence", screen = true) {
            SentenceDialog(Sentence("今日推薦", Lang.ZH, "本日のおすすめ", Lang.JA), onCopy = { copied = it }, onDismiss = {})
        }
        rule.onNodeWithContentDescription("複製這一句的原文和譯文").performClick()
        assertEquals("本日のおすすめ\n今日推薦", copied)
    }

    /** 雲端精翻的結果：多了情境說明、讀音和補充。 */
    @Test
    fun cameraListCloud() {
        val scene = Scene.menu()
        val cloud = CloudPhoto(
            SignResult(
                "餐廳門口的今日菜單看板",
                "今天推薦天婦羅定食和綜合生魚片，最後點餐時間是 21:30。",
                listOf(
                    SignItem("本日のおすすめ", "ほんじつのおすすめ", "今日推薦", "", 150, 240, 760, 340),
                    SignItem("天ぷら定食　1,200円", "てんぷらていしょく", "天婦羅定食　1,200 日圓", "炸蝦、炸蔬菜配白飯和味噌湯；價格通常含稅。", 150, 460, 800, 540),
                    SignItem("刺身盛り合わせ　1,800円", "さしみもりあわせ", "綜合生魚片　1,800 日圓", "當日的幾種生魚片拼盤。", 150, 620, 880, 700),
                    SignItem("ラストオーダー 21:30", "", "最後點餐 21:30", "", 150, 1040, 780, 1120),
                ),
            ),
            1080, 1440,
        )
        sheet("S3-camera-list-cloud") { CameraListContent(frozenUi(scene).copy(cloud = cloud), onPick = {}, onCopy = {}, onCopyAll = {}, onRetry = {}) }
    }

    /** 沒有相機權限：整頁只做引導，下面可以改從相簿選。 */
    @Test
    fun cameraNoPermission() {
        standardModels()
        app("S3-camera-nopermission", "camera")
    }

    /** 沒設定雲端金鑰時按了「雲端精翻」：說明為什麼不能用。 */
    @Test
    fun cameraHelp() = sheet("S3-camera-help") { CameraHelpContent() }

    @Test
    fun cameraHelpOpen() = sheet("S3-camera-help-open") { CameraHelpContent(expanded = setOf(0, 1)) }

    @Test
    fun cameraCloudHelp() = sheet("S3-camera-cloud-help") { CloudKeyHelpContent(onDismiss = {}, onSettings = {}) }

    // ── S4 螢幕 ──────────────────────────────────────────────────

    private fun allowScreen() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(rule.activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun screenIdle() {
        standardModels()
        allowScreen()
        app("S4-screen-idle", "screen")
    }

    @Test
    fun screenRunning() {
        standardModels()
        allowScreen()
        ScreenTranslateBus._running.value = true
        ScreenTranslateBus._status.value = "即時翻譯中：畫面停下來就會翻"
        app("S4-screen-running", "screen")
    }

    /** 執行中但有狀況（服務回報的不是平常那幾句）。 */
    @Test
    fun screenTrouble() {
        standardModels()
        allowScreen()
        ScreenTranslateBus._running.value = true
        ScreenTranslateBus._status.value = "手機很熱，即時翻譯先暫停了。降溫後會自動繼續"
        app("S4-screen-trouble", "screen")
    }

    /** 暫停中、通知被關掉、字幕正在擷取聲音：幾種提醒一起出現時排不排得下。 */
    @Test
    fun screenRunningNotices() {
        standardModels()
        shell("S4-screen-running-notices", Tab.SCREEN, running = setOf(Tab.SCREEN, Tab.SUBTITLES)) {
            ScreenPage(
                ScreenPageState(
                    mode = ScreenMode.TAP_HOLD, running = true, status = "即時翻譯已暫停：點一下浮動按鈕繼續",
                    look = lookSummary(g.settings.current.bubbleSize, g.settings.current.bubbleTuck),
                    notifyMissing = true, subtitlesRunning = true,
                ),
            )
        }
    }

    /** 權限還沒給：引導。 */
    @Test
    fun screenPermission() {
        standardModels()
        app("S4-screen-permission", "screen")
    }

    /** 給了一項、還差一項。 */
    @Test
    fun screenPermissionHalf() = shell("S4-screen-permission-half", Tab.SCREEN) {
        ScreenPermissionPage(screenPermissionNeeds(canOverlay = true, canNotify = false))
    }

    /** 還沒下載模型：最上面的準備卡。 */
    @Test
    fun screenNoModel() {
        allowScreen()
        app("S4-screen-nomodel", "screen")
    }

    /** 專業模式：引擎晶片、文字辨識引擎、翻譯速度，執行中的狀態卡多一行除錯資訊。 */
    @Test
    fun screenPro() {
        standardModels()
        allowScreen()
        pro()
        app("S4-screen-pro", "screen")
    }

    private val timing = ScreenTranslateBus.Timing(
        lookMs = 38, ocrMs = 212, blocks = 14, translated = 14, firstMs = 640, totalMs = 3900,
        ocrEngine = "PP-OCRv6 漫畫版・CPU", detMs = 88, recMs = 124, drawMs = 7,
        model = "Hy-MT3 1.8B", device = "CPU", fellBack = "NPU 載入失敗", rounds = 12,
        round = TranslationMemory.Counts(3, 10, 1), total = TranslationMemory.Counts(41, 96, 5),
    )

    @Test
    fun screenProRunning() {
        standardModels()
        allowScreen()
        pro()
        ScreenTranslateBus._running.value = true
        ScreenTranslateBus._status.value = "即時翻譯中：畫面停下來就會翻"
        ScreenTranslateBus._timing.value = timing
        app("S4-screen-pro-running", "screen")
    }

    /** 專業模式的「翻譯速度」面板。 */
    @Test
    fun screenSpeedPanel() {
        standardModels()
        pro()
        ScreenTranslateBus._timing.value = timing
        setField<LlmPerf?>(g.llm, "_perf", LlmPerf(230, 310, 3700, 3900, 70, 4, 14))
        try {
            sheet("S4-screen-speed") { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { SpeedPanel(running = true) } }
        } finally {
            setField<LlmPerf?>(g.llm, "_perf", null)
        }
    }

    @Test
    fun screenHelp() = sheet("S4-screen-help") { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { ScreenHelpContent() } }

    /** 使用說明：點開其中一段詳細說明。 */
    @Test
    fun screenHelpOpen() = sheet("S4-screen-help-open") { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { ScreenHelpContent(expanded = setOf(0)) } }

    private fun look(name: String, backdrop: PreviewBackdrop, trial: TrialState = TrialState.OFF, look: BubbleLook = BubbleLook()) = shot(name) {
        SubPage("浮動按鈕外觀", onBack = {}) { BubbleLookContent(look, trial, onLook = {}, onTrial = {}, onGrantOverlay = {}, backdrop = backdrop) }
    }

    /** 浮動按鈕外觀：預覽可以換三種背景。 */
    @Test
    fun bubbleLookLight() = look("S4-look-light", PreviewBackdrop.LIGHT)

    @Test
    fun bubbleLookDark() = look("S4-look-dark", PreviewBackdrop.DARK, trial = TrialState.ON)

    @Test
    fun bubbleLookManga() = look("S4-look-manga", PreviewBackdrop.MANGA, trial = TrialState.RUNNING, look = BubbleLook(holder = true))

    /** 整頁（接著真的設定）：還沒給「顯示在其他 App 上層」時的樣子。 */
    @Test
    fun bubbleLookPage() = shot("S4-look-page") { SubPage("浮動按鈕外觀", onBack = {}) { tw.jptranslator.ui.screen.BubbleLookPanel() } }

    /**
     * 浮動按鈕的選單（Android View，不是 Compose）：一般、專業模式（多「顯示除錯資訊」）、試用中。
     * 畫在假的 App 畫面上、靠右邊的按鈕旁邊。簡易模式的那兩張會檢查 View 上的字。
     */
    @Test
    fun bubbleMenus() {
        if (dark) return
        val ctx = rule.activity
        val density = ctx.resources.displayMetrics.density
        val w = 1080
        val h = 1500
        val gapPx = 30
        val variants = listOf<Triple<String, Boolean?, Boolean>>(
            Triple("一般", null, false),
            Triple("專業模式", true, false),
            Triple("試用中", null, true),
        )
        val bmp = Bitmap.createBitmap(w * variants.size + gapPx * (variants.size - 1), h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(128, 128, 128))
        val backdrop = Scene.appLight(w, h).bitmap
        val style = BubbleStyle()
        val dockX = w - style.dockDp * density
        val dockY = 700f
        variants.forEachIndexed { i, (_, debug, trial) ->
            val left = i * (w + gapPx).toFloat()
            c.drawBitmap(backdrop, left, 0f, null)
            val seal = ScreenBubble.SealView(ctx, density)
            seal.style = style
            seal.spin.cancel()
            seal.phase = 120f
            seal.setEdge(true, w - dockX)
            val size = (style.windowDp * density).toInt()
            layout(seal, size, size)
            draw(seal, c, left + dockX - size / 2f, dockY - size / 2f)
            val card = ScreenBubble.menuCard(ctx, density, ScreenMode.LIVE, debug = debug, trial = trial) {}
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            draw(card, c, left + dockX - size / 2f - 8 * density - card.measuredWidth, dockY - card.measuredHeight / 2f)
            // 選單是專業模式才有除錯那一項：沒有的兩種照簡易模式檢查
            if (debug == null) checkSimple("S4-bubble-menu", viewTexts(card))
        }
        save("S4-bubble-menu", bmp)
    }

    /** 手機變熱的提醒卡（也是 Android View）。 */
    @Test
    fun bubbleNotice() {
        if (dark) return
        val ctx = rule.activity
        val density = ctx.resources.displayMetrics.density
        val w = 1080
        val h = 900
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawBitmap(Scene.appLight(w, h).bitmap, 0f, 0f, null)
        val card = ScreenBubble.noticeCard(
            ctx, density, "手機很熱", "即時翻譯先暫停了，降溫後會自動繼續。建議先結束螢幕翻譯，讓手機降溫。", "結束螢幕翻譯",
            maxWidth = (w * 0.8f).toInt(), onAction = {}, onClose = {},
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        draw(card, c, w - card.measuredWidth - 100f, 300f)
        checkSimple("S4-bubble-notice", viewTexts(card))
        save("S4-bubble-notice", bmp)
    }

    /**
     * 譯文疊在其他 App 的畫面上（[ScreenOverlayView]）：左邊原本的畫面；中間是即時／點一下（視窗最多 80% 不透明）；
     * 右邊是按住翻譯（暫停的畫面，完全蓋住）。
     */
    private fun overlay(name: String, scene: Scene) {
        if (dark) return
        val w = scene.bitmap.width
        val h = scene.bitmap.height
        val gapPx = 30
        val bmp = Bitmap.createBitmap(w * 3 + gapPx * 2, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(128, 128, 128))
        c.drawBitmap(scene.bitmap, 0f, 0f, null)
        val view = ScreenOverlayView(rule.activity)
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, w, h)
        view.setContent(null, scene.overlayItems(204 / 255f))
        c.save()
        c.translate(w + gapPx.toFloat(), 0f)
        c.drawBitmap(scene.bitmap, 0f, 0f, null)
        c.saveLayerAlpha(0f, 0f, w.toFloat(), h.toFloat(), 204)
        view.draw(c)
        c.restore()
        c.restore()
        view.setContent(scene.bitmap, scene.overlayItems())
        draw(view, c, 2f * (w + gapPx), 0f)
        save(name, bmp)
    }

    @Test
    fun overlayLight() = overlay("S4-overlay-light-screen", Scene.appLight())

    @Test
    fun overlayDark() = overlay("S4-overlay-dark-screen", Scene.appDark())

    @Test
    fun overlayManga() = overlay("S4-overlay-manga", Scene.manga())

    @Test
    fun overlayBusy() = overlay("S4-overlay-busy", Scene.busy())

    @Test
    fun overlayNight() = overlay("S4-overlay-night", Scene.night())

    /** 霧化程度的效果：每一列是一種背景，由左到右是原本的畫面、霧化 0／20／40／60／100（底色 0）、最後一格是預設。只畫底、不寫字。 */
    @Test
    fun fogLevels() {
        if (dark) return
        val scenes = listOf(Scene.busy(), Scene.night(), Scene.manga())
        val levels = listOf(0 to 0, 20 to 0, 40 to 0, 60 to 0, 100 to 0, 60 to 40)
        val w = scenes[0].bitmap.width
        val h = 520
        val bmp = Bitmap.createBitmap((w + 20) * (levels.size + 1), (h + 20) * scenes.size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.GRAY)
        try {
            scenes.forEachIndexed { row, scene ->
                val y = (row * (h + 20)).toFloat()
                val top = (scene.found.first().box.centerY() - h / 2).coerceIn(0, scene.bitmap.height - h)
                fun put(b: Bitmap, col: Int) = c.drawBitmap(b, android.graphics.Rect(0, top, w, top + h), android.graphics.RectF(col * (w + 20f), y, col * (w + 20f) + w, y + h), null)
                put(scene.bitmap, 0)
                levels.forEachIndexed { i, (blur, tint) ->
                    tw.jptranslator.engine.vision.OverlayStyle.set(blur, tint)
                    put(OverlayRenderer.flatten(scene.bitmap, scene.overlayItems().map { it.copy(text = "") }, 2.75f), i + 1)
                }
            }
        } finally {
            tw.jptranslator.engine.vision.OverlayStyle.set(60, 40)
        }
        save("S9-fog-levels", bmp)
    }

    /** 螢幕即時翻譯的底：由左到右是原本的畫面、相機、即時翻譯（預設）、即時翻譯（完全蓋住原文）。 */
    @Test
    fun liveCover() {
        if (dark) return
        val scenes = listOf(Scene.appLight(), Scene.manga(), Scene.busy())
        val w = scenes[0].bitmap.width
        val h = 760
        val bmp = Bitmap.createBitmap((w + 20) * 4, (h + 20) * scenes.size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.GRAY)
        try {
            scenes.forEachIndexed { row, scene ->
                val y = (row * (h + 20)).toFloat()
                val top = (scene.found.first().box.top - 80).coerceIn(0, scene.bitmap.height - h)
                fun put(b: Bitmap, col: Int) = c.drawBitmap(b, android.graphics.Rect(0, top, w, top + h), android.graphics.RectF(col * (w + 20f), y, col * (w + 20f) + w, y + h), null)
                put(scene.bitmap, 0)
                listOf(1f to false, 0.8f to false, 0.8f to true).forEachIndexed { i, (alpha, cover) ->
                    tw.jptranslator.engine.vision.OverlayStyle.set(60, 40, cover)
                    put(OverlayRenderer.flatten(scene.bitmap, scene.overlayItems(alpha), 2.75f, alpha), i + 1)
                }
            }
        } finally {
            tw.jptranslator.engine.vision.OverlayStyle.set(60, 40)
        }
        save("S9-live-cover", bmp)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = bothThemes()
    }
}
