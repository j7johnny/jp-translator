package tw.jptranslator.ui.theme

import tw.jptranslator.core.UiSkin
import tw.jptranslator.ui.theme.skin.LocalSkin
import tw.jptranslator.ui.theme.skin.SkinKit
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ThemeMode

/*
 * 2.0 的外觀：Material Design 3。規則寫在 docs/2.0-介面設計.md，重點：
 * - 顏色只用 MaterialTheme.colorScheme 的角色，加上 MaterialTheme.extended 的 success／warning。
 * - 形狀用 MaterialTheme.shapes 的預設值，字用 MaterialTheme.typography（系統字型）。
 * - 元件用 Material 3 現成的；App 自己的組合放在 ui/components。
 * - 原味以外的「包裝」（漫畫、藍染、水墨、花磚）在 ui/theme/skin：換配色、形狀、標題字體和零件的樣子，版面不變。
 */

private val LocalExtendedColors = staticCompositionLocalOf { LightExtended }
private val LocalDarkTheme = staticCompositionLocalOf { false }

/** success、warning 兩組延伸色。 */
val MaterialTheme.extended: ExtendedColors
    @Composable @ReadOnlyComposable get() = LocalExtendedColors.current

/** 目前是不是深色主題（依 App 的設定，不一定和系統相同）。 */
val isAppDark: Boolean
    @Composable @ReadOnlyComposable get() = LocalDarkTheme.current

/** Material 3 的字階；中文的大標題用 Regular 太細，標題類加到 Medium。 */
private val AppTypography = Typography().let { t ->
    t.copy(
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.Medium),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Medium),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Medium),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Medium),
    )
}

/** 包裝的線條、花紋比較重，標題和按鈕上的字也加粗才壓得住。 */
private val BoldTypography = AppTypography.let { t ->
    t.copy(
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.Bold),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Bold),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Bold),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.Bold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Bold),
    )
}

/** 原味的圓角：Material 3 預設的。 */
private val PlainShapes = Shapes()

/**
 * [dynamicColor]：跟隨系統的色彩（Material You，從桌布取色）；關掉就用 App 自己的配色。
 * [skin]：包裝；有選的時候用它自己的配色，不看 [dynamicColor]。沒有深色版的包裝一律是淺色。
 */
@Composable
fun AppTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    skin: UiSkin = UiSkin.PLAIN,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    } && skin.hasDark
    val kit = SkinKit.of(skin, dark)
    val scheme = when {
        kit != null -> kit.scheme
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            LocalContext.current.let { if (dark) dynamicDarkColorScheme(it) else dynamicLightColorScheme(it) }
        dark -> DarkScheme
        else -> LightScheme
    }
    CompositionLocalProvider(
        LocalExtendedColors provides if (dark) DarkExtended else LightExtended,
        LocalDarkTheme provides dark,
        LocalSkin provides kit,
    ) {
        // 只能有一個 MaterialTheme：分成「原味」和「包裝」兩個呼叫的話，在兩邊之間切換時 Compose 會把整個 App 的畫面
        // 丟掉重建，正在看的那一頁就不見了（SkinSwitchTest 會檢查）
        MaterialTheme(
            colorScheme = scheme,
            shapes = kit?.shapes ?: PlainShapes,
            typography = if (kit == null) AppTypography else BoldTypography,
            content = content,
        )
    }
}

private val JA_LOCALE = LocaleList("ja-JP")
private val ZH_LOCALE = LocaleList("zh-TW")

/**
 * 原文、譯文用的字：中日文共用很多漢字，但字形不同（例如「直」「骨」），指定語系，日文才會用日文字形顯示。
 */
fun TextStyle.forLang(lang: Lang): TextStyle = copy(localeList = if (lang == Lang.JA) JA_LOCALE else ZH_LOCALE)
