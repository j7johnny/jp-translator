package tw.jptranslator.engine.vision

import kotlin.math.floor

/**
 * 直排（漫畫對話框）的排版，純邏輯：把一段字切成一格一格，算出用多大的字可以排進一個框，
 * 由右往左分成幾欄、每欄幾格。真正畫字在 service/OverlayRenderer（螢幕翻譯和相機共用）。
 *
 * - 一格通常是一個字；兩位以內的半形數字併成一格（縱中橫，例如「9點」的 9、「12月」的 12）。
 * - 標點換成直排用的樣子（，。、「」（）…── 等），位置才對。
 */
object VerticalText {

    /** 一格的高度是字級的幾倍（字和字之間留一點點）。 */
    const val ADVANCE = 1.05f

    /** 欄和欄之間的空隙是字級的幾倍。 */
    const val COLUMN_GAP = 0.3f

    /** 排好的結果：[rows] 是每欄最多幾格、[columns] 是幾欄；字級 [size]。 */
    data class Grid(val size: Float, val rows: Int, val columns: Int) {
        val advance: Float get() = size * ADVANCE
        val gap: Float get() = size * COLUMN_GAP

        /** 全部的欄加起來多寬、最長的一欄多高。 */
        val width: Float get() = columns * size + (columns - 1).coerceAtLeast(0) * gap
        fun height(cells: Int): Float = minOf(rows, cells) * advance
    }

    /** 把一段字切成一格一格（空白不佔格，換行當作換欄）。 */
    fun cells(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        val cps = text.codePoints().toArray()
        while (i < cps.size) {
            val c = cps[i]
            if (c == '\n'.code) {
                out += NEW_COLUMN
                i++
                continue
            }
            if (Character.isWhitespace(c)) {
                i++
                continue
            }
            // 半形數字：兩位以內併成一格，三位以上一個一格
            if (c in '0'.code..'9'.code) {
                var j = i
                while (j < cps.size && cps[j] in '0'.code..'9'.code) j++
                if (j - i <= 2) {
                    out += String(cps, i, j - i)
                } else {
                    for (k in i until j) out += String(cps, k, 1)
                }
                i = j
                continue
            }
            out += vertical(String(Character.toChars(c)))
            i++
        }
        // 開頭、結尾的換欄沒有意義
        while (out.firstOrNull() == NEW_COLUMN) out.removeAt(0)
        while (out.lastOrNull() == NEW_COLUMN) out.removeAt(out.size - 1)
        return out
    }

    /** 標點換成直排用的樣子；不是標點的原樣回傳。 */
    fun vertical(s: String): String = FORMS[s] ?: s

    /**
     * 用字級 [size] 把 [cells] 排進寬 [width]、高 [height] 的框：每欄能放幾格、要幾欄。
     * 放不下（太寬或連一格都放不進）回傳 null。
     */
    fun layout(cells: List<String>, width: Float, height: Float, size: Float): Grid? {
        if (size <= 0f) return null
        val rows = floor(height / (size * ADVANCE)).toInt()
        if (rows < 1 || size > width) return null
        val columns = columnsFor(cells, rows)
        val grid = Grid(size, rows, columns)
        return if (grid.width <= width + 0.5f) grid else null
    }

    /**
     * 找出放得進框裡、又不超過 [maxSize] 的最大字級（最小 [minSize]，那樣也放不下就用最小的，超出的部分會被切掉）。
     */
    fun fit(cells: List<String>, width: Float, height: Float, minSize: Float, maxSize: Float): Grid {
        var lo = minSize
        var hi = maxSize.coerceAtMost(width).coerceAtLeast(lo)
        // 最大的字就放得下：不用再找
        layout(cells, width, height, hi)?.let { return it }
        var best = layout(cells, width, height, lo)
        repeat(8) {
            val mid = (lo + hi) / 2f
            val g = layout(cells, width, height, mid)
            if (g != null) {
                best = g
                lo = mid
            } else {
                hi = mid
            }
        }
        return best ?: run {
            // 連最小的字都放不下：用最小的字，至少一格一欄
            val rows = floor(height / (minSize * ADVANCE)).toInt().coerceAtLeast(1)
            Grid(minSize, rows, columnsFor(cells, rows))
        }
    }

