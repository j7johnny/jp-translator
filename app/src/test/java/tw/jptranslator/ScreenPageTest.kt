package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.BubbleSize
import tw.jptranslator.core.BubbleTuck
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.service.BubbleSnap
import tw.jptranslator.service.BubbleStyle
import tw.jptranslator.service.ScreenDebug
import tw.jptranslator.service.ScreenTranslateBus.Timing
import tw.jptranslator.ui.components.blocked
import tw.jptranslator.ui.screen.BubbleLook
import tw.jptranslator.ui.screen.ScreenPhase
import tw.jptranslator.ui.screen.StartStep
import tw.jptranslator.ui.screen.lookSummary
import tw.jptranslator.ui.screen.runningTitle
import tw.jptranslator.ui.screen.screenPermissionNeeds
import tw.jptranslator.ui.screen.screenPhase
import tw.jptranslator.ui.screen.screenProblem
import tw.jptranslator.ui.screen.speedLines
import tw.jptranslator.ui.screen.speedReport
import tw.jptranslator.ui.screen.speedSummary
import tw.jptranslator.ui.screen.stoppedBySystem
import tw.jptranslator.ui.screen.trialMessage

/** 螢幕頁（設計規格 S4）不碰 Android 的邏輯：浮動按鈕吸到邊緣的位置、除錯資訊的文字、狀態的判斷。 */
class ScreenPageTest {

    // ── 浮動按鈕靠邊：一個 1080×2400 的螢幕，上下各扣掉 100 的系統列 ──

    private val area = BubbleSnap.Area(0f, 100f, 1080f, 2300f)

    /** 預設的樣子（中、吃進一點）在 3 倍密度的螢幕上：視窗邊長 192，靠邊時圓心離邊 54（半徑 90 的六成）。 */
    private val size = (BubbleStyle().windowDp * 3f).toInt()
    private val dock = BubbleStyle().dockDp * 3f

    @Test
    fun defaultLookInPixels() {
        assertEquals(192, size)
        assertEquals(54f, dock, 0.001f)
    }

    @Test
    fun snapsToTheNearerEdge() {
        // 中心在中線左邊 → 吸到左邊；右邊 → 右邊。高度不變
        val left = BubbleSnap.rest(x = 300, y = 900, area, dock, size)
        assertFalse(left.right)
        assertEquals(900, left.y)
        val right = BubbleSnap.rest(x = 500, y = 900, area, dock, size)
        assertTrue(right.right)
        assertEquals(900, right.y)
        // 剛好在正中間算左邊（中心 540 = 444 + 96）
        assertFalse(BubbleSnap.rest(x = 444, y = 900, area, dock, size).right)
        assertTrue(BubbleSnap.rest(x = 445, y = 900, area, dock, size).right)
    }

    @Test
    fun dockedButtonIsPartlyOutsideTheEdge() {
        // 靠右：圓心離右邊 54，所以視窗左上角在 1080 − 54 − 96 = 930，視窗右邊（1122）超出螢幕 42
        val right = BubbleSnap.rest(x = 700, y = 500, area, dock, size)
        assertEquals(930, right.x)
        assertEquals(1080f - dock, BubbleSnap.dockCenterX(area, true, dock), 0.001f)
        // 靠左：對稱，視窗左上角在 54 − 96 = −42
        val left = BubbleSnap.rest(x = 100, y = 500, area, dock, size)
        assertEquals(-42, left.x)
    }

    @Test
    fun wholeButtonShowsWhenNotTucked() {
        // 「整顆露出」：圓心離邊就是視窗的一半，視窗剛好貼著邊
        val style = BubbleStyle(tuck = BubbleTuck.NONE)
        val px = 3f
        val window = (style.windowDp * px).toInt()
        val r = BubbleSnap.rest(x = 900, y = 500, area, style.dockDp * px, window)
        assertEquals(1080 - window, r.x)
        val l = BubbleSnap.rest(x = 0, y = 500, area, style.dockDp * px, window)
        assertEquals(0, l.x)
    }

