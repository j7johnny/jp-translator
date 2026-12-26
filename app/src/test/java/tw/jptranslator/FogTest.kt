package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.Fog
import tw.jptranslator.engine.vision.ScreenDiff
import tw.jptranslator.engine.vision.ScreenLiveTracker
import tw.jptranslator.engine.vision.ScreenTapSession
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.TextInk

/** 譯文底下的霧：抹掉原文、模糊過的背景。 */
class FogTest {
    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val box = Box(100, 200, 340, 260)

    /** 直的筆畫：每 12 個像素有 4 個是字。 */
    private fun stroke(x: Int, y: Int) = x % 12 < 4 && y in 10 until 50

    private fun pixels(f: (Int, Int) -> Int) = IntArray(box.width * box.height) { f(it % box.width, it / box.width) }

    @Test
    fun plainBackgroundNeedsNoFog() {
        assertNull(Fog.make(pixels { x, y -> if (stroke(x, y)) black else white }, box, TextInk(white, black, 40)))
    }

    @Test
    fun softStrokeEdgesLeaveNoStains() {
        // 筆畫兩側各有一個混色的像素：不能留下髒痕，純色就還是純色
        val grey = 0xFFB0B0B0.toInt()
        fun c(x: Int, y: Int) = when {
            stroke(x, y) -> black
            stroke(x + 1, y) || stroke(x + 11, y) -> grey
            else -> white
        }
        assertNull(Fog.make(pixels(::c), box, TextInk(white, black, 40)))
    }

    @Test
    fun fastEnoughForAFullPage() {
        // 一整頁 30 塊字，每塊 900×90
        val big = Box(0, 0, 900, 90)
        val px = IntArray(big.width * big.height) { if (stroke(it % 900, it / 900 % 60)) white else (0xFF shl 24) or (it % 97) }
        val ink = TextInk((0xFF shl 24) or 48, white, 40)
        repeat(20) { Fog.make(px, big, ink) }
        val t0 = System.nanoTime()
        repeat(30) { Fog.make(px, big, ink) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("霧：一頁 30 塊 $ms 毫秒")
        assertTrue("$ms 毫秒", ms < 500)
    }

    @Test
    fun followsTheBackgroundWithoutTheText() {
        // 由左到右變亮的藍色，上面白字
        fun bg(x: Int) = (0xFF shl 24) or ((20 + x / 4) shl 16) or (40 shl 8) or (60 + x / 3)
        val fog = Fog.make(pixels { x, y -> if (stroke(x, y)) white else bg(x) }, box, TextInk(bg(120), white, 40))
        assertNotNull(fog)
        for (cy in 0 until fog!!.rows) for (cx in 0 until fog.cols) {
            val at = ((cx + 0.5f) * fog.cell).toInt()
            val d = ScreenDiff.delta(fog.colors[cy * fog.cols + cx], bg(at))
            assertTrue("($cx,$cy) 差 $d：不能有字的白色留下來", d <= 12)
        }
    }

    @Test
    fun textStaysReadable() {
        // 右半邊很亮，白字在上面會看不清楚：那裡要往底色靠
        val dark = 0xFF202020.toInt()
        val fog = Fog.make(pixels { x, _ -> if (x < 120) dark else 0xFF787878.toInt() }, box, TextInk(dark, white, 40))!!
        assertTrue(fog.colors.all { TextInk.contrast(white, it) >= 4.4 })
    }

    @Test
    fun unknownPixelsUseTheBase() {
        // 被遮掉的地方不知道是什麼
        assertNull(Fog.make(IntArray(box.width * box.height), box, TextInk(0xFF335577.toInt(), white, 40)))
    }

    @Test
    fun comparingIgnoresTheSoftEdgeButReadingDoesNot() {
        val t = ScreenLiveTracker()
        val b = Box(100, 100, 300, 140)
        val ink = TextInk(white, black, 60)
        t.onOcr(listOf(ScreenText(b, "あ", ink))) { true }
        t.place(mapOf("あ" to "啊"))
        assertEquals(listOf(b.inflate(ScreenLiveTracker.MASK_MARGIN)), t.masks())
        assertEquals(listOf(b.inflate(11)), t.drawn())
    }

    /** 貼上譯文之後，淡出的邊緣改變了框外面幾個像素：不能當成畫面動了、把剛貼上的譯文收掉。 */
    @Test
    fun softEdgeDoesNotLookLikeTheScreenMoved() {
        val w = 400
        val h = 300
        val boxes = listOf(Box(60, 60, 260, 100), Box(60, 160, 260, 200))
        fun screen(edge: Int): IntArray = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (boxes.any { it.inflate(edge).contains(x, y) }) 0xFF405060.toInt() else if ((x / 3 + y / 3) % 2 == 0) white else black
        }
        fun thumb(px: IntArray) = IntArray(w / 4 * (h / 4)) { px[(it / (w / 4)) * 4 * w + (it % (w / 4)) * 4] }
        fun crop(px: IntArray) = { b: Box -> IntArray(b.width * b.height) { px[(b.top + it / b.width) * w + b.left + it % b.width] } }
        val plain = screen(0)
        val session = ScreenTapSession()
        session.start(thumb(plain), w / 4, listOf(ScreenText(boxes[0], "あ"), ScreenText(boxes[1], "い")))
        session.tracker.place(mapOf("あ" to "啊", "い" to "伊"))
        val covered = screen(ScreenLiveTracker.edge(null) - 1)
        repeat(3) { k ->
            assertEquals(ScreenTapSession.Change.NONE, session.onFrame(thumb(covered), w / 4, emptyList(), 100L * k, crop(covered)))
        }
        // 真的動了還是看得出來
        val moved = IntArray(w * h) { covered[(it + w * 20) % (w * h)] }
        assertEquals(ScreenTapSession.Change.ALL, session.onFrame(thumb(moved), w / 4, emptyList(), 900, crop(moved)))
    }
}
