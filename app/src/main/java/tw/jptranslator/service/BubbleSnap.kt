package tw.jptranslator.service

import kotlin.math.roundToInt

/**
 * 浮動按鈕「靠邊」的位置計算：放開後吸到哪一邊、靠邊時停在哪、拖曳時可以到哪。
 * 真的按鈕（[ScreenBubble]）和外觀頁的預覽用同一份，所以預覽裡吸過去的位置和真的一樣。
 * 不碰 Android，座標的單位由呼叫端決定（都是像素）。
 */
internal object BubbleSnap {

    /** 按鈕可以放的範圍（真的按鈕：螢幕扣掉系統列；預覽：預覽區）。 */
    data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val centerX: Float get() = (left + right) / 2f
    }

    /** 放開後停的位置：視窗左上角的 [x]、[y]，以及靠在右邊還是左邊。 */
    data class Rest(val x: Int, val y: Int, val right: Boolean)

    /** 按鈕中心在 [centerX]：比較靠近右邊嗎（剛好在正中間算左邊）。 */
    fun towardRight(centerX: Float, area: Area): Boolean = centerX > area.centerX

    /**
     * 靠邊時按鈕中心的 x：離那一邊 [dock]。
     * [dock] 比按鈕的半徑小，就是有一塊吃進邊緣外面（[BubbleStyle.dockDp]）。
     */
    fun dockCenterX(area: Area, right: Boolean, dock: Float): Float = if (right) area.right - dock else area.left + dock

    /** 靠邊時視窗左上角的 x（視窗是邊長 [size] 的正方形）。 */
    fun edgeX(area: Area, right: Boolean, dock: Float, size: Int): Int =
        (dockCenterX(area, right, dock) - size / 2f).roundToInt()

    /**
     * 拖曳時視窗左上角可以到的 x：左右都不超過靠邊的位置。
     * [extra]：彈回去的動畫可以超過多少（再往邊緣外面一點點）。
     */
    fun clampX(x: Int, area: Area, dock: Float, size: Int, extra: Int = 0): Int {
        val min = edgeX(area, false, dock, size) - extra
        // 範圍比按鈕還窄時（不應該發生）靠左，不要丟例外
        return x.coerceIn(min, (edgeX(area, true, dock, size) + extra).coerceAtLeast(min))
    }

    /** 上下：整顆都要在範圍裡。 */
    fun clampY(y: Int, area: Area, size: Int): Int {
        val top = area.top.roundToInt()
        return y.coerceIn(top, (area.bottom.roundToInt() - size).coerceAtLeast(top))
    }

    /**
     * 在 [x]、[y] 放開：吸到比較近的那一邊，高度不變。
     * [keepRight] 不是 null 時留在指定的那一邊（換大小、螢幕旋轉之後重新靠邊）。
     */
    fun rest(x: Int, y: Int, area: Area, dock: Float, size: Int, keepRight: Boolean? = null): Rest {
        val right = keepRight ?: towardRight(x + size / 2f, area)
        return Rest(edgeX(area, right, dock, size), clampY(y, area, size), right)
    }
}
