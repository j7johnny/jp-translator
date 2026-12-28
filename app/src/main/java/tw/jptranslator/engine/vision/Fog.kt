package tw.jptranslator.engine.vision

import kotlin.math.abs
import kotlin.math.max

/**
 * 譯文底下的背景：把原文的筆畫抹掉、再模糊過的原畫面，像隔著一層霧。純 Kotlin，不依賴 Android。
 *
 * 只存很小的一張圖（一格 [cell] 個像素），畫的時候放大、平滑內插就是模糊的樣子，不用真的對整塊做大範圍的模糊。
 * [box] 是它蓋住的範圍（畫面座標；最右、最下的一格可能超出去一點），[colors] 一列一列排、每列 [cols] 格，都是不透明的 ARGB。
 *
 * 霧要濃到底下的原文和花紋看不出來（設計規格 §9）：模糊的範圍是一開始的兩倍（[RADIUS]），
 * 模糊完再往那一塊的底色靠四成（[TOWARD_BASE]；可以在設定裡調，見 [OverlayStyle]）。相機和螢幕翻譯共用，要調只調這裡。
 */
class Fog(val box: Box, val cell: Int, val cols: Int, val colors: IntArray) {
    val rows: Int get() = colors.size / cols

    /** 同一塊霧搬到別的位置（相機晃了一下、那一塊字跟著移動時，霧跟著框走，不用重做）。 */
    fun moved(dx: Int, dy: Int): Fog =
        if (dx == 0 && dy == 0) this else Fog(Box(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy), cell, cols, colors)

    companion object {
        /**
         * 模糊幾次、每次看左右幾格：三次的平均很接近高斯模糊。
         * 一格大約是四分之一個字，左右各兩格、做三次，等於看到一個半字以外：漫畫的網點、招牌的紋路都糊成一片。
         */
        private const val PASSES = 3
        private const val RADIUS = 2

        /**
         * 模糊完再往底色靠多少。只靠模糊的話，筆畫粗、背景花的地方還是隱約看得到原文的形狀；
         * 往底色靠四成之後看不出來，又還留著背景原本的明暗和顏色，不像另外貼了一塊色塊。
         */
        const val TOWARD_BASE = 0.4f

        /** 筆畫往外多算幾個像素。 */
        private const val EDGE = 2

        /** 每格最多看幾乘幾個像素。 */
        private const val PER_CELL = 4

        /** 每一格和底色都差不到這麼多：背景是純色，不用另外存。 */
        private const val FLAT = 4

        /** 字和霧的對比至少要有這麼大，不夠的地方往底色靠。 */
        private const val MIN_CONTRAST = 4.5

        /**
         * [px] 是畫面上 [box] 這一塊的像素（一列一列排；全透明的當作不知道），[ink] 是取好的底色、字色和字的大小。
         * 背景是純色時回傳 null：直接用底色蓋就好。[toward]：模糊完往底色靠多少（0～1；1 就是純色）。
         */
        fun make(px: IntArray, box: Box, ink: TextInk, toward: Float = TOWARD_BASE): Fog? {
            if (toward >= 1f) return null
            val w = box.width
            if (box.isEmpty || px.size < w * box.height) return null
            val cell = (ink.size / 4).coerceIn(4, 16)
            val cols = (w + cell - 1) / cell
            val rows = (box.height + cell - 1) / cell
            val step = max(1, cell / PER_CELL)
            val strokes = strokes(px, w, box.height, ink)
            // 每一格：不是筆畫的像素的平均（r、g、b）和佔了多少（n）。筆畫那裡是空的，模糊時由旁邊補進來
            val acc = Array(4) { FloatArray(cols * rows) }
            for (cy in 0 until rows) for (cx in 0 until cols) {
                val i = cy * cols + cx
                var seen = 0
                for (y in cy * cell until minOf((cy + 1) * cell, box.height) step step) {
                    for (x in cx * cell until minOf((cx + 1) * cell, w) step step) {
                        val c = px[y * w + x]
                        seen++
                        if ((c ushr 24) == 0 || strokes[y * w + x]) continue
                        acc[0][i] += ((c shr 16) and 0xFF).toFloat()
                        acc[1][i] += ((c shr 8) and 0xFF).toFloat()
                        acc[2][i] += (c and 0xFF).toFloat()
                        acc[3][i] += 1f
                    }
                }
                if (seen > 0) for (a in acc) a[i] /= seen
            }
            for (a in acc) repeat(PASSES) { blur(a, cols, rows) }
            var flat = true
            val colors = IntArray(cols * rows) { i ->
                val n = acc[3][i]
                // 附近全是筆畫：不知道背景是什麼，用底色
                val c = if (n < 0.02f) ink.background else mix(rgb(acc[0][i] / n, acc[1][i] / n, acc[2][i] / n), ink.background, toward.coerceIn(0f, 1f))
                readable(c, ink).also { if (delta(it, ink.background) > FLAT) flat = false }
            }
            return if (flat) null else Fog(box, cell, cols, colors)
        }

        /** 筆畫佔了哪些像素：比較像字的，再往外多算 [EDGE] 個（筆畫的邊緣是和背景混在一起的顏色，留著會像髒痕）。 */
        private fun strokes(px: IntArray, w: Int, h: Int, ink: TextInk): BooleanArray {
            val core = BooleanArray(w * h) { i ->
                val c = px[i]
                (c ushr 24) != 0 && c != ink.background && delta(c, ink.text) < delta(c, ink.background) * 1.5f
            }
            return grow(grow(core, w, h, 1), w, h, w)
        }

        /** 往前、往後各多算 [EDGE] 個；[stride] 是 1（左右）或 [w]（上下）。 */
        private fun grow(a: BooleanArray, w: Int, h: Int, stride: Int): BooleanArray {
            val out = a.copyOf()
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                if (!a[i]) continue
                val at = if (stride == 1) x else y
                val last = (if (stride == 1) w else h) - 1
                for (d in max(-EDGE, -at)..minOf(EDGE, last - at)) out[i + d * stride] = true
            }
            return out
        }

