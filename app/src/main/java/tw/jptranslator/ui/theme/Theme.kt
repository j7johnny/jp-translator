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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.jptranslator.R
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ThemeMode

/*
 * 風格：濃和風——藍染的布、生成色的和紙、浮世繪的朱色題箋。
 * - 底是生成色的和紙（深色主題是藍染的夜色，不是純黑）。
 * - 每一頁最上面、最下面各有一條藍染的布（[WafuColors.band]），上面是青海波的紋樣。
 * - 朱色只留給「正在進行」的東西和日文，像蓋上去的朱印一樣醒目；
 *   出錯用臙脂色，和朱色分得開。
 * - 「忙碌中」用山吹色，「完成」用松葉色。
 * - 標題用明體（Noto Serif TC），內文和譯文用黑體，小字也清楚。
 */

private val Light = lightColorScheme(
    primary = Color(0xFF1B3358),
    onPrimary = Color(0xFFF8F2E4),
    primaryContainer = Color(0xFFCBD8E6),
    onPrimaryContainer = Color(0xFF0E1F3A),
    secondary = Color(0xFF4A5A70),
    onSecondary = Color(0xFFF8F2E4),
    secondaryContainer = Color(0xFFD9DED8),
    onSecondaryContainer = Color(0xFF1A2536),
    tertiary = Color(0xFFC23B22),
    onTertiary = Color(0xFFFFF8EE),
    tertiaryContainer = Color(0xFFF6D5C8),
    onTertiaryContainer = Color(0xFF4A1206),
    error = Color(0xFF8E2433),
    onError = Color(0xFFFFF8EE),
    errorContainer = Color(0xFFF1D3D2),
    onErrorContainer = Color(0xFF3D0A12),
    background = Color(0xFFF4EDDD),
    onBackground = Color(0xFF1E1A16),
    surface = Color(0xFFF4EDDD),
    onSurface = Color(0xFF1E1A16),
    surfaceVariant = Color(0xFFE6DCC5),
    onSurfaceVariant = Color(0xFF554C3E),
    outline = Color(0xFF8A7E69),
    outlineVariant = Color(0xFFCFC3A8),
    surfaceContainerLowest = Color(0xFFFCF8EE),
    surfaceContainerLow = Color(0xFFF8F2E4),
    surfaceContainer = Color(0xFFEFE7D4),
    surfaceContainerHigh = Color(0xFFE8DFC9),
    surfaceContainerHighest = Color(0xFFE0D6BE),
    inverseSurface = Color(0xFF1B2A44),
    inverseOnSurface = Color(0xFFF4EDDD),
    inversePrimary = Color(0xFFA9C3E6),
    scrim = Color(0xFF0A101C),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFA9C3E6),
    onPrimary = Color(0xFF0D2242),
    primaryContainer = Color(0xFF26406B),
    onPrimaryContainer = Color(0xFFD7E3F5),
    secondary = Color(0xFFB5C0D2),
    onSecondary = Color(0xFF1F2B40),
    secondaryContainer = Color(0xFF334260),
    onSecondaryContainer = Color(0xFFD5DEEE),
    tertiary = Color(0xFFF27B63),
    onTertiary = Color(0xFF4A0E04),
    tertiaryContainer = Color(0xFF6A2A1D),
    onTertiaryContainer = Color(0xFFFFD9CF),
    error = Color(0xFFF2A7AE),
    onError = Color(0xFF4F0F1A),
    errorContainer = Color(0xFF5A1F29),
    onErrorContainer = Color(0xFFFFD9DC),
    background = Color(0xFF0E1524),
    onBackground = Color(0xFFEDE4D0),
    surface = Color(0xFF0E1524),
    onSurface = Color(0xFFEDE4D0),
    surfaceVariant = Color(0xFF2A3650),
    onSurfaceVariant = Color(0xFFB9B09B),
    outline = Color(0xFF7F8798),
    outlineVariant = Color(0xFF33405A),
    surfaceContainerLowest = Color(0xFF0A101C),
    surfaceContainerLow = Color(0xFF131C2E),
    surfaceContainer = Color(0xFF172238),
    surfaceContainerHigh = Color(0xFF1E2B45),
    surfaceContainerHighest = Color(0xFF273654),
    inverseSurface = Color(0xFFEDE4D0),
    inverseOnSurface = Color(0xFF1B2A44),
    inversePrimary = Color(0xFF1B3358),
    scrim = Color(0xFF05080F),
)

/** 和風元件用的顏色：藍染的布條、紙片、朱印、金。 */
@Immutable
data class WafuColors(
    /** 藍染的布（每頁最上面的橫條、最下面的分頁列）。 */
    val band: Color,
    /** 布上的字。 */
    val onBand: Color,
    /** 主要按鈕的布：淺色主題和布條同色，深色主題要亮一階才看得出是按鈕。 */
    val action: Color,
    /** 布上紋樣的線。 */
    val bandLine: Color,
    /** 布上的紙片（狀態、方向切換等小元件的底）。 */
    val chip: Color,
    val onChip: Color,
    /** 紙上紋樣的線（很淡）。 */
    val paperLine: Color,
    /** 朱印、題箋。 */
    val seal: Color,
    val onSeal: Color,
    /** 金（山吹色）的點綴。 */
    val gold: Color,
    /** 紙卡片的框線。 */
    val ink: Color,
)

