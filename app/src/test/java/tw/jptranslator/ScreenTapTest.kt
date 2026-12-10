package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.ScreenTapSession
import tw.jptranslator.engine.vision.ScreenTapSession.Change
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.TextInk
import kotlin.math.abs
import kotlin.math.max

/** 「點一下翻譯」什麼時候清掉譯文，以及譯文照原文的底色、字色畫。 */
class ScreenTapTest {

    // ── 模擬一個小螢幕（和 VisionTest 一樣：240×320，縮圖每 4 點取 1 點）──

    private val w = 240
    private val h = 320
    private val factor = 4
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun blank() = IntArray(w * h) { white }

    private fun drawText(screen: IntArray, box: Box, seed: Int) {
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) {
                if ((x + y * 3 + seed * 7) % 5 == 0) screen[y * w + x] = black
            }
        }
    }

    private fun fill(screen: IntArray, box: Box, color: Int) {
        for (y in box.top until box.bottom) for (x in box.left until box.right) screen[y * w + x] = color
    }

    /** 模擬 80% 不透明的譯文視窗。 */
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

    /** 比較像真的譯文：80% 不透明的底色上寫著中文（筆畫比原文密），底下的畫面透出 20%。 */
    private fun withTranslations(screen: IntArray, overlays: List<Box>): IntArray {
        val out = screen.copyOf()
        for (b in overlays) {
            for (y in b.top until b.bottom) {
                for (x in b.left until b.right) {
                    val top = if ((x * 2 + y) % 3 == 0) 0 else 255
                    val under = out[y * w + x] and 0xFF
                    val v = (0.8 * top + 0.2 * under).toInt()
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

    private fun thumb(screen: IntArray): IntArray {
        val tw = w / factor
        val th = h / factor
        return IntArray(tw * th) { i -> screen[(i / tw) * factor * w + (i % tw) * factor] }
    }

    private val a = Box(20, 40, 220, 70)
    private val b = Box(20, 120, 220, 150)
    private val c = Box(20, 200, 220, 230)

    private fun page(seedA: Int = 1, seedB: Int = 2, seedC: Int = 3, dy: Int = 0) = blank().also {
        drawText(it, Box(a.left, a.top + dy, a.right, a.bottom + dy), seedA)
        drawText(it, Box(b.left, b.top + dy, b.right, b.bottom + dy), seedB)
        drawText(it, Box(c.left, c.top + dy, c.right, c.bottom + dy), seedC)
    }

    private val texts = listOf(ScreenText(a, "あ"), ScreenText(b, "い"), ScreenText(c, "う"))

    private fun ScreenTapSession.frame(screen: IntArray, now: Long, ignore: List<Box> = emptyList(), real: Boolean = false): Change {
        val shown = tracker.shown.map { it.box }
        val seen = if (real) withTranslations(screen, shown) else withOverlays(screen, shown)
        return onFrame(thumb(seen), w / factor, ignore, now) { box -> crop(seen, box) }
    }

    // ── 點一下翻譯 ────────────────────────────────────────────────

    @Test
    fun tapTranslationStaysWhileTheScreenStaysStill() {
        val s = ScreenTapSession(scale = factor)
        val screen = page()
        s.start(thumb(screen), w / factor, texts)
        assertTrue(s.active)
        assertEquals(3, s.total)
        assertEquals(3, s.tracker.wanted(emptyMap()).size)

        // 畫面沒動：什麼都不用做
        assertEquals(Change.NONE, s.frame(screen, 100))
        // 翻好一句貼一句：自己的譯文蓋上去不算畫面變了
        assertTrue(s.tracker.place(mapOf("あ" to "啊"), 200))
        assertEquals(Change.NONE, s.frame(screen, 300))
        assertEquals(Change.NONE, s.frame(screen, 400))
        assertTrue(s.tracker.place(mapOf("あ" to "啊", "い" to "咿", "う" to "嗚"), 500))
        assertEquals(Change.NONE, s.frame(screen, 600))
        assertEquals(Change.NONE, s.frame(screen, 700))
        assertEquals(3, s.tracker.shown.size)
    }

    @Test
    fun tapTranslationClearsWhenThePageScrolls() {
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(page()), w / factor, texts)
        s.tracker.place(mapOf("あ" to "啊"), 0)
        assertEquals(Change.NONE, s.frame(page(), 100))
        // 往上捲了一點：字都換了位置 → 全部收起來
        assertEquals(Change.ALL, s.frame(page(dy = -14), 200))
        assertFalse(s.active)
        assertTrue(s.tracker.shown.isEmpty())
        assertTrue(s.tracker.candidates.isEmpty())
        // 收起來之後就不管了
        assertEquals(Change.NONE, s.frame(page(dy = -30), 300))
    }

    @Test
    fun twoBlocksChangingAtOnceClearsEverything() {
        // 五塊字裡面有兩塊同時換了（聊天室來了新訊息、列表更新）：當成換了畫面
        val boxes = (0 until 5).map { i -> Box(20, 20 + i * 60, 220, 50 + i * 60) }
        fun screen(vararg seeds: Int) = blank().also { s -> boxes.forEachIndexed { i, box -> drawText(s, box, seeds[i]) } }
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(screen(1, 2, 3, 4, 5)), w / factor, boxes.mapIndexed { i, box -> ScreenText(box, "字$i") })
        assertEquals(Change.NONE, s.frame(screen(1, 2, 3, 4, 5), 100))
        assertEquals(Change.ALL, s.frame(screen(1, 6, 3, 8, 5), 200))
    }

    @Test
    fun aScrollRightAfterEverythingIsPlacedStillClears() {
        // 譯文一次全部貼上去（翻過的字、一批翻完），貼上之後看到的第一張畫面就已經捲了一點：
        // 譯文底下被蓋住看不出來，要從旁邊看出字移動了
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(page()), w / factor, texts)
        assertTrue(s.tracker.place(mapOf("あ" to "啊", "い" to "咿", "う" to "嗚"), 0))
        assertEquals(Change.ALL, s.frame(page(dy = -14), 100))
        assertFalse(s.active)

        // 只捲了其中一塊旁邊（例如一塊字在動）：只拿掉那一塊
        val s2 = ScreenTapSession(scale = factor)
        s2.start(thumb(page()), w / factor, texts)
        s2.tracker.place(mapOf("あ" to "啊", "い" to "咿", "う" to "嗚"), 0)
        val oneMoved = page().also { scr ->
            fill(scr, Box(c.left, c.top - 20, c.right, c.bottom + 20), white)
            drawText(scr, Box(c.left, c.top - 12, c.right, c.bottom - 12), 3)
        }
        assertEquals(Change.SOME, s2.frame(oneMoved, 100))
        assertEquals(listOf("あ", "い"), s2.tracker.shown.map { it.text })

        // 畫面沒動的話，第一張照常當作基準，之後也不會被拿掉
        val s3 = ScreenTapSession(scale = factor)
        s3.start(thumb(page()), w / factor, texts)
        s3.tracker.place(mapOf("あ" to "啊", "い" to "咿", "う" to "嗚"), 0)
        assertEquals(Change.NONE, s3.frame(page(), 100, real = true))
        assertEquals(Change.NONE, s3.frame(page(), 200, real = true))
        assertEquals(3, s3.tracker.shown.size)
    }

    @Test
    fun tapTranslationClearsWhenTheTextUnderAShownTranslationChanges() {
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(page()), w / factor, texts)
        s.tracker.place(mapOf("あ" to "啊", "い" to "咿", "う" to "嗚"), 0)
        assertEquals(Change.NONE, s.frame(page(), 100))
        // 翻到下一頁：每一塊底下的字都換了
        assertEquals(Change.ALL, s.frame(page(seedA = 4, seedB = 5, seedC = 6), 200))
        assertFalse(s.active)
    }

    @Test
    fun onlyOneBlockChangingDropsJustThatBlock() {
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(page()), w / factor, texts)
        s.tracker.place(mapOf("あ" to "啊"), 0)
        assertEquals(Change.NONE, s.frame(page(), 100))
        // 只有一塊在變（倒數的數字、跑出來的一行字）：只拿掉那一塊，其他的照樣翻
        assertEquals(Change.SOME, s.frame(page(seedC = 9), 200))
        assertTrue(s.active)
        assertEquals(listOf("い"), s.tracker.wanted(emptyMap()))
        assertEquals(1, s.tracker.shown.size)

        // 貼上去的那一塊底下換了字：拿掉它
        val s2 = ScreenTapSession(scale = factor)
        s2.start(thumb(page()), w / factor, texts)
        s2.tracker.place(mapOf("あ" to "啊"), 0)
        assertEquals(Change.NONE, s2.frame(page(), 100))
        assertEquals(Change.SOME, s2.frame(page(seedA = 8), 200))
        assertTrue(s2.tracker.shown.isEmpty())
        assertEquals(2, s2.tracker.wanted(emptyMap()).size)
    }

    @Test
    fun smallAnimationsTheButtonAndTheStatusBarDoNotClear() {
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(page()), w / factor, texts)
        s.tracker.place(mapOf("あ" to "啊"), 0)
        assertEquals(Change.NONE, s.frame(page(), 100))
        // 沒有字的地方有個小動畫（游標、小圖示）
        val blink = page().also { fill(it, Box(200, 280, 212, 292), 0xFF3366CC.toInt()) }
        assertEquals(Change.NONE, s.frame(blink, 200))
        // 浮動按鈕（按下去會變色，常常就停在字上面）和狀態列的時間：不算
        val bubble = Box(160, 190, 240, 270)
        val statusBar = Box(0, 0, 240, 16)
        val busy = page().also {
            fill(it, bubble, 0xFFC23B22.toInt())
            fill(it, statusBar, 0xFF202020.toInt())
        }
        assertEquals(Change.NONE, s.frame(busy, 300, ignore = listOf(bubble, statusBar)))
        assertTrue(s.active)
    }

    @Test
    fun aPageFullOfTranslationsDoesNotClearItself() {
        // 漫畫、文章：譯文蓋住大半個畫面，自己的譯文不能算成「畫面變了」
        val blocks = (0 until 8).map { i -> Box(10, 10 + i * 38, 230, 44 + i * 38) }
        val screen = blank().also { s -> blocks.forEachIndexed { i, box -> drawText(s, box, i) } }
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(screen), w / factor, blocks.mapIndexed { i, box -> ScreenText(box, "字$i") })
        assertEquals(Change.NONE, s.frame(screen, 100))
        for (n in 1..8) {
            s.tracker.place((0 until n).associate { "字$it" to "譯$it" }, n * 100L)
            assertEquals("貼了 $n 塊", Change.NONE, s.frame(screen, n * 100L + 50, real = true))
        }
        assertEquals(8, s.tracker.shown.size)
    }

    @Test
    fun aBigChangeElsewhereClearsEverything() {
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(page()), w / factor, texts.take(2))
        s.tracker.place(mapOf("あ" to "啊"), 0)
        assertEquals(Change.NONE, s.frame(page(), 100))
        // 換 App、跳出全螢幕的畫面：下半部整個都變了（那裡沒有字）
        val other = page().also { fill(it, Box(0, 160, 240, 320), 0xFF225533.toInt()) }
        assertEquals(Change.ALL, s.frame(other, 200))

        // 螢幕旋轉（縮圖大小不一樣）也一樣
        val s2 = ScreenTapSession(scale = factor)
        s2.start(thumb(page()), w / factor, texts)
        assertEquals(Change.ALL, s2.onFrame(IntArray(10), 5, emptyList(), 100) { IntArray(0) })
    }

    @Test
    fun tapTranslationKeepsTheColoursOfTheOriginalText() {
        val ink = TextInk(0xFFFDF0C8.toInt(), 0xFF781414.toInt())
        val s = ScreenTapSession(scale = factor)
        s.start(thumb(page()), w / factor, listOf(ScreenText(a, "あ", ink), ScreenText(b, "い")))
        s.tracker.place(mapOf("あ" to "啊", "い" to "咿"), 0)
        assertEquals(ink, s.tracker.shown.first { it.text == "あ" }.ink)
        assertEquals(null, s.tracker.shown.first { it.text == "い" }.ink)
    }

    // ── 原文的顏色 ────────────────────────────────────────────────

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun close(expected: Int, actual: Int, tolerance: Int = 6): Boolean {
        fun ch(c: Int, s: Int) = (c shr s) and 0xFF
        val d = max(abs(ch(expected, 16) - ch(actual, 16)), max(abs(ch(expected, 8) - ch(actual, 8)), abs(ch(expected, 0) - ch(actual, 0))))
        return d <= tolerance
    }

    @Test
    fun inkTakesTheBackgroundAndTheStrokeColour() {
        val cream = rgb(250, 240, 200)
        val red = rgb(120, 20, 20)
        val mix = rgb(185, 130, 110) // 筆畫邊緣和底色混在一起的顏色
        val width = 40
        val height = 24
        val inner = Box(6, 6, 34, 18)
        val px = IntArray(width * height) { cream }
        for (y in inner.top until inner.bottom) {
            for (x in inner.left until inner.right) {
                when ((x + y) % 4) {
                    0 -> px[y * width + x] = red
                    1 -> px[y * width + x] = mix
                }
            }
        }
        val ink = must(TextInk.sample(px, width, inner))
        assertEquals(cream, ink.background)
        assertTrue("字的顏色 ${Integer.toHexString(ink.text)}", close(red, ink.text))
    }

    @Test
    fun whiteSubtitleOnADarkVideoStaysWhiteOnDark() {
        val width = 60
        val height = 30
        val inner = Box(8, 8, 52, 22)
        // 暗暗的、有雜色的影片畫面上的白字
        val px = IntArray(width * height) { i -> rgb(20 + i % 17, 25 + i % 13, 40 + i % 11) }
        for (y in inner.top until inner.bottom) {
            for (x in inner.left until inner.right) if ((x * 3 + y) % 5 < 2) px[y * width + x] = rgb(250, 250, 250)
        }
        val ink = must(TextInk.sample(px, width, inner))
        assertTrue(TextInk.contrast(ink.text, ink.background) >= 3.0)
        assertTrue("底色 ${Integer.toHexString(ink.background)}", (ink.background shr 16 and 0xFF) < 60)
        assertTrue("字的顏色 ${Integer.toHexString(ink.text)}", close(rgb(250, 250, 250), ink.text))
    }

    @Test
    fun hardToReadColoursFallBackToBlackOrWhite() {
        val width = 30
        val height = 20
        val inner = Box(5, 5, 25, 15)
        // 深灰底上更深一點的灰字：照原本的顏色會看不清楚
        val px = IntArray(width * height) { rgb(60, 60, 60) }
        for (y in inner.top until inner.bottom) for (x in inner.left until inner.right) if ((x + y) % 3 == 0) px[y * width + x] = rgb(85, 85, 85)
        val ink = must(TextInk.sample(px, width, inner))
        assertEquals(0xFFFFFFFF.toInt(), ink.text)
        assertTrue(TextInk.contrast(ink.text, ink.background) >= 3.0)

        // 淺底上沒有字（取到空白）：黑字
        val empty = IntArray(width * height) { rgb(240, 240, 235) }
        assertEquals(black, must(TextInk.sample(empty, width, inner)).text)
        // 框整個在範圍外：取不到
        assertEquals(null, TextInk.sample(empty, width, Box(40, 40, 50, 50)))
    }

    @Test
    fun glyphSizeComesFromTheLines() {
        // 橫排兩行：一個字的大小是一行的高度
        assertEquals(30, TextInk.glyphSize(listOf(Box(0, 0, 400, 30), Box(0, 40, 260, 70)), Box(0, 0, 400, 70)))
        // 直排（漫畫）三欄：一個字的大小是一欄的寬度
        assertEquals(28, TextInk.glyphSize(listOf(Box(0, 0, 28, 300), Box(40, 0, 68, 260), Box(80, 0, 110, 200)), Box(0, 0, 110, 300)))
        // 不知道每一行在哪：整塊當作一行
        assertEquals(36, TextInk.glyphSize(emptyList(), Box(10, 10, 300, 46)))
        assertEquals(0, TextInk.glyphSize(emptyList(), Box(10, 10, 10, 46)))
    }

    @Test
    fun inkSkipsAreasThatWereMaskedOut() {
        // 字的左邊被浮動按鈕遮掉（塗成灰色）：標成透明的地方不算，底色還是白的
        val width = 40
        val height = 24
        val inner = Box(6, 6, 34, 18)
        val px = IntArray(width * height) { rgb(255, 255, 255) }
        for (y in inner.top until inner.bottom) for (x in inner.left until inner.right) if ((x + y) % 4 == 0) px[y * width + x] = rgb(10, 10, 10)
        for (y in 0 until height) for (x in 0 until 22) px[y * width + x] = 0
        val ink = must(TextInk.sample(px, width, inner))
        assertEquals(rgb(255, 255, 255), ink.background)
        assertEquals(rgb(10, 10, 10), ink.text)
        // 全部都被遮掉：取不到
        assertEquals(null, TextInk.sample(IntArray(width * height), width, inner))
    }

    @Test
    fun inkWorksWhenTheBoxTouchesTheEdgeAndOnHugeBlocks() {
        // 字的框貼著區域的邊緣（畫面最上面的字）：底色用框最外面的一圈
        val width = 20
        val px = IntArray(width * 10) { rgb(30, 60, 120) }
        for (y in 3 until 7) for (x in 4 until 16) if (x % 2 == 0) px[y * width + x] = rgb(255, 255, 255)
        val ink = must(TextInk.sample(px, width, Box(0, 0, 20, 10)))
        assertEquals(rgb(30, 60, 120), ink.background)
        assertEquals(rgb(255, 255, 255), ink.text)

        // 很大的一塊（整頁的文章）：隔幾點取一點，結果一樣
        val bw = 900
        val bh = 700
        val big = IntArray(bw * bh) { rgb(255, 255, 255) }
        for (y in 10 until bh - 10) for (x in 10 until bw - 10) if ((x + y) % 7 == 0) big[y * bw + x] = rgb(40, 40, 40)
        val bigInk = must(TextInk.sample(big, bw, Box(10, 10, bw - 10, bh - 10)))
        assertEquals(rgb(255, 255, 255), bigInk.background)
        assertTrue(close(rgb(40, 40, 40), bigInk.text))
    }

    private fun <T> must(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
