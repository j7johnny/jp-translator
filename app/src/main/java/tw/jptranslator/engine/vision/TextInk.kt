package tw.jptranslator.engine.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow

/**
 * 一塊字原本的樣子：底色 [background] 和字的顏色 [text]（都是不透明的 ARGB）、一個字大約多大 [size]（像素，0 = 不知道）、
 * 是不是直排 [vertical]（漫畫的對話框）。[fog] 是模糊過的原畫面，純色的沒有。
 * [veil] 是畫在半透明視窗上時用的底（螢幕即時翻譯），把會透出來的原文先扣掉。
 * 譯文照這些畫在原文的位置，看起來就像把原文直接換成中文（和系統「畫圈搜尋」的翻譯一樣），不用另外框起來。
 */
data class TextInk(
    val background: Int,
    val text: Int,
    val size: Int = 0,
    val vertical: Boolean = false,
    val fog: Fog? = null,
    val veil: Veil? = null,
) {
    companion object {
        /** 字和底色至少要有這麼大的對比（WCAG 的對比值），不夠就改用黑字或白字。 */
        private const val MIN_CONTRAST = 3.0

        /** 字裡面和底色差這麼多以下的，都當成底色（沒有字）。 */
        private const val MIN_INK_DELTA = 40

        /** 最多看這麼多個像素就夠了（大塊的字隔幾個取一個）。 */
        private const val MAX_SAMPLES = 20_000

        /**
         * 從畫面上取一塊字的顏色。[px] 是畫面上一塊區域的像素（寬 [width]），
         * [inner] 是字的範圍（用這塊區域裡的座標）。[inner] 外面那一圈當作底色；
         * 裡面和底色差最多的那些像素（字的筆畫）當作字的顏色。區域太小、取不到的話回傳 null。
         * 完全透明的像素（alpha 是 0）當作不知道，不算進去（呼叫端用它標出被遮掉的地方）。
         */
        fun sample(px: IntArray, width: Int, inner: Box): TextInk? {
            if (width <= 0 || px.isEmpty()) return null
            val height = px.size / width
            val box = inner.clip(width, height)
            if (box.isEmpty) return null

            // 底色：字外面那一圈；字的框剛好貼著區域邊緣的話，用框最外面的一圈
            val ring = Histogram()
            for (y in 0 until height) {
                val row = y * width
                val inY = y >= box.top && y < box.bottom
                for (x in 0 until width) {
                    if (inY && x >= box.left && x < box.right) continue
                    ring.addKnown(px[row + x])
                }
            }
            if (ring.count < 8) {
                for (x in box.left until box.right) {
                    ring.addKnown(px[box.top * width + x])
                    ring.addKnown(px[(box.bottom - 1) * width + x])
                }
                for (y in box.top until box.bottom) {
                    ring.addKnown(px[y * width + box.left])
                    ring.addKnown(px[y * width + box.right - 1])
                }
            }
            if (ring.count == 0) return null
            val bg = ring.median()

            // 字的顏色：框裡和底色差最多的那些像素
            val n = box.width.toLong() * box.height
            val step = if (n <= MAX_SAMPLES) 1 else kotlin.math.ceil(kotlin.math.sqrt(n.toDouble() / MAX_SAMPLES)).toInt()
            var maxDelta = 0
            for (y in box.top until box.bottom step step) {
                val row = y * width
                for (x in box.left until box.right step step) {
                    val c = px[row + x]
                    if (known(c)) maxDelta = max(maxDelta, delta(c, bg))
                }
            }
            var fg = 0
            if (maxDelta >= MIN_INK_DELTA) {
                // 筆畫的邊緣是和底色混在一起的顏色，只取差最多的那些
                val cut = maxDelta * 6 / 10
                val ink = Histogram()
                for (y in box.top until box.bottom step step) {
                    val row = y * width
                    for (x in box.left until box.right step step) {
                        val c = px[row + x]
                        if (known(c) && delta(c, bg) >= cut) ink.add(c)
                    }
                }
                fg = ink.median()
            }
            if (maxDelta < MIN_INK_DELTA || contrast(fg, bg) < MIN_CONTRAST) fg = readableOn(bg)
            return TextInk(opaque(bg), opaque(fg))
        }

        /**
         * 一個字大約多大（像素）：每一行（直排是每一欄）比較窄的那一邊，取中位數。[lines] 是每一行的範圍；
         * 沒有的話用整塊的範圍（當作只有一行）。
         */
        fun glyphSize(lines: List<Box>, block: Box): Int {
            val sizes = (lines.ifEmpty { listOf(block) }).map { minOf(it.width, it.height) }.filter { it > 0 }.sorted()
            return if (sizes.isEmpty()) 0 else sizes[sizes.size / 2]
        }

        /** 在 [bg] 上看得清楚的黑字或白字。 */
        fun readableOn(bg: Int): Int =
            if (contrast(BLACK, bg) >= contrast(WHITE, bg)) BLACK else WHITE

        /** 兩個顏色的對比值（1～21）。 */
        fun contrast(a: Int, b: Int): Double {
            val la = luminance(a)
            val lb = luminance(b)
            return (max(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
        }

        /** 0～255 對應的線性亮度。先算好：霧的每一格都要比對比，一直算次方太慢。 */
        private val LINEAR = DoubleArray(256) { v ->
            val s = v / 255.0
            if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }

        private fun luminance(c: Int): Double =
            0.2126 * LINEAR[(c shr 16) and 0xFF] + 0.7152 * LINEAR[(c shr 8) and 0xFF] + 0.0722 * LINEAR[c and 0xFF]

        private fun delta(a: Int, b: Int): Int = max(
            abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)),
            max(abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)), abs((a and 0xFF) - (b and 0xFF))),
        )

        private fun opaque(c: Int): Int = c or (0xFF shl 24)

        private fun known(c: Int): Boolean = (c ushr 24) != 0

        private const val BLACK = 0xFF000000.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()
    }

    /** 每個顏色分量各自數，取中位數（比平均不容易被雜色帶偏）。 */
    private class Histogram {
        private val r = IntArray(256)
        private val g = IntArray(256)
        private val b = IntArray(256)
        var count = 0
            private set

        fun addKnown(c: Int) {
            if ((c ushr 24) != 0) add(c)
        }

        fun add(c: Int) {
            r[(c shr 16) and 0xFF]++
            g[(c shr 8) and 0xFF]++
            b[c and 0xFF]++
            count++
        }

        fun median(): Int {
            if (count == 0) return 0
            return (mid(r) shl 16) or (mid(g) shl 8) or mid(b)
        }

        private fun mid(h: IntArray): Int {
            val half = (count + 1) / 2
            var acc = 0
            for (i in h.indices) {
                acc += h[i]
                if (acc >= half) return i
            }
            return 255
        }
    }
}
