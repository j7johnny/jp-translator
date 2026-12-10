package tw.jptranslator.engine.vision

import kotlin.math.max
import kotlin.math.min

/** 辨識到的一行字（直排時是一欄）。 */
data class TextLine(val text: String, val box: Box)

/** 辨識到的一塊字：要一起翻譯的一個單位。 */
data class TextGroup(val lines: List<TextLine>) {
    val box: Box = Box(
        lines.minOf { it.box.left }, lines.minOf { it.box.top },
        lines.maxOf { it.box.right }, lines.maxOf { it.box.bottom },
    )
}

/**
 * 直排文字（漫畫的對話框、直式招牌）的整理。純邏輯，不碰 Android 的類別。
 *
 * 文字辨識常把同一個對話框的每一欄拆成不同的塊，欄的順序也不一定對。一欄一欄分開翻，
 * 句子是斷的，翻出來不通順，而且塊數多、要翻很久。這裡把緊鄰的欄合併成一塊，
 * 並照直排的讀法（由右到左）排好。
 */
object TextLayout {

    /** 又高又窄、而且不只一個字：直排的一欄。 */
    fun isColumn(line: TextLine): Boolean =
        line.text.length >= 2 && line.box.width > 0 && line.box.height * 10 >= line.box.width * 16

    /** 這一塊是不是直排：至少有一欄，其他的頂多是單獨一個字（例如「！」自己佔一欄）。 */
    fun isVertical(group: TextGroup): Boolean =
        group.lines.any(::isColumn) && group.lines.all { isColumn(it) || it.text.length == 1 }

    /**
     * 整理辨識結果：把屬於同一個對話框的直排文字合併成一塊，欄由右到左排好。橫排的塊原樣保留。
     * 回傳的順序：直排（合併後）在原本第一塊的位置。
     * [merge] 關掉時完全不動，保留文字辨識原本的分塊和順序（合併或排序出錯時的退路）。
     */
    fun arrange(groups: List<TextGroup>, merge: Boolean = true): List<TextGroup> {
        if (!merge) return groups
        val vertical = groups.map { it.lines.isNotEmpty() && isVertical(it) }
        val parent = IntArray(groups.size) { it }
        fun find(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            var c = i
            while (parent[c] != r) {
                val n = parent[c]
                parent[c] = r
                c = n
            }
            return r
        }
        for (i in groups.indices) {
            if (!vertical[i]) continue
            for (j in i + 1 until groups.size) {
                if (vertical[j] && sameBubble(groups[i], groups[j])) {
                    val a = find(i)
                    val b = find(j)
                    if (a != b) parent[max(a, b)] = min(a, b)
                }
            }
        }
        val out = ArrayList<TextGroup>(groups.size)
        for (i in groups.indices) {
            if (!vertical[i]) {
                out += groups[i]
                continue
            }
            if (find(i) != i) continue
            val lines = groups.indices.filter { vertical[it] && find(it) == i }.flatMap { groups[it].lines }
            out += TextGroup(readingOrder(lines))
        }
        return out
    }

    /**
     * 直排的讀法：欄由右到左；同一欄（辨識時被拆成上下幾段，例如句尾的「！」自己一段）由上到下。
     * 是不是同一欄看左右有沒有重疊，不能直接比中心點：上下兩段的中心常常差個一兩個像素。
     */
    internal fun readingOrder(lines: List<TextLine>): List<TextLine> {
        val columns = ArrayList<MutableList<TextLine>>()
        // 先放寬的（完整的一欄），窄的（單獨的標點）才知道要歸到哪一欄
        for (line in lines.sortedByDescending { it.box.width }) {
            val column = columns.firstOrNull { sameColumn(it.first(), line) }
            if (column != null) column += line else columns += mutableListOf(line)
        }
        return columns
            .sortedByDescending { it.first().box.left + it.first().box.right }
            .flatMap { column -> column.sortedBy { it.box.top } }
    }

    private fun sameColumn(a: TextLine, b: TextLine): Boolean {
        val overlap = min(a.box.right, b.box.right) - max(a.box.left, b.box.left)
        return overlap * 2 >= min(a.box.width, b.box.width)
    }

    /** 這一塊裡「一欄」的寬度（取中間值），大約就是字的大小；沒有完整的一欄時是 null。 */
    private fun columnWidth(group: TextGroup): Int? {
        val widths = group.lines.filter(::isColumn).map { it.box.width }.sorted()
        return if (widths.isEmpty()) null else widths[widths.size / 2]
    }

    /**
     * 兩塊直排文字是不是同一個對話框：字差不多大、左右緊鄰（間隔小於大約一欄的寬度），
     * 而且上下大部分重疊。不同的對話框之間隔著框線和留白，間隔會比較大；
     * 旁邊的小字（註解、振假名）字的大小差很多，不算同一句話。
     */
    internal fun sameBubble(a: TextGroup, b: TextGroup): Boolean {
        val wa = columnWidth(a) ?: return false
        val wb = columnWidth(b) ?: return false
        val small = min(wa, wb)
        if (max(wa, wb) * 10 > small * 16) return false
        val gap = max(a.box.left, b.box.left) - min(a.box.right, b.box.right)
        if (gap * 10 > small * 8) return false
        val overlap = min(a.box.bottom, b.box.bottom) - max(a.box.top, b.box.top)
        return overlap * 2 >= min(a.box.height, b.box.height)
    }
}