    /**
     * 每一格放在第幾欄（0 = 最右邊那欄）第幾格。換欄記號不佔格。
     * 逗號、句號、問號、下引號不放在一欄的最上面，上引號不放在最下面，「……」「——」不拆成兩欄：連前面的字一起移到下一欄。
     */
    fun positions(cells: List<String>, rows: Int): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>(cells.size)
        var col = 0
        var row = 0
        var start = 0
        for ((i, c) in cells.withIndex()) {
            if (c == NEW_COLUMN) {
                if (row > 0) {
                    col++
                    row = 0
                }
                start = i + 1
                out += -1 to -1
                continue
            }
            if (row >= rows) {
                start = breakBefore(cells, start, i)
                col++
                row = 0
                for (k in start until i) out[k] = col to row++
            }
            out += col to row
            row++
        }
        return out
    }

    /** 從 [start] 開始的這一欄滿了，第 [i] 格要換欄：從哪一格開始換。往前找幾格都不合適，就直接在 [i] 換。 */
    private fun breakBefore(cells: List<String>, start: Int, i: Int): Int {
        val near = i downTo maxOf(start + 1, i - MAX_PULL)
        fun fits(k: Int) = cells[k] !in NOT_FIRST && cells[k - 1] !in NOT_LAST
        return near.firstOrNull { fits(it) && !(cells[it] in RUNS && cells[it] == cells[it - 1]) } ?: near.firstOrNull(::fits) ?: i
    }

    private fun columnsFor(cells: List<String>, rows: Int): Int {
        if (cells.isEmpty()) return 0
        return positions(cells, rows).maxOf { it.first } + 1
    }

    /** 換欄的記號（原文的換行）。 */
    const val NEW_COLUMN = "\n"

    /** 換欄時最多把前面幾格一起移過去。 */
    private const val MAX_PULL = 3

    /** 不放在一欄最上面的。 */
    private val NOT_FIRST = setOf("︐", "︑", "︒", "︓", "︔", "︕", "︖", "﹂", "﹄", "︶", "︼", "︾", "﹀", "︺", "︸", "·", "・", "♪", "♡", "♥", "％", "%")

    /** 不放在一欄最下面的。 */
    private val NOT_LAST = setOf("﹁", "﹃", "︵", "︻", "︽", "︿", "︹", "︷")

    /** 連在一起時不拆開的（刪節號、破折號、波浪號）。 */
    private val RUNS = setOf("︙", "︰", "︱", "︴")

    /** 直排用的標點（Unicode 的直排符號）。 */
    private val FORMS = mapOf(
        "，" to "︐", "," to "︐", "、" to "︑", "。" to "︒", "：" to "︓", "；" to "︔",
        "！" to "︕", "!" to "︕", "？" to "︖", "?" to "︖",
        "「" to "﹁", "」" to "﹂", "『" to "﹃", "』" to "﹄",
        "（" to "︵", "(" to "︵", "）" to "︶", ")" to "︶",
        "【" to "︻", "】" to "︼", "《" to "︽", "》" to "︾", "〈" to "︿", "〉" to "﹀",
        "〔" to "︹", "〕" to "︺", "｛" to "︷", "｝" to "︸",
        "…" to "︙", "‥" to "︰", "—" to "︱", "―" to "︱", "─" to "︱", "～" to "︴",
        "ー" to "︱", "－" to "︱",
    )

    /** 這塊原文是直排的嗎：大部分的行（欄）都是細長直立的。[lines] 是每一行的範圍，沒有就看整塊。 */
    fun isVertical(lines: List<Box>, block: Box): Boolean {
        val ls = lines.filter { !it.isEmpty }
        if (ls.isEmpty()) return block.height >= block.width * 2 && block.width > 0
        val tall = ls.count { it.height >= it.width * 1.5f }
        return tall * 2 > ls.size
    }
}
