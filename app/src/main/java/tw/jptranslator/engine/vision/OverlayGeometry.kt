package tw.jptranslator.engine.vision

import kotlin.math.roundToInt

/**
 * 譯文疊圖的排版計算（設計規格 §9；螢幕翻譯和相機共用），純邏輯，不碰 Android。
 * 真正畫圖在 service/OverlayRenderer：它只管畫，尺寸、位置、淡出的程度都從這裡拿，兩邊才會一模一樣。
 *
 * 單位：框和字的大小都是「影像的像素」（螢幕翻譯是螢幕像素，相機是那張畫面或照片的像素）。
 * [dp] 是一個 dp 等於幾個這樣的像素：螢幕翻譯就是螢幕的密度；相機的照片縮小顯示時，是密度除以縮小的倍率，
 * 這樣「最小的字」在畫面上看起來一樣大，存成圖片時也用同一個數字，存出來的圖才會和畫面上看到的一樣。
 */
object OverlayGeometry {
    /** 不知道原文多大時，譯文最大的字級（dp）。 */
    const val MAX_SIZE_DP = 36f

    /** 譯文最小的字級（dp）：再小就看不清楚了，寧可超出去被切掉。 */
    const val MIN_SIZE_DP = 7f

    /**
     * 原文一行的高度裡，字本身大約佔多少（辨識到的框比字大一點點）。
     * 譯文最大就到這麼大，看起來才會和原文差不多大（0.85 的時候實機上明顯比原文小一號）。
     */
    const val ORIGINAL_SIZE_RATIO = 0.9f

    /** 字和框的邊緣留多少（dp）。 */
    const val PAD_DP = 2f

    /** 霧的角有多圓（dp）。沒有外框，圓一點點只是讓淡出的邊緣不要有尖角。 */
    const val CORNER_DP = 3f

    /** 霧完全蓋住的範圍比辨識到的框大幾個像素（蓋掉字的邊緣）。 */
    const val COVER = ScreenLiveTracker.MASK_MARGIN - 1

    /**
     * 譯文最大可以多大：原文的字有多大（[glyph]，像素），譯文最大就到差不多那麼大——短的譯文不會放得比原文大很多。
     * 不知道原文多大（0）就用 [MAX_SIZE_DP]。[em]：量到的原文字級（見 [TextInk.em]），有的話就照它。
     */
    fun maxTextSize(glyph: Int, dp: Float, em: Float = 0f): Float =
        if (em > 0f) em.roundToInt().toFloat() else if (glyph > 0) (glyph * ORIGINAL_SIZE_RATIO).toInt().toFloat() else (MAX_SIZE_DP * dp).toInt().toFloat()

    /**
     * 只有一行的原文，譯文比它長的時候，往旁邊的空白借一點地方（[TextInk.freeLeft]、[TextInk.freeRight]），
     * 不然「開催日 → 舉辦日期」就得縮小四分之一。左右的空白差不多（按鈕、置中的標題）就兩邊一起長，不然往右長。
     * 畫的時候和即時翻譯記「自己蓋住哪裡」都用這個，兩邊要一模一樣：不然會去辨識自己畫上去的字。
     */
    fun textArea(box: Box, text: String, ink: TextInk?): Box {
        if (ink == null || ink.vertical || ink.em <= 0f || ink.pitch > 0f) return box
        val need = kotlin.math.ceil(TextInk.advance(text) * ink.em * AREA_MARGIN).toInt() - box.width
        if (need <= 0) return box
        val both = minOf(ink.freeLeft, ink.freeRight)
        val centered = both > 0 && kotlin.math.abs(ink.freeLeft - ink.freeRight) <= ink.em * 0.5f
        val left = if (centered) minOf((need + 1) / 2, both) else 0
        return Box(box.left - left, box.top, box.right + minOf(need - left, ink.freeRight), box.bottom)
    }

    private const val AREA_MARGIN = 1.03f

    /** 要統一大小的一塊字：最大可以多大 [size]、原文幾行 [lines]、[size] 可能差幾倍 [slack]（1 = 很準，見 [TextInk.emSlack]）、上次畫的時候用多大 [before]（0 = 沒有畫過）。 */
    data class Sized(val size: Float, val lines: Int = 1, val slack: Float = 1f, val before: Float = 0f)

