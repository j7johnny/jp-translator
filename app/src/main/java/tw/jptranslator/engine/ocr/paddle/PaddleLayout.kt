package tw.jptranslator.engine.ocr.paddle

import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.LooseLine
import tw.jptranslator.engine.vision.TextLayout
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * PP-OCR 讀到的一行一行 → 一塊一塊要翻譯的文字（每一塊裡的行已經照讀的順序排好）。
 *
 * 分段和排順序的邏輯（[TextLayout]）是照「畫面是正的」寫的：同一欄看左右有沒有重疊、欄由右到左排……
 * 手拿著手機拍，整個畫面常常歪個幾度到十幾度，歪了之後相鄰兩欄的外框會疊在一起，順序就亂了。
 * 所以先從每一行的走向估出整個畫面歪了幾度，把每一行的位置轉回正的再分段；
 * 分完之後回傳的仍然是原本的行（座標是影像上真正的位置）。
 */
object PaddleLayout {

    /** 一塊文字：[lines] 照讀的順序。 */
    class Block(val lines: List<OcrLine>)

    fun arrange(lines: List<OcrLine>, mergeVertical: Boolean = true): List<Block> {
        if (lines.isEmpty()) return emptyList()
        val skew = skewRadians(lines)
        // 以所有行的中心當軸心轉回去（軸心選哪裡不影響相對位置）
        val pivotX = lines.map { centerX(it.box) }.average().toFloat()
        val pivotY = lines.map { centerY(it.box) }.average().toFloat()
        val c = cos(-skew)
        val s = sin(-skew)
        val loose = lines.mapIndexed { i, l ->
            val b = l.box
            val dx = centerX(b) - pivotX
            val dy = centerY(b) - pivotY
            val cx = pivotX + dx * c - dy * s
            val cy = pivotY + dx * s + dy * c
            val halfW = b.width / 2
            val halfH = b.height / 2
            // 這一行自己的走向（上邊：左上 → 右上），也轉回去
            val ex = b.xs[1] - b.xs[0]
            val ey = b.ys[1] - b.ys[0]
            val len = hypot(ex, ey)
            val ux = if (len > 0.5f) (ex * c - ey * s) / len else 1f
            val uy = if (len > 0.5f) (ex * s + ey * c) / len else 0f
            LooseLine(
                l.text,
                Box((cx - halfW).roundToInt(), (cy - halfH).roundToInt(), (cx + halfW).roundToInt(), (cy + halfH).roundToInt()),
                l.vertical,
                max(1, min(b.width, b.height).roundToInt()),
                // 直排的欄不用走向；橫排的行轉正之後大致是水平的
                if (l.vertical) 1f else ux,
                if (l.vertical) 0f else uy,
                id = i,
            )
        }.filter { !it.box.isEmpty }
        return TextLayout.arrangeLoose(loose, mergeVertical).map { g -> Block(g.lines.map { lines[it.id] }) }
    }

    /**
     * 整個畫面歪了幾度（弧度；順時針為正）。看每一行長邊的方向：橫排的行偏離水平多少、直排的欄偏離垂直多少，
     * 取中間值（比較長的行方向比較可靠，算比較多票）。夠長的行太少、或歪得很小，就當作沒有歪。
     */
    fun skewRadians(lines: List<OcrLine>): Float {
        class Vote(val angle: Float, val weight: Float)

        val votes = lines.mapNotNull { l ->
            val b = l.box
            val long = max(b.width, b.height)
            val short = min(b.width, b.height)
            // 接近正方形的框（一兩個字）方向不可靠
            if (short < 1f || long < short * 2f) return@mapNotNull null
            val angle = if (b.height > b.width) {
                // 直排：左邊（左上 → 左下）本來朝正下方
                atan2(-(b.xs[3] - b.xs[0]), b.ys[3] - b.ys[0])
            } else {
                // 橫排：上邊（左上 → 右上）本來朝正右方
                atan2(b.ys[1] - b.ys[0], b.xs[1] - b.xs[0])
            }
            Vote(angle, long)
        }.sortedBy { it.angle }
        if (votes.size < 2) return 0f
        val half = votes.sumOf { it.weight.toDouble() } / 2
        var acc = 0.0
        var median = votes.last().angle
        for (v in votes) {
            acc += v.weight
            if (acc >= half) {
                median = v.angle
                break
            }
        }
        return if (abs(median) < MIN_SKEW) 0f else median
    }

    private fun centerX(b: TextBox) = (b.xs[0] + b.xs[1] + b.xs[2] + b.xs[3]) / 4
    private fun centerY(b: TextBox) = (b.ys[0] + b.ys[1] + b.ys[2] + b.ys[3]) / 4

    /** 歪不到這麼多（約 1.5 度）就不轉：估計的誤差也差不多這麼大。 */
    private const val MIN_SKEW = 0.026f
}