    @Test
    fun keepsItsSideWhenAskedTo() {
        // 換大小、螢幕旋轉後重新靠邊：就算現在的位置比較靠近另一邊，也留在原本那一邊
        assertTrue(BubbleSnap.rest(x = 0, y = 500, area, dock, size, keepRight = true).right)
        assertFalse(BubbleSnap.rest(x = 900, y = 500, area, dock, size, keepRight = false).right)
    }

    @Test
    fun dragStaysBetweenTheDockedPositions() {
        // 左右不超過靠邊的位置
        assertEquals(-42, BubbleSnap.clampX(-500, area, dock, size))
        assertEquals(930, BubbleSnap.clampX(5000, area, dock, size))
        assertEquals(400, BubbleSnap.clampX(400, area, dock, size))
        // 彈回去的動畫可以超過一點點
        assertEquals(-42 - 30, BubbleSnap.clampX(-500, area, dock, size, extra = 30))
        assertEquals(930 + 30, BubbleSnap.clampX(5000, area, dock, size, extra = 30))
        // 上下：整顆都在系統列之間
        assertEquals(100, BubbleSnap.clampY(-20, area, size))
        assertEquals(2300 - size, BubbleSnap.clampY(9999, area, size))
        assertEquals(100, BubbleSnap.rest(x = 700, y = 0, area, dock, size).y)
        assertEquals(2300 - size, BubbleSnap.rest(x = 700, y = 2290, area, dock, size).y)
    }

    @Test
    fun tinyAreaDoesNotThrow() {
        // 預覽區還沒量好大小（0×0）時也不能出錯
        val none = BubbleSnap.Area(0f, 0f, 0f, 0f)
        val r = BubbleSnap.rest(x = 10, y = 10, none, dock, size)
        assertEquals(0, r.y)
        assertEquals(BubbleSnap.edgeX(none, r.right, dock, size), r.x)
        // 範圍比按鈕還窄：靠左
        assertEquals(BubbleSnap.edgeX(none, false, 200f, size), BubbleSnap.clampX(50, none, 200f, size))
    }

    @Test
    fun styleComesFromSettings() {
        // 預設的設定就是預設的樣子；預覽用的 BubbleLook 和設定算出來的一樣
        assertEquals(BubbleStyle(), BubbleStyle.from(Settings()))
        val s = Settings(bubbleSize = BubbleSize.LARGE, bubbleTuck = BubbleTuck.MORE, bubbleHolder = true, bubbleHints = false)
        assertEquals(BubbleStyle.from(s), BubbleLook(s.bubbleSize, s.bubbleTuck, s.bubblePull, s.bubbleHolder, s.bubbleHints).style)
        assertEquals(70f, BubbleStyle.from(s).sealDp, 0.001f)
        assertEquals("大・吃進多一點", lookSummary(s.bubbleSize, s.bubbleTuck))
    }

    // ── 除錯資訊的文字 ──

    private val round = Timing(
        lookMs = 38, ocrMs = 212, blocks = 14,
        translated = 14, firstMs = 640, totalMs = 3900,
        ocrEngine = "PP-OCRv6 漫畫版・CPU", detMs = 80, recMs = 130,
        drawMs = 12,
        model = "Hy-MT3 1.8B", device = "CPU",
        rounds = 3,
        round = TranslationMemory.Counts(fresh = 10, session = 4, kept = 0),
        total = TranslationMemory.Counts(fresh = 30, session = 9, kept = 2),
    )

    @Test
    fun debugLineHasEveryStep() {
        assertEquals(
            "PP-OCRv6 漫畫版・CPU 212ms（找字 80＋讀字 130）｜Hy-MT3 1.8B・CPU 第一句 0.64s・14 句 3.90s｜疊圖 12ms｜新翻 10・這一次 4・跨次 0",
            ScreenDebug.line(round),
        )
    }

    @Test
    fun debugLineBeforeAnything() {
        assertEquals("還沒有資料，翻過一次畫面就會顯示", ScreenDebug.line(Timing()))
        // 辨識過、還沒翻完：只有辨識那一段；引擎沒有分開算找字和讀字就不寫括號
        assertEquals("ML Kit 143ms", ScreenDebug.line(Timing(ocrMs = 143, blocks = 3, ocrEngine = "ML Kit")))
        // 不知道引擎名稱也不會空著
        assertEquals("辨識 143ms", ScreenDebug.line(Timing(ocrMs = 143)))
    }

