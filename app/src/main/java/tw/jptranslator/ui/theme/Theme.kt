package tw.jptranslator.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ThemeMode

/*
 * 配色的想法：和紙、墨、藍染、朱印。
 * - 底色是帶一點暖的紙白（深色時是墨黑），長時間看不刺眼。
 * - 主色是藍染的靛藍：按鈕、選取中的項目。
 * - 朱色只留給「正在進行」的東西（聆聽中、即時翻譯中）和日文，像蓋上去的印章一樣醒目。
 * - 「忙碌中」用山吹色（琥珀），「完成」用松葉綠，和上面兩個顏色一眼就能分開。
 */

private val Light = lightColorScheme(
    primary = Color(0xFF22407A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDAE2FF),
    onPrimaryContainer = Color(0xFF0A1B45),
    secondary = Color(0xFF55607A),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDE3F2),
    onSecondaryContainer = Color(0xFF121C31),
    tertiary = Color(0xFFC8361F),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDAD2),
    onTertiaryContainer = Color(0xFF3F0700),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    background = Color(0xFFFBF8F2),
    onBackground = Color(0xFF1D1B18),
    surface = Color(0xFFFBF8F2),
    onSurface = Color(0xFF1D1B18),
    surfaceVariant = Color(0xFFE8E2D6),
    onSurfaceVariant = Color(0xFF4E4A42),
    outline = Color(0xFF807A6E),
    outlineVariant = Color(0xFFD2CBBD),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F2EA),
    surfaceContainer = Color(0xFFF1ECE2),
    surfaceContainerHigh = Color(0xFFEBE5DA),
    surfaceContainerHighest = Color(0xFFE5DFD3),
    inverseSurface = Color(0xFF32302C),
    inverseOnSurface = Color(0xFFF5F0E7),
    inversePrimary = Color(0xFFAFC5FF),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFAFC5FF),
    onPrimary = Color(0xFF0D2A66),
    primaryContainer = Color(0xFF263B6E),
    onPrimaryContainer = Color(0xFFDAE2FF),
    secondary = Color(0xFFBDC6DC),
    onSecondary = Color(0xFF273046),
    secondaryContainer = Color(0xFF3D465A),
    onSecondaryContainer = Color(0xFFD9E2F8),
    tertiary = Color(0xFFFFB4A3),
    onTertiary = Color(0xFF621004),
    tertiaryContainer = Color(0xFF5E2A20),
    onTertiaryContainer = Color(0xFFFFDAD2),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF4F2422),
    onErrorContainer = Color(0xFFF9DEDC),
    background = Color(0xFF131416),
    onBackground = Color(0xFFE6E2DA),
    surface = Color(0xFF131416),
    onSurface = Color(0xFFE6E2DA),
    surfaceVariant = Color(0xFF44464C),
    onSurfaceVariant = Color(0xFFC6C2B8),
    outline = Color(0xFF908C82),
    outlineVariant = Color(0xFF44464C),
    surfaceContainerLowest = Color(0xFF0E0F10),
    surfaceContainerLow = Color(0xFF1A1B1E),
    surfaceContainer = Color(0xFF1F2023),
    surfaceContainerHigh = Color(0xFF292A2E),
    surfaceContainerHighest = Color(0xFF343539),
    inverseSurface = Color(0xFFE6E2DA),
    inverseOnSurface = Color(0xFF32302C),
    inversePrimary = Color(0xFF22407A),
)

/** 「現在在做什麼」的顏色：進行中（朱）、忙碌（山吹）、完成（松葉）。 */
@Immutable
data class StateColors(
    val live: Color,
    /** 放在 [live] 上面的文字、圖示（深色主題的朱色比較亮，要用深色字） */
    val onLive: Color,
    val liveContainer: Color,
    val onLiveContainer: Color,
    val busy: Color,
    val busyContainer: Color,
    val onBusyContainer: Color,
    val ok: Color,
    val okContainer: Color,
    val onOkContainer: Color,
)

private val LightState = StateColors(
    live = Color(0xFFC8361F),
    onLive = Color.White,
    liveContainer = Color(0xFFFFDAD2),
    onLiveContainer = Color(0xFF3F0700),
    busy = Color(0xFF8A5300),
    busyContainer = Color(0xFFFFDDB0),
    onBusyContainer = Color(0xFF2C1700),
    ok = Color(0xFF1E6B4A),
    okContainer = Color(0xFFC9EFD9),
    onOkContainer = Color(0xFF002114),
)

private val DarkState = StateColors(
    live = Color(0xFFFF8A70),
    onLive = Color(0xFF4A0E04),
    liveContainer = Color(0xFF5E2A20),
    onLiveContainer = Color(0xFFFFDAD2),
    busy = Color(0xFFFFB95C),
    busyContainer = Color(0xFF5C3A00),
    onBusyContainer = Color(0xFFFFDDB0),
    ok = Color(0xFF8AD6AE),
    okContainer = Color(0xFF0B5136),
    onOkContainer = Color(0xFFC9EFD9),
)

private val LocalStateColors = staticCompositionLocalOf { LightState }
private val LocalDarkTheme = staticCompositionLocalOf { false }

/** 目前主題的狀態顏色。 */
val stateColors: StateColors
    @Composable @ReadOnlyComposable get() = LocalStateColors.current

/** 目前是不是深色主題（依 App 的設定，不一定和系統相同）。 */
val isAppDark: Boolean
    @Composable @ReadOnlyComposable get() = LocalDarkTheme.current

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val AppTypography = Typography().let { t ->
    t.copy(
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun JpTranslatorTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    CompositionLocalProvider(
        LocalStateColors provides if (dark) DarkState else LightState,
        LocalDarkTheme provides dark,
    ) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            shapes = AppShapes,
            typography = AppTypography,
            content = content,
        )
    }
}

/** 語言的代表色：日文是朱色，中文是靛藍。 */
@Composable
@ReadOnlyComposable
fun langColor(lang: Lang): Color =
    if (lang == Lang.JA) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary

private val JA_LOCALE = LocaleList("ja-JP")
private val ZH_LOCALE = LocaleList("zh-TW")

/**
 * 中日文共用很多漢字，但字形不同（例如「直」「骨」）。指定語系，日文才會用日文字形顯示。
 */
fun TextStyle.forLang(lang: Lang): TextStyle =
    copy(localeList = if (lang == Lang.JA) JA_LOCALE else ZH_LOCALE)
