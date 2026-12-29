package tw.jptranslator.engine.vision

/**
 * 譯文疊圖可以自己調的兩件事（「設定 → 外觀」；相機和螢幕翻譯共用），和毛玻璃的兩個旋鈕一樣：
 * - 霧化程度 [blur]：原文四周的背景糊到多遠。0 只抹掉筆畫、花紋大致還在，1 糊成一片均勻的顏色。
 * - 底色不透明度 [tint]：糊完再疊上多少那一塊的底色。0 是只有模糊，1 是整塊純色。
 *
 * 不管怎麼調，清楚的原文都不會透出來：筆畫先抹掉才模糊，這一層也一定完全蓋住。
 * 設定改了由 App 寫進來，取顏色（[InkSampler]）的時候讀，所以只影響之後才辨識到的字。
 */
object OverlayStyle {
    /** 設定裡的數字（百分比）的預設值。 */
    const val BLUR_DEFAULT = 60
    const val TINT_DEFAULT = 40

    @Volatile
    var blur: Float = BLUR_DEFAULT / 100f
        private set

    @Volatile
    var tint: Float = TINT_DEFAULT / 100f
        private set

    fun set(blurPercent: Int, tintPercent: Int) {
        blur = blurPercent.coerceIn(0, 100) / 100f
        tint = tintPercent.coerceIn(0, 100) / 100f
    }
}
