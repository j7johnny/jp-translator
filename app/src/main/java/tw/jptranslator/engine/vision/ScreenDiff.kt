package tw.jptranslator.engine.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 整數矩形（純 Kotlin，不依賴 Android，方便單元測試）。right、bottom 不含。 */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val area: Int get() = max(0, width) * max(0, height)
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun intersects(o: Box): Boolean = left < o.right && o.left < right && top < o.bottom && o.top < bottom

    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom

    /** 四邊各往外擴 [d] 像素。 */
    fun inflate(d: Int): Box = Box(left - d, top - d, right + d, bottom + d)

    /** 剛好包住兩個的範圍。 */
    fun union(o: Box): Box = Box(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))

    /** 限制在 [w]×[h] 的畫面裡。 */
    fun clip(w: Int, h: Int): Box = Box(max(0, left), max(0, top), min(w, right), min(h, bottom))

    /** 座標除以 [factor]（對應到縮小後的小圖），外緣無條件擴大，確保整塊都蓋到。 */
    fun shrink(factor: Int): Box =
        Box(left / factor, top / factor, (right + factor - 1) / factor, (bottom + factor - 1) / factor)
}

/**
 * 螢幕即時翻譯用的畫面比對。
 *
 * 譯文是蓋在原文上面的，蓋住之後就看不到底下的原文有沒有換掉。但譯文視窗是半透明的
 * （Android 規定能讓觸控穿透的視窗最多 80% 不透明），底下的畫面一變，
 * 擷取到的像素還是會跟著變一點點，用這個判斷該不該把譯文拿掉重新辨識。
 */
object ScreenDiff {

    /** 兩個像素（ARGB）差多少：取 R、G、B 三個差值裡最大的。 */
    fun delta(p: Int, q: Int): Int {
        val dr = abs(((p shr 16) and 0xFF) - ((q shr 16) and 0xFF))
        val dg = abs(((p shr 8) and 0xFF) - ((q shr 8) and 0xFF))
        val db = abs((p and 0xFF) - (q and 0xFF))
        return max(dr, max(dg, db))
    }

    /**
     * 同一塊區域前後兩次的像素，是否有夠多明顯不同（底下的文字換了）。
     * 少數幾個像素在變（閃爍的游標、「下一句」的小箭頭）不算。
     */
    fun regionChanged(ref: IntArray, cur: IntArray, tolerance: Int = 6, minFraction: Float = 0.012f): Boolean {
        if (ref.size != cur.size) return true
        if (ref.isEmpty()) return false
        val need = max(1, (ref.size * minFraction).toInt())
        var n = 0
        for (i in ref.indices) {
            if (ref[i] != cur[i] && delta(ref[i], cur[i]) > tolerance && ++n >= need) return true
        }
        return false
    }

    /**
     * 兩張同樣大小的縮圖，在 [ignore]（我們自己的譯文、浮動按鈕）以外的地方是否不同。
     * 用來判斷「畫面只是多了我們自己貼上的譯文」，這時不需要重新辨識整張畫面。
     */
    fun changedOutside(a: IntArray, b: IntArray, width: Int, ignore: List<Box>, tolerance: Int = 10): Boolean {
        if (a.size != b.size || width <= 0) return true
        val height = a.size / width
        // 先標出不用比的格子
        val skip = BooleanArray(a.size)
        for (box in ignore) {
            val c = box.clip(width, height)
            for (y in c.top until c.bottom) {
                val row = y * width
                for (x in c.left until c.right) skip[row + x] = true
            }
        }
        for (i in a.indices) {
            if (!skip[i] && a[i] != b[i] && delta(a[i], b[i]) > tolerance) return true
        }
        return false
    }
}
