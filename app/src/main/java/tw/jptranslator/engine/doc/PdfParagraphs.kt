package tw.jptranslator.engine.doc

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// 這個檔案不依賴 Android 和 pdfbox，可以直接在電腦上做單元測試。
// PDF 裡沒有「段落」，只有一個個擺在固定座標上的字；這裡負責把一行一行的字接回段落。

/**
 * PDF 頁面上的一行字。座標的單位是點（1/72 吋），原點在頁面左上角，y 往下變大。
 * @param x 第一個字的左邊
 * @param y 橫排：這一行的基線；直排：第一個字的下緣（同一欄裡越下面越大）
 * @param length 這一行沿著書寫方向有多長
 * @param size 字的大小
 * @param vertical 直排（由上往下寫，一行一行往左排）
 */
class PdfLine(
    val page: Int,
    val text: String,
    val x: Float,
    val y: Float,
    val length: Float,
    val size: Float,
    val vertical: Boolean = false,
)

/** 頁面上的一個字（直排的頁面要自己把字接成行，見 [PdfParagraphs.verticalLines]）。 */
class PdfGlyph(val text: String, val x: Float, val y: Float, val size: Float)

object PdfParagraphs {
    /** 句子結束的標點（後面可以跟著下引號、括號）。 */
    private const val SENTENCE_END = "。．.！？!?…‥"
    private const val CLOSERS = "」』）)】〕］]》〉”’\"'"
    private const val OPENERS = "「『（【〔［《〈“‘"

    // ---------- 行 → 段落 ----------

    /** 整理過、算好相對位置的一行。 */
    private class L(val src: PdfLine, val text: String) {
        val page get() = src.page
        val vertical get() = src.vertical
        val size = if (src.size > 0.5f) src.size else 10f

        /** 沿書寫方向的起點、終點（橫排是左右，直排是上下）。 */
        val start = if (src.vertical) src.y else src.x
        val end = start + max(src.length, 0f)

        /** 行與行排列方向上的位置，越後面的行越大（橫排往下、直排往左）。 */
        val cross = if (src.vertical) -src.x else src.y

        /** 在頁面上佔的上下範圍（找頁首、頁尾用）。直排的 y 是第一個字的下緣。 */
        val top = src.y - size
        val bottom = if (src.vertical) src.y - size + max(src.length, size) else src.y

        /** 橫排分兩欄的頁面：1 = 左欄，2 = 右欄，3 = 橫跨兩欄的行（大標題）；0 = 這一頁沒有分欄。 */
        var column = 0
    }

    /** 一頁裡同一種排法的行的統計。 */
    private class Layout(val left: Float, val right: Float, val pitch: Float)

    /**
     * 把整份文件的行（依閱讀順序）接成段落。
     * 會丟掉頁碼、每頁重複的頁首頁尾、注音；跨行的句子接回去（中日文直接接，英文補空白、把行尾的連字號接回來）。
     */
    fun build(lines: List<PdfLine>): List<String> {
        var all = lines.mapNotNull { line -> cleanLine(line.text).takeIf { it.isNotBlank() }?.let { L(line, it) } }
        if (all.isEmpty()) return emptyList()
        val bodySize = bodySize(all)
        all = all.filterNot { isRuby(it, bodySize) }
        all = dropHeadersAndFooters(all)
        if (all.isEmpty()) return emptyList()
        all = splitColumns(all)

        val layouts = layouts(all)
        fun layout(l: L) = layouts.getValue(key(l))
        // 這份文件的段落開頭有沒有縮排：有的話，跨頁時沒縮排的行就是接著上一頁的段落
        val indented = all.count { it.text.startsWith('\u3000') || it.start - layout(it).left > 0.7f * it.size }
        val usesIndent = indented * 30 >= all.size

        val blocks = ArrayList<String>()
        val current = StringBuilder()
        fun flush() {
            val text = current.toString().trim { it.isWhitespace() || it == '\u3000' }
            if (text.any { it.isLetterOrDigit() }) blocks += text
            current.setLength(0)
        }
        var prev: L? = null
        for (line in all) {
            val p = prev
            if (p != null && startsNewBlock(p, line, layout(p), layout(line), usesIndent)) flush()
            append(current, line.text)
            prev = line
        }
        flush()
        return blocks
    }

