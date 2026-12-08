package tw.jptranslator.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import tw.jptranslator.core.Lang

private val Red = Color(0xFFC8102E)
private val RedDark = Color(0xFFFFB3B0)
private val Navy = Color(0xFF1F3A68)

private val Light = lightColorScheme(
    primary = Red,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDAD7),
    onPrimaryContainer = Color(0xFF410005),
    secondary = Navy,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD7E2FF),
    onSecondaryContainer = Color(0xFF001A40),
    background = Color(0xFFFFFBFF),
    surface = Color(0xFFFFFBFF),
)

private val Dark = darkColorScheme(
    primary = RedDark,
    onPrimary = Color(0xFF68000F),
    primaryContainer = Color(0xFF93001E),
    onPrimaryContainer = Color(0xFFFFDAD7),
    secondary = Color(0xFFACC7FF),
    onSecondary = Color(0xFF002F67),
    secondaryContainer = Color(0xFF2C4675),
    onSecondaryContainer = Color(0xFFD7E2FF),
)

@Composable
fun JpTranslatorTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        content = content,
    )
}

private val JA_LOCALE = LocaleList("ja-JP")
private val ZH_LOCALE = LocaleList("zh-TW")

/**
 * 中日文共用很多漢字，但字形不同（例如「直」「骨」）。指定語系，日文才會用日文字形顯示。
 */
fun TextStyle.forLang(lang: Lang): TextStyle =
    copy(localeList = if (lang == Lang.JA) JA_LOCALE else ZH_LOCALE)
