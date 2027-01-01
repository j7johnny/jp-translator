package tw.jptranslator

import tw.jptranslator.engine.vision.ScreenText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.ocr.OcrTiming
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.Fog
import tw.jptranslator.engine.vision.LiveTextTracker
import tw.jptranslator.engine.vision.OverlayGeometry
import tw.jptranslator.engine.vision.OverlayStyle
import tw.jptranslator.engine.vision.ScreenLiveTracker
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.engine.vision.VerticalText
import tw.jptranslator.ui.camera.CameraDebug
import tw.jptranslator.ui.camera.CameraProgress
import tw.jptranslator.ui.camera.CameraSession
import tw.jptranslator.ui.camera.CameraUi
import tw.jptranslator.ui.camera.OverlayBlock
import tw.jptranslator.ui.camera.bilingual
import tw.jptranslator.ui.camera.cameraStatus
import tw.jptranslator.ui.camera.carryInks
import tw.jptranslator.ui.camera.cloudBox
import tw.jptranslator.ui.camera.lines
import tw.jptranslator.ui.camera.liveOverlayBlocks
import tw.jptranslator.ui.camera.logLine
import tw.jptranslator.ui.camera.overlayBlock
import tw.jptranslator.ui.camera.overlayBlocks
import tw.jptranslator.ui.camera.progress
import tw.jptranslator.ui.camera.savedPhotoName
import tw.jptranslator.ui.camera.sentenceCount
import tw.jptranslator.ui.components.StatusKind
import java.util.TimeZone

