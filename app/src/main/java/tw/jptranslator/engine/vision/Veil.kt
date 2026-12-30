package tw.jptranslator.engine.vision

/**
 * 螢幕即時翻譯用的底：把會透出來的原文事先扣掉。純 Kotlin，不依賴 Android。
 *
 * 即時翻譯的視窗最多八成不透明（Android 的規定，不然底下的 App 收不到觸控），底下的原文一定會透出兩成。
 * 但是原本的畫面長什麼樣子是知道的：想要看到的顏色是 D、視窗不透明度是 a、底下是 S，
 * 那一點就畫 (D − (1 − a) × S) / a，疊起來剛好是 D，原文就看不到了。
 *
 * 能畫的只有 0～255，D 太亮、太暗的地方扣不乾淨。白底黑字最明顯：黑筆畫上最亮只能做到 204。兩種做法，使用者選（[OverlayStyle.cover]）：
 * - 底色照舊（預設）：想要的顏色不變，和相機看起來一樣；扣不掉的那一點原文留著，會隱約看到。
 * - 完全蓋住：整塊的底調到每一點都做得出來（[around]），原文完全看不到；代價是白底會變成淺灰色塊。
 * [box] 是它蓋住的範圍（畫面座標），[colors] 一列一列排，都是不透明的 ARGB。
 */
class Veil(val box: Box, val colors: IntArray) {

    companion object {
        /** 找最亮、最暗的時候，兩頭各略過這麼多比例的像素（雜點不算）。 */
        private const val IGNORE = 0.002f

        /**
         * [px] 是畫面上 [box] 這一塊的像素（全透明的當作不知道）。想看到的顏色是 [fog]（同一個 [box] 做的），
         * 沒有霧（純色）就是 [base]。[alpha]：視窗多不透明；完全不透明就不需要，回傳 null。
         * [cover]：完全蓋住原文，底色可以跟著變。
         */
        fun make(px: IntArray, box: Box, alpha: Float, fog: Fog?, base: Int, cover: Boolean = OverlayStyle.cover): Veil? {
            val w = box.width
            val h = box.height
            if (alpha >= 0.999f || alpha <= 0.05f || box.isEmpty || px.size < w * h) return null
            val rest = 1f - alpha
            // 這一塊裡每個顏色最暗、最亮是多少：想看到的顏色要在每一點都做得出來，才扣得乾淨
            val low = FloatArray(3)
            val high = FloatArray(3) { 255f }
            if (cover) for (k in 0..2) {
                val (dark, bright) = around(px, w * h, SHIFTS[k])
                low[k] = rest * bright
                high[k] = maxOf(255 * alpha + rest * dark, low[k])
            }
            val out = IntArray(w * h)
            val aim = FloatArray(3)
            if (fog == null) {
                for (k in 0..2) aim[k] = ((base shr SHIFTS[k]) and 0xFF).toFloat()
                reachable(aim, low, high)
                for (i in out.indices) out[i] = cancel(px[i], aim[0], aim[1], aim[2], rest)
                return Veil(box, out)
            }
            // 霧的每一格先調好，再放大（和畫圖時一樣平滑內插）
            val cells = FloatArray(fog.colors.size * 3)
            for (i in fog.colors.indices) {
                for (k in 0..2) aim[k] = ((fog.colors[i] shr SHIFTS[k]) and 0xFF).toFloat()
                reachable(aim, low, high)
                aim.copyInto(cells, i * 3)
            }
            val cols = fog.cols
            val row = FloatArray(cols * 3)
            // 每一欄落在哪兩格之間，每一列都一樣：先算好
            val left = IntArray(w)
            val right = IntArray(w)
            val part = FloatArray(w)
            for (x in 0 until w) {
                val gx = ((x + 0.5f) / fog.cell - 0.5f).coerceIn(0f, cols - 1f)
                val x0 = gx.toInt()
                left[x] = x0 * 3
                right[x] = minOf(x0 + 1, cols - 1) * 3
                part[x] = gx - x0
            }
            for (y in 0 until h) {
                val gy = ((y + 0.5f) / fog.cell - 0.5f).coerceIn(0f, fog.rows - 1f)
                val y0 = gy.toInt()
                val ty = gy - y0
                val up = y0 * cols * 3
                val down = minOf(y0 + 1, fog.rows - 1) * cols * 3
                for (j in row.indices) row[j] = cells[up + j] * (1 - ty) + cells[down + j] * ty
                for (x in 0 until w) {
                    val t = part[x]
                    val l = left[x]
                    val r = right[x]
                    val i = y * w + x
                    out[i] = cancel(
                        px[i],
                        row[l] * (1 - t) + row[r] * t, row[l + 1] * (1 - t) + row[r + 1] * t, row[l + 2] * (1 - t) + row[r + 2] * t,
                        rest,
                    )
                }
            }
            return Veil(box, out)
        }

        private val SHIFTS = intArrayOf(16, 8, 0)

        /** 把想看到的顏色調到做得出來的範圍裡：太亮就三個顏色一起變暗、太暗就一起變亮，不會偏色。 */
        private fun reachable(c: FloatArray, low: FloatArray, high: FloatArray) {
            var dim = 1f
            for (k in 0..2) if (c[k] > high[k]) dim = minOf(dim, high[k] / c[k])
            for (k in 0..2) c[k] *= dim
            var lift = 0f
            for (k in 0..2) if (c[k] < low[k]) lift = maxOf(lift, (low[k] - c[k]) / (255 - c[k]))
            for (k in 0..2) c[k] = (c[k] + (255 - c[k]) * lift).coerceIn(low[k], high[k])
        }

        /** 底下是 [under] 的這一點要畫什麼，看起來才會是 ([r], [g], [b])。[rest]：底下透出來的比例。 */
        private fun cancel(under: Int, r: Float, g: Float, b: Float, rest: Float): Int {
            if ((under ushr 24) == 0) return pack(r, g, b)
            val k = 1f / (1f - rest)
            return pack(
                (r - rest * ((under shr 16) and 0xFF)) * k,
                (g - rest * ((under shr 8) and 0xFF)) * k,
                (b - rest * (under and 0xFF)) * k,
            )
        }

        private fun pack(r: Float, g: Float, b: Float): Int = (0xFF shl 24) or
            ((r + 0.5f).toInt().coerceIn(0, 255) shl 16) or ((g + 0.5f).toInt().coerceIn(0, 255) shl 8) or (b + 0.5f).toInt().coerceIn(0, 255)

        /** 最暗、最亮的值。 */
        private fun around(px: IntArray, n: Int, shift: Int): Pair<Int, Int> {
            val count = IntArray(256)
            var known = 0
            for (i in 0 until n) if ((px[i] ushr 24) != 0) {
                count[(px[i] shr shift) and 0xFF]++
                known++
            }
            if (known == 0) return 0 to 255
            val skip = (known * IGNORE).toInt()
            var dark = 0
            var seen = count[0]
            while (seen <= skip && dark < 255) seen += count[++dark]
            var bright = 255
            seen = count[255]
            while (seen <= skip && bright > 0) seen += count[--bright]
            return dark to bright
        }
    }
}