private val LightWafu = WafuColors(
    band = Color(0xFF1B3358),
    onBand = Color(0xFFF4EDDD),
    action = Color(0xFF1B3358),
    bandLine = Color(0x24F4EDDD),
    chip = Color(0xFFFCF8EE),
    onChip = Color(0xFF1E1A16),
    paperLine = Color(0x121B3358),
    seal = Color(0xFFC23B22),
    onSeal = Color(0xFFFFF8EE),
    gold = Color(0xFFB8860B),
    ink = Color(0xFF3A332A),
)

private val DarkWafu = WafuColors(
    band = Color(0xFF16233D),
    onBand = Color(0xFFEDE4D0),
    action = Color(0xFF2C4C80),
    bandLine = Color(0x1FA9C3E6),
    chip = Color(0xFF273654),
    onChip = Color(0xFFEDE4D0),
    paperLine = Color(0x14A9C3E6),
    seal = Color(0xFFE0553B),
    onSeal = Color(0xFFFFF8EE),
    gold = Color(0xFFE9B85B),
    ink = Color(0xFF8E9AB2),
)

private val LocalWafu = staticCompositionLocalOf { LightWafu }

/** 目前主題的和風配色。 */
val wafu: WafuColors
    @Composable @ReadOnlyComposable get() = LocalWafu.current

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
    live = Color(0xFFC23B22),
    onLive = Color(0xFFFFF8EE),
    liveContainer = Color(0xFFF6D5C8),
    onLiveContainer = Color(0xFF4A1206),
    busy = Color(0xFF8A6200),
    busyContainer = Color(0xFFF4E0AE),
    onBusyContainer = Color(0xFF2E2000),
    ok = Color(0xFF2F6B45),
    okContainer = Color(0xFFCFE6CF),
    onOkContainer = Color(0xFF0A2613),
)

private val DarkState = StateColors(
    live = Color(0xFFF27B63),
    onLive = Color(0xFF4A0E04),
    liveContainer = Color(0xFF6A2A1D),
    onLiveContainer = Color(0xFFFFD9CF),
    busy = Color(0xFFF0BE5A),
    busyContainer = Color(0xFF5A4208),
    onBusyContainer = Color(0xFFFBE5B0),
    ok = Color(0xFF9BD3A0),
    okContainer = Color(0xFF1F4A2C),
    onOkContainer = Color(0xFFCFEBD0),
)

private val LocalStateColors = staticCompositionLocalOf { LightState }
private val LocalDarkTheme = staticCompositionLocalOf { false }

/** 目前主題的狀態顏色。 */
val stateColors: StateColors
    @Composable @ReadOnlyComposable get() = LocalStateColors.current

/** 目前是不是深色主題（依 App 的設定，不一定和系統相同）。 */
val isAppDark: Boolean
    @Composable @ReadOnlyComposable get() = LocalDarkTheme.current

// 和風的東西多半是方正的：紙片、木牌、印章。圓角只留一點點
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(14.dp),
)

/** 明體（只含介面用得到的字，見 scripts/subset-fonts.py；缺的字會用系統字型）。 */
val Mincho = FontFamily(
    Font(R.font.noto_serif_tc_bold, FontWeight.Bold),
    Font(R.font.noto_serif_tc_black, FontWeight.Black),
)

private val AppTypography = Typography().let { t ->
    fun TextStyle.mincho(weight: FontWeight = FontWeight.Bold) =
        copy(fontFamily = Mincho, fontWeight = weight, letterSpacing = 0.5.sp)
    t.copy(
        displayLarge = t.displayLarge.mincho(FontWeight.Black),
        displayMedium = t.displayMedium.mincho(FontWeight.Black),
        displaySmall = t.displaySmall.mincho(FontWeight.Black),
        headlineLarge = t.headlineLarge.mincho(FontWeight.Black),
        headlineMedium = t.headlineMedium.mincho(FontWeight.Black),
        headlineSmall = t.headlineSmall.mincho(FontWeight.Black),
        titleLarge = t.titleLarge.mincho(),
        titleMedium = t.titleMedium.mincho(),
        titleSmall = t.titleSmall.mincho(),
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
        LocalWafu provides if (dark) DarkWafu else LightWafu,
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
 * 原文、譯文用的字：中日文共用很多漢字，但字形不同（例如「直」「骨」），指定語系，日文才會用日文字形顯示。
 * 一律用系統的黑體——明體只含介面用得到的字，拿來顯示任意內容會缺字。
 */
fun TextStyle.forLang(lang: Lang): TextStyle =
    copy(localeList = if (lang == Lang.JA) JA_LOCALE else ZH_LOCALE, fontFamily = FontFamily.Default, letterSpacing = 0.sp)

/** 任意內容（模型輸出、錯誤訊息）用黑體顯示，避免明體缺字。 */
fun TextStyle.plain(): TextStyle = copy(fontFamily = FontFamily.Default, letterSpacing = 0.sp)