    @Test
    fun debugLineShowsFallbackAndCloud() {
        // 本來要用 NPU、結果在 CPU 上算
        val fell = round.copy(fellBack = "NPU 載入失敗")
        assertEquals("Hy-MT3 1.8B・NPU→CPU", ScreenDebug.where(fell))
        assertTrue("Hy-MT3 1.8B・NPU→CPU 第一句" in ScreenDebug.line(fell))
        // 雲端、跨次的紀錄沒有運算位置
        assertEquals("Gemini 2.5 Flash", ScreenDebug.where(round.copy(model = "Gemini 2.5 Flash", device = null)))
        // 還不知道是誰翻的
        assertEquals("", ScreenDebug.where(Timing()))
        assertEquals("翻譯 第一句 0.50s・2 句 1.20s", ScreenDebug.translation(Timing(translated = 2, firstMs = 500, totalMs = 1200)))
    }

    @Test
    fun roundLogLine() {
        assertEquals(
            "即時翻譯・第 3 輪｜看畫面 38ms｜辨識 212ms・14 塊（PP-OCRv6 漫畫版・CPU）｜翻譯 14 句・第一句 0.64s・共 3.90s（Hy-MT3 1.8B・CPU）｜疊圖 12ms｜新翻 10・這一次 4・跨次 0",
            ScreenDebug.roundLog(ScreenMode.LIVE, round),
        )
        val fell = ScreenDebug.roundLog(ScreenMode.TAP, round.copy(fellBack = "NPU 載入失敗"))
        assertTrue(fell.startsWith("點一下翻譯・第 3 輪"))
        assertTrue(fell.endsWith("｜NPU→CPU：NPU 載入失敗"))
    }

    // ── 翻譯速度面板 ──

    @Test
    fun speedPanelLines() {
        val lines = speedLines(round, localModel = "每秒 78.5 個 token（同時最多 4 句）").toMap()
        assertEquals("38 毫秒", lines["看一次畫面"])
        assertEquals("212 毫秒（14 塊文字・PP-OCRv6 漫畫版・CPU：找字 80、讀字 130 毫秒）", lines["文字辨識"])
        assertEquals("第一句 0.6 秒，14 句共 3.9 秒", lines["翻譯"])
        assertEquals("Hy-MT3 1.8B", lines["翻譯模型"])
        assertEquals("CPU", lines["運算位置"])
        assertEquals("沒有", lines["退回 CPU"])
        assertEquals("12 毫秒", lines["疊圖"])
        assertEquals("新翻 10・這一次 4・跨次 0", lines["這一輪"])
        assertEquals("新翻 30・這一次 9・跨次 2（翻了 3 輪）", lines["開始以來"])
        assertEquals("每秒 78.5 個 token（同時最多 4 句）", lines["本機模型"])
        assertEquals("14 句 3.9 秒", speedSummary(round))
    }

    @Test
    fun speedPanelFallbackAndEmpty() {
        assertEquals("有：NPU 載入失敗", speedLines(round.copy(fellBack = "NPU 載入失敗")).toMap()["退回 CPU"])
        // 雲端翻的：沒有「退回 CPU」這一列
        val cloud = speedLines(round.copy(model = "Gemini 2.5 Flash", device = null)).toMap()
        assertFalse("退回 CPU" in cloud)
        assertTrue(cloud.getValue("運算位置").startsWith("不在這支手機上算"))
        // 還沒翻過：什麼都沒有
        assertTrue(speedLines(Timing()).isEmpty())
        assertNull(speedSummary(Timing()))
        // 點一下翻譯沒有「看畫面」這一步
        assertFalse("看一次畫面" in speedLines(round.copy(lookMs = 0)).toMap())
    }

    @Test
    fun speedReportForCopying() {
        val text = speedReport("翻譯飯糰", listOf("翻譯" to "14 句", "疊圖" to "12 毫秒"), parallel = 4, threads = 6)
        assertEquals("翻譯飯糰 螢幕翻譯速度\n翻譯：14 句\n疊圖：12 毫秒\n同時翻 4 句・執行緒 6", text)
    }

    // ── 狀態 ──

