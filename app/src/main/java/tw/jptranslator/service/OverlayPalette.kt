package tw.jptranslator.service

/**
 * 浮動視窗（浮動按鈕、選單、疊在畫面上的提示、浮動字幕）和通知用的顏色。
 * 這些是一般的 View／Canvas，不經過 Compose 的主題，色碼集中在這裡，和 ui/theme/Color.kt 對齊：
 * 那邊整組重算時，這裡要跟著改（每個常數後面寫了對應的色彩角色）。
 *
 * 浮動視窗蓋在別的 App 上面，不知道底下是深是淺，所以不跟著系統的深淺色切換，固定分兩種面：
 * - 淺色的面（選單、提醒卡片）：自己有不透明的底，照淺色那一套色彩角色。
 * - 深色半透明的面（進度外圈、拖曳提示、浮動字幕）：直接疊在別人的畫面上，固定深色底配亮色的字，同 OnImage。
 */
internal object OverlayPalette {
    // ── 主色 ──

    /** 浮動按鈕待命、選取中、主要動作；通知的強調色。LightScheme.primary */
    const val PRIMARY = 0xFF435E91.toInt()

    /** 比主色深一階：按下去的樣子、淺色主色底上的字。LightScheme.onPrimaryContainer */
    const val PRIMARY_DARK = 0xFF2A4678.toInt()

    /** 主色、錯誤色上面的字和圖示。LightScheme.onPrimary */
    const val ON_PRIMARY = 0xFFFFFFFF.toInt()

    /** 還沒選的項目的標記底色。LightScheme.primaryContainer */
    const val PRIMARY_CONTAINER = 0xFFD7E2FF.toInt()

    // ── 淺色的面 ──

    /** 選單、提醒卡片的底。LightScheme.surfaceContainerLow */
    const val SURFACE = 0xFFF3F3FA.toInt()

    /** 淺色面上的字。LightScheme.onSurface */
    const val ON_SURFACE = 0xFF1A1B20.toInt()

    /** 淺色面上次要的字；也是浮動按鈕暫停時的底（退成不帶主色的深灰）。LightScheme.onSurfaceVariant */
    const val ON_SURFACE_VARIANT = 0xFF44474F.toInt()

    /** 卡片的外框線、分隔線。LightScheme.outlineVariant */
    const val OUTLINE_VARIANT = 0xFFC4C6D0.toInt()

    /** 選取中那一列的底。LightScheme.secondaryContainer */
    const val SECONDARY_CONTAINER = 0xFFDAE2F9.toInt()

    /** 結束、刪除。LightScheme.error */
    const val ERROR = 0xFFBA1A1A.toInt()

    /** 要注意但不是錯誤（手機發熱）。LightExtended.warning */
    const val WARNING = 0xFF994700.toInt()

    /** 選單後面暗下來的那一層、浮動按鈕的陰影。LightScheme.scrim 的 32%（Material 對話框後面暗下來的程度） */
    const val DIM = 0x52000000

    // ── 深色半透明的面 ──

    /** 疊在別的 App 上的底。OnImage.scrim */
    const val SCRIM = 0xCC14161C.toInt()

    /** 深色底上的字。OnImage.content */
    const val ON_SCRIM = 0xFFFFFFFF.toInt()

    /** 深色底上次要的字（原文、關閉鈕）。OnImage.contentDim */
    const val ON_SCRIM_DIM = 0xCCFFFFFF.toInt()

    /** 深色底上的「進行中、就是這裡」。OnImage.live */
    const val LIVE = 0xFFACC7FF.toInt()

    /** 深色底上的「處理中」（辨識文字、翻譯的進度）。OnImage.busy */
    const val BUSY = 0xFFFFB68B.toInt()

    /** 「處理中」那個顏色上面的字。DarkExtended.onWarning */
    const val ON_BUSY = 0xFF522300.toInt()
}
