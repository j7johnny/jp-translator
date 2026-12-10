package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.VerticalText

/** 漫畫對話框的直排譯文：怎麼切格子、標點、排幾欄、用多大的字。 */
class VerticalTextTest {

    @Test
    fun cellsSplitCharactersAndTurnPunctuation() {
        assertEquals(listOf("真", "的", "嗎", "︖", "騙", "人", "的", "吧", "︕"), VerticalText.cells("真的嗎？騙人的吧！"))
        // 引號、逗點、句點、刪節號換成直排用的樣子
        assertEquals(listOf("﹁", "走", "︐", "快", "︒", "﹂", "︙"), VerticalText.cells("「走，快。」…"))
        // 兩位以內的數字併成一格（縱中橫），三位以上一個一格；空白不佔格
        assertEquals(listOf("9", "點", "12", "月"), VerticalText.cells("9點 12月"))
        assertEquals(listOf("1", "0", "0", "人"), VerticalText.cells("100人"))
        // 換行是換欄；開頭結尾的換行不要
        assertEquals(listOf("上", VerticalText.NEW_COLUMN, "下"), VerticalText.cells("\n上\n下\n"))
    }

    @Test
    fun columnsGoRightToLeftAndWrap() {
        val cells = VerticalText.cells("前面很危險要小心走")
        // 每欄 4 格：9 個字排成 3 欄，第 5 個字是第二欄（從右邊數）的第一格
        val pos = VerticalText.positions(cells, rows = 4)
        assertEquals(0 to 0, pos[0])
        assertEquals(0 to 3, pos[3])
        assertEquals(1 to 0, pos[4])
        assertEquals(2 to 0, pos[8])
        // 換行的地方直接換到下一欄
        val withBreak = VerticalText.cells("前面\n很危險")
        val p2 = VerticalText.positions(withBreak, rows = 4)
        assertEquals(-1 to -1, p2[2])
        assertEquals(1 to 0, p2[3])
    }

    @Test
    fun layoutFitsColumnsIntoTheBox() {
        val cells = VerticalText.cells("前面很危險要小心走") // 9 格
        // 30 的字：一格 31.5 高，框高 130 → 每欄 4 格 → 3 欄；寬 30*3 + 9*2 = 108
        val g = VerticalText.layout(cells, width = 120f, height = 130f, size = 30f)!!
        assertEquals(4, g.rows)
        assertEquals(3, g.columns)
        assertEquals(108f, g.width, 0.01f)
        // 框太窄就放不下
        assertNull(VerticalText.layout(cells, width = 100f, height = 130f, size = 30f))
        // 字比框還寬也放不下
        assertNull(VerticalText.layout(cells, width = 20f, height = 400f, size = 30f))
    }

    @Test
    fun fitPicksTheLargestSizeThatFitsButNotBiggerThanTheOriginal() {
        val cells = VerticalText.cells("真的嗎騙人的吧")
        // 很大的框：字級停在原文的大小
        val big = VerticalText.fit(cells, width = 400f, height = 600f, minSize = 10f, maxSize = 40f)
        assertEquals(40f, big.size, 0.01f)
        // 細長的對話框：找得到放得下的最大字級
        val narrow = VerticalText.fit(cells, width = 70f, height = 200f, minSize = 10f, maxSize = 60f)
        assertTrue(narrow.size in 25f..35f)
        assertNotNull(VerticalText.layout(cells, 70f, 200f, narrow.size))
        // 再大一點點就放不下了
        assertNull(VerticalText.layout(cells, 70f, 200f, narrow.size + 1f))
        // 連最小的字都放不下：用最小的字
        val tiny = VerticalText.fit(cells, width = 12f, height = 20f, minSize = 10f, maxSize = 30f)
        assertEquals(10f, tiny.size, 0.01f)
    }

    @Test
    fun verticalOriginalsAreDetectedFromTheirColumns() {
        // 漫畫：三欄細長的直排
        assertTrue(VerticalText.isVertical(listOf(Box(0, 0, 30, 200), Box(40, 0, 70, 160), Box(80, 0, 110, 120)), Box(0, 0, 110, 200)))
        // 一般的橫排兩行
        assertFalse(VerticalText.isVertical(listOf(Box(0, 0, 400, 30), Box(0, 40, 300, 70)), Box(0, 0, 400, 70)))
        // 只有一個字（方的）：當作橫排
        assertFalse(VerticalText.isVertical(listOf(Box(0, 0, 30, 32)), Box(0, 0, 30, 32)))
        // 不知道每一行：看整塊
        assertTrue(VerticalText.isVertical(emptyList(), Box(0, 0, 30, 150)))
        assertFalse(VerticalText.isVertical(emptyList(), Box(0, 0, 150, 30)))
    }
}