    @Test
    fun usualStatusIsNotAProblem() {
        val live = "即時翻譯中：螢幕上的文字會自動翻譯，點一下浮動按鈕「譯」可以暫停"
        assertNull(screenProblem(running = true, status = live))
        assertNull(screenProblem(running = true, status = "按住浮動按鈕「譯」：暫停畫面並翻譯；放開就回到原本的畫面"))
        assertNull(screenProblem(running = true, status = "點一下浮動按鈕「譯」：翻譯目前的畫面，畫面一動就收起來"))
        assertNull(screenProblem(running = false, status = ""))
        assertEquals(ScreenPhase.RUNNING, screenPhase(true, live, StartStep.IDLE))
    }

    @Test
    fun pausedIsItsOwnState() {
        val paused = "即時翻譯已暫停：手機很熱，降溫後會自動繼續（點一下浮動按鈕可以馬上繼續）"
        assertNull(screenProblem(running = true, status = paused))
        assertEquals(ScreenPhase.PAUSED, screenPhase(true, paused, StartStep.IDLE))
    }

    @Test
    fun anythingElseIsAProblem() {
        // 執行中翻譯失敗
        val failed = "請先到「更多 → 下載內容」下載翻譯模型"
        assertEquals(failed, screenProblem(running = true, status = failed))
        assertEquals(ScreenPhase.TROUBLE, screenPhase(true, failed, StartStep.IDLE))
        // 沒開始成功：原因留在畫面上，狀態卡回到「還沒開始」
        val denied = "沒有取得螢幕擷取授權"
        assertEquals(denied, screenProblem(running = false, status = denied))
        assertEquals(ScreenPhase.IDLE, screenPhase(false, denied, StartStep.IDLE))
        assertFalse(stoppedBySystem(denied))
        // 被系統停掉：是提醒，不是錯誤
        assertTrue(stoppedBySystem("螢幕翻譯已停止：系統結束了螢幕擷取（鎖定螢幕、或開始其他螢幕擷取時會這樣）。需要時請再開始一次。"))
    }

    @Test
    fun startingSteps() {
        assertEquals(ScreenPhase.ASKING, screenPhase(false, "", StartStep.ASKING))
        assertEquals(ScreenPhase.STARTING, screenPhase(false, "", StartStep.STARTING))
        // 服務已經跑起來就算執行中，不管按鈕那邊還在不在等
        assertEquals(ScreenPhase.RUNNING, screenPhase(true, "", StartStep.STARTING))
    }

    @Test
    fun runningCardSaysModeAndCount() {
        assertEquals("即時翻譯・已翻 12 次", runningTitle(ScreenMode.LIVE, 12))
        assertEquals("按住翻譯・切到其他 App 就能翻譯", runningTitle(ScreenMode.HOLD, 0))
    }

    @Test
    fun trialExplainsWhatTheRealOneDoes() {
        assertTrue("暫停" in trialMessage(ScreenMode.LIVE, hold = false)!!)
        assertTrue("翻譯目前的畫面" in trialMessage(ScreenMode.TAP, hold = false)!!)
        assertTrue("按住" in trialMessage(ScreenMode.HOLD, hold = true)!!)
        assertTrue("按住" in trialMessage(ScreenMode.TAP_HOLD, hold = true)!!)
        ScreenMode.entries.forEach { m ->
            listOf(true, false).forEach { hold -> trialMessage(m, hold)?.let { assertTrue(it.startsWith("試用中，不會翻譯。")) } }
        }
        // 那種方式下沒有作用的動作：不說話
        assertNull(trialMessage(ScreenMode.HOLD, hold = false))
        assertNull(trialMessage(ScreenMode.LIVE, hold = true))
    }

    // ── 權限 ──

    @Test
    fun overlayAndNotificationBlockThePage() {
        assertTrue(screenPermissionNeeds(canOverlay = false, canNotify = true).blocked())
        assertTrue(screenPermissionNeeds(canOverlay = true, canNotify = false).blocked())
        // 擷取螢幕是開始時系統才問，不擋住這一頁
        val ok = screenPermissionNeeds(canOverlay = true, canNotify = true)
        assertFalse(ok.blocked())
        assertEquals(listOf("顯示在其他 App 上層", "通知", "擷取螢幕"), ok.map { it.name })
    }
}
