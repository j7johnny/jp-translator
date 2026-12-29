package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.Fog
import tw.jptranslator.engine.vision.OverlayStyle
import tw.jptranslator.engine.vision.ScreenDiff
import tw.jptranslator.engine.vision.ScreenLiveTracker
import tw.jptranslator.engine.vision.ScreenTapSession
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.engine.vision.Veil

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
        val base = bg(120)
        val fog = Fog.make(pixels { x, y -> if (stroke(x, y)) white else bg(x) }, box, TextInk(base, white, 40), blur = 0.15f)
        assertNotNull(fog)
        for (cy in 0 until fog!!.rows) for (cx in 0 until fog.cols) {
            val at = ((cx + 0.5f) * fog.cell).toInt()
            // 霧比較濃：模糊完的背景再往底色靠四成
            val d = ScreenDiff.delta(fog.colors[cy * fog.cols + cx], toward(bg(at), base, OverlayStyle.TINT_DEFAULT / 100f))
            assertTrue("($cx,$cy) 差 $d：不能有字的白色留下來", d <= 12)
        }
        // 還是跟著背景：左邊比右邊暗
        assertTrue(blue(fog.colors[0]) + 20 < blue(fog.colors[fog.cols - 1]))
    }

    private fun blue(c: Int) = c and 0xFF

    private fun toward(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** 霧要濃到看不出底下的花紋（設計規格 §9）：很花的背景，霧上相鄰兩格的顏色幾乎一樣，而且比原本的背景更靠近底色。 */
    @Test
    fun busyBackgroundTurnsIntoAnEvenHaze() {
        val base = 0xFF606060.toInt()
        // 棋盤格：一格 10 個像素，深淺差很多
        fun bg(x: Int, y: Int) = if ((x / 10 + y / 10) % 2 == 0) 0xFF202020.toInt() else 0xFFA0A0A0.toInt()
        val fog = Fog.make(pixels { x, y -> bg(x, y) }, box, TextInk(base, white, 40))!!
        for (cy in 0 until fog.rows) for (cx in 1 until fog.cols) {
            val d = ScreenDiff.delta(fog.colors[cy * fog.cols + cx], fog.colors[cy * fog.cols + cx - 1])
            assertTrue("($cx,$cy) 和左邊差 $d：花紋還看得出來", d <= 16)
        }
        assertTrue(fog.colors.all { ScreenDiff.delta(it, base) <= 40 })
    }

    @Test
    fun movedFogKeepsItsColors() {
        fun bg(x: Int) = (0xFF shl 24) or ((20 + x / 4) shl 16) or (40 shl 8) or (60 + x / 3)
        val fog = Fog.make(pixels { x, _ -> bg(x) }, box, TextInk(bg(120), white, 40))!!
        val moved = fog.moved(7, -5)
        assertEquals(Box(107, 195, 347, 255), moved.box)
        assertTrue(fog.colors.contentEquals(moved.colors))
        assertEquals(fog.cell, moved.cell)
        assertEquals(fog.cols, moved.cols)
        assertTrue(fog.moved(0, 0) === fog)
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

    // ── 半透明視窗上的底：把透出來的原文先扣掉 ──

    /** 疊在 [under] 上、不透明度 [alpha] 的視窗畫了 [over]，看到的是什麼。 */
    private fun shown(over: Int, under: Int, alpha: Float): Int {
        fun ch(s: Int) = (((over shr s) and 0xFF) * alpha + ((under shr s) and 0xFF) * (1 - alpha) + 0.5f).toInt()
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun spread(colors: List<Int>) = listOf(16, 8, 0).maxOf { s -> colors.maxOf { (it shr s) and 0xFF } - colors.minOf { (it shr s) and 0xFF } }

    @Test
    fun originalTextDoesNotShowThroughTheWindow() {
        val cases = listOf(
            "白底黑字" to (white to black),
            "黑底白字" to (black to white),
            "紅底白字" to (0xFFD02030.toInt() to white),
            "灰底藍字" to (0xFFC8C8C8.toInt() to 0xFF2040B0.toInt()),
        )
        for ((name, c) in cases) {
            val (bg, fg) = c
            val px = pixels { x, y -> if (stroke(x, y)) fg else if (stroke(x + 1, y)) toward(bg, fg, 0.5f) else bg }
            val veil = Veil.make(px, box, 0.8f, null, bg)!!
            val plain = spread(px.map { shown(bg, it, 0.8f) })
            val now = spread(px.indices.map { shown(veil.colors[it], px[it], 0.8f) })
            println("$name：原文和底差 $plain → $now")
            assertTrue("$name：還看得到原文（$now）", now <= 2)
            assertTrue(plain >= 20)
        }
    }

    /** 背景有漸層時也一樣：看到的只有霧，沒有原文；黃色的底不能變綠。 */
    @Test
    fun veilShowsTheFogAndKeepsTheHue() {
        fun bg(x: Int) = (0xFF shl 24) or ((200 + x / 6) shl 16) or ((150 + x / 6) shl 8) or 60
        val px = pixels { x, y -> if (stroke(x, y)) black else bg(x) }
        val ink = TextInk(bg(120), black, 40)
        val fog = Fog.make(px, box, ink, 0.5f, 0f)!!
        val veil = Veil.make(px, box, 0.8f, fog, ink.background)!!
        val seen = px.indices.map { shown(veil.colors[it], px[it], 0.8f) }
        // 相鄰兩點（一點在筆畫上、一點不在）看起來一樣
        for (y in 20 until 40) for (x in 1 until box.width) {
            val i = y * box.width + x
            assertTrue("($x,$y)", ScreenDiff.delta(seen[i], seen[i - 1]) <= 3)
        }
        val mid = seen[30 * box.width + 120]
        val ratio = ((mid shr 16) and 0xFF).toFloat() / ((mid shr 8) and 0xFF)
        assertEquals("紅和綠的比例不變", 220f / 170f, ratio, 0.06f)
    }

    @Test
    fun opaqueWindowNeedsNoVeil() {
        assertNull(Veil.make(pixels { _, _ -> white }, box, 1f, null, white))
    }

    @Test
    fun unknownPixelsKeepTheWantedColor() {
        val want = 0xFF808080.toInt()
        val veil = Veil.make(IntArray(box.width * box.height), box, 0.8f, null, want)!!
        assertTrue(veil.colors.all { ScreenDiff.delta(it, want) <= 1 })
    }

    @Test
    fun veilIsFastEnough() {
        val big = Box(0, 0, 1200, 120)
        val px = IntArray(big.width * big.height) { if (stroke(it % 1200, it / 1200 % 60)) white else (0xFF shl 24) or (it % 97) }
        val ink = TextInk((0xFF shl 24) or 48, white, 40)
        fun once() = Fog.make(px, big, ink).let { f -> Veil.make(px, big, 0.8f, f, ink.background) }
        repeat(20) { once() }
        val t0 = System.nanoTime()
        repeat(20) { once() }
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("霧＋扣原文：一頁 20 塊 $ms 毫秒")
        assertTrue("$ms 毫秒", ms < 1500)
    }
}