/** 相機頁和共用疊圖裡不碰 Android 的部分：排版的數字、要畫哪些譯文、狀態、除錯資訊、檔名、「這一次使用」。 */
class CameraPageTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    // ---- 疊圖的排版（螢幕翻譯和相機共用） ----

    @Test
    fun photoFitsInsideTheViewAndIsCentred() {
        // 橫的照片放進直的畫面：寬度貼齊，上下留黑
        val fit = OverlayGeometry.fit(4000, 3000, 1080f, 2000f)
        assertEquals(0.27f, fit.scale, 0.0001f)
        assertEquals(0f, fit.dx, 0.01f)
        assertEquals((2000f - 3000 * 0.27f) / 2, fit.dy, 0.01f)
        assertEquals(540f, fit.x(2000), 0.01f)
        assertEquals(1000f, fit.y(1500), 0.01f)
        // 直的照片放進比較寬的畫面：高度貼齊，左右留黑
        val tall = OverlayGeometry.fit(1000, 4000, 1080f, 2000f)
        assertEquals(0.5f, tall.scale, 0.0001f)
        assertEquals(290f, tall.dx, 0.01f)
        assertEquals(0f, tall.dy, 0.01f)
    }

    @Test
    fun liveFrameIsDrawnAsIs() {
        // 即時畫面和拍下來的那一格就是畫面的大小：不縮放、不位移
        assertEquals(OverlayGeometry.Fit(), OverlayGeometry.fit(1080, 2000, 1080f, 2000f))
        // 還沒排版好（大小是 0）不能除以零
        assertEquals(OverlayGeometry.Fit(), OverlayGeometry.fit(0, 0, 1080f, 2000f))
        assertEquals(OverlayGeometry.Fit(), OverlayGeometry.fit(100, 100, 0f, 0f))
    }

    /** 字級用寬度量：框高差很多（全是假名、有括號），同樣大的字量出來還是一樣（實際網頁的數字，原文 37.8）。 */
    @Test
    fun emComesFromTheWidthOfTheLine() {
        fun line(w: Int, h: Int) = Box(0, 0, w, h)
        val a = TextInk.emSize("クマの生息域を走る以上リスクをゼロにするこ", listOf(line(791, 38)), 38)
        val b = TextInk.emSize("マラソンアンケートについて", listOf(line(495, 33)), 33)
        assertEquals(37.7f, a, 0.5f)
        assertEquals(37.95f, b, 0.5f)
        // 字距拉開的大標題：不會估得比框還高
        assertEquals(123f, TextInk.emSize("開催中止", listOf(line(532, 123)), 123), 10f)
        // 英文也估得出來（實際 42）；太短的不估
        assertEquals(42f, TextInk.emSize("This guide explains how to install the application", listOf(line(949, 49)), 49), 2.5f)
        assertEquals(0f, TextInk.emSize("行", listOf(line(38, 38)), 38), 0f)
        assertEquals(0f, TextInk.emSize("マラソンについて", emptyList(), 38), 0f)
        assertEquals(38f, OverlayGeometry.maxTextSize(33, 3f, 37.8f), 0f)
    }

    @Test
    fun linePitchIsTheMedianDistance() {
        val lines = listOf(Box(0, 0, 100, 38), Box(0, 62, 100, 100), Box(0, 125, 100, 163))
        assertEquals(62.5f, TextInk.linePitch(lines, 38), 0.6f)
        assertEquals(0f, TextInk.linePitch(lines.take(1), 38), 0f)
        assertEquals("同一行左右兩段", 0f, TextInk.linePitch(listOf(Box(0, 0, 100, 38), Box(200, 3, 300, 41)), 38), 0f)
    }

    /** 一樣大的字用同一個大小；真的不一樣大的（13 和 15）不混在一起；字很少、量不準的跟著最接近的。 */
    @Test
    fun similarSizesBecomeOne() {
        fun even(vararg s: OverlayGeometry.Sized) = OverlayGeometry.evenSizes(s.toList())
        val z = OverlayGeometry::Sized
        assertEquals(listOf(38f, 38f, 38f, 51f), even(z(37f, 1, 1f, 0f), z(38f, 10, 1f, 0f), z(39.5f, 1, 1f, 0f), z(51f, 1, 1f, 0f)))
        assertEquals(listOf(34f, 34f, 38.5f, 38.5f), even(z(33.5f, 1, 1f, 0f), z(34f, 2, 1f, 0f), z(38.5f, 1, 1f, 0f), z(42f, 1, 1.15f, 0f)))
        // 18 級的四個字標題不會被拉成和 16 級的內文一樣大；兩三個字的表格欄位會跟著旁邊的
        assertEquals(listOf(41f, 46.75f), even(z(41f, 5, 1f, 0f), z(46.75f, 1, TextInk.emSlack(4f), 0f)))
        assertEquals(listOf(36f, 36f), even(z(36f, 1, 1f, 0f), z(41f, 1, TextInk.emSlack(3f), 0f)))
        assertEquals("差太多就自己一個", listOf(38f, 60f), even(z(38f, 1, 1f, 0f), z(60f, 1, 1.15f, 0f)))
        assertEquals(emptyList<Float>(), even())
    }

    /** 即時翻譯一句一句貼上去：已經在畫面上的不會因為多了一句就變大變小，新的跟著它們。 */
    @Test
    fun sizesDoNotJumpWhenMoreTextArrives() {
        val first = OverlayGeometry.evenSizes(listOf(OverlayGeometry.Sized(37f)))
        val then = OverlayGeometry.evenSizes(listOf(OverlayGeometry.Sized(37f, before = first[0]), OverlayGeometry.Sized(39f, 5), OverlayGeometry.Sized(39f, 5)))
        assertEquals(listOf(37f, 37f, 37f), then)
    }

    /** 譯文比較長：往旁邊的空白長；兩邊一樣空（按鈕）就兩邊一起；沒有空白就不動。 */
    @Test
    fun longerTranslationBorrowsEmptySpace() {
        val box = Box(100, 10, 214, 50)
        val ink = TextInk(white, black, 40, em = 38f)
        assertEquals(box, OverlayGeometry.textArea(box, "舉辦日期", ink))
        assertEquals(Box(100, 10, 257, 50), OverlayGeometry.textArea(box, "舉辦日期", ink.copy(freeRight = 190)))
        assertEquals(Box(100, 10, 230, 50), OverlayGeometry.textArea(box, "舉辦日期", ink.copy(freeRight = 16)))
        assertEquals(Box(78, 10, 235, 50), OverlayGeometry.textArea(box, "舉辦日期", ink.copy(freeLeft = 60, freeRight = 60)))
        assertEquals("短的不用借", box, OverlayGeometry.textArea(box, "日期", ink.copy(freeRight = 190)))
        assertEquals("好幾行的不用借", box, OverlayGeometry.textArea(box, "舉辦日期", ink.copy(freeRight = 190, pitch = 60f)))
    }

    @Test
    fun freeSpaceStopsAtAnythingThatIsNotBackground() {
        val row = IntArray(10) { white }.also { it[6] = black }
        assertEquals(6, TextInk.freeColumns(row, 10, white, fromLeft = true))
        assertEquals(3, TextInk.freeColumns(row, 10, white, fromLeft = false))
        row[2] = 0 // 遮掉的地方不知道有什麼
        assertEquals(2, TextInk.freeColumns(row, 10, white, fromLeft = true))
    }

    /** 即時翻譯記住的範圍要包含借來的地方，不然會辨識到自己畫上去的字；霧還是只蓋原文。 */
    @Test
    fun trackerRemembersTheBorrowedSpace() {
        val box = Box(100, 10, 214, 50)
        val ink = TextInk(white, black, 40, em = 38f, freeRight = 190)
        val t = ScreenLiveTracker()
        t.onOcr(listOf(ScreenText(box, "開催日", ink))) { true }
        t.place(mapOf("開催日" to "舉辦日期"))
        val s = t.shown.single()
        assertEquals(box, s.source)
        assertEquals(OverlayGeometry.textArea(s.source, s.translation, s.ink), s.box)
        assertTrue(s.box.right > box.right && t.masks().single().right > s.box.right)
        // 旁邊已經有別塊譯文：不借，畫的那一邊也算出一樣的
        t.onOcr(listOf(ScreenText(Box(60, 10, 96, 50), "会場", ink.copy(freeRight = 120)))) { true }
        t.place(mapOf("会場" to "活動會場地點"))
        val second = t.shown.last()
        assertEquals(second.source, second.box)
        assertEquals(second.box, OverlayGeometry.textArea(second.source, second.translation, second.ink))
    }

    /** 行距照原文；放不下就加到剛好放得下，不會變成負的。 */
    @Test
    fun leadingFollowsTheOriginal() {
        assertEquals(19f, OverlayGeometry.extraLeading(63f, 44f, 3, 98f), 0f)
        assertEquals(10f, OverlayGeometry.extraLeading(63f, 44f, 3, 20f), 0f)
        assertEquals(0f, OverlayGeometry.extraLeading(63f, 44f, 3, -4f), 0f)
        assertEquals(0f, OverlayGeometry.extraLeading(0f, 44f, 3, 98f), 0f)
        assertEquals(0f, OverlayGeometry.extraLeading(63f, 44f, 1, 98f), 0f)
    }

    @Test
    fun translationIsNeverMuchBiggerThanTheOriginal() {
        // 知道原文多大：最大到原文那一行的九成（框比字大一點點，這樣看起來差不多大）
        assertEquals(36f, OverlayGeometry.maxTextSize(40, 3f), 0f)
        // 不知道：36dp
        assertEquals(108f, OverlayGeometry.maxTextSize(0, 3f), 0f)
        // 照片縮小顯示時一個 dp 是比較多個像素，上限跟著變大，畫面上看起來一樣
        assertEquals(360f, OverlayGeometry.maxTextSize(0, 10f), 0f)
    }

    @Test
    fun oneLineIsCenteredAndAParagraphStartsAtTheTop() {
        // 只有一行的框：上下置中；行高的留白超出框時是負的
        assertEquals(2f, OverlayGeometry.textTop(44, 40, 40), 0f)
        assertEquals(-3f, OverlayGeometry.textTop(40, 46, 40), 0f)
        // 一整段（框有好幾行高）：從最上面開始排，不要浮在中間
        assertEquals(0f, OverlayGeometry.textTop(400, 180, 40), 0f)
        // 不知道原文多大：置中
        assertEquals(110f, OverlayGeometry.textTop(400, 180, 0), 0f)
    }

    @Test
    fun blurAndTintFollowTheSettings() {
        try {
            OverlayStyle.set(0, 100)
            assertEquals(0f, OverlayStyle.blur, 0f)
            assertEquals(1f, OverlayStyle.tint, 0f)
            OverlayStyle.set(250, -5)
            assertEquals(1f, OverlayStyle.blur, 0f)
            assertEquals(0f, OverlayStyle.tint, 0f)
        } finally {
            OverlayStyle.set(OverlayStyle.BLUR_DEFAULT, OverlayStyle.TINT_DEFAULT)
        }

        // 深淺相間的直條紋，中間調的底色
        val w = 240
        val h = 48
        val px = IntArray(w * h) { i -> if (i % w / 16 % 2 == 0) 0xFFB0B0B0.toInt() else white }
        val ink = TextInk(0xFFD8D8D8.toInt(), black, 32)
        val box = Box(0, 0, w, h)
        /** 相鄰兩格差多少：花紋還看不看得出來。 */
        fun pattern(f: Fog) = (1 until f.cols - 1).maxOf { kotlin.math.abs((f.colors[it] and 0xFF) - (f.colors[it - 1] and 0xFF)) }
        val weak = pattern(Fog.make(px, box, ink, blur = 0f, tint = 0f)!!)
        val strong = Fog.make(px, box, ink, blur = 1f, tint = 0f)?.let(::pattern) ?: 0
        assertTrue("霧化開到最大，花紋要幾乎不見：$weak → $strong", weak >= 8 && strong * 4 <= weak)
        // 底色：越多越接近純色，調到滿就不用存霧
        fun spread(f: Fog) = f.colors.maxOf { it and 0xFF } - f.colors.minOf { it and 0xFF }
        val light = Fog.make(px, box, ink, blur = 0f, tint = 0.1f)!!
        val heavy = Fog.make(px, box, ink, blur = 0f, tint = 0.8f)!!
        assertTrue("${spread(heavy)} < ${spread(light)}", spread(heavy) < spread(light))
        assertNull(Fog.make(px, box, ink, blur = 0.5f, tint = 1f))
    }

    @Test
    fun fogFadesOutSmoothlyWithNoHardEdge() {
        val fade = OverlayGeometry.fade(TextInk(white, black, 40))
        assertEquals(ScreenLiveTracker.edge(TextInk(white, black, 40)) - ScreenLiveTracker.MASK_MARGIN, fade)
        assertEquals(255, OverlayGeometry.fadeAlpha(0, fade))
        assertEquals(0, OverlayGeometry.fadeAlpha(fade + 1, fade))
        // 一圈比一圈淡，最外面那一圈幾乎看不到（所以不像加了框）
        val alphas = (1..fade).map { OverlayGeometry.fadeAlpha(it, fade) }
        assertEquals(alphas.sortedDescending(), alphas)
        assertEquals(alphas.distinct(), alphas)
        assertTrue(alphas.first() > 200)
        assertTrue(alphas.last() in 1..40)
        // 不用淡出
        assertEquals(0, OverlayGeometry.fadeAlpha(1, 0))
    }

    @Test
    fun fadeFollowsTheTextSize() {
        // 字大淡出的範圍大，但有上下限
        assertEquals(4, OverlayGeometry.fade(null))
        assertEquals(4, OverlayGeometry.fade(TextInk(white, black, 12)))
        assertEquals(8, OverlayGeometry.fade(TextInk(white, black, 200)))
    }

    @Test
    fun verticalColumnsAreCentredOrStartFromTheRight() {
        val box = Box(100, 100, 300, 500)
        // 兩欄、字級 40：放得下，左右置中、最長的那一欄上下置中
        val grid = VerticalText.Grid(40f, rows = 8, columns = 2)
        val o = OverlayGeometry.verticalOrigin(box, 6f, grid, longest = 5)
        assertEquals(200f + grid.width / 2, o.right, 0.01f)
        assertEquals(106f + (388f - 5 * grid.advance) / 2, o.top, 0.01f)
        // 欄太多放不下：靠右（直排從右邊讀起，開頭不能被切掉），而且不往上超出去
        val wide = VerticalText.Grid(40f, rows = 8, columns = 9)
        val w = OverlayGeometry.verticalOrigin(box, 6f, wide, longest = 20)
        assertEquals(294f, w.right, 0.01f)
        assertEquals(106f, w.top, 0.01f)
    }

    // ---- 要畫哪些譯文 ----

    private fun item(box: Box, vararg texts: String, stable: Boolean = true) = LiveTextTracker.Item(box, texts.toList(), stable)

    @Test
    fun nothingIsDrawnWithoutATranslation() {
        val box = Box(0, 0, 100, 40)
        assertNull(overlayBlock(box, "駅", null, null))
        assertNull(overlayBlock(box, "駅", "  ", null))
        // 譯文和原文一樣（數字、本來就是中文）：蓋一塊一樣的字沒有意義
        assertNull(overlayBlock(box, "2026", "2026", null))
        assertNull(overlayBlock(box, "東京", " 東京 ", null))
        assertEquals(OverlayBlock(box, "車站", "駅"), overlayBlock(box, "駅", "車站", null))
    }

    @Test
    fun liveBlocksUseWhicheverReadingHasATranslation() {
        val ink = TextInk(white, black, 30)
        val items = listOf(
            item(Box(0, 0, 100, 40), "出口", "出ロ"),
            item(Box(0, 60, 100, 100), "入ロ", "入口"),
            item(Box(0, 120, 100, 160), "改札", stable = false),
        )
        val blocks = liveOverlayBlocks(items, listOf(ink, null, null), mapOf("出口" to "出口處", "入口" to "入口處"))
        assertEquals(2, blocks.size)
        assertEquals(OverlayBlock(Box(0, 0, 100, 40), "出口處", "出口", ink), blocks[0])
        // 主要的寫法沒有譯文，另一種寫法有：用有的那一個，原文也記那一個（放大時顯示、查除錯資訊）
        assertEquals(OverlayBlock(Box(0, 60, 100, 100), "入口處", "入口"), blocks[1])
        // 沒有字：什麼都不畫
        assertTrue(liveOverlayBlocks(emptyList(), emptyList(), mapOf("a" to "b")).isEmpty())
        // 原文的樣子還沒取到（清單比較短）也不會出錯
        assertEquals(2, liveOverlayBlocks(items, emptyList(), mapOf("出口" to "出口處", "入口" to "入口處")).size)
    }

    @Test
    fun liveStateDrivesTheOverlayTheCountAndTheStatus() {
        val ink = TextInk(white, black, 30)
        val ui = CameraUi(
            liveItems = listOf(
                item(Box(0, 0, 100, 40), "出口"),
                item(Box(0, 60, 100, 100), "入口"),
                item(Box(0, 120, 100, 160), "改札", stable = false),
            ),
            liveInks = listOf(ink, null, null),
            translations = mapOf("出口" to "出口處"),
        )
        // 畫面上只畫有譯文的那一塊；「譯文 N 句」的 N 也是它
        assertEquals(listOf(OverlayBlock(Box(0, 0, 100, 40), "出口處", "出口", ink)), ui.overlayBlocks())
        assertEquals(1, ui.sentenceCount())
        // 確認過的兩塊要翻，翻好一塊；只看到一次的那一塊還不算
        assertEquals(CameraProgress(total = 2, done = 1, seen = true), ui.progress())
        assertEquals(StatusKind.BUSY to "翻譯中 1/2", cameraStatus(ui.progress(), holdMode = false))
        // 沒有字：什麼都不畫、沒有「譯文 N 句」
        assertTrue(CameraUi().overlayBlocks().isEmpty())
        assertEquals(0, CameraUi().sentenceCount())
        assertEquals(StatusKind.LIVE to "即時", cameraStatus(CameraUi().progress(), holdMode = false))
    }

    @Test
    fun cloudNumbersOnlyGoOnHorizontalText() {
        val box = Box(0, 0, 100, 40)
        assertEquals("3. 禁止進入", OverlayBlock(box, "禁止進入", "立入禁止", number = 3).label)
        assertEquals("3. 禁止進入", OverlayBlock(box, "禁止進入", "立入禁止", TextInk(white, black, 30), number = 3).label)
        // 直排一格一個字，編號會被拆開
        assertEquals("禁止進入", OverlayBlock(box, "禁止進入", "立入禁止", TextInk(white, black, 30, vertical = true), number = 3).label)
        assertEquals("禁止進入", OverlayBlock(box, "禁止進入", "立入禁止").label)
    }

    @Test
    fun cloudBoxesAreScaledBackToThePhoto() {
        // 送出去的是縮小一半的圖
        assertEquals(Box(20, 40, 200, 100), cloudBox(10, 20, 100, 50, 2f, 2f))
        assertEquals(Box(10, 20, 100, 50), cloudBox(10, 20, 100, 50, 1f, 1f))
    }

    @Test
    fun missedBlockKeepsItsLookAndTheFogMovesWithIt() {
        val fog = Fog(Box(10, 10, 110, 50), 10, 10, IntArray(40) { black })
        val ink = TextInk(white, black, 30, fog = fog)
        val before = listOf(item(Box(10, 10, 110, 50), "出口") to ink, item(Box(10, 80, 110, 120), "入口") to null)
        // 這一格沒看到「出口」，追蹤把框往右下移了一點；「入口」重新取到了
        val fresh = TextInk(black, white, 28)
        val now = listOf(item(Box(16, 14, 116, 54), "出口"), item(Box(10, 80, 110, 120), "入口"))
        val inks = carryInks(now, before) { if (it.texts.first() == "入口") fresh else null }
        assertEquals(Box(16, 14, 116, 54), inks[0]!!.fog!!.box)
        assertSame(fog.colors, inks[0]!!.fog!!.colors)
        assertEquals(ink.copy(fog = null), inks[0]!!.copy(fog = null))
        assertSame(fresh, inks[1])
    }

    @Test
    fun aDifferentBlockDoesNotInheritTheLook() {
        val ink = TextInk(white, black, 30)
        val before = listOf(item(Box(10, 10, 110, 50), "出口") to ink)
        // 文字不一樣
        assertEquals(listOf<TextInk?>(null), carryInks(listOf(item(Box(10, 10, 110, 50), "入口")), before) { null })
        // 大小不一樣（沒看到的那一輪框只會平移，大小變了就是重新辨識到的另一塊）
        assertEquals(listOf<TextInk?>(null), carryInks(listOf(item(Box(10, 10, 140, 50), "出口")), before) { null })
        // 上一格也沒取到
        assertEquals(listOf<TextInk?>(null), carryInks(listOf(item(Box(10, 10, 110, 50), "出口")), listOf(before[0].first to null)) { null })
        // 同樣的字有兩塊：拿最近的那一塊
        val far = TextInk(black, white, 30)
        val two = listOf(item(Box(10, 10, 110, 50), "出口") to ink, item(Box(10, 400, 110, 440), "出口") to far)
        assertEquals(far, carryInks(listOf(item(Box(12, 396, 112, 436), "出口")), two) { null }[0])
    }

    // ---- 狀態晶片 ----

    @Test
    fun statusChipSaysWhatTheCameraIsDoing() {
        assertEquals(StatusKind.LIVE to "即時", cameraStatus(CameraProgress(), holdMode = false))
        // 只看到一次的字還不翻，先說辨識中
        assertEquals(StatusKind.BUSY to "辨識中", cameraStatus(CameraProgress(seen = true), holdMode = false))
        assertEquals(StatusKind.BUSY to "翻譯中 1/3", cameraStatus(CameraProgress(seen = true, total = 3, done = 1), holdMode = false))
        assertEquals(StatusKind.LIVE to "即時", cameraStatus(CameraProgress(seen = true, total = 3, done = 3), holdMode = false))
        assertEquals(StatusKind.IDLE to "按住快門翻譯", cameraStatus(CameraProgress(), holdMode = true))
    }

    @Test
    fun statusChipWhenFrozen() {
        assertEquals(StatusKind.BUSY to "辨識中", cameraStatus(CameraProgress(frozen = true, analyzing = true), holdMode = false))
        assertEquals(StatusKind.BUSY to "翻譯中 0/4", cameraStatus(CameraProgress(frozen = true, total = 4), holdMode = false))
        assertEquals(StatusKind.IDLE to "定格", cameraStatus(CameraProgress(frozen = true, total = 4, done = 4), holdMode = false))
        // 照片上沒有字也是定格
        assertEquals(StatusKind.IDLE to "定格", cameraStatus(CameraProgress(frozen = true), holdMode = false))
        assertEquals(StatusKind.DONE to "放開繼續", cameraStatus(CameraProgress(frozen = true, holding = true, total = 2, done = 2), holdMode = true))
        // 雲端精翻優先
        assertEquals(StatusKind.BUSY to "雲端精翻中", cameraStatus(CameraProgress(frozen = true, cloudBusy = true, total = 4, done = 4), holdMode = false))
        assertEquals(StatusKind.BUSY to "雲端精翻中 5 句", cameraStatus(CameraProgress(frozen = true, cloudBusy = true, cloudFound = 5), holdMode = false))
    }

    // ---- 除錯資訊（專業模式） ----

    @Test
    fun debugLinesShowEveryStepThatHasNumbers() {
        // 什麼都還沒做：只有句數那一行
        assertEquals(listOf("新翻 0・這一次 0・跨次 0"), CameraDebug().lines())
        val full = CameraDebug(
            ocr = OcrTiming("PP-OCRv6・NPU", totalMs = 412, detMs = 150, recMs = 240, lines = 7),
            round = BlockTranslator.Round(count = 5, firstMs = 380, totalMs = 1650),
            translator = "Hy-MT2 1.8B・CPU",
            overlayMs = 3.26f,
            overlayCount = 5,
            counts = TranslationMemory.Counts(fresh = 3, session = 2, kept = 1),
        )
        assertEquals(
            listOf(
                "辨識 PP-OCRv6・NPU",
                "　0.41s＝找字 0.15s＋讀字 0.24s・7 行",
                "翻譯 Hy-MT2 1.8B・CPU",
                "　第一句 0.38s・整頁 1.65s・5 句",
                "疊圖 3.3ms・5 塊",
                "新翻 3・這一次 2・跨次 1",
            ),
            full.lines(),
        )
        // 沒有分開量找字、讀字的引擎：只寫總時間
        assertEquals("　0.30s・2 行", CameraDebug(ocr = OcrTiming("ML Kit", 300, lines = 2)).lines()[1])
    }

    @Test
    fun logLineHasTimesAndCountsButNoText() {
        val line = CameraDebug(
            ocr = OcrTiming("PP-OCRv6・NPU", totalMs = 412, detMs = 150, recMs = 240, lines = 7),
            round = BlockTranslator.Round(count = 5, firstMs = 380, totalMs = 1650),
            translator = "Hy-MT2 1.8B・CPU",
            overlayMs = 3.26f,
            overlayCount = 5,
            counts = TranslationMemory.Counts(fresh = 3, session = 2, kept = 1),
        ).logLine()
        assertEquals("翻譯 5 句・第一句 0.38s・整頁 1.65s・Hy-MT2 1.8B・CPU｜辨識 0.41s・7 行・PP-OCRv6・NPU｜疊圖 3.3ms｜新翻 3・這一次 2・跨次 1", line)
        assertEquals("新翻 0・這一次 0・跨次 0", CameraDebug().logLine())
    }

    // ---- 存成圖片的檔名 ----

    @Test
    fun savedPhotoIsNamedAfterTheAppAndTheTime() {
        val taipei = TimeZone.getTimeZone("Asia/Taipei")
        // 2026-12-28 15:30:45 台北時間
        val at = 1798443045000L
        assertEquals("翻譯飯糰_20261228_153045.jpg", savedPhotoName("翻譯飯糰", at, taipei))
        // 時區不同，檔名上的時間跟著手機的時間走
        assertEquals("翻譯飯糰_20261228_073045.jpg", savedPhotoName("翻譯飯糰", at, TimeZone.getTimeZone("UTC")))
    }

    @Test
    fun savedPhotoNameNeverHasCharactersAFileCannotHave() {
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals("ab_19700101_000000.jpg", savedPhotoName("a/b:*?\"<>|\\\n", 0, utc))
        assertEquals("photo_19700101_000000.jpg", savedPhotoName(" / ", 0, utc))
    }

    // ---- 「這一次使用」什麼時候開始、結束（S13） ----

    private class Log {
        val events = mutableListOf<String>()
        val session = CameraSession(onEnter = { events += "enter" }, onLeave = { events += "leave" }, awayLimitMs = 1000)
    }

    @Test
    fun sessionStartsOnTheCameraTabAndEndsWhenSwitchingTabs() {
        val log = Log()
        val s = log.session
        s.tabShown()
        // App 還沒到前景：先不開始
        assertFalse(s.active)
        s.appStarted(0)
        assertTrue(s.active)
        // 重複的事件不會重複開始
        s.tabShown()
        s.appStarted(1)
        s.tabHidden()
        assertFalse(s.active)
        s.tabHidden()
        assertEquals(listOf("enter", "leave"), log.events)
        // 再切回來是新的一次
        s.tabShown()
        assertEquals(listOf("enter", "leave", "enter"), log.events)
    }

    @Test
    fun sessionEndsWhenTheAppGoesToTheBackground() {
        val log = Log()
        val s = log.session
        s.appStarted(0)
        s.tabShown()
        s.appStopped(10)
        assertEquals(listOf("enter", "leave"), log.events)
        // 在背景時不會開始；回到前景才開始新的一次
        s.tabShown()
        assertFalse(s.active)
        s.appStarted(20)
        assertEquals(listOf("enter", "leave", "enter"), log.events)
    }

    @Test
    fun pickingAPhotoIsNotLeaving() {
        val log = Log()
        val s = log.session
        s.appStarted(0)
        s.tabShown()
        // 開相簿：照片選擇器蓋住整個 App，App 收到「退到背景」
        s.awayBegin()
        s.appStopped(100)
        assertTrue(s.active)
        // 選好回來
        s.appStarted(600)
        s.awayEnd()
        assertTrue(s.active)
        assertEquals(listOf("enter"), log.events)
        // 之後退到背景就是真的離開
        s.appStopped(700)
        assertEquals(listOf("enter", "leave"), log.events)
    }

    @Test
    fun pickerResultMayArriveBeforeTheAppIsBackInFront() {
        val log = Log()
        val s = log.session
        s.appStarted(0)
        s.tabShown()
        s.awayBegin()
        s.appStopped(100)
        // 結果先到、「回到前景」後到：不能在中間被當成離開
        s.awayEnd()
        assertTrue(s.active)
        s.appStarted(300)
        assertEquals(listOf("enter"), log.events)
        // 已經不是在選照片了
        s.appStopped(400)
        assertEquals(listOf("enter", "leave"), log.events)
    }

    @Test
    fun permissionDialogIsNotLeaving() {
        val log = Log()
        val s = log.session
        s.appStarted(0)
        s.tabShown()
        // 權限視窗通常只是蓋在上面（App 沒有收到「退到背景」）；有收到也一樣不算
        s.awayBegin()
        s.awayEnd()
        s.awayBegin()
        s.appStopped(50)
        s.appStarted(80)
        s.awayEnd()
        assertEquals(listOf("enter"), log.events)
    }

    @Test
    fun awayTooLongCountsAsANewSession() {
        // 在選照片的畫面直接按 Home 走掉，很久以後才回來：當作離開過，重新開始
        val log = Log()
        val s = log.session
        s.appStarted(0)
        s.tabShown()
        s.awayBegin()
        s.appStopped(100)
        s.appStarted(5000)
        assertEquals(listOf("enter", "leave", "enter"), log.events)
        assertTrue(s.active)
        // 剛好在期限內不算
        val quick = Log()
        quick.session.appStarted(0)
        quick.session.tabShown()
        quick.session.awayBegin()
        quick.session.appStopped(100)
        quick.session.appStarted(1100)
        assertEquals(listOf("enter"), quick.events)
    }

    @Test
    fun switchingTabsWhileAwayStillEnds() {
        val log = Log()
        val s = log.session
        s.appStarted(0)
        s.tabShown()
        s.awayBegin()
        s.tabHidden()
        assertEquals(listOf("enter", "leave"), log.events)
        // 「正在選照片」不會留到下一次
        s.tabShown()
        s.appStopped(10)
        assertEquals(listOf("enter", "leave", "enter", "leave"), log.events)
    }

    /** 複製的是原文和譯文一起；沒有原文或兩個一樣時不重複。 */
    @Test
    fun copiesOriginalAndTranslation() {
        assertEquals("本日のおすすめ\n今日推薦", bilingual("本日のおすすめ", "今日推薦"))
        assertEquals("今日推薦", bilingual("", "今日推薦"))
        assertEquals("1,200", bilingual("1,200 ", "1,200"))
    }
}