        /** 字在 [c] 上看不清楚的話，往底色靠到看得清楚為止。 */
        private fun readable(c: Int, ink: TextInk): Int {
            val need = minOf(MIN_CONTRAST, TextInk.contrast(ink.text, ink.background))
            var out = c
            for (k in 1..4) {
                if (TextInk.contrast(ink.text, out) >= need) return out
                out = mix(c, ink.background, k / 4f)
            }
            return ink.background
        }

        /** 左右、上下各平均一次；邊上缺的那幾格不算。 */
        private fun blur(a: FloatArray, cols: Int, rows: Int) {
            val line = FloatArray(max(cols, rows))
            fun pass(start: Int, stride: Int, n: Int) {
                for (i in 0 until n) line[i] = a[start + i * stride]
                for (i in 0 until n) {
                    var sum = 0f
                    val from = max(0, i - RADIUS)
                    val to = minOf(n - 1, i + RADIUS)
                    for (j in from..to) sum += line[j]
                    a[start + i * stride] = sum / (to - from + 1)
                }
            }
            for (y in 0 until rows) pass(y * cols, 1, cols)
            for (x in 0 until cols) pass(x, cols, rows)
        }

        private fun rgb(r: Float, g: Float, b: Float): Int = (0xFF shl 24) or
            (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)

        private fun mix(a: Int, b: Int, t: Float): Int {
            fun ch(s: Int) = ((a shr s) and 0xFF) * (1 - t) + ((b shr s) and 0xFF) * t
            return rgb(ch(16), ch(8), ch(0))
        }

        private fun delta(a: Int, b: Int): Int = max(
            abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)),
            max(abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)), abs((a and 0xFF) - (b and 0xFF))),
        )
    }
}
