package tw.jptranslator

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSettings
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.translate.Origin
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.service.SubtitleLook
import tw.jptranslator.service.SubtitleOverlay
import tw.jptranslator.service.SubtitleSource
import tw.jptranslator.service.SubtitleTrace
import tw.jptranslator.ui.nav.Tab
import tw.jptranslator.ui.subtitles.LiveCalls
import tw.jptranslator.ui.subtitles.LiveFix
import tw.jptranslator.ui.subtitles.LiveHelpContent
import tw.jptranslator.ui.subtitles.LivePage
import tw.jptranslator.ui.subtitles.LivePerms
import tw.jptranslator.ui.subtitles.LiveUi
import tw.jptranslator.ui.subtitles.SubtitleStyleContent

/** S5 字幕（即時字幕）：字幕分頁和浮動字幕的視窗。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualSubtitlesTest(dark: Boolean) : VisualBase(dark) {

    private fun allowAll() {
        ShadowSettings.setCanDrawOverlays(true)
        shadowOf(rule.activity.application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO)
    }

    private fun trace(ms: Long, delay: Long, origin: Origin = Origin.NEW) =
        SubtitleTrace("Haas-ja v1.5・CPU", 180, TranslationInfo("PLaMo 3 Translate 0.8B", "CPU", ms = ms, origin = origin), delay)

    /** 最近的幾句字幕；[debug] 時帶著除錯資訊（專業模式才畫）。 */
    private fun lines(debug: Boolean = true) = listOf(
        SubtitleLine(1, Lang.JA, "今日は京都の嵐山に来ています。", "今天來到京都的嵐山。", done = true, trace = trace(420, 1300).takeIf { debug }),
        SubtitleLine(2, Lang.JA, "平日なのに、すごい人ですね。", "明明是平日，人卻好多呢。", done = true, trace = trace(380, 1150, Origin.SESSION).takeIf { debug }),
        SubtitleLine(3, Lang.JA, "まずは竹林の小径を歩いてみましょう。", "首先去竹林小徑走走吧。", done = true, trace = trace(510, 1480).takeIf { debug }),
    )

    private fun page(name: String, ui: LiveUi, perms: LivePerms = LivePerms(), busy: Boolean = false, running: Boolean = ui.running) =
        shell(name, Tab.SUBTITLES, running = if (running) setOf(Tab.SUBTITLES) else emptySet()) { LivePage(ui, LiveCalls(), perms, busy = busy) }

    /** 還沒開始：兩張聲音來源卡＋Netflix 的說明。 */
    @Test
    fun idle() {
        standardModels()
        allowAll()
        app("S5-subtitles-idle", "subtitles")
    }

    /** 選了麥克風。 */
    @Test
    fun idleMic() {
        standardModels()
        allowAll()
        g.settings.update { it.copy(subtitleUseMic = true, subtitleAutoLang = true, subtitleTileAdded = true) }
        app("S5-subtitles-idle-mic", "subtitles")
    }

    /** 聆聽中：最近兩句＋說到一半的那一句。 */
    @Test
    fun listening() {
        standardModels()
        allowAll()
        SubtitleBus._running.value = true
        SubtitleBus._source.value = SubtitleSource.PLAYBACK
        SubtitleBus._status.value = "正在聽手機播放的聲音…"
        SubtitleBus._lines.value = lines()
        SubtitleBus._partial.value = "こちらが名物の"
        try {
            app("S5-subtitles-listening", "subtitles")
        } finally {
            SubtitleBus._source.value = null
        }
    }

    /** 聽手機的聲音，但 10 秒都沒有聲音：提醒可以改用麥克風。 */
    @Test
    fun silent() {
        standardModels()
        page("S5-subtitles-silent", LiveUi(running = true, status = "正在聽手機播放的聲音…", silent = true, lines = lines().take(1)))
    }

    /** 執行中出了狀況（服務回報的不是「正在聽」）。 */
    @Test
    fun problem() {
        standardModels()
        page("S5-subtitles-problem", LiveUi(running = true, useMic = true, status = "手機很熱，字幕先暫停了。降溫後會自動繼續", lines = lines()))
    }

    /** 沒有同意系統的擷取詢問。 */
    @Test
    fun captureDenied() {
        standardModels()
        page("S5-subtitles-capture-denied", LiveUi(captureDenied = true, tileHint = true))
    }

    /** 權限引導：什麼都還沒給。 */
    @Test
    fun permission() {
        standardModels()
        app("S5-subtitles-permission", "subtitles")
    }

    /** 權限給了一部分。 */
    @Test
    fun permissionHalf() {
        standardModels()
        page("S5-subtitles-permission-half", LiveUi(), LivePerms(mic = true, overlay = false, notify = true))
    }

    /** 還沒下載模型：最上面的準備卡，主要按鈕變成「下載需要的模型」。 */
    @Test
    fun noModel() {
        allowAll()
        app("S5-subtitles-nomodel", "subtitles")
    }

    /** 正在下載。 */
    @Test
    fun downloading() = page("S5-subtitles-downloading", LiveUi(ready = false, fix = LiveFix.DOWNLOADING))

    /** 處理影片時即時字幕不能用。 */
    @Test
    fun busy() {
        standardModels()
        page("S5-subtitles-video-busy", LiveUi(), busy = true)
    }

    /** 專業模式：每一句下面多一行除錯資訊，狀態卡多一行這次用了幾次紀錄。 */
    @Test
    fun proListening() {
        standardModels()
        pro()
        page(
            "S5-subtitles-pro-listening",
            LiveUi(running = true, status = "正在聽手機播放的聲音…", lines = lines(), partial = "こちらが名物の", memory = "新翻 3・這一次 1・跨次 0"),
        )
    }

    /** 專業模式：一句沒翻成。 */
    @Test
    fun proFailedLine() {
        standardModels()
        pro()
        val failed = SubtitleLine(4, Lang.JA, "こちらが名物のだし巻き卵です。", "", done = true, error = true, trace = SubtitleTrace("Haas-ja v1.5・CPU", 190, null, 2400, failed = true, errorId = 7))
        page("S5-subtitles-pro-failed", LiveUi(running = true, status = "正在聽手機播放的聲音…", lines = lines().takeLast(1) + failed))
    }

    @Test
    fun proIdle() {
        standardModels()
        allowAll()
        pro()
        app("S5-subtitles-pro-idle", "subtitles")
    }

    /** 字幕樣式面板（簡易）。 */
    @Test
    fun styleSheet() = sheet("S5-sheet-style") { SubtitleStyleContent(g.settings.current, onChange = {}) }

    /** 字幕樣式面板（專業：多「顯示除錯資訊那一行」）。 */
    @Test
    fun styleSheetPro() {
        pro()
        g.settings.update { it.copy(subtitleDebugLine = true) }
        sheet("S5-sheet-style-pro") { SubtitleStyleContent(g.settings.current, onChange = {}) }
    }

    @Test
    fun helpSheet() = sheet("S5-sheet-help") { LiveHelpContent() }

    @Test
    fun helpSheetOpen() = sheet("S5-sheet-help-open") { LiveHelpContent(expanded = setOf(0)) }

    /**
     * 浮動字幕（Android View）：一般、不顯示原文、10 秒沒聲音的提示、專業模式多一行除錯資訊。
     * 疊在一張假的影片畫面上。前三種照簡易模式檢查 View 上看得到的字。
     */
    @Test
    fun overlayWindow() {
        if (dark) return
        val ctx = rule.activity
        val w = 1080
        val cell = 520
        val gapPx = 24
        data class Variant(val look: SubtitleLook, val silent: Boolean, val debug: String?, val long: Boolean = false)
        val simple = SubtitleLook(fontSp = 20, opacity = 0.6f, showOriginal = true, debugMenu = false, debugLine = false)
        val variants = listOf(
            Variant(simple, false, null),
            Variant(simple.copy(showOriginal = false, fontSp = 28), false, null),
            Variant(simple, true, null),
            Variant(simple, false, null, long = true),
            Variant(simple.copy(debugMenu = true, debugLine = true), false, "Haas-ja v1.5・CPU｜辨識 0.18s｜PLaMo 3 Translate 0.8B・CPU｜翻譯 0.42s｜新翻｜延遲 1.3s"),
        )
        val bmp = Bitmap.createBitmap(w, cell * variants.size + gapPx * (variants.size - 1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(128, 128, 128))
        val video = Scene.busy(w, cell).bitmap
        variants.forEachIndexed { i, v ->
            val top = i * (cell + gapPx).toFloat()
            c.drawBitmap(video, 0f, top, null)
            val overlay = SubtitleOverlay(ctx, v.look)
            if (v.long) {
                overlay.setTexts(
                    "朝からこんな贅沢していいんでしょうか、と思いながらも、結局おかわりまでしてしまいました。",
                    "一邊想著一大早就這麼奢侈真的可以嗎，結果還是忍不住又添了一碗。",
                )
            } else {
                overlay.setTexts("こちらが名物のだし巻き卵です。", "這是招牌的高湯蛋捲。", v.debug)
            }
            overlay.setSilentHint(v.silent)
            layout(overlay.view, w)
            draw(overlay.view, c, 0f, top + cell - overlay.view.measuredHeight - 40f)
            if (!v.look.debugMenu) checkSimple("S5-overlay-window", viewTexts(overlay.view))
        }
        save("S5-overlay-window", bmp)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = bothThemes()
    }
}