    /** 版面統計的單位：同一頁、同一欄、同一種排法。（[layouts] 靠最低位分直排橫排。） */
    private fun key(l: L): Int = (l.page * 4 + l.column) * 2 + (if (l.vertical) 1 else 0)

    /** 同一類的版面才能互相借用寬度：不分欄的頁、分欄的其中一欄、橫跨兩欄的行。 */
    private fun kind(key: Int): Int = (key and 1) * 3 + when ((key shr 1) % 4) {
        0 -> 0
        3 -> 2
        else -> 1
    }

    private fun startsNewBlock(prev: L, cur: L, prevLayout: Layout, curLayout: Layout, usesIndent: Boolean): Boolean {
        if (prev.vertical != cur.vertical) return true
        val together = prev.page == cur.page && prev.column == cur.column
        // 同一行被拆成兩截（中間空了一大段，例如用定位點對齊的文字）：接回去
        if (together && abs(cur.cross - prev.cross) < 0.3f * cur.size && cur.start >= prev.end - cur.size) return false
        // 字的大小不一樣：標題和內文
        if (max(prev.size, cur.size) > 1.15f * min(prev.size, cur.size)) return true

        val ended = endsSentence(prev.text)
        // 段落開頭的縮排：一個全形空白，或是比上一行往內縮（整段都內縮的引文不算）
        val indent = cur.start - curLayout.left
        val prevIndent = prev.start - prevLayout.left
        if (cur.text.startsWith('\u3000')) return true
        if (indent > 0.7f * cur.size && indent - prevIndent > 0.7f * cur.size) return true
        // 對話：上一句講完了，這一行從上引號開始
        if (ended && cur.text.first() in OPENERS) return true

        // 上一行沒寫到底：段落的最後一行
        val width = prevLayout.right - prevLayout.left
        val shortBy = prevLayout.right - prev.end
        if (width > 4 * prev.size) {
            if (shortBy > 0.25f * width) return true
            // 中日文的行除了最後一行都會寫滿；英文每一行本來就長短不齊，要短得明顯一點才算
            // （英文又有縮排習慣的文件就不靠這條了：新的段落會縮排，沒縮排的就是同一段，不然換欄、換頁的地方很容易切錯）
            val cjk = isCjk(prev.text.last())
            val margin = if (cjk) 1.5f * prev.size else max(0.1f * width, 3 * prev.size)
            if (ended && shortBy > margin && (cjk || !usesIndent)) return true
        }

        if (together) {
            val gap = cur.cross - prev.cross
            // 行距比平常大：段落之間空了一行
            if (gap >= -0.5f * prevLayout.pitch) return gap > 1.45f * prevLayout.pitch
            // 不然就是跳回上面，和換頁一樣處理
        }
        // 換頁、換欄時看不出行距。上一頁最後一行寫滿了：有縮排習慣的文件就當成同一段接下去，沒有的看句子結束了沒
        return ended && !usesIndent
    }

    private fun endsSentence(text: String): Boolean {
        var i = text.length - 1
        while (i >= 0 && (text[i] in CLOSERS || text[i].isWhitespace())) i--
        if (i < 0) return false
        // 只有下引號、沒有句號的結尾（「……と言った」）也算講完
        return text[i] in SENTENCE_END || (i < text.length - 1 && text.last() in "」』")
    }

    /** 把下一行接到段落後面。 */
    private fun append(sb: StringBuilder, next: String) {
        if (sb.isEmpty()) {
            sb.append(next)
            return
        }
        val last = sb.last()
        val first = next.first()
        when {
            // 軟連字號：只在行尾斷字時才會顯示，接回去就不需要了
            last == '\u00AD' -> sb.setLength(sb.length - 1)
            // 英文在行尾把一個字切成兩半（pa- / tient）：接回去
            (last == '-' || last == '\u2010') && sb.length >= 2 && sb[sb.length - 2].isLetter() && !isCjk(sb[sb.length - 2]) && first.isLowerCase() ->
                sb.setLength(sb.length - 1)
            isCjk(last) || isCjk(first) -> Unit
            else -> sb.append(' ')
        }
        sb.append(next)
    }

