package tw.jptranslator.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * 車站看板：日本車站的案內看板。
 * - 每頁最上面、最下面是深色的看板，白色粗黑體字。
 * - 每個分頁是一條「路線」，有自己的路線色：看板下緣的色帶、站號牌的框、分頁記號的圓環。
 * - 頁名是站號牌（白底、路線色粗框，上面是兩個英文字母的代號）。
 * - 標籤是黃色的出口牌（黃底黑字）。大按鈕是綠色（出發），執行中變紅色（停止）。
 * - 底是水泥灰，卡片是白色的大圓角看板。標題用粗黑體。
 */

/** 五個分頁的路線色：相機（橘）、螢幕（黃綠）、字幕（天藍）、對話（桃紅）、設定（紫）。 */
internal val StationLines = listOf(
    Color(0xFFF15A22),
    Color(0xFF80C241),
    Color(0xFF00A7DB),
    Color(0xFFE85298),
    Color(0xFF8F76D6),
)

/** 站號牌上的英文代號。 */
private val StationCodes = listOf("CA", "SC", "SB", "TK", "ST")

internal fun stationLine(index: Int): Color = StationLines[index.coerceIn(0, StationLines.lastIndex)]

private val SignInk = Color(0xFF14181D)

internal val StationSpec = StyleSpec(
    light = Palette(
        scheme = lightColorScheme(
            primary = Color(0xFF1B2B3C),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFD5DEE8),
            onPrimaryContainer = Color(0xFF0F1B28),
            secondary = Color(0xFF48586A),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFDDE3EA),
            onSecondaryContainer = Color(0xFF1A2633),
            tertiary = Color(0xFFD9480F),
            onTertiary = Color.White,
            tertiaryContainer = Color(0xFFFFDCCB),
            onTertiaryContainer = Color(0xFF4A1500),
            error = Color(0xFFC4001A),
            onError = Color.White,
            errorContainer = Color(0xFFFFDAD6),
            onErrorContainer = Color(0xFF410008),
            background = Color(0xFFECEEF0),
            onBackground = SignInk,
            surface = Color(0xFFECEEF0),
            onSurface = SignInk,
            surfaceVariant = Color(0xFFDDE1E6),
            onSurfaceVariant = Color(0xFF4A535E),
            outline = Color(0xFF7A8490),
            outlineVariant = Color(0xFFC9CFD6),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFF7F8F9),
            surfaceContainer = Color(0xFFE6E9EC),
            surfaceContainerHigh = Color(0xFFDFE3E7),
            surfaceContainerHighest = Color(0xFFD5DAE0),
            inverseSurface = Color(0xFF1B2B3C),
            inverseOnSurface = Color(0xFFF2F4F6),
            inversePrimary = Color(0xFFA9C4E0),
            scrim = Color.Black,
        ),
        deco = DecoColors(
            band = Color(0xFF1B2430),
            onBand = Color.White,
            bandLine = Color(0x24FFFFFF),
            action = Color(0xFF00843D),
            onAction = Color.White,
            actionEdge = Color.Transparent,
            chip = Color.White,
            onChip = SignInk,
            chipEdge = Color.Transparent,
            paperLine = Color.Transparent,
            seal = Color(0xFFFFD400),
            onSeal = SignInk,
            title = Color.White,
            onTitle = SignInk,
            accent = Color(0xFF00843D),
            ink = Color(0xFF1B2430),
        ),
        state = StateColors(
            live = Color(0xFFD7000F),
            onLive = Color.White,
            liveContainer = Color(0xFFFFDAD6),
            onLiveContainer = Color(0xFF410002),
            busy = Color(0xFF9A5B00),
            busyContainer = Color(0xFFFFE2B0),
            onBusyContainer = Color(0xFF2E1B00),
            ok = Color(0xFF00703C),
            okContainer = Color(0xFFC9EBD4),
            onOkContainer = Color(0xFF00210F),
        ),
    ),
    dark = Palette(
        scheme = darkColorScheme(
            primary = Color(0xFF9CC8F0),
            onPrimary = Color(0xFF06243D),
            primaryContainer = Color(0xFF22415E),
            onPrimaryContainer = Color(0xFFD3E6F8),
            secondary = Color(0xFFB7C4D2),
            onSecondary = Color(0xFF22303E),
            secondaryContainer = Color(0xFF34465A),
            onSecondaryContainer = Color(0xFFD6E1EC),
            tertiary = Color(0xFFFF9E6B),
            onTertiary = Color(0xFF4A1500),
            tertiaryContainer = Color(0xFF6E2B0C),
            onTertiaryContainer = Color(0xFFFFDCCB),
            error = Color(0xFFFFB3B0),
            onError = Color(0xFF5C0010),
            errorContainer = Color(0xFF7A1320),
            onErrorContainer = Color(0xFFFFDAD6),
            background = Color(0xFF0D1218),
            onBackground = Color(0xFFE6EAEE),
            surface = Color(0xFF0D1218),
            onSurface = Color(0xFFE6EAEE),
            surfaceVariant = Color(0xFF2A333D),
            onSurfaceVariant = Color(0xFFB3BCC6),
            outline = Color(0xFF7C8794),
            outlineVariant = Color(0xFF323C47),
            surfaceContainerLowest = Color(0xFF161D26),
            surfaceContainerLow = Color(0xFF131A22),
            surfaceContainer = Color(0xFF18212B),
            surfaceContainerHigh = Color(0xFF1F2A36),
            surfaceContainerHighest = Color(0xFF283543),
            inverseSurface = Color(0xFFE6EAEE),
            inverseOnSurface = Color(0xFF1B2B3C),
            inversePrimary = Color(0xFF1B2B3C),
            scrim = Color.Black,
        ),
        deco = DecoColors(
            band = Color(0xFF05080B),
            onBand = Color.White,
            bandLine = Color(0x24FFFFFF),
            action = Color(0xFF00994A),
            onAction = Color.White,
            actionEdge = Color.Transparent,
            chip = Color(0xFF1F2A36),
            onChip = Color(0xFFE6EAEE),
            chipEdge = Color.Transparent,
            paperLine = Color.Transparent,
            seal = Color(0xFFFFD400),
            onSeal = SignInk,
            title = Color.White,
            onTitle = SignInk,
            accent = Color(0xFF4CC27A),
            ink = Color(0xFF8E9AA8),
        ),
        state = StateColors(
            live = Color(0xFFD7000F),
            onLive = Color.White,
            liveContainer = Color(0xFF5C0A10),
            onLiveContainer = Color(0xFFFFDAD6),
            busy = Color(0xFFFFC04D),
            busyContainer = Color(0xFF5A3E00),
            onBusyContainer = Color(0xFFFFE2B0),
            ok = Color(0xFF5DD68A),
            okContainer = Color(0xFF0F4A28),
            onOkContainer = Color(0xFFC9EBD4),
        ),
    ),
    typography = typographyOf(FontFamily.Default, FontWeight.Black, FontWeight.Bold, 0.3.sp),
)