    /**
     * 同一個畫面上一樣大的字用同一個大小：量起來會差個百分之幾，譯文一大一小很明顯。
     * 量得準的，差在 [SAME_SIZE] 以內算一組，用行數最多的那個大小（中位數）；13 和 15 這種真的不一樣大的不能混在一起。
     * 量不準的（字很少）跟著最接近的一組，差超過 [Sized.slack] 就自己一個。
     * 已經畫在畫面上的維持原本的大小：即時翻譯是一句一句貼上去的，不能每多一句全部就跳一下。
     */
    fun evenSizes(items: List<Sized>): List<Float> {
        val out = items.map { it.size }.toMutableList()
        val groups = ArrayList<Float>()
        fun settle(members: List<Int>, limit: Float) {
            val half = members.sumOf { items[it].lines.coerceAtLeast(1) } / 2f
            var sum = 0
            val middle = items[members.first { sum += items[it].lines.coerceAtLeast(1); sum >= half }].size
            val size = members.map { items[it].before }.filter { it > 0f && near(it, middle, limit) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: middle
            for (i in members) out[i] = size
            groups += size
        }
        val sure = items.indices.filter { items[it].slack <= 1f }.sortedBy { items[it].size }
        var from = 0
        while (from < sure.size) {
            var to = from
            while (to + 1 < sure.size && near(items[sure[from]].size, items[sure[to + 1]].size, SAME_SIZE)) to++
            settle(sure.subList(from, to + 1), SAME_SIZE)
            from = to + 1
        }
        for (i in items.indices) {
            if (items[i].slack <= 1f) continue
            val nearest = groups.minByOrNull { maxOf(it, items[i].size) / minOf(it, items[i].size) }
            if (nearest != null && near(nearest, items[i].size, items[i].slack)) out[i] = nearest else settle(listOf(i), items[i].slack)
        }
        return out
    }

    private fun near(a: Float, b: Float, limit: Float): Boolean = maxOf(a, b) <= minOf(a, b) * limit

    private const val SAME_SIZE = 1.09f

    /**
     * 行和行之間要多加多少（像素），讓譯文的行距和原文 [pitch] 一樣。[natural]：沒有加的時候一行多高；
     * [room]：排好之後框裡還剩多高。放不下的話就加到剛好放得下。
     */
    fun extraLeading(pitch: Float, natural: Float, lineCount: Int, room: Float): Float =
        if (pitch <= 0f || lineCount < 2) 0f else minOf(pitch - natural, room / (lineCount - 1)).coerceAtLeast(0f)

    /**
     * 排好的譯文（高 [textHeight]）在框（高 [boxHeight]）裡往下移多少。[glyph]：原文一行多高（0 = 不知道）。
     * 只有一行的框上下置中；一整段（好幾行）的框從最上面開始排，像原本那一段一樣——
     * 中文通常比較短，置中的話上下各空一截，看起來像浮在中間。
     * 一行字上下的留白可以超出框一點（見 OverlayRenderer.fit），所以置中時可能是負的。
     */
    fun textTop(boxHeight: Int, textHeight: Int, glyph: Int): Float =
        if (isParagraph(boxHeight, glyph) && textHeight < boxHeight) 0f else (boxHeight - textHeight) / 2f

    fun isParagraph(boxHeight: Int, glyph: Int): Boolean = glyph > 0 && boxHeight > glyph * PARAGRAPH_LINES

    /** 框比原文一行高這麼多倍以上：是一整段，不是一行。 */
    private const val PARAGRAPH_LINES = 1.8f

    /** 霧往框外淡出幾個像素：跟著字的大小（和比對畫面時避開的範圍是同一個數字，見 [ScreenLiveTracker.edge]）。 */
    fun fade(ink: TextInk?): Int = ScreenLiveTracker.edge(ink) - ScreenLiveTracker.MASK_MARGIN

    /**
     * 淡出的邊緣，離完全蓋住的範圍 [d] 個像素（1 = 最裡面那一圈）的地方有多不透明（0～255）。
     * 兩頭平、中間陡（smoothstep）：靠裡面幾乎全蓋住，往外很快變淡，看不到一條生硬的邊，也不像加了框。
     */
    fun fadeAlpha(d: Int, fade: Int): Int {
        if (fade <= 0 || d > fade) return 0
        if (d <= 0) return 255
        val t = 1f - d / (fade + 1f)
        return (255 * t * t * (3 - 2 * t)).toInt()
    }

    /** 直排的整組欄放在框裡的哪裡：[right] 是最右邊那一欄的右緣，[top] 是第一格的上緣。 */
    data class Origin(val right: Float, val top: Float)

    /**
     * 直排：整組欄在框裡左右置中、最長的那一欄（[longest] 格）上下置中。
     * 放不下時（用最小的字還是太寬）靠右對齊：直排從右邊開始讀，開頭不能被切掉。
     */
    fun verticalOrigin(box: Box, pad: Float, grid: VerticalText.Grid, longest: Int): Origin {
        val w = (box.width - pad * 2).coerceAtLeast(8f)
        val h = (box.height - pad * 2).coerceAtLeast(8f)
        val right = minOf(box.left + pad + (w + grid.width) / 2f, box.right - pad)
        val top = box.top + pad + ((h - longest * grid.advance) / 2f).coerceAtLeast(0f)
        return Origin(right, top)
    }

    /**
     * 一張影像等比例放進畫面、置中之後的位置：影像的 (x, y) 畫在畫面的 (dx + x × scale, dy + y × scale)。
     * 相機的即時畫面和拍下來的那一格本來就和畫面一樣大（scale 是 1）；相簿的照片才會縮放、四周留黑。
     */
    data class Fit(val scale: Float = 1f, val dx: Float = 0f, val dy: Float = 0f) {
        fun x(imageX: Int): Float = dx + imageX * scale
        fun y(imageY: Int): Float = dy + imageY * scale
    }

    fun fit(imageW: Int, imageH: Int, viewW: Float, viewH: Float): Fit {
        if (imageW <= 0 || imageH <= 0 || viewW <= 0f || viewH <= 0f) return Fit()
        val scale = minOf(viewW / imageW, viewH / imageH)
        return Fit(scale, (viewW - imageW * scale) / 2f, (viewH - imageH * scale) / 2f)
    }
}