    /** 中日文（字與字之間不用空白）。韓文要空白，不算在內。 */
    internal fun isCjk(c: Char): Boolean = c.code.let {
        it in 0x2E80..0x9FFF || it in 0xF900..0xFAFF || it in 0xFF00..0xFFEF || it in 0xD840..0xD87F || it in 0xDC00..0xDFFF
    }

    private val SPACES = Regex("""[ \t\u00A0]+""")
    private val SPACE_INSIDE_CJK = Regex("""(?<=[\u2E80-\u9FFF\uF900-\uFAFF\uFF00-\uFFEF]) (?=[\u2E80-\u9FFF\uF900-\uFAFF\uFF00-\uFFEF])""")

    private fun cleanLine(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (c in raw) if (c == '\t' || c == '\u3000' || c >= ' ' && c != '\u007F' && c != '\uFFFD' && c != '\uFEFF') sb.append(c)
        // 字距比較寬的 PDF，抽文字時字和字之間會多出空白；中日文的字之間不該有
        return SPACE_INSIDE_CJK.replace(SPACES.replace(sb, " "), "").trim { it == ' ' }
    }

    /** 內文的字級：字數最多的那一種大小。 */
    private fun bodySize(lines: List<L>): Float {
        val weight = HashMap<Int, Int>()
        for (l in lines) weight.merge((l.size * 2).roundToInt(), l.text.length, Int::plus)
        return weight.entries.maxWith(compareBy({ it.value }, { it.key })).key / 2f
    }

    private fun isKana(c: Char): Boolean = c in '\u3041'..'\u30FF' || c == ' ' || c == '・'

    /** 注音（振り仮名）：比內文小一半左右、只有假名的短行。 */
    private fun isRuby(l: L, bodySize: Float): Boolean =
        l.size < 0.62f * bodySize && l.text.length <= 40 && l.text.all { isKana(it) }

    private fun median(values: List<Float>): Float? = if (values.isEmpty()) null else values.sorted()[values.size / 2]

    private fun layouts(all: List<L>): Map<Int, Layout> {
        val groups = all.groupBy { key(it) }
        class Raw(val left: Float, val right: Float, val pitch: Float?, val count: Int)
        val raw = groups.mapValues { (_, lines) ->
            // 左邊界：最多行對齊的那個位置（有縮排的行是少數）；一樣多就取比較靠外的
            val buckets = lines.groupingBy { (it.start * 2).roundToInt() }.eachCount()
            val left = buckets.entries.maxWith(compareBy({ it.value }, { -it.key })).key / 2f
            val right = lines.maxOf { it.end }
            val gaps = lines.zipWithNext { a, b -> b.cross - a.cross }.filter { it > 0.2f && it < 6 * lines[0].size }
            Raw(left, right, median(gaps), lines.size)
        }
        // 行數太少的頁（章名頁、最後一頁）看不出版面有多寬，借用其他頁的
        fun typical(kind: Int, pick: (Raw) -> Float?): Float? =
            median(raw.filter { kind(it.key) == kind && it.value.count >= 4 }.values.mapNotNull(pick))
        return raw.mapValues { (k, r) ->
            val size = groups.getValue(k)[0].size
            val width = typical(kind(k)) { it.right - it.left }
            val right = if (r.count < 4 && width != null) max(r.right, r.left + width) else r.right
            Layout(r.left, right, r.pitch ?: typical(kind(k)) { it.pitch } ?: (1.6f * size))
        }
    }

    // ---------- 分欄 ----------

