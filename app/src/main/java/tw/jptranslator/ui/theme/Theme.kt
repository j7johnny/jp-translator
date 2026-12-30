package tw.jptranslator.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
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

/**
 * [dynamicColor]：跟隨系統的色彩（Material You，從桌布取色）；關掉就用 App 自己的配色。
 */
@Composable
fun AppTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            LocalContext.current.let { if (dark) dynamicDarkColorScheme(it) else dynamicLightColorScheme(it) }
        dark -> DarkScheme
        else -> LightScheme
    }
    CompositionLocalProvider(
        LocalExtendedColors provides if (dark) DarkExtended else LightExtended,
        LocalDarkTheme provides dark,
    ) {
        MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
    }
}

private val JA_LOCALE = LocaleList("ja-JP")
private val ZH_LOCALE = LocaleList("zh-TW")

/**
 * 原文、譯文用的字：中日文共用很多漢字，但字形不同（例如「直」「骨」），指定語系，日文才會用日文字形顯示。
 */
fun TextStyle.forLang(lang: Lang): TextStyle = copy(localeList = if (lang == Lang.JA) JA_LOCALE else ZH_LOCALE)
