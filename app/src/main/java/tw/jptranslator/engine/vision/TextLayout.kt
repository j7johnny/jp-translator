package tw.jptranslator.engine.vision

import kotlin.math.max
import kotlin.math.min

/** 辨識到的一行字（直排時是一欄）。[id] 給呼叫端認回原本是哪一行用，整理的過程不看它。 */
data class TextLine(val text: String, val box: Box, val id: Int = -1)

/** 辨識到的一塊字：要一起翻譯的一個單位。 */
data class TextGroup(val lines: List<TextLine>) {
    val box: Box = Box(
        lines.minOf { it.box.left }, lines.minOf { it.box.top },
        lines.maxOf { it.box.right }, lines.maxOf { it.box.bottom },
    )
}

/**
 * 還沒分段的一行字（PP-OCR 是一行一行回傳的，不像 ML Kit 會先分好段落）。
 * [vertical]：直排的一欄；[size]：字的大小（這一行短的那一邊，像素）。
 * [dirX]、[dirY]：橫排時這一行的走向（單位向量）。手拿著拍常常是歪的，一行很長的字歪個兩三度，
 * 頭尾的高度就差了一個字，所以判斷上下兩行的距離時要沿著字的走向算，不能只看外框。
 */
data class LooseLine(
    val text: String,
    val box: Box,
    val vertical: Boolean,
    val size: Int,
    val dirX: Float = 1f,
    val dirY: Float = 0f,
    /** 給呼叫端認回原本是哪一行用，會原樣帶到整理後的 [TextLine.id]。 */
    val id: Int = -1,
    /** 辨識的時候已經分好是第幾塊（ML Kit 會）：同一塊的幾行一定在一起；沒有分是 -1。 */
    val block: Int = -1,
) {
    /** 沿著走向的長度（橫排才有意義）。 */
    val length: Float
        get() {
            // 外框是「斜的矩形」的外接矩形：寬 = 長×|dx| + 字高×|dy|
            val ax = kotlin.math.abs(dirX)
            val ay = kotlin.math.abs(dirY)
            return if (ax >= ay) (box.width - size * ay) / ax.coerceAtLeast(0.01f) else (box.height - size * ax) / ay.coerceAtLeast(0.01f)
        }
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
     * 把一行一行的辨識結果分成段落，再交給 [arrange]：
     * - 橫排：上下緊鄰、字差不多大、左右對得上的幾行是同一段（一句話折成好幾行）；
     * - 直排：每一欄先各自一塊，由 [arrange] 把同一個對話框的欄合起來；
     * - 漢字旁邊標讀音的小字（振假名）丟掉，不然會被當成另一句話翻出一堆碎片。
     * [mergeVertical] 只管直排的欄要不要合併成對話框（和 ML Kit 那條路的開關同一個意思）；
     * 橫排的段落一律會合（ML Kit 自己本來就會分段，這裡是補上同樣的事）。
     */
    fun arrangeLoose(lines: List<LooseLine>, mergeVertical: Boolean = true): List<TextGroup> {
        val kept = lines.filter { l -> lines.none { isRubyOf(l, it) } }
        val parent = IntArray(kept.size) { it }
        fun find(i: Int): Int {
            var r = i
            while (parent[r] != r) r = parent[r]
            return r
        }
        fun union(i: Int, j: Int) {
            val a = find(i)
            val b = find(j)
            if (a != b) parent[max(a, b)] = min(a, b)
        }
        for (i in kept.indices) {
            for (j in i + 1 until kept.size) {
                val together = kept[i].block >= 0 && kept[i].block == kept[j].block
                if (together || sameParagraph(kept[i], kept[j]) || isTailOf(kept[i], kept[j]) || isTailOf(kept[j], kept[i])) union(i, j)
            }
        }
        val groups = kept.indices.filter { find(it) == it }.map { root ->
            val members = kept.indices.filter { find(it) == root }.map { kept[it] }
            // 直排（一欄加上接在下面的「！」）照直排的讀法排好；[arrange] 不合併時不會再排一次
            TextGroup(if (members.any { it.vertical }) readingOrder(members.map { TextLine(it.text, it.box, it.id) }) else rowOrder(members))
        }
        return arrange(groups, mergeVertical)
    }

    /** 橫排的讀法：由上到下；同一列（上下大部分重疊）的由左到右。 */
    private fun rowOrder(lines: List<LooseLine>): List<TextLine> {
        val rows = ArrayList<MutableList<LooseLine>>()
        for (line in lines.sortedBy { it.box.top }) {
            val row = rows.lastOrNull()?.takeIf { r ->
                val first = r.first().box
                min(first.bottom, line.box.bottom) - max(first.top, line.box.top) > min(first.height, line.box.height) / 2
            }
            if (row != null) row += line else rows += mutableListOf(line)
        }
        return rows.flatMap { row -> row.sortedBy { it.box.left } }.map { TextLine(it.text, it.box, it.id) }
    }

    /**
     * 兩行橫排的字是不是同一段（一句話折成兩行）：字差不多大、上下緊鄰，而且對得上——
     * 靠左對齊、置中對齊，或大部分重疊。上面那行比下面短很多又沒對齊的，是另一塊字（例如標題上面的小標籤）。
     *
     * 菜單、告示常常是一行一項（「醤油らーめん／味噌らーめん」「850円／950円」「1番線…／2番線…」），
     * 排得一樣整齊，但每一行是分開的東西，合在一起反而翻不好。所以另外要求「看起來是折行」：
     * 上面那行夠長（短短幾個字的是清單裡的一項）、沒有在句號驚嘆號結束、下面那行不是從編號或記號開始。
     *
     * 網頁、文章的內文行距常常很大（行高是字的 1.7 倍以上）。靠左對齊、上面那行又排滿了的，是同一段折行：
     * 這種的行距放寬到 [MAX_PITCH_FULL]，下面那行從數字、括號開始也算（剛好折在那裡）。
     */
    internal fun sameParagraph(a: LooseLine, b: LooseLine): Boolean {
        if (a.vertical || b.vertical) return false
        val small = sharedSize(a, b)
        if (small <= 0f) return false
        // 沿著 a 的走向量：u 是走向，n 是垂直走向往下的方向
        val ux = a.dirX
        val uy = a.dirY
        val dx = (b.box.left + b.box.right - a.box.left - a.box.right) / 2f
        val dy = (b.box.top + b.box.bottom - a.box.top - a.box.bottom) / 2f
        val across = -dx * uy + dy * ux
        // 兩行的距離（行距）：太近是左右並排的兩塊字，太遠是不同段
        if (kotlin.math.abs(across) < small * 0.5f || kotlin.math.abs(across) > small * MAX_PITCH_FULL) return false
        val far = kotlin.math.abs(across) > small * MAX_PITCH
        val along = dx * ux + dy * uy
        val (up, down) = if (across > 0) a to b else b to a
        val upLen = up.length
        val downLen = down.length
        // 以上面那行的中心為原點，沿走向的位置
        val shift = if (across > 0) along else -along
        val upLeft = -upLen / 2
        val downLeft = shift - downLen / 2
        val leftAligned = kotlin.math.abs(upLeft - downLeft) <= small
        val centered = kotlin.math.abs(shift) <= small
        // 上面那行排滿了（靠左對齊，而且不比下面短）：內文折行
        val full = leftAligned && upLen >= downLen * FULL_LINE
        if (far && !full && !continuesQuote(up.text.trim(), down.text.trim())) return false
        if (!looksWrapped(up.text, down.text, full)) return false
        if (leftAligned || centered) return true
        val overlap = min(upLen / 2, shift + downLen / 2) - max(upLeft, downLeft)
        return overlap * 2 >= min(upLen, downLen) && downLen <= upLen * 1.5f
    }

    /**
     * 兩行如果是一樣大的字，大約多大（像素）；大小不一樣回傳 0。盡量用寬度量的字級（見 [TextInk.emSize]）：
     * 框的高度會差兩三成，內文會被切開，15 和 13 這種標題和說明又會黏在一起。
     */
    private fun sharedSize(a: LooseLine, b: LooseLine): Float {
        val ea = emOf(a)
        val eb = emOf(b)
        // 一段的最後剩一兩個字（「す。」）：量不準，框可能很小也可能高一截，不要差太多就算
        val short = if (a.text.length <= b.text.length) a else b
        val long = if (short === a) eb else ea
        if (short.text.length <= 2 && long > 0f && short.size <= long * 1.4f && short.size >= long * 0.5f) return long
        if (ea > 0f && eb > 0f) {
            val sureA = TextInk.emSure(a.text)
            val sureB = TextInk.emSure(b.text)
            if (max(ea, eb) <= min(ea, eb) * if (sureA && sureB) 1.12f else 1.25f) return min(ea, eb)
            // 字少、夾著英文的那行寬度量不準：框差不多高的話也算，照量得準的那行
            val alike = max(a.size, b.size) * 100 <= min(a.size, b.size) * 115
            return if (alike && sureA != sureB) (if (sureA) ea else eb) else 0f
        }
        val small = min(a.size, b.size)
        return if (max(a.size, b.size) * 10 > small * 14) 0f else small.toFloat()
    }

    private fun emOf(l: LooseLine): Float = TextInk.emSize(l.text, listOf(Box(0, 0, l.length.toInt(), l.size)), l.size)

    /**
     * [upper] 和下一行 [lower] 看起來是一句話折成兩行（不是清單裡的兩項）。
     * [full]：上面那行靠左對齊而且排滿了（見 [sameParagraph]）。
     */
    internal fun looksWrapped(upper: String, lower: String, full: Boolean = false): Boolean {
        val up = upper.trim()
        val low = lower.trim()
        if (up.isEmpty() || low.isEmpty()) return false
        // 短短幾個字的一行是清單裡的一項（菜名、價錢、按鈕）
        if (up.length < MIN_WRAPPED_CHARS) return false
        // 上面已經是完整的一句。例外：引號後面接助詞，句子還沒完（「…マラソン」／の中止について）
        if (up.last() in SENTENCE_END && !continuesQuote(up, low)) return false
        // 下面從編號、記號開始：新的一項。例外：上面那行排滿了、自己又不是從編號記號開始的，是剛好折在那裡
        if (startsItem(low) && !(full && up.length >= FULL_LINE_CHARS && !startsItem(up))) return false
        // 上面比下面短很多：不是折行（折行時上面那行會排滿）
        return up.length * 10 >= low.length * 8
    }

    /** 上面在引號結束、下面從助詞開始：一定是同一句（「…マラソン」／の中止について），行距大一點也算。 */
    private fun continuesQuote(up: String, low: String): Boolean =
        up.isNotEmpty() && low.isNotEmpty() && up.last() in QUOTE_END && low.first() in PARTICLES

    private fun startsItem(line: String): Boolean = line.first() in LIST_MARK || line.first().isDigit()

    private const val MIN_WRAPPED_CHARS = 8
    private const val SENTENCE_END = "。．！？!?」』"
    private const val QUOTE_END = "」』"

    /** 日文的句子不會從這些助詞開始：一行從這裡開始的，是接著上一行的。 */
    private const val PARTICLES = "のをにがはでとへも"

    /** 一般的行距最多是字的幾倍；內文折行（上面那行排滿）放寬到 [MAX_PITCH_FULL]。 */
    private const val MAX_PITCH = 1.6f
    private const val MAX_PITCH_FULL = 2.2f

    /** 上面那行至少有下面那行的這麼長，才算排滿；排滿的一行至少有幾個字。 */
    private const val FULL_LINE = 0.92f
    private const val FULL_LINE_CHARS = 12
    private const val LIST_MARK = "※・●○■□◆◇★☆▶►-−—•＊*（(「【"

    /** [tail] 是不是接在直排的 [column] 正下方的單獨一個字（句尾的「！」「？」常被框成另一塊）。 */
    private fun isTailOf(tail: LooseLine, column: LooseLine): Boolean {
        if (!column.vertical || tail.vertical || tail.text.length != 1) return false
        val overlap = min(tail.box.right, column.box.right) - max(tail.box.left, column.box.left)
        if (overlap * 2 < min(tail.box.width, column.box.width)) return false
        val gap = tail.box.top - column.box.bottom
        return gap * 10 <= column.size * 8 && tail.box.top > column.box.top + column.box.height / 2
    }

    /**
     * [ruby] 是不是 [base] 旁邊標讀音的小字：全部是假名、字小很多，
     * 直排時貼在右邊、橫排時貼在上面，而且範圍落在 [base] 之內。
     */
    internal fun isRubyOf(ruby: LooseLine, base: LooseLine): Boolean {
        if (ruby === base || ruby.vertical != base.vertical) return false
        if (ruby.size * 100 > base.size * 62 || !ruby.text.all(::isKana)) return false
        return if (base.vertical) {
            val overlap = min(ruby.box.bottom, base.box.bottom) - max(ruby.box.top, base.box.top)
            overlap * 10 >= ruby.box.height * 6 &&
                ruby.box.left >= base.box.left + base.box.width / 2 &&
                ruby.box.left - base.box.right <= base.size / 2
        } else {
            val overlap = min(ruby.box.right, base.box.right) - max(ruby.box.left, base.box.left)
            overlap * 10 >= ruby.box.width * 6 &&
                ruby.box.bottom <= base.box.top + base.box.height / 2 &&
                base.box.top - ruby.box.bottom <= base.size / 2
        }
    }

    private fun isKana(c: Char): Boolean = c in '\u3040'..'\u30FF' || c == '・' || c == '･'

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