    /**
     * 橫排、分成左右兩欄的頁面（論文、雜誌）：找出兩欄中間那條沒有字的空隙，標出每一行屬於哪一欄。
     * 不分的話，左欄的每一行看起來都「沒寫到底」，會被當成一行一段。
     * 行的順序原則上不動（相信檔案裡的順序是先左欄再右欄）；只有左右兩欄的行一直交錯出現時
     * （依位置排序的頁面會這樣），才重新排成「上方的大標題 → 左欄 → 右欄 → 其他」，每一欄由上到下。
     */
    private fun splitColumns(all: List<L>): List<L> {
        var reordered = false
        val pages = all.groupBy { it.page }.mapValues { (_, lines) ->
            val flat = lines.filter { !it.vertical }
            val gutter = findGutter(flat) ?: return@mapValues lines
            for (l in flat) l.column = if (l.end <= gutter + 0.3f * l.size) 1 else if (l.start >= gutter) 2 else 3
            val sides = flat.filter { it.column != 3 }
            val switches = sides.zipWithNext().count { (a, b) -> a.column != b.column }
            if (switches <= 2) return@mapValues lines
            reordered = true
            val top = sides.minOf { it.top }
            val above = lines.filter { it.column == 3 && it.bottom <= top + 1f }
            // 既然順序不能信了，每一欄裡面就照位置由上到下排
            above + lines.filter { it.column == 1 }.sortedBy { it.cross } + lines.filter { it.column == 2 }.sortedBy { it.cross } +
                lines.filter { (it.column == 3 && it !in above) || it.column == 0 }
        }
        return if (reordered) all.map { it.page }.distinct().flatMap { pages.getValue(it) } else all
    }

    /** 兩欄中間空隙的位置（左欄的右緣）；不是兩欄的頁面回 null。 */
    private fun findGutter(lines: List<L>): Float? {
        if (lines.size < 8) return null
        val size = lines[lines.size / 2].size
        val left = lines.minOf { it.start }
        val width = lines.maxOf { it.end } - left
        if (width < 20 * size) return null
        var best: Float? = null
        var bestCrossing = Int.MAX_VALUE
        for (candidate in lines.map { it.end }.filter { it > left + 0.3f * width && it < left + 0.7f * width }.distinct()) {
            val leftSide = lines.filter { it.end <= candidate + 1f }
            val rightSide = lines.filter { it.start >= candidate + 0.8f * size }
            val crossing = lines.size - leftSide.size - rightSide.size
            // 兩邊都要有夠多、夠長的行（表格裡短短的一欄數字不算），橫跨的只能是少數（大標題）
            if (leftSide.size < 4 || rightSide.size < 4 || crossing > max(1, lines.size / 8)) continue
            val leftLength = median(leftSide.map { it.end - it.start }) ?: continue
            val rightLength = median(rightSide.map { it.end - it.start }) ?: continue
            if (leftLength < 0.25f * width || rightLength < 0.25f * width) continue
            if (crossing < bestCrossing || (crossing == bestCrossing && candidate > best!!)) {
                best = candidate
                bestCrossing = crossing
            }
        }
        // 右欄的起點要統一用同一個標準：空隙右邊開始的行
        return best?.let { it + 0.8f * size }?.let { rightStart -> lines.filter { it.end < rightStart }.maxOfOrNull { it.end } }
    }

    // ---------- 頁首、頁尾、頁碼 ----------

    private val PAGE_NUMBER = Regex(
        """^[\s\-–—―‐~〜・\[(（【]*(?:(?:page|p\.?|第)\s*)?(?:\d{1,4}|[ivxlc]{1,7})\s*(?:頁|页|ページ)?(?:\s*(?:/|／|of)\s*\d{1,4})?[\s\-–—―‐~〜・\])）】]*$""",
        RegexOption.IGNORE_CASE,
    )
    private val DIGITS = Regex("""\d+""")
    private val WHITESPACE = Regex("""\s+""")

    private class Edge(val line: L, val top: Boolean, val isolated: Boolean)

