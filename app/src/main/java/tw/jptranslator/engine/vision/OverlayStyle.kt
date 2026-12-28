package tw.jptranslator.engine.vision

/**
 * 譯文疊圖可以自己調的兩件事（「設定 → 外觀」；相機和螢幕翻譯共用）：
 * - 霧的濃度 [towardBase]：蓋住原文的那一層，往那一塊的底色靠多少。0 是只把背景模糊（花紋都還在），1 是整塊純色。
 * - 底的不透明度 [opacity]：那一層有多不透明。調低會隱約看得到底下的原文。
 *
 * 設定改了由 App 寫進來；取顏色（[InkSampler]）和畫圖（service/OverlayRenderer）的時候讀。
 * 改濃度只影響之後才辨識到的字，改不透明度下一次重畫就看得到。
 */
object OverlayStyle {
    /** 設定裡的數字（百分比）的範圍和預設值。 */
    const val FOG_DEFAULT = 40
    const val OPACITY_DEFAULT = 100
    const val OPACITY_MIN = 40

    @Volatile
    var towardBase: Float = FOG_DEFAULT / 100f
        private set

    @Volatile
    var opacity: Float = OPACITY_DEFAULT / 100f
        private set

    fun set(fogPercent: Int, opacityPercent: Int) {
        towardBase = fogPercent.coerceIn(0, 100) / 100f
        opacity = opacityPercent.coerceIn(OPACITY_MIN, 100) / 100f
    }

    /** 那一層畫出來的不透明度（0～255），[alpha] 是原本要畫的（淡出的邊緣比較淡）。 */
    fun alpha(alpha: Int): Int = (alpha * opacity).toInt().coerceIn(0, 255)
}