// ── 零件 ──────────────────────────────────────────────────────────

/** 深色的看板。頁面頂端的那一條，下緣有這一頁的路線色帶；分頁列只有一條細線。 */
@Composable
internal fun StationBand(modifier: Modifier, hem: Hem, content: @Composable BoxScope.() -> Unit) {
    val d = deco
    val line = stationLine(LocalPageIndex.current)
    Box(
        modifier
            .background(d.band)
            .drawBehind {
                when (hem) {
                    Hem.BOTTOM -> {
                        val t = 5.dp.toPx()
                        drawRect(line, Offset(0f, size.height - t), Size(size.width, t))
                    }
                    Hem.TOP -> drawRect(d.bandLine, Offset.Zero, Size(size.width, 1.dp.toPx()))
                    Hem.NONE -> {}
                }
            },
    ) {
        CompositionLocalProvider(LocalContentColor provides d.onBand) { content() }
    }
}

/** 站號牌：白底、路線色的粗框，上面是英文代號，下面是頁名。 */
@Composable
internal fun StationTitle(text: String, modifier: Modifier) {
    val d = deco
    val index = LocalPageIndex.current
    val shape = RoundedCornerShape(7.dp)
    Column(
        modifier
            .semantics(mergeDescendants = true) { contentDescription = text }
            .clip(shape)
            .background(d.title)
            .border(2.5.dp, stationLine(index), shape)
            .padding(start = 5.dp, end = 5.dp, top = 4.dp, bottom = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            StationCodes[index.coerceIn(0, StationCodes.lastIndex)],
            Modifier.clearAndSetSemantics { },
            style = TextStyle(fontWeight = FontWeight.Black, fontSize = 10.sp, lineHeight = 11.sp, letterSpacing = 1.sp),
            color = d.onTitle.copy(alpha = 0.75f),
        )
        Text(
            text,
            Modifier.clearAndSetSemantics { },
            style = TextStyle(fontWeight = FontWeight.Black, fontSize = 13.sp, lineHeight = 15.sp),
            color = d.onTitle,
            maxLines = 1,
        )
    }
}

/**
 * 標籤。沒有指定顏色的是黃色出口牌（黃底黑字）；指定了顏色的（完成、失敗…）是那個顏色的牌子或框。
 */
@Composable
internal fun StationSeal(text: String, modifier: Modifier, color: Color?, filled: Boolean, onColor: Color?, style: TextStyle) {
    val d = deco
    val shape = RoundedCornerShape(4.dp)
    val plate = color == null || filled
    val ground = color ?: d.seal
    val ink = when {
        color == null -> d.onSeal
        filled -> onColor ?: Color.White
        else -> color
    }
    Box(
        modifier
            .then(if (plate) Modifier.background(ground, shape) else Modifier.border(2.dp, ground, shape))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = style.copy(fontFamily = FontFamily.Default, fontWeight = FontWeight.Black, letterSpacing = 0.5.sp), color = ink, maxLines = 1)
    }
}

/** 分頁的記號：路線色的圓環裡一個圖示（選到的是白底粗環）。 */
@Composable
internal fun StationTabMark(icon: ImageVector, index: Int, selected: Boolean, size: Dp) {
    val d = deco
    val line = stationLine(index)
    val ring by animateDpAsState(if (selected) 4.dp else 2.dp, tween(180), label = "ring")
    val fill by animateColorAsState(if (selected) Color.White else Color.Transparent, tween(180), label = "fill")
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .border(ring, if (selected) line else line.copy(alpha = 0.8f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(size * 0.5f), tint = if (selected) SignInk else d.onBand.copy(alpha = 0.85f))
    }
}

/** 小節的標題：路線色的直條＋粗黑體字。 */
@Composable
internal fun StationSectionTitle(text: String, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(5.dp).height(17.dp).clip(RoundedCornerShape(2.dp)).background(stationLine(LocalPageIndex.current)))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    }
}