    /**
     * 頁碼和每一頁都重複出現的頁首、頁尾不是內文，留著會把跨頁的段落從中間切斷。
     * 只看每一頁最上面和最下面、和其他行不重疊的那一行：
     * - 只有數字（或「- 3 -」「3 / 120」）→ 頁碼；要嘛很多頁都有，要嘛和內文隔得明顯比行距遠。
     * - 把數字遮掉以後文字一樣的短行，在很多頁的同一邊出現 → 書名、章名。
     */
    private fun dropHeadersAndFooters(all: List<L>): List<L> {
        val pages = all.groupBy { it.page }
        val edges = ArrayList<Edge>()
        for ((_, lines) in pages) {
            // 平常的行距（判斷「和內文隔得遠不遠」用）；直排的頁面上下方向沒有行距，用字的大小估
            val flat = lines.filter { !it.vertical }
            val pitch = (if (flat.size * 2 >= lines.size) median(flat.zipWithNext { a, b -> b.cross - a.cross }.filter { it > 0.2f }) else null)
                ?: (1.6f * (median(lines.filter { it.vertical == (flat.size * 2 < lines.size) }.map { it.size }) ?: lines[0].size))
            for (line in lines) {
                val others = lines.filter { it !== line }
                val isTop = others.all { it.top >= line.bottom - 1f }
                val isBottom = others.all { it.bottom <= line.top + 1f }
                if (!isTop && !isBottom) continue
                if (others.isEmpty()) {
                    // 整頁只有這一行：是頁碼才算（章名頁的標題不能丟）
                    edges += Edge(line, top = false, isolated = true)
                    continue
                }
                val distance = if (isTop) others.minOf { it.top } - line.bottom else line.top - others.maxOf { it.bottom }
                edges += Edge(line, isTop, isolated = distance > 0.9f * pitch)
            }
        }
        val pageCount = pages.size
        val drop = HashSet<L>()

        val numbers = edges.filter { PAGE_NUMBER.matches(it.line.text) }
        val numberedPages = numbers.map { it.line.page }.distinct().size
        for (e in numbers) {
            if (e.isolated || (pageCount >= 2 && numberedPages >= max(2, ceil(0.4 * pageCount).toInt()))) drop += e.line
        }

        if (pageCount >= 3) {
            val repeated = edges.filter { it.line !in drop && it.line.text.length <= 50 }
                .groupBy { (if (it.top) "T" else "B") + WHITESPACE.replace(DIGITS.replace(it.line.text, "#"), "") }
            for ((_, group) in repeated) {
                val count = group.map { it.line.page }.distinct().size
                // 很多頁都有；或是出現次數少一點（每章換一次的章名），但每次都和內文隔開
                if (count >= max(3, ceil(0.25 * pageCount).toInt()) || (count >= 3 && group.all { it.isolated })) {
                    group.forEach { drop += it.line }
                }
            }
        }
        return if (drop.isEmpty()) all else all.filter { it !in drop }
    }

    // ---------- 直排 ----------

    private fun verticalStep(a: PdfGlyph, b: PdfGlyph): Boolean {
        val size = max(a.size, b.size)
        return abs(b.x - a.x) <= 0.35f * size && b.y > a.y && b.y - a.y <= 2.2f * size
    }

    private fun horizontalStep(a: PdfGlyph, b: PdfGlyph): Boolean {
        val size = max(a.size, b.size)
        return abs(b.y - a.y) <= 0.35f * size && b.x > a.x && b.x - a.x <= 2.2f * size
    }

    /**
     * 這一頁是不是直排：照字在檔案裡的順序看，下一個字多半在正下方就是直排。
     * （直排的頁面如果交給一般的做法——依位置由上到下、由左到右排——每一欄的字會被拆散，整頁變成亂碼。）
     */
    fun looksVertical(glyphs: List<PdfGlyph>): Boolean {
        var down = 0
        var right = 0
        for (i in 1 until glyphs.size) {
            if (verticalStep(glyphs[i - 1], glyphs[i])) down++ else if (horizontalStep(glyphs[i - 1], glyphs[i])) right++
        }
        return down >= 8 && down > 2 * right
    }

    private class Run(val vertical: Boolean, first: PdfGlyph) {
        val text = StringBuilder(first.text)
        val x = first.x
        val y = first.y
        val size = first.size
        var last = first
        var count = 1
        fun add(g: PdfGlyph) {
            text.append(g.text)
            last = g
            count++
        }
    }

