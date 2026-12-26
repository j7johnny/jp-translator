package tw.jptranslator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.asr.AsrStatus
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.ScreenDiff
import tw.jptranslator.engine.vision.ScreenLive
import tw.jptranslator.engine.vision.ScreenLiveTracker
import tw.jptranslator.engine.vision.ScreenSettle
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.TextGroup
import tw.jptranslator.engine.vision.TextLayout
import tw.jptranslator.engine.vision.TextLine
import tw.jptranslator.ui.common.EngineNotices
import tw.jptranslator.ui.common.NoticeKind
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** 螢幕翻譯、文字排隊翻譯與左上角狀態提示的邏輯。 */
class VisionTest {

    // ── 模擬一個小螢幕 ─────────────────────────────────────────────

    private val w = 240
    private val h = 320
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun blank() = IntArray(w * h) { white }

    /** 在 [box] 裡畫出像文字的黑白條紋；[seed] 不同，條紋的位置就不同（代表不同的字）。 */
    private fun drawText(screen: IntArray, box: Box, seed: Int) {
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) {
                if ((x + y * 3 + seed * 7) % 5 == 0) screen[y * w + x] = black
            }
        }
    }

    /** 模擬 80% 不透明的譯文視窗：白底蓋在原本的畫面上，底下的畫面還透出 20%。 */
    private fun withOverlays(screen: IntArray, overlays: List<Box>): IntArray {
        val out = screen.copyOf()
        for (b in overlays) {
            for (y in b.top until b.bottom) {
                for (x in b.left until b.right) {
                    val under = out[y * w + x] and 0xFF
                    val v = (0.8 * 255 + 0.2 * under).toInt()
                    out[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                }
            }
        }
        return out
    }

    private fun crop(screen: IntArray, box: Box): IntArray {
        val out = IntArray(box.width * box.height)
        var i = 0
        for (y in box.top until box.bottom) for (x in box.left until box.right) out[i++] = screen[y * w + x]
        return out
    }

    private val factor = 4

    private fun thumb(screen: IntArray): IntArray {
        val tw = w / factor
        val th = h / factor
        return IntArray(tw * th) { i -> screen[(i / tw) * factor * w + (i % tw) * factor] }
    }

    // ── 畫面比對 ──────────────────────────────────────────────────

    @Test
    fun boxGeometry() {
        val a = Box(10, 10, 50, 30)
        assertEquals(40, a.width)
        assertEquals(800, a.area)
        assertTrue(a.intersects(Box(49, 29, 60, 60)))
        assertFalse(a.intersects(Box(50, 10, 60, 30))) // 邊貼著邊不算重疊
        assertEquals(Box(7, 7, 53, 33), a.inflate(3))
        assertEquals(Box(0, 0, 20, 30), Box(-5, -5, 20, 40).clip(100, 30))
        // 縮小時外緣無條件擴大，原本的範圍一定被蓋到
        assertEquals(Box(2, 2, 13, 8), a.shrink(4))
        assertTrue(Box(5, 5, 5, 9).isEmpty)
    }

    @Test
    fun regionChangeIgnoresSmallBlinksButSeesNewText() {
        val box = Box(20, 40, 220, 80)
        val first = blank().also { drawText(it, box, seed = 1) }
        val second = blank().also { drawText(it, box, seed = 2) }
        val overlays = listOf(box)
        val ref = crop(withOverlays(first, overlays), box)

        // 完全一樣
        assertFalse(ScreenDiff.regionChanged(ref, crop(withOverlays(first, overlays), box)))
        // 底下的字換了：雖然被譯文蓋住只透出 20%，還是看得出來
        assertTrue(ScreenDiff.regionChanged(ref, crop(withOverlays(second, overlays), box)))

        // 只有角落一個小游標在閃（不到 1% 的面積）：不算
        val blink = first.copyOf()
        for (y in 70 until 76) for (x in 205 until 215) blink[y * w + x] = black
        assertFalse(ScreenDiff.regionChanged(ref, crop(withOverlays(blink, overlays), box)))

        // 大小不同（螢幕旋轉）一律當作變了
        assertTrue(ScreenDiff.regionChanged(ref, IntArray(10)))
    }

    @Test
    fun changedOutsideOnlyLooksOutsideOurOwnOverlays() {
        val box = Box(20, 40, 220, 80)
        val base = blank().also { drawText(it, box, seed = 1) }
        val a = thumb(base)
        val covered = thumb(withOverlays(base, listOf(box)))
        val ignore = listOf(box.inflate(ScreenLiveTracker.MASK_MARGIN).shrink(factor))

        // 只多了我們自己的譯文：忽略那一塊之後沒有差別
        assertFalse(ScreenDiff.changedOutside(a, covered, w / factor, ignore))
        // 沒有忽略的話當然不一樣
        assertTrue(ScreenDiff.changedOutside(a, covered, w / factor, emptyList()))

        // 別的地方出現新的文字
        val other = base.copyOf().also { drawText(it, Box(20, 200, 220, 240), seed = 3) }
        assertTrue(ScreenDiff.changedOutside(a, thumb(withOverlays(other, listOf(box))), w / factor, ignore))
    }

    // ── 即時翻譯的流程 ─────────────────────────────────────────────

    /**
     * 模擬 ScreenTranslateService 的即時翻譯迴圈（不含擷取和真的辨識），時間由測試控制。
     * 用的是和 App 同一份 [ScreenLive]；擷取到的畫面上會有我們自己貼上去的譯文（80% 不透明）。
     */
    private inner class LiveSim(var ignore: List<Box> = emptyList()) {
        val live = ScreenLive(scale = factor)
        val tracker get() = live.tracker
        val settle get() = live.settle
        var ocrCount = 0

        /** 這張畫面拿掉了譯文：上面還蓋著那些譯文，這一輪不辨識（和 App 一樣）。 */
        private var skipOcr = false

        /** 有一張新的畫面。回傳被拿掉的譯文的位置。 */
        fun frame(screen: IntArray, now: Long): List<Box> {
            val f = withOverlays(screen, tracker.shown.map { it.box })
            val removed = live.onFrame(thumb(f), w / factor, ignore, now) { crop(f, it) }
            skipOcr = removed.isNotEmpty()
            return removed.map { it.box }
        }

        /** 看完畫面之後：需要的話辨識（[ocr] 回傳這時畫面上的字）。 */
        fun step(now: Long, ocr: () -> List<ScreenText>): ScreenSettle.Why {
            live.refresh(now)
            if (skipOcr) {
                skipOcr = false
                return ScreenSettle.Why.NONE
            }
            val why = settle.decide(now)
            if (why != ScreenSettle.Why.NONE) {
                ocrCount++
                live.onOcr(now, why, ocr())
            }
            return why
        }
    }

    @Test
    fun liveTranslatesRightAfterTheScreenSettlesAndRemovesWhenTextChanges() {
        val sim = LiveSim()
        val tracker = sim.tracker
        val box = Box(20, 40, 220, 80)
        var screen = blank().also { drawText(it, box, seed = 1) }
        var onScreen = listOf(ScreenText(box, "こんにちは"))
        val translations = HashMap<String, String>()

        // 第一張畫面：剛出現，先等它停下來
        sim.frame(screen, 0)
        assertEquals(ScreenSettle.Why.NONE, sim.step(0) { onScreen })
        assertEquals(ScreenSettle.Why.NONE, sim.step(120) { onScreen })
        // 停了 250 毫秒：辨識一次就直接翻，不用等第二次辨識
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(250) { onScreen })
        assertEquals(listOf("こんにちは"), tracker.wanted(translations))

        // 譯文回來了：貼上去
        translations["こんにちは"] = "你好"
        assertTrue(tracker.place(translations))
        assertEquals(listOf("你好"), tracker.shown.map { it.translation })
        assertEquals(emptyList<String>(), tracker.wanted(translations))

        // 下一張畫面上多了我們的譯文：記下那一塊的樣子，而且不需要重新辨識
        assertTrue(sim.frame(screen, 450).isEmpty())
        for (t in listOf(600L, 1000L, 3000L)) {
            assertTrue(sim.frame(screen, t).isEmpty())
            assertEquals(ScreenSettle.Why.NONE, sim.step(t) { onScreen })
        }
        assertEquals(1, sim.ocrCount)
        assertEquals(1, tracker.shown.size)

        // 底下的對話換成下一句：把譯文拿掉
        screen = blank().also { drawText(it, box, seed = 2) }
        onScreen = listOf(ScreenText(box, "ありがとう"))
        assertEquals(listOf(box), sim.frame(screen, 3200))
        assertEquals(0, tracker.shown.size)
        assertEquals(ScreenSettle.Why.NONE, sim.step(3200) { onScreen })

        // 譯文消失後的畫面：等停下來，辨識一次就翻
        assertTrue(sim.frame(screen, 3400).isEmpty())
        assertEquals(ScreenSettle.Why.NONE, sim.step(3400) { onScreen })
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(3650) { onScreen })
        assertEquals(listOf("ありがとう"), tracker.wanted(translations))
        assertEquals(2, sim.ocrCount)
    }

    @Test
    fun statusBarClockAndNetworkSpeedDoNotKeepTriggeringOcr() {
        val bar = Box(0, 0, w, 12)
        val text = Box(20, 100, 220, 140)
        fun screen(tick: Int) = blank().also {
            drawText(it, text, seed = 1)
            drawText(it, bar, seed = tick) // 狀態列的網速每秒都在變
        }
        val words = listOf(ScreenText(text, "静かな画面"))

        // 知道狀態列在哪裡（直向、狀態列顯示中）：只辨識一次
        val sim = LiveSim(ignore = listOf(bar))
        sim.frame(screen(0), 0)
        var t = 0L
        var firstWanted = -1L
        while (t <= 30_000) {
            if (t % 1000 == 0L) sim.frame(screen((t / 1000).toInt()), t)
            sim.step(t) { words }
            if (firstWanted < 0 && sim.tracker.wanted(emptyMap()).isNotEmpty()) firstWanted = t
            t += 120
        }
        assertEquals(1, sim.ocrCount)
        assertTrue("靜止後很快就開始翻（$firstWanted ms）", firstWanted in 250..400)

        // 不知道狀態列在哪裡（例如橫向時系統沒有回報）：一直閃的小地方會越等越久，不會每秒辨識一次
        val blind = LiveSim()
        blind.frame(screen(0), 0)
        t = 0
        while (t <= 30_000) {
            if (t % 1000 == 0L) blind.frame(screen((t / 1000).toInt()), t)
            blind.step(t) { words }
            t += 120
        }
        assertTrue("辨識了 ${blind.ocrCount} 次", blind.ocrCount <= 7)
        assertEquals(listOf("静かな画面"), blind.tracker.wanted(emptyMap()))
    }

    @Test
    fun scrollingWaitsUntilItStopsThenTranslatesWithOneOcr() {
        val sim = LiveSim()
        /** 一整頁的文字，往上捲了 [offset] 像素。 */
        fun page(offset: Int): Pair<IntArray, List<ScreenText>> {
            val screen = blank()
            val words = ArrayList<ScreenText>()
            for (k in 0 until 12) {
                val top = 10 + k * 40 - offset
                val box = Box(10, top, 230, top + 24).clip(w, h)
                if (box.height < 12) continue
                drawText(screen, box, seed = k + offset)
                words += ScreenText(box, "行$k の文")
            }
            return screen to words
        }
        var (screen, words) = page(0)
        sim.frame(screen, 0)
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(250) { words })
        assertEquals(1, sim.ocrCount)

        // 捲動 1 秒：每 120 毫秒畫面都在動，不辨識捲到一半的畫面
        var t = 500L
        var offset = 0
        while (t < 1500) {
            offset += 12
            page(offset).let { screen = it.first; words = ArrayList(it.second) }
            sim.frame(screen, t)
            assertEquals("捲動中 $t", ScreenSettle.Why.NONE, sim.step(t) { words })
            t += 120
        }
        assertEquals(1, sim.ocrCount)
        // 停下來：250 毫秒後辨識一次，畫面上的字全部直接翻
        assertEquals(ScreenSettle.Why.NONE, sim.step(t) { words })
        assertEquals(ScreenSettle.Why.NONE, sim.step(t + 120) { words })
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(t + 250) { words })
        assertEquals(words.map { it.text }.toSet(), sim.tracker.candidates.map { it.text }.toSet())
        assertEquals(2, sim.ocrCount)
    }

    @Test
    fun textOverAMovingBackgroundNeedsToBeSeenTwice() {
        val sim = LiveSim()
        val moving = Box(0, 160, w, 320) // 下半部一直在動（動態背景、影片）
        val subtitle = Box(20, 280, 220, 310)
        val still = Box(20, 40, 220, 80)
        fun screen(tick: Int) = blank().also {
            drawText(it, still, seed = 1)
            drawText(it, moving, seed = tick)
        }
        val words = listOf(ScreenText(still, "上は静か"), ScreenText(subtitle, "字幕の文"))
        var t = 0L
        val ocrAt = ArrayList<Long>()
        var subtitleWantedAt = -1L
        while (t <= 12_000) {
            sim.frame(screen((t / 120).toInt()), t)
            val why = sim.step(t) { words }
            if (why != ScreenSettle.Why.NONE) ocrAt += t
            if (subtitleWantedAt < 0 && "字幕の文" in sim.tracker.wanted(emptyMap())) subtitleWantedAt = t
            // 靜止的那一行第一次辨識就可以翻
            if (ocrAt.size == 1) assertEquals(listOf("上は静か"), sim.tracker.wanted(emptyMap()))
            t += 120
        }
        // 上半部停下來就辨識；下半部一直在動，超過 1.5 秒再辨識一次，連續兩次都看到才翻
        assertTrue("第一次辨識在 ${ocrAt.first()}", ocrAt.first() in 250..400)
        assertTrue("字幕在 $subtitleWantedAt 才翻", subtitleWantedAt in 1500..2000)
        // 一直在動的字幕，翻好之前不會因為背景又動了就不要
        assertTrue("字幕的字還在排隊", "字幕の文" in sim.tracker.wanted(emptyMap()))
        // 看不到新字的話，辨識的間隔越拉越長
        val gaps = ocrAt.zipWithNext { a, b -> b - a }
        assertTrue("辨識間隔 $gaps", gaps.size in 3..5 && gaps[1] > gaps[0] && gaps[2] > gaps[1] && gaps.all { it <= 6200 })
    }

    @Test
    fun textSeenWhileMovingIsTranslatedOnceItStopsWithoutAnotherOcr() {
        val sim = LiveSim()
        val still = Box(20, 40, 220, 80)
        val typing = Box(20, 200, 220, 230)
        // 上面的字早就停了，下面的字在辨識的那一刻剛好最後一次變動（打字效果的最後一個字）
        sim.frame(blank().also { drawText(it, still, seed = 1) }, 0)
        sim.frame(blank().also { drawText(it, still, seed = 1); drawText(it, typing, seed = 2) }, 300)
        val words = listOf(ScreenText(still, "前の行"), ScreenText(typing, "最後の字"))
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(300) { words })
        assertEquals(listOf("前の行"), sim.tracker.wanted(emptyMap()))
        // 之後都沒再變：停滿 250 毫秒就可以翻，不用再辨識一次
        assertEquals(ScreenSettle.Why.NONE, sim.step(420) { words })
        assertEquals(listOf("前の行"), sim.tracker.wanted(emptyMap()))
        assertEquals(ScreenSettle.Why.NONE, sim.step(560) { words })
        assertEquals(setOf("前の行", "最後の字"), sim.tracker.wanted(emptyMap()).toSet())
        assertEquals(1, sim.ocrCount)

        // 還沒翻好之前底下又變了：那一塊不要了，等停下來重新辨識
        sim.frame(blank().also { drawText(it, still, seed = 1); drawText(it, typing, seed = 3) }, 700)
        assertEquals(ScreenSettle.Why.NONE, sim.step(700) { words })
        assertEquals(listOf("前の行"), sim.tracker.wanted(emptyMap()))
    }

    @Test
    fun removingAnOverlayStillChecksTheRestOfThatFrame() {
        val sim = LiveSim()
        val a = Box(20, 40, 220, 80)
        val b = Box(20, 120, 220, 160)
        var screen = blank().also { drawText(it, a, seed = 1); drawText(it, b, seed = 2) }
        val words = listOf(ScreenText(a, "一行目"), ScreenText(b, "二行目"))
        sim.frame(screen, 0)
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(250) { words })
        // 第一行先翻好、貼上去；第二行還在翻
        assertTrue(sim.tracker.place(mapOf("一行目" to "第一行"), 300))
        assertTrue(sim.frame(screen, 400).isEmpty())
        sim.step(400) { words }

        // 下一段對話：兩行都換了。第一行的譯文拿掉，這張畫面不辨識
        screen = blank().also { drawText(it, a, seed = 3); drawText(it, b, seed = 4) }
        assertEquals(listOf(a), sim.frame(screen, 600))
        assertEquals(ScreenSettle.Why.NONE, sim.step(600) { words })
        // 第二行的譯文這時才回來：底下已經換成別的字，不能貼上去
        assertFalse(sim.tracker.place(mapOf("一行目" to "第一行", "二行目" to "第二行"), 600))
        assertTrue(sim.tracker.shown.isEmpty())
        // 停下來之後重新辨識
        val next = listOf(ScreenText(a, "三行目"), ScreenText(b, "四行目"))
        sim.frame(screen, 700) // 譯文拿掉之後的畫面
        sim.step(700) { next }
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(950) { next })
        assertEquals(setOf("三行目", "四行目"), sim.tracker.wanted(emptyMap()).toSet())
    }

    @Test
    fun aBigAnimationDoesNotBlockTheRestOfTheScreen() {
        val sim = LiveSim()
        val first = Box(20, 40, 220, 80)
        val second = Box(20, 100, 220, 140)
        val anim = Box(0, 160, w, 320)
        val words = listOf(ScreenText(first, "最初の行"))
        sim.frame(blank().also { drawText(it, first, seed = 1) }, 0)
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(250) { words })

        // 1 秒後：新的一行出現，同時下半部開始一閃一閃（每 300 毫秒換一次樣子）
        val more = words + ScreenText(second, "次の行")
        val before = sim.ocrCount
        var t = 1000L
        var wantedAt = -1L
        while (t <= 11_000) {
            if ((t - 1000) % 300 == 0L) {
                val phase = ((t - 1000) / 300 % 2).toInt()
                sim.frame(blank().also { drawText(it, first, 1); drawText(it, second, 2); drawText(it, anim, 10 + phase) }, t)
            }
            sim.step(t) { more }
            if (wantedAt < 0 && "次の行" in sim.tracker.wanted(emptyMap())) wantedAt = t
            t += 60
        }
        // 一直閃的一大片不會讓別的地方永遠等下去；之後也不會一直辨識
        assertTrue("新的一行在 $wantedAt 才翻", wantedAt in 1000..2800)
        val n = sim.ocrCount - before
        assertTrue("辨識了 $n 次", n in 2..6)

        // 兩大片輪流動（每 0.6 秒換一邊）：一直有一大片剛開始動，也最多等 1.5 秒
        val roam = LiveSim()
        val upper = Box(0, 160, w, 224)
        val lower = Box(0, 256, w, 320)
        roam.frame(blank().also { drawText(it, first, 1) }, 0)
        assertEquals(ScreenSettle.Why.SETTLED, roam.step(250) { words })
        t = 1000
        wantedAt = -1
        while (t <= 6000) {
            val upperMoving = (t - 1000) / 600 % 2 == 0L
            val tick = (t / 120).toInt()
            roam.frame(
                blank().also {
                    drawText(it, first, 1)
                    drawText(it, second, 2)
                    drawText(it, upper, if (upperMoving) tick else 0)
                    drawText(it, lower, if (upperMoving) 0 else tick)
                },
                t,
            )
            roam.step(t) { more }
            if (wantedAt < 0 && "次の行" in roam.tracker.wanted(emptyMap())) wantedAt = t
            t += 120
        }
        assertTrue("新的一行在 $wantedAt 才翻", wantedAt in 1000..2800)
    }

    @Test
    fun aBigFlashingAreaBacksOffButSwitchingPagesDoesNot() {
        // 一大片一閃一閃、但沒有新的字（動畫廣告、閃光特效）：越等越久
        val sim = LiveSim()
        val text = Box(20, 40, 220, 80)
        val flash = Box(0, 160, w, 320)
        val words = listOf(ScreenText(text, "上の行"))
        var t = 0L
        var on = false
        sim.frame(blank().also { drawText(it, text, 1) }, 0)
        while (t < 20_000) {
            if (t > 0 && t % 1000 == 0L) {
                on = !on
                sim.frame(blank().also { drawText(it, text, 1); if (on) drawText(it, flash, 5) }, t)
            }
            sim.step(t) { words }
            t += 100
        }
        assertTrue("閃了 20 次，辨識了 ${sim.ocrCount} 次", sim.ocrCount in 2..13)

        // 在兩頁之間切來切去（分頁、上一頁）：每次都馬上辨識，譯文馬上貼回去
        val pages = LiveSim()
        val pageA = blank().also { drawText(it, Box(0, 0, w, h), seed = 1) }
        val pageB = blank().also { drawText(it, Box(0, 0, w, h), seed = 2) }
        val wordsA = listOf(ScreenText(Box(20, 40, 220, 80), "ページA"))
        val wordsB = listOf(ScreenText(Box(20, 40, 220, 80), "ページB"))
        t = 0
        var showing = 0
        pages.frame(pageA, 0)
        val delays = ArrayList<Long>()
        var switchedAt = 0L
        var waiting = true
        while (t < 12_000) {
            if (t > 0 && t % 1000 == 0L) {
                showing = 1 - showing
                pages.frame(if (showing == 0) pageA else pageB, t)
                switchedAt = t
                waiting = true
            }
            val cur = if (showing == 0) wordsA else wordsB
            if (pages.step(t) { cur } != ScreenSettle.Why.NONE && waiting) {
                delays += t - switchedAt
                waiting = false
            }
            t += 50
        }
        assertEquals(12, delays.size)
        assertTrue("切換之後多久辨識 $delays", delays.all { it <= 300 })
    }

    @Test
    fun subtitleOverAMovingBackgroundStaysUpInsteadOfFlickering() {
        val sim = LiveSim()
        val moving = Box(0, 160, w, 320)
        val subtitle = Box(20, 280, 220, 310)
        val words = listOf(ScreenText(subtitle, "字幕の文"))
        val translations = mapOf("字幕の文" to "字幕")
        var t = 0L
        val placed = ArrayList<Long>()
        val removed = ArrayList<Long>()
        while (t <= 15_000) {
            if (sim.frame(blank().also { drawText(it, moving, seed = (t / 120).toInt()) }, t).isNotEmpty()) removed += t
            sim.step(t) { words }
            if (sim.tracker.place(translations, t)) placed += t
            t += 120
        }
        // 連續兩次看到才貼；貼上去之後背景一直在動，也至少留 2.5 秒，不會一貼上就被拿掉
        assertTrue("貼上 $placed 拿掉 $removed", placed.isNotEmpty() && placed.first() in 1500..2200)
        for ((i, r) in removed.withIndex()) assertTrue("貼上 $placed 拿掉 $removed", r - placed[i] >= 2500)
        // 拿掉之後馬上再看一次：同一句還在就貼回去，只空一下下
        assertTrue("貼上 $placed 拿掉 $removed", removed.size >= 2)
        for ((i, r) in removed.withIndex()) assertTrue("貼上 $placed 拿掉 $removed", placed[i + 1] - r <= 1200)
        // 辨識的次數有上限：每 1.5 秒頂多一次
        assertTrue("辨識了 ${sim.ocrCount} 次", sim.ocrCount <= 11)
    }

    @Test
    fun failedOcrIsRetriedLaterWithoutTrustingOldText() {
        val sim = LiveSim()
        val still = Box(20, 40, 220, 80)
        val typing = Box(20, 200, 220, 230)
        sim.frame(blank().also { drawText(it, still, seed = 1) }, 0)
        sim.frame(blank().also { drawText(it, still, seed = 1); drawText(it, typing, seed = 2) }, 300)
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(300) { listOf(ScreenText(still, "前の行"), ScreenText(typing, "途中")) })
        // 下面的字又變了，這時辨識失敗
        sim.frame(blank().also { drawText(it, still, seed = 1); drawText(it, typing, seed = 3) }, 400)
        sim.live.refresh(700)
        assertEquals(ScreenSettle.Why.SETTLED, sim.settle.decide(700))
        sim.live.onOcrFailed(700)
        // 辨識失敗前看到的「途中」不能因為之後停下來了就拿去翻（底下已經換了）
        for (t in listOf(800L, 1000L, 1500L)) {
            assertEquals(ScreenSettle.Why.NONE, sim.step(t) { emptyList() })
            assertEquals(listOf("前の行"), sim.tracker.wanted(emptyMap()))
        }
        // 隔一秒再試一次
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(1700) { listOf(ScreenText(still, "前の行"), ScreenText(typing, "最後")) })
        assertEquals(setOf("前の行", "最後"), sim.tracker.wanted(emptyMap()).toSet())
    }

    @Test
    fun textUnderTheStatusBarIsReadOnceTheBarHides() {
        val bar = Box(0, 0, w, 12)
        val top = Box(20, 0, 220, 12)
        val sim = LiveSim(ignore = listOf(bar))
        val screen = blank().also { drawText(it, top, seed = 1); drawText(it, Box(20, 100, 220, 140), seed = 2) }
        val words = listOf(ScreenText(Box(20, 100, 220, 140), "本文"))
        sim.frame(screen, 0)
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(250) { words })
        // 遊戲切成全螢幕，狀態列藏起來了（系統晚一點才告訴我們，那時畫面已經不會再變）
        sim.ignore = emptyList()
        sim.frame(screen, 2000)
        assertEquals(ScreenSettle.Why.NONE, sim.step(2000) { words })
        assertEquals(ScreenSettle.Why.SETTLED, sim.step(2250) { words + ScreenText(top, "上の字") })
        assertTrue("上の字" in sim.tracker.wanted(emptyMap()))
    }

    @Test
    fun blinkingCursorWaitsLongerEachTimeButBigChangesDoNot() {
        val settle = ScreenSettle(scale = factor)
        val tw = w / factor
        val base = blank().also { drawText(it, Box(20, 40, 220, 80), seed = 1) }
        val cursor = Box(100, 200, 104, 216)
        fun withCursor(on: Boolean) = thumb(base.copyOf().also { s ->
            if (on) for (y in cursor.top until cursor.bottom) for (x in cursor.left until cursor.right) s[y * w + x] = black
        })
        settle.onFrame(withCursor(false), tw, emptyList(), 0)
        assertEquals(ScreenSettle.Why.SETTLED, settle.decide(250))
        settle.onOcr(250, ScreenSettle.Why.SETTLED, productive = true)

        // 游標每 500 毫秒閃一次，辨識了也沒有新的字：越等越久
        var t = 500L
        var on = true
        var count = 0
        while (t < 20_000) {
            settle.onFrame(withCursor(on), tw, emptyList(), t)
            on = !on
            for (dt in 0L until 500L step 50L) {
                if (settle.decide(t + dt) != ScreenSettle.Why.NONE) {
                    count++
                    settle.onOcr(t + dt, ScreenSettle.Why.SETTLED, productive = false)
                }
            }
            t += 500
        }
        assertTrue("游標觸發了 $count 次辨識", count in 2..6)

        // 整個畫面換了（捲動、翻頁）：馬上照常辨識，游標那一塊也不用再等
        val page = blank().also { drawText(it, Box(0, 0, w, h), seed = 5) }
        settle.onFrame(thumb(page), tw, emptyList(), t)
        assertEquals(ScreenSettle.Why.NONE, settle.decide(t + 100))
        assertEquals(ScreenSettle.Why.SETTLED, settle.decide(t + 250))
        settle.onOcr(t + 250, ScreenSettle.Why.SETTLED, productive = true)
        // 之後在游標的位置打了一個字：停下來就辨識
        val typed = page.copyOf().also { s ->
            for (y in cursor.top until cursor.bottom) for (x in cursor.left until cursor.right) s[y * w + x] = black
        }
        settle.onFrame(thumb(typed), tw, emptyList(), t + 1000)
        assertEquals(ScreenSettle.Why.SETTLED, settle.decide(t + 1250))
    }

    @Test
    fun liveLooksOftenOnlyWhileSomethingIsSettling() {
        val settle = ScreenSettle(scale = factor)
        val tw = w / factor
        val a = thumb(blank())
        val b = thumb(blank().also { drawText(it, Box(20, 40, 220, 80), seed = 1) })
        settle.onFrame(a, tw, emptyList(), 0)
        settle.onOcr(300, ScreenSettle.Why.SETTLED, productive = false)
        // 什麼都沒動
        assertEquals(700L, settle.nextLookIn(1000, 120, 400, 700))
        // 剛動過：常常看
        settle.onFrame(b, tw, emptyList(), 1000)
        assertEquals(120L, settle.nextLookIn(1100, 120, 400, 700))
        // 一直動了兩秒（動態背景）：慢一點
        var t = 1000L
        var flip = false
        while (t < 3200) {
            settle.onFrame(if (flip) a else b, tw, emptyList(), t)
            flip = !flip
            t += 100
        }
        assertEquals(400L, settle.nextLookIn(t, 120, 400, 700))
    }

    @Test
    fun liveTrackerSkipsUnchangedTextAndCoveredBlocks() {
        val tracker = ScreenLiveTracker(maxWanted = 2)
        val small = ScreenText(Box(10, 10, 60, 20), "設定")
        val big = ScreenText(Box(10, 100, 230, 160), "大きい文字")
        val mid = ScreenText(Box(10, 200, 150, 230), "中くらい")
        assertEquals(ScreenLiveTracker.Found.NEW, tracker.onOcr(listOf(small, big, mid)) { true })

        // 一次只排幾塊，大的先翻
        assertEquals(listOf("大きい文字", "中くらい"), tracker.wanted(emptyMap()))
        // 剛剛翻譯失敗的先讓給其他文字，不要一直佔著名額
        assertEquals(listOf("中くらい", "設定"), tracker.wanted(emptyMap(), skip = setOf("大きい文字")))

        // 譯文和原文一樣（手機介面本來就是中文）：不貼，也不再排隊
        val translations = mapOf("設定" to "設定", "大きい文字" to "大字")
        assertTrue(tracker.place(translations))
        assertEquals(listOf("大きい文字"), tracker.shown.map { it.text })
        assertEquals(listOf("中くらい"), tracker.wanted(translations))

        // 辨識結果裡和已經貼上的譯文重疊的、和浮動按鈕重疊的都不要；一樣的字不算新的
        val button = Box(200, 250, 240, 320)
        assertEquals(
            ScreenLiveTracker.Found.NOTHING_NEW,
            tracker.onOcr(
                listOf(ScreenText(Box(0, 120, 100, 150), "大字"), ScreenText(Box(190, 260, 235, 300), "譯"), mid),
                extra = listOf(button),
            ) { true },
        )
        assertEquals(listOf("中くらい"), tracker.candidates.map { it.text })

        // 在動的地方：第一次看到不翻，同一個位置再看到差不多的字（辨識差一兩個字）才翻
        val moving = ScreenText(Box(10, 250, 150, 280), "動いている字幕です")
        tracker.onOcr(listOf(moving)) { false }
        assertEquals(emptyList<String>(), tracker.wanted(emptyMap()))
        tracker.onOcr(listOf(moving.copy(text = "動いている字幕でず"))) { false }
        assertEquals(listOf("動いている字幕でず"), tracker.wanted(emptyMap()))
        // 背景還在動：辨識之後又變了也先留著。那裡停下來了、而且和辨識時不一樣（換成別的字了）：不要了
        tracker.refresh(changed = { true }, stable = { false }, quiet = { false })
        assertEquals(listOf("動いている字幕でず"), tracker.wanted(emptyMap()))
        tracker.refresh(changed = { true }, stable = { false }, quiet = { true })
        assertEquals(emptyList<String>(), tracker.wanted(emptyMap()))

        // 切回剛剛看過的字：和上次不一樣，但最近看過
        assertEquals(ScreenLiveTracker.Found.SEEN_BEFORE, tracker.onOcr(listOf(mid)) { true })

        tracker.reset()
        assertEquals(0, tracker.shown.size)
        assertEquals(emptyList<String>(), tracker.wanted(emptyMap()))
    }

    // ── 文字排隊翻譯 ───────────────────────────────────────────────

    @Test
    fun blockTranslatorTranslatesInOrderAndRetriesFailures() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val calls = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String>()
        var failB = true
        val tr = BlockTranslator(scope, Lang.JA, onError = { errors += it }) { text, from ->
            calls += "${from.code}:$text"
            if (text == "b" && failB) throw IllegalStateException("壞掉了")
            text.uppercase()
        }
        try {
            tr.want(listOf("a", "b", "c"))
            withTimeout(5000) { tr.translations.first { it.size == 2 } }
            assertEquals(mapOf("a" to "A", "c" to "C"), tr.translations.value)
            assertEquals(listOf("ja:a", "ja:b", "ja:c"), calls.toList())
            assertEquals(listOf("壞掉了"), errors.toList())
            assertEquals(setOf("b"), tr.failedTexts)

            // 失敗的再試一次
            failB = false
            tr.retryFailed()
            withTimeout(5000) { tr.translations.first { it.size == 3 } }
            assertEquals("B", tr.translations.value["b"])
            assertTrue(tr.failedTexts.isEmpty())

            // 換方向：之前的結果清掉，用新的語言重翻
            tr.setSource(Lang.ZH)
            assertTrue(tr.translations.value.isEmpty())
            tr.want(listOf("a"))
            withTimeout(5000) { tr.translations.first { it.isNotEmpty() } }
            assertEquals("zh:a", calls.last())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun blockTranslatorRunsSeveralAtOnceUpToTheLimit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        var limit = 3
        var now = 1000L
        val tr = BlockTranslator(scope, Lang.JA, parallel = { limit }, clock = { now }) { text, _ ->
            peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            gate.await()
            running.decrementAndGet()
            text.uppercase()
        }
        try {
            val texts = ('a'..'j').map { it.toString() }
            tr.want(texts)
            // 三個同時在翻，其他的在等
            withTimeout(5000) { while (running.get() < 3) delay(5) }
            delay(100)
            assertEquals(3, running.get())
            assertNull(tr.lastRound.value)
            now = 3500L
            gate.complete(Unit)
            withTimeout(5000) { tr.translations.first { it.size == texts.size } }
            assertEquals(3, peak.get())
            assertEquals(texts.associateWith { it.uppercase() }, tr.translations.value)

            // 全部翻完之後才算一輪：十塊，從開始到結束 2.5 秒
            val round = withTimeout(5000) { tr.lastRound.first { it != null } }!!
            assertEquals(10, round.count)
            assertEquals(2500L, round.firstMs)
            assertEquals(2500L, round.totalMs)

            // 同樣的文字不會重翻；上限改了，下一批馬上用新的
            limit = 1
            peak.set(0)
            tr.want(texts + listOf("k", "l"))
            withTimeout(5000) { tr.translations.first { it.size == texts.size + 2 } }
            assertEquals(1, peak.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun blockTranslatorNeverExceedsTheLimitOrTranslatesTwice(): Unit = runBlocking {
        // 好幾個工作同時搶名額：不能擠過上限，同一塊也不能被翻兩次。這種錯要碰運氣才會出現，所以多跑幾輪
        repeat(150) { round ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val running = AtomicInteger()
            val peak = AtomicInteger()
            val calls = CopyOnWriteArrayList<String>()
            val gate = CompletableDeferred<Unit>()
            val limit = 1 + round % 3
            val tr = BlockTranslator(scope, Lang.JA, parallel = { limit }) { text, _ ->
                calls += text
                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                gate.await()
                running.decrementAndGet()
                text.uppercase()
            }
            try {
                val texts = ('a'..'j').map { it.toString() }
                tr.want(texts)
                withTimeout(5000) { while (running.get() < limit) delay(1) }
                gate.complete(Unit)
                withTimeout(5000) { tr.translations.first { it.size == texts.size } }
                val done = withTimeout(5000) { tr.lastRound.first { it != null } }!!
                assertEquals("第 $round 輪同時翻的塊數", limit, peak.get())
                assertEquals("第 $round 輪翻譯的次數", texts, calls.sorted())
                assertEquals("第 $round 輪算進這一輪的塊數", texts.size, done.count)
            } finally {
                scope.cancel()
            }
        }
    }

    /** 翻得很快時，「名額滿了」和「那一塊翻完了」常常撞在一起：不能以為整輪翻完了，提早結算。 */
    @Test
    fun blockTranslatorCountsTheWholeRound(): Unit = runBlocking {
        val texts = ('a'..'j').map { it.toString() }
        repeat(6000) { round ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val tr = BlockTranslator(scope, Lang.JA, parallel = { 1 + round % 3 }) { text, _ -> text.uppercase() }
            try {
                tr.want(texts)
                assertEquals("第 $round 輪", texts.size, withTimeout(5000) { tr.lastRound.first { it != null } }!!.count)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun blockTranslatorDropsResultsOfTheOldDirection(): Unit = runBlocking {
        // 翻到一半換方向：舊方向的譯文不能混進新的結果
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val tr = BlockTranslator(scope, Lang.JA) { text, from ->
            if (from == Lang.JA) {
                started.complete(Unit)
                gate.await()
            }
            "${from.code}:$text"
        }
        try {
            tr.want(listOf("a"))
            withTimeout(5000) { started.await() }
            tr.setSource(Lang.ZH)
            gate.complete(Unit)
            tr.want(listOf("a"))
            withTimeout(5000) { tr.translations.first { it.isNotEmpty() } }
            delay(50)
            assertEquals(mapOf("a" to "zh:a"), tr.translations.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun blockTranslatorCanStartOnAnImmediateDispatcher() = runBlocking {
        // viewModelScope 用的是「馬上執行」的 dispatcher：建構到一半工作就開始跑了，那時所有屬性都要已經初始化好
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val tr = BlockTranslator(scope, Lang.JA, parallel = { 2 }) { text, _ -> text.uppercase() }
        try {
            tr.want(listOf("a", "b"))
            withTimeout(5000) { tr.translations.first { it.size == 2 } }
            assertEquals(2, withTimeout(5000) { tr.lastRound.first { it != null } }!!.count)
        } finally {
            scope.cancel()
        }
    }

    // ── 直排文字（漫畫對話框）──────────────────────────────────────

    private fun column(text: String, left: Int, top: Int, width: Int = 30) =
        TextLine(text, Box(left, top, left + width, top + text.length * width))

    @Test
    fun verticalColumnsAreReadRightToLeftAndMergedPerBubble() {
        // 一個對話框被拆成三塊（每一欄一塊），順序還是亂的；右邊遠處是另一個對話框
        val bubble = listOf(
            TextGroup(listOf(column("本気で", 160, 100))),
            TextGroup(listOf(column("お前、", 200, 100))),
            TextGroup(listOf(column("言ってるのか", 120, 110), column("？", 85, 110))),
        )
        val other = TextGroup(listOf(column("逃げろ！", 400, 90), column("早く", 360, 90)))
        val caption = TextGroup(listOf(TextLine("第3話 決戦", Box(100, 20, 320, 50))))

        val merged = TextLayout.arrange(bubble + other + caption)
        assertEquals(3, merged.size)
        assertEquals(listOf("お前、", "本気で", "言ってるのか", "？"), merged[0].lines.map { it.text })
        assertEquals(Box(85, 100, 230, 290), merged[0].box)
        assertEquals(listOf("逃げろ！", "早く"), merged[1].lines.map { it.text })
        assertEquals(caption, merged[2])

        // 關掉合併時完全不動：保留文字辨識原本的分塊和順序
        assertEquals(bubble + other + caption, TextLayout.arrange(bubble + other + caption, merge = false))
    }

    @Test
    fun verticalColumnSplitIntoPiecesIsReadTopToBottom() {
        // 同一欄被拆成上下兩段，下面那段（句尾的「！」）的中心偏右了幾個像素：還是要接在後面
        val body = TextLine("逃げろ", Box(200, 100, 230, 190))
        val mark = TextLine("！", Box(204, 195, 230, 225))
        val next = TextLine("早く行け", Box(160, 100, 190, 220))
        val out = TextLayout.arrange(listOf(TextGroup(listOf(mark, next, body))))
        assertEquals(listOf("逃げろ", "！", "早く行け"), out.single().lines.map { it.text })
    }

    @Test
    fun verticalMergeIgnoresSmallTextBesideTheBubble() {
        val bubble = TextGroup(listOf(TextLine("そうだな", Box(300, 100, 340, 260))))
        // 旁邊的小字（字只有一半大）：就算靠得很近也不是同一句話
        val aside = TextGroup(listOf(TextLine("ちいさい", Box(275, 100, 293, 172))))
        // 振假名：緊貼在右邊的一小欄
        val ruby = TextGroup(listOf(TextLine("ふり", Box(342, 110, 356, 138))))
        assertFalse(TextLayout.sameBubble(bubble, aside))
        assertFalse(TextLayout.sameBubble(bubble, ruby))
        // 字差不多大（假名的欄比漢字窄一點）還是會合併
        val kana = TextGroup(listOf(TextLine("ですよね", Box(256, 100, 290, 250))))
        assertTrue(TextLayout.sameBubble(bubble, kana))
    }

    @Test
    fun blockTranslatorDropsOffScreenBlocksOnlyWhenSlotsAreNeeded(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = java.util.concurrent.CopyOnWriteArrayList<String>()
        val cancelled = java.util.concurrent.CopyOnWriteArrayList<String>()
        val gate = CompletableDeferred<Unit>()
        val tr = BlockTranslator(scope, Lang.JA, parallel = { 2 }) { text, _ ->
            started += text
            try {
                gate.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled += text
                throw e
            }
            text.uppercase()
        }
        try {
            tr.want(listOf("a", "b"))
            withTimeout(5000) { while (started.size < 2) delay(5) }

            // 畫面換成只有一塊新的：名額滿了，停掉一塊舊的讓位就夠了，另一塊繼續翻完
            tr.want(listOf("c"))
            withTimeout(5000) { while ("c" !in started) delay(5) }
            assertEquals(1, cancelled.size)

            // 沒有新的在等：舊的不用停
            tr.want(emptyList())
            delay(100)
            assertEquals(1, cancelled.size)

            gate.complete(Unit)
            val survivor = listOf("a", "b").single { it !in cancelled }
            withTimeout(5000) { tr.translations.first { it.size == 2 } }
            assertEquals(mapOf(survivor to survivor.uppercase(), "c" to "C"), tr.translations.value)
            // 被讓位的那一塊不算失敗：回到畫面上會再翻一次
            assertTrue(tr.failedTexts.isEmpty())
            tr.want(cancelled.toList())
            withTimeout(5000) { tr.translations.first { it.size == 3 } }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun verticalMergeLeavesSeparateBubblesAndHorizontalTextAlone() {
        val a = TextGroup(listOf(column("そうだな", 300, 100)))
        // 隔了超過一欄的寬度：不同的對話框
        val far = TextGroup(listOf(column("なるほど", 240, 100)))
        // 左右緊鄰但上下幾乎沒有重疊：上下兩個對話框
        val below = TextGroup(listOf(column("まさか", 265, 215)))
        // 橫排的兩行（寬大於高）不會被當成直排
        val horizontal = TextGroup(
            listOf(TextLine("営業時間のお知らせ", Box(10, 400, 280, 430)), TextLine("本日は休業します", Box(10, 435, 250, 465))),
        )
        assertFalse(TextLayout.sameBubble(a, far))
        assertFalse(TextLayout.sameBubble(a, below))
        assertFalse(TextLayout.isVertical(horizontal))
        val out = TextLayout.arrange(listOf(a, far, below, horizontal))
        assertEquals(listOf(a, far, below, horizontal), out)
    }

    // ── 左上角的模型狀態提示 ────────────────────────────────────────

    @Test
    fun engineNoticeShowsLoadingSwitchingDoneAndErrors() {
        val now = 100_000L
        val idle = EngineNotices.of(LlmStatus.Idle, AsrStatus.Idle, now)
        assertNull(idle)

        val loading = EngineNotices.of(LlmStatus.Loading("Hy-MT3 1.8B", null, now - 2000), AsrStatus.Idle, now)!!
        assertEquals(NoticeKind.LOADING, loading.kind)
        assertEquals("載入翻譯模型中", loading.title)
        assertEquals("Hy-MT3 1.8B", loading.detail)
        assertEquals(now - 2000, loading.since)

        val switching = EngineNotices.of(LlmStatus.Loading("PLaMo", "Hy-MT3 1.8B", now), AsrStatus.Idle, now)!!
        assertEquals("切換翻譯模型中", switching.title)
        assertEquals("Hy-MT3 1.8B → PLaMo", switching.detail)

        val reload = EngineNotices.of(LlmStatus.Loading("PLaMo", "PLaMo", now), AsrStatus.Idle, now)!!
        assertEquals("重新載入翻譯模型中", reload.title)

        val asr = EngineNotices.of(LlmStatus.Ready("PLaMo", "", 1500, now - 60_000), AsrStatus.Loading("SenseVoice", now), now)!!
        assertEquals("載入語音模型中", asr.title)

        val both = EngineNotices.of(LlmStatus.Loading("PLaMo", null, now - 500), AsrStatus.Loading("SenseVoice", now), now)!!
        assertEquals("載入模型中", both.title)
        assertEquals(now - 500, both.since)

        // 剛載入完成：提示幾秒後自己消失
        val ready = LlmStatus.Ready("PLaMo", "", 3250, now - 1000)
        val done = EngineNotices.of(ready, AsrStatus.Idle, now)!!
        assertEquals(NoticeKind.DONE, done.kind)
        assertEquals("PLaMo（3.2 秒）", done.detail)
        assertNull(EngineNotices.of(ready, AsrStatus.Idle, now + EngineNotices.DONE_FLASH_MS))

        // 載入失敗會一直顯示；只用雲端時不顯示本地翻譯模型的錯誤
        val error = EngineNotices.of(LlmStatus.Error("無法載入 X"), AsrStatus.Idle, now)!!
        assertEquals(NoticeKind.ERROR, error.kind)
        assertNull(EngineNotices.of(LlmStatus.Error("無法載入 X"), AsrStatus.Idle, now, localInUse = false))
        val asrError = EngineNotices.of(LlmStatus.Idle, AsrStatus.Error("無法載入 Y"), now, localInUse = false)!!
        assertEquals("語音模型載入失敗", asrError.title)
    }
}
