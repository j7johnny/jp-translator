package tw.jptranslator.engine.ocr.paddle

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 一行字的外框：可以是斜的矩形。四個角依序是左上、右上、右下、左下（照影像上的位置排，不是照文字的方向）。
 * 座標是影像上的像素，可以有小數。
 */
class TextBox(val xs: FloatArray, val ys: FloatArray, val score: Float) {
    /** 上邊和下邊比較長的那個。 */
    val width: Float get() = max(dist(0, 1), dist(3, 2))

    /** 左邊和右邊比較長的那個。 */
    val height: Float get() = max(dist(0, 3), dist(1, 2))

    val left: Float get() = xs.min()
    val top: Float get() = ys.min()
    val right: Float get() = xs.max()
    val bottom: Float get() = ys.max()

    private fun dist(a: Int, b: Int) = hypot(xs[a] - xs[b], ys[a] - ys[b])
}

/**
 * 文字偵測模型（DB）的後處理：模型輸出一張「每個點是不是文字」的機率圖，這裡把它變成一個一個的框。
 * 純邏輯，不依賴 Android，也不依賴 OpenCV。
 *
 * 做法和 PaddleOCR 的 DBPostProcess 一樣：
 * 1. 機率超過 [thresh] 的點算文字，相連的點是同一行字；
 * 2. 每一團點找出面積最小的外接矩形（可以是斜的）；
 * 3. 矩形裡的平均機率太低（[boxThresh]）就丟掉；
 * 4. 模型學的是「縮小一圈」的文字範圍，所以把矩形往外放大一圈（[unclip]）還原。
 */
object DbBoxes {