    /**
     * 直排頁面：把字（照檔案裡的順序，假設就是閱讀順序）接成一欄一欄。
     * 注音（小字的假名）丟掉；被注音、直排中的橫排數字（縦中横）打斷的同一欄會接回去；
     * 橫著寫的頁首、頁碼另外成一行（vertical = false）。
     */
    fun verticalLines(page: Int, glyphs: List<PdfGlyph>): List<PdfLine> {
        if (glyphs.isEmpty()) return emptyList()
        val sizes = HashMap<Int, Int>()
        for (g in glyphs) sizes.merge((g.size * 2).roundToInt(), 1, Int::plus)
        val body = sizes.entries.maxWith(compareBy({ it.value }, { it.key })).key / 2f

        // 假粗體會把同一個字在幾乎同樣的位置再畫一次
        val seen = HashSet<String>()
        fun duplicate(g: PdfGlyph): Boolean {
            val gx = (g.x / 2).roundToInt()
            val gy = (g.y / 2).roundToInt()
            for (dx in -1..1) for (dy in -1..1) if ("${g.text}|${gx + dx}|${gy + dy}" in seen) return true
            seen += "${g.text}|$gx|$gy"
            return false
        }

        // 1. 連續往下（或往右）的字接成一串
        val runs = ArrayList<Run>()
        var current: Run? = null
        var orientationKnown = false
        for (g in glyphs) {
            if (g.text.isEmpty() || g.text.all { it < ' ' }) continue
            if (duplicate(g)) continue
            val run = current
            val continues = run != null && abs(run.size - g.size) <= 0.2f * run.size && when {
                !orientationKnown -> verticalStep(run.last, g) || horizontalStep(run.last, g)
                run.vertical -> verticalStep(run.last, g)
                else -> horizontalStep(run.last, g)
            }
            if (run != null && continues) {
                if (!orientationKnown) {
                    // 第二個字才看得出這一串是直的還是橫的
                    if (!verticalStep(run.last, g)) {
                        val flat = Run(false, run.last)
                        runs[runs.size - 1] = flat
                        flat.add(g)
                        current = flat
                    } else {
                        run.add(g)
                    }
                    orientationKnown = true
                } else {
                    run.add(g)
                }
            } else {
                current = Run(true, g).also { runs += it }
                orientationKnown = false
            }
        }

        // 注音：比內文小、只有假名的一串（要整串看；一個字一個字看的話，小字的頁首裡的假名也會被丟掉）
        runs.removeAll { run -> run.size < 0.7f * body && run.text.all { isKana(it) } }

        // 2. 同一欄被打斷的幾串接回去
        val out = ArrayList<PdfLine>()
        var column: Run? = null
        var columnEnd = 0f
        fun flush() {
            val c = column ?: return
            if (c.vertical) {
                out += PdfLine(page, c.text.toString(), c.x, c.y, columnEnd - c.y, c.size, vertical = true)
            } else {
                out += PdfLine(page, c.text.toString(), c.x, c.y, c.last.x + c.last.size - c.x, c.size, vertical = false)
            }
            column = null
        }
        for (run in runs) {
            val c = column
            if (c != null && c.vertical) {
                val below = run.y - columnEnd
                val sameColumn = abs(run.x - c.x) <= 0.6f * c.size
                // 縦中横：欄裡橫著擺的兩三個數字（平成12年）
                val sideways = !run.vertical && run.count <= 4 && run.x >= c.x - c.size && run.x <= c.x + c.size
                // 從上一個字的同一格（橫排的第二個數字）到往下空一格以內，都算接著這一欄
                if (below > -1.2f * c.size && below <= 1.7f * c.size && (sideways || (sameColumn && (run.vertical || run.count == 1)))) {
                    c.text.append(run.text)
                    c.last = run.last
                    columnEnd = if (run.vertical) run.last.y + run.size else run.y + run.size
                    continue
                }
            }
            flush()
            column = run
            columnEnd = if (run.vertical) run.last.y + run.size else run.y + run.size
        }
        flush()
        return out
    }
}
