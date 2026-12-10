package tw.jptranslator.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.jptranslator.R
import tw.jptranslator.core.AppStyle
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ThemeMode

/*
 * 介面有四種風格可以換（設定 → 一般設定 → 外觀），每一種都有淺色和深色：
 * - 和風・藍染（預設）：藍染的布、生成色的和紙、朱印，標題用明體。
 * - 車站看板：日本車站的案內看板——深色看板、每個分頁一條路線色、站號牌、黃色出口牌。
 * - 電競 HUD：純黑底、霓虹的紅與青、斜切角的面板。
 * - 極簡雜誌：大量留白、明體大標題、黑白加一點朱色。
 *
 * 各個畫面不直接管風格：它們用 Deco.kt 裡的零件（每頁頂端的橫條、頁名牌、標籤、卡片…），
 * 零件自己依目前的風格決定長相。每種風格的配色、字體和它獨有的畫法在 Style*.kt。
 *
 * 共通的規則（每種風格都一樣）：
 * - 「正在進行」的東西和日文用同一個醒目的顏色（tertiary／live），出錯用另一個分得開的顏色。
 * - 「忙碌中」偏黃，「完成」偏綠。
 * - 原文、譯文一律用系統的黑體，小字也清楚。
 */

/** 裝飾零件用的顏色。名字描述的是「用在哪裡」，各風格填自己的顏色。 */
@Immutable
data class DecoColors(
    /** 每頁最上面的橫條、最下面的分頁列。 */
    val band: Color,
    /** 橫條上的字和圖示。 */
    val onBand: Color,
    /** 橫條上紋樣的線（和風的青海波、HUD 的掃描線）。 */
    val bandLine: Color,
    /** 每頁最主要的那顆大按鈕。 */
    val action: Color,
    val onAction: Color,
    /** 大按鈕的框線（不需要就透明）。 */
    val actionEdge: Color,
    /** 橫條上的小元件（引擎狀態、方向切換）的底。 */
    val chip: Color,
    val onChip: Color,
    /** 小元件的框線（不需要就透明）。 */
    val chipEdge: Color,
    /** 頁面底上很淡的紋樣線。 */
    val paperLine: Color,
    /** 標籤（和風的朱印、車站的黃色出口牌…）。 */
    val seal: Color,
    val onSeal: Color,
    /** 頁名牌的底和字。 */
    val title: Color,
    val onTitle: Color,
    /** 點綴色（和風的金、車站的綠、HUD 的青…）。 */
    val accent: Color,
    /** 框線按鈕的線。 */
    val ink: Color,
)

/** 「現在在做什麼」的顏色：進行中、忙碌、完成。 */
@Immutable
data class StateColors(
    val live: Color,
    /** 放在 [live] 上面的文字、圖示 */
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

/** 一種風格在淺色或深色時的全部顏色。 */
internal class Palette(val scheme: ColorScheme, val deco: DecoColors, val state: StateColors)

internal class StyleSpec(val light: Palette, val dark: Palette, val typography: Typography) {
    fun palette(dark: Boolean): Palette = if (dark) this.dark else light
}

internal fun specOf(style: AppStyle): StyleSpec = when (style) {
    AppStyle.WAFU -> WafuSpec
    AppStyle.STATION -> StationSpec
    AppStyle.HUD -> HudSpec
    AppStyle.MAGAZINE -> MagazineSpec
}

private val LocalStyle = staticCompositionLocalOf { AppStyle.WAFU }
private val LocalDeco = staticCompositionLocalOf { WafuSpec.light.deco }
private val LocalStateColors = staticCompositionLocalOf { WafuSpec.light.state }
private val LocalDarkTheme = staticCompositionLocalOf { false }

/** 目前在哪一個分頁（0～4）。車站風格每個分頁有自己的路線色和代號。 */
val LocalPageIndex = staticCompositionLocalOf { 0 }

/** 目前的風格。 */
val appStyle: AppStyle
    @Composable @ReadOnlyComposable get() = LocalStyle.current

/** 目前風格的裝飾配色。 */
val deco: DecoColors
    @Composable @ReadOnlyComposable get() = LocalDeco.current

/** 目前風格的狀態顏色。 */
val stateColors: StateColors
    @Composable @ReadOnlyComposable get() = LocalStateColors.current

/** 目前是不是深色主題（依 App 的設定，不一定和系統相同）。 */
val isAppDark: Boolean
    @Composable @ReadOnlyComposable get() = LocalDarkTheme.current

/**
 * 同一個「角的大小」在各風格的形狀：和風是小圓角（紙片、木牌），車站是大圓角（看板），
 * HUD 是斜切的對角，雜誌是直角。
 */
internal fun shapeFor(style: AppStyle, corner: Dp): CornerBasedShape = when (style) {
    AppStyle.WAFU -> RoundedCornerShape(corner)
    AppStyle.STATION -> RoundedCornerShape(corner * 2)
    AppStyle.HUD -> CutCornerShape(topStart = 0.dp, topEnd = corner * 1.5f, bottomEnd = 0.dp, bottomStart = corner * 1.5f)
    AppStyle.MAGAZINE -> RoundedCornerShape(0.dp)
}

/** 目前風格的形狀；[corner] 是和風時的圓角大小，其他風格依比例換成自己的樣子。 */
@Composable
@ReadOnlyComposable
fun styleShape(corner: Dp): Shape = shapeFor(LocalStyle.current, corner)

private fun shapesFor(style: AppStyle) = Shapes(
    extraSmall = shapeFor(style, 2.dp),
    small = shapeFor(style, 4.dp),
    medium = shapeFor(style, 6.dp),
    large = shapeFor(style, 8.dp),
    extraLarge = shapeFor(style, 14.dp),
)

/** 明體（只含介面用得到的字，見 scripts/subset-fonts.py；缺的字會用系統字型）。 */
val Mincho = FontFamily(
    Font(R.font.noto_serif_tc_bold, FontWeight.Bold),
    Font(R.font.noto_serif_tc_black, FontWeight.Black),
)

/** 標題用 [family]：大標題 [head] 的粗細、小標題 [title] 的粗細，字距 [spacing]。內文不動。 */
internal fun typographyOf(family: FontFamily, head: FontWeight, title: FontWeight, spacing: TextUnit): Typography {
    val t = Typography()
    fun TextStyle.styled(weight: FontWeight) = copy(fontFamily = family, fontWeight = weight, letterSpacing = spacing)
    return t.copy(
        displayLarge = t.displayLarge.styled(head),
        displayMedium = t.displayMedium.styled(head),
        displaySmall = t.displaySmall.styled(head),
        headlineLarge = t.headlineLarge.styled(head),
        headlineMedium = t.headlineMedium.styled(head),
        headlineSmall = t.headlineSmall.styled(head),
        titleLarge = t.titleLarge.styled(title),
        titleMedium = t.titleMedium.styled(title),
        titleSmall = t.titleSmall.styled(title),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun JpTranslatorTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    style: AppStyle = AppStyle.WAFU,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val spec = specOf(style)
    val palette = spec.palette(dark)
    CompositionLocalProvider(
        LocalStyle provides style,
        LocalDeco provides palette.deco,
        LocalStateColors provides palette.state,
        LocalDarkTheme provides dark,
    ) {
        MaterialTheme(
            colorScheme = palette.scheme,
            shapes = shapesFor(style),
            typography = spec.typography,
            content = content,
        )
    }
}

/** 語言的代表色：日文用醒目的那個顏色，中文用主色。 */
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