    /**
     * [prob] 是 [width]×[height] 的機率圖；回傳的座標會乘上 [scaleX]、[scaleY] 換回原本影像的座標，
     * 並限制在 [imageWidth]×[imageHeight] 裡。
     */
    fun find(
        prob: FloatArray,
        width: Int,
        height: Int,
        scaleX: Float,
        scaleY: Float,
        imageWidth: Int,
        imageHeight: Int,
        thresh: Float = 0.3f,
        boxThresh: Float = 0.5f,
        unclip: Float = 1.6f,
        maxBoxes: Int = 1000,
    ): List<TextBox> {
        require(prob.size >= width * height)
        val seen = BooleanArray(width * height)
        var stack = IntArray(1024)
        val out = ArrayList<TextBox>()
        for (start in 0 until width * height) {
            if (seen[start] || prob[start] <= thresh) continue
            // 找出和這個點相連的整團點（八個方向都算相連），記下每一列最左、最右的位置
            var top = start / width
            var bottom = top
            var n = 0
            stack[n++] = start
            seen[start] = true
            val rows = HashMap<Int, IntArray>()
            while (n > 0) {
                val p = stack[--n]
                val x = p % width
                val y = p / width
                if (y < top) top = y
                if (y > bottom) bottom = y
                val row = rows.getOrPut(y) { intArrayOf(x, x) }
                if (x < row[0]) row[0] = x
                if (x > row[1]) row[1] = x
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= height) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= width) continue
                        val q = ny * width + nx
                        if (!seen[q] && prob[q] > thresh) {
                            seen[q] = true
                            if (n == stack.size) stack = stack.copyOf(n * 2)
                            stack[n++] = q
                        }
                    }
                }
            }
            // 每一列最左、最右那兩格的四個角就夠決定外框了
            val px = FloatArray(rows.size * 4)
            val py = FloatArray(rows.size * 4)
            var k = 0
            for ((y, row) in rows) {
                px[k] = row[0].toFloat(); py[k++] = y.toFloat()
                px[k] = row[1] + 1f; py[k++] = y.toFloat()
                px[k] = row[0].toFloat(); py[k++] = y + 1f
                px[k] = row[1] + 1f; py[k++] = y + 1f
            }
            val rect = minAreaRect(px, py) ?: continue
            if (min(rect.w, rect.h) < MIN_SIDE) continue
            val score = meanInside(prob, width, height, rect)
            if (score < boxThresh) continue
            // 往外放大：四邊各多出「面積 × 倍率 ÷ 周長」
            val grow = rect.w * rect.h * unclip / (2 * (rect.w + rect.h))
            val big = Rect(rect.cx, rect.cy, rect.ux, rect.uy, rect.w + 2 * grow, rect.h + 2 * grow)
            if (min(big.w, big.h) < MIN_SIDE + 2) continue
            out += toBox(big, scaleX, scaleY, imageWidth, imageHeight, score)
            if (out.size >= maxBoxes) break
        }
        return out
    }

    /** 斜的矩形：中心、長邊方向的單位向量 (ux, uy)、沿這個方向的長度 w、垂直方向的長度 h。 */
    internal class Rect(val cx: Float, val cy: Float, val ux: Float, val uy: Float, val w: Float, val h: Float)

    /** 包住所有點、面積最小的矩形。點太少或全部在同一個位置時回傳 null。 */
    internal fun minAreaRect(xs: FloatArray, ys: FloatArray): Rect? {
        val hull = convexHull(xs, ys)
        val n = hull.size / 2
        if (n < 3) return null
        var best: Rect? = null
        var bestArea = Float.MAX_VALUE
        // 面積最小的外接矩形一定有一邊貼著凸包的某一邊：每一邊都試一次
        for (i in 0 until n) {
            val j = (i + 1) % n
            var ux = hull[j * 2] - hull[i * 2]
            var uy = hull[j * 2 + 1] - hull[i * 2 + 1]
            val len = hypot(ux, uy)
            if (len < 1e-6f) continue
            ux /= len
            uy /= len
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (p in 0 until n) {
                val x = hull[p * 2]
                val y = hull[p * 2 + 1]
                val u = x * ux + y * uy
                val v = -x * uy + y * ux
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val w = maxU - minU
            val h = maxV - minV
            val area = w * h
            if (area < bestArea) {
                bestArea = area
                val cu = (minU + maxU) / 2
                val cv = (minV + maxV) / 2
                best = Rect(cu * ux - cv * uy, cu * uy + cv * ux, ux, uy, w, h)
            }
        }
        return best
    }

    /** 凸包（Andrew 的單調鏈）。回傳 x、y 交錯的陣列，逆時針。 */
    internal fun convexHull(xs: FloatArray, ys: FloatArray): FloatArray {
        val n = xs.size
        if (n < 3) return FloatArray(0)
        val order = (0 until n).sortedWith(compareBy({ xs[it] }, { ys[it] }))
        val hull = IntArray(n * 2)
        var k = 0
        fun cross(o: Int, a: Int, b: Int) = (xs[a] - xs[o]) * (ys[b] - ys[o]) - (ys[a] - ys[o]) * (xs[b] - xs[o])
        for (i in order) {
            while (k >= 2 && cross(hull[k - 2], hull[k - 1], i) <= 0) k--
            hull[k++] = i
        }
        val lower = k + 1
        for (idx in n - 2 downTo 0) {
            val i = order[idx]
            while (k >= lower && cross(hull[k - 2], hull[k - 1], i) <= 0) k--
            hull[k++] = i
        }
        k-- // 最後一點和第一點相同
        val out = FloatArray(k * 2)
        for (i in 0 until k) {
            out[i * 2] = xs[hull[i]]
            out[i * 2 + 1] = ys[hull[i]]
        }
        return out
    }

    /** 矩形裡機率的平均值。 */
    private fun meanInside(prob: FloatArray, width: Int, height: Int, r: Rect): Float {
        val ex = (abs(r.ux) * r.w + abs(r.uy) * r.h) / 2
        val ey = (abs(r.uy) * r.w + abs(r.ux) * r.h) / 2
        val x0 = max(0, (r.cx - ex).toInt())
        val x1 = min(width - 1, (r.cx + ex).toInt())
        val y0 = max(0, (r.cy - ey).toInt())
        val y1 = min(height - 1, (r.cy + ey).toInt())
        var sum = 0.0
        var count = 0
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x + 0.5f - r.cx
                val dy = y + 0.5f - r.cy
                if (abs(dx * r.ux + dy * r.uy) <= r.w / 2 && abs(-dx * r.uy + dy * r.ux) <= r.h / 2) {
                    sum += prob[y * width + x]
                    count++
                }
            }
        }
        return if (count == 0) 0f else (sum / count).toFloat()
    }

    /**
     * 斜的矩形 → 四個角（左上、右上、右下、左下），換回原本影像的座標。
     *
     * 哪個角是「左上」看長邊的方向決定，不是單純照座標排：
     * - 長邊比較橫：橫排的一行，從左端的上面那個角排起；
     * - 長邊比較直：直排的一欄，從上端的左邊那個角排起。
     * PaddleOCR 原本是照 x 座標排，直排的欄只要歪個幾度（手拿著拍），最左邊的兩個角就變成欄的「下端」，
     * 整欄會被當成橫排、而且頭尾顛倒，讀出來是亂的。
     */
    internal fun toBox(r: Rect, scaleX: Float, scaleY: Float, imageWidth: Int, imageHeight: Int, score: Float): TextBox {
        // (lx, ly) 是長邊的方向，len 是長邊、thick 是短邊
        val alongIsLong = r.w >= r.h
        var lx = if (alongIsLong) r.ux else -r.uy
        var ly = if (alongIsLong) r.uy else r.ux
        val len = max(r.w, r.h)
        val thick = min(r.w, r.h)
        val xs: FloatArray
        val ys: FloatArray
        if (abs(lx) >= abs(ly)) {
            // 橫排：長邊朝右，短邊朝下
            if (lx < 0) { lx = -lx; ly = -ly }
            val sx = -ly
            val sy = lx
            xs = floatArrayOf(
                r.cx - lx * len / 2 - sx * thick / 2, r.cx + lx * len / 2 - sx * thick / 2,
                r.cx + lx * len / 2 + sx * thick / 2, r.cx - lx * len / 2 + sx * thick / 2,
            )
            ys = floatArrayOf(
                r.cy - ly * len / 2 - sy * thick / 2, r.cy + ly * len / 2 - sy * thick / 2,
                r.cy + ly * len / 2 + sy * thick / 2, r.cy - ly * len / 2 + sy * thick / 2,
            )
        } else {
            // 直排：長邊朝下，短邊朝右
            if (ly < 0) { lx = -lx; ly = -ly }
            val sx = ly
            val sy = -lx
            xs = floatArrayOf(
                r.cx - lx * len / 2 - sx * thick / 2, r.cx - lx * len / 2 + sx * thick / 2,
                r.cx + lx * len / 2 + sx * thick / 2, r.cx + lx * len / 2 - sx * thick / 2,
            )
            ys = floatArrayOf(
                r.cy - ly * len / 2 - sy * thick / 2, r.cy - ly * len / 2 + sy * thick / 2,
                r.cy + ly * len / 2 + sy * thick / 2, r.cy + ly * len / 2 - sy * thick / 2,
            )
        }
        return TextBox(
            FloatArray(4) { (xs[it] * scaleX).coerceIn(0f, imageWidth.toFloat()) },
            FloatArray(4) { (ys[it] * scaleY).coerceIn(0f, imageHeight.toFloat()) },
            score,
        )
    }

    /** 比這個還窄的一團點不算文字（機率圖上的像素）。 */
    private const val MIN_SIDE = 3f
}
