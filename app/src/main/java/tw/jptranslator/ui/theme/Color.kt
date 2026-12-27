package tw.jptranslator.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/*
 * 色彩：種子色 #2F5DA8，用 Material 的 Tonal Spot 算出淺色、深色兩套色彩角色
 * （@material/material-color-utilities 的 SchemeTonalSpot，對比度 0）。要換主色時整組重算，不要只改其中幾個。
 */

internal val LightScheme = lightColorScheme(
    primary = Color(0xFF435E91),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD7E2FF),
    onPrimaryContainer = Color(0xFF2A4678),
    inversePrimary = Color(0xFFACC7FF),
    secondary = Color(0xFF565E71),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDAE2F9),
    onSecondaryContainer = Color(0xFF3F4759),
    tertiary = Color(0xFF715574),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFBD7FC),
    onTertiaryContainer = Color(0xFF583E5B),
    background = Color(0xFFF9F9FF),
    onBackground = Color(0xFF1A1B20),
    surface = Color(0xFFF9F9FF),
    onSurface = Color(0xFF1A1B20),
    surfaceVariant = Color(0xFFE1E2EC),
    onSurfaceVariant = Color(0xFF44474F),
    surfaceTint = Color(0xFF435E91),
    inverseSurface = Color(0xFF2F3036),
    inverseOnSurface = Color(0xFFF0F0F7),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF93000A),
    outline = Color(0xFF74777F),
    outlineVariant = Color(0xFFC4C6D0),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF9F9FF),
    surfaceContainer = Color(0xFFEDEDF4),
    surfaceContainerHigh = Color(0xFFE8E7EE),
    surfaceContainerHighest = Color(0xFFE2E2E9),
    surfaceContainerLow = Color(0xFFF3F3FA),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD9D9E0),
)

internal val DarkScheme = darkColorScheme(
    primary = Color(0xFFACC7FF),
    onPrimary = Color(0xFF0F2F60),
    primaryContainer = Color(0xFF2A4678),
    onPrimaryContainer = Color(0xFFD7E2FF),
    inversePrimary = Color(0xFF435E91),
    secondary = Color(0xFFBEC6DC),
    onSecondary = Color(0xFF283041),
    secondaryContainer = Color(0xFF3F4759),
    onSecondaryContainer = Color(0xFFDAE2F9),
    tertiary = Color(0xFFDEBCDF),
    onTertiary = Color(0xFF402844),
    tertiaryContainer = Color(0xFF583E5B),
    onTertiaryContainer = Color(0xFFFBD7FC),
    background = Color(0xFF111318),
    onBackground = Color(0xFFE2E2E9),
    surface = Color(0xFF111318),
    onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF44474F),
    onSurfaceVariant = Color(0xFFC4C6D0),
    surfaceTint = Color(0xFFACC7FF),
    inverseSurface = Color(0xFFE2E2E9),
    inverseOnSurface = Color(0xFF2F3036),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8E9099),
    outlineVariant = Color(0xFF44474F),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF37393E),
    surfaceContainer = Color(0xFF1E2025),
    surfaceContainerHigh = Color(0xFF282A2F),
    surfaceContainerHighest = Color(0xFF33353A),
    surfaceContainerLow = Color(0xFF1A1B20),
    surfaceContainerLowest = Color(0xFF0C0E13),
    surfaceDim = Color(0xFF111318),
)

/**
 * Material 沒有的兩組語意色（和主色調和過）：
 * success＝完成、就緒；warning＝要注意但不是錯誤（發熱、建議處理）。
 */
@Immutable
data class ExtendedColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

internal val LightExtended = ExtendedColors(
    success = Color(0xFF006D43),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFF92F7BC),
    onSuccessContainer = Color(0xFF002111),
    warning = Color(0xFF994700),
    onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFFDBC8),
    onWarningContainer = Color(0xFF321300),
)

internal val DarkExtended = ExtendedColors(
    success = Color(0xFF76DAA1),
    onSuccess = Color(0xFF003920),
    successContainer = Color(0xFF005231),
    onSuccessContainer = Color(0xFF92F7BC),
    warning = Color(0xFFFFB68B),
    onWarning = Color(0xFF522300),
    warningContainer = Color(0xFF743400),
    onWarningContainer = Color(0xFFFFDBC8),
)

/**
 * 疊在相機畫面、照片上的元件用的顏色：底下是什麼都有可能，所以固定用深色半透明底配白字，不跟主題走。
 */
object OnImage {
    val scrim = Color(0xCC14161C)
    val content = Color(0xFFFFFFFF)
    val contentDim = Color(0xCCFFFFFF)
    val live = Color(0xFFACC7FF)
    val busy = Color(0xFFFFB68B)
    val done = Color(0xFF76DAA1)
    val error = Color(0xFFFFB4AB)
}
