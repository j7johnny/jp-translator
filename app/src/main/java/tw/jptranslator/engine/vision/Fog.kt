package tw.jptranslator.engine.vision

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max

/**
 * 譯文底下的背景：把原本的畫面（連原文的字一起）模糊過，像隔著一片毛玻璃。純 Kotlin，不依賴 Android。
 *
 * 只存縮小的一張圖（一格 [cell] 個像素，越糊格子越大），畫的時候放大、平滑內插，不用真的對整塊做大範圍的模糊。
 * [box] 是它蓋住的範圍（畫面座標；最右、最下的一格可能超出去一點），[colors] 一列一列排、每列 [cols] 格，都是不透明的 ARGB。
 *
 * 糊多遠、再疊多少底色可以在設定裡調（[OverlayStyle]）；相機和螢幕翻譯共用。
 */
class Fog(val box: Box, val cell: Int, val cols: Int, val colors: IntArray) {
    val rows: Int get() = colors.size / cols

    /** 同一塊霧搬到別的位置（相機晃了一下、那一塊字跟著移動時，霧跟著框走，不用重做）。 */
    fun moved(dx: Int, dy: Int): Fog =
        if (dx == 0 && dy == 0) this else Fog(Box(box.left + dx, box.top + dy, box.right + dx, box.bottom + dy), cell, cols, colors)

    companion object {
        /** 拉到最高時，高斯模糊的標準差是字的大小的幾倍：一整行字、漫畫的網點、招牌的紋路都糊成一片。 */
        private const val SIGMA_MAX = 1.5f

        /**
         * 模糊的標準差是字的大小的幾倍。用平方：低的那一段變得慢，字從清楚到認不出來（大約 0.25 倍）拉得出層次。
         * 0% 完全不糊、20% 字的邊緣變軟、40% 勉強認得出來、60% 剩下深淺的痕跡、100% 一片均勻。
         */
        fun sigma(blur: Float): Float = blur.coerceIn(0f, 1f).let { it * it * SIGMA_MAX }

        /** 每格最多看幾乘幾個像素。 */
        private const val PER_CELL = 4

        /** 每一格和底色都差不到這麼多：背景是純色，不用另外存。 */
        private const val FLAT = 4

        /** 字和霧的對比至少要有這麼大，不夠的地方往底色靠。 */
        private const val MIN_CONTRAST = 4.5

        /**
         * [px] 是畫面上 [box] 這一塊的像素（一列一列排；全透明的當作不知道），[ink] 是取好的底色、字色和字的大小。
         * 糊完每個地方都和底色一樣時回傳 null：直接用底色蓋就好。[blur]、[tint] 見 [OverlayStyle]（0～1；[tint] 是 1 就是純色）。
         */
        fun make(
            px: IntArray,
            box: Box,
            ink: TextInk,
            blur: Float = OverlayStyle.BLUR_DEFAULT / 100f,
            tint: Float = OverlayStyle.TINT_DEFAULT / 100f,
        ): Fog? {
            if (tint >= 1f) return null
            val w = box.width
            if (box.isEmpty || px.size < w * box.height) return null
            val sigma = sigma(blur) * ink.size
            // 一格是標準差的一半：放大之後看不出格子。只糊一點點時，字小就一個像素一格，字大不用那麼細
            val cell = if (blur <= 0f) 1 else (sigma / 2).toInt().coerceAtLeast(max(1, ink.size / 20))
            val cols = (w + cell - 1) / cell
            val rows = (box.height + cell - 1) / cell
            val step = max(1, cell / PER_CELL)
            // 每一格：知道的像素的平均（r、g、b）和佔了多少（n）。不知道的地方是空的，模糊時由旁邊補進來
            val acc = Array(4) { FloatArray(cols * rows) }
            for (cy in 0 until rows) for (cx in 0 until cols) {
                var r = 0
                var g = 0
                var b = 0
                var n = 0
                var seen = 0
                for (y in cy * cell until minOf((cy + 1) * cell, box.height) step step) {
                    for (x in cx * cell until minOf((cx + 1) * cell, w) step step) {
                        val c = px[y * w + x]
                        seen++
                        if ((c ushr 24) == 0) continue
                        r += (c shr 16) and 0xFF
                        g += (c shr 8) and 0xFF
                        b += c and 0xFF
                        n++
                    }
                }
                if (seen == 0) continue
                val i = cy * cols + cx
                acc[0][i] = r.toFloat() / seen
                acc[1][i] = g.toFloat() / seen
                acc[2][i] = b.toFloat() / seen
                acc[3][i] = n.toFloat() / seen
            }
            val kernel = kernel(sigma / cell)
            if (kernel.size > 1) for (a in acc) smooth(a, cols, rows, kernel)
            var flat = true
            val need = minOf(MIN_CONTRAST, TextInk.contrast(ink.text, ink.background))
            val colors = IntArray(cols * rows) { i ->
                val n = acc[3][i]
                // 附近全是不知道的：用底色
                val c = if (n < 0.02f) ink.background else mix(rgb(acc[0][i] / n, acc[1][i] / n, acc[2][i] / n), ink.background, tint.coerceIn(0f, 1f))
                readable(c, ink, need).also { if (delta(it, ink.background) > FLAT) flat = false }
            }
            return if (flat) null else Fog(box, cell, cols, colors)
        }

        /** 高斯模糊的權重（中間那一格和往一邊的，另一邊一樣）；[sigma] 的單位是格。 */
        private fun kernel(sigma: Float): FloatArray {
            if (sigma < 0.3f) return floatArrayOf(1f)
            val reach = ceil(sigma * 2.5f).toInt()
            return FloatArray(reach + 1) { exp(-(it * it) / (2 * sigma * sigma)) }
        }

        /** 字在 [c] 上看不清楚的話，往底色靠到看得清楚為止。 */
        private fun readable(c: Int, ink: TextInk, need: Double): Int {
            if (TextInk.contrast(ink.text, c) >= need) return c
            // 只靠到剛好看得清楚：一次靠一大步的話，相鄰的兩格會差很多，看起來像一條一條的
            var from = 0f
            var to = 1f
            repeat(6) {
                val t = (from + to) / 2
                if (TextInk.contrast(ink.text, mix(c, ink.background, t)) >= need) to = t else from = t
            }
            return mix(c, ink.background, to)
        }

        /** 左右、上下各糊一次；邊上缺的那幾格不算。 */
        private fun smooth(a: FloatArray, cols: Int, rows: Int, kernel: FloatArray) {
            val line = FloatArray(max(cols, rows))
            val reach = kernel.size - 1
            fun pass(start: Int, stride: Int, n: Int) {
                for (i in 0 until n) line[i] = a[start + i * stride]
                for (i in 0 until n) {
                    var sum = 0f
                    var weight = 0f
                    for (j in max(0, i - reach)..minOf(n - 1, i + reach)) {
                        val k = kernel[abs(j - i)]
                        sum += line[j] * k
                        weight += k
                    }
                    a[start + i * stride] = sum / weight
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
