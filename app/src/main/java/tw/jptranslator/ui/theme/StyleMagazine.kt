package tw.jptranslator.ui.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * 極簡雜誌：日本設計雜誌的版面。
 * - 白紙黑字，朱色只點一下（進行中的東西、日文、標籤）。
 * - 沒有色塊：每頁最上面、最下面和頁面同色，只用一條粗的墨線隔開。
 * - 卡片是直角，上緣一條墨線，其餘只有很淡的框。按鈕是墨色的實心方塊。
 * - 標題用明體，字距拉開。
 */

private val Sumi = Color(0xFF111111)
private val Paper = Color(0xFFFAF9F6)

internal val MagazineSpec = StyleSpec(
    light = Palette(
        scheme = lightColorScheme(
            primary = Sumi,
            onPrimary = Paper,
            primaryContainer = Color(0xFFE3E2DC),
            onPrimaryContainer = Sumi,
            secondary = Color(0xFF55534E),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFE8E7E1),
            onSecondaryContainer = Color(0xFF1C1B19),
            tertiary = Color(0xFFD4351C),
            onTertiary = Color.White,
            tertiaryContainer = Color(0xFFFBDCD4),
            onTertiaryContainer = Color(0xFF48100A),
            error = Color(0xFF9B1C31),
            onError = Color.White,
            errorContainer = Color(0xFFF4D6D9),
            onErrorContainer = Color(0xFF3D0A12),
            background = Paper,
            onBackground = Sumi,
            surface = Paper,
            onSurface = Sumi,
            surfaceVariant = Color(0xFFE8E7E1),
            onSurfaceVariant = Color(0xFF55534E),
            outline = Color(0xFF8A8780),
            outlineVariant = Color(0xFFD0CEC6),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFF5F4F0),
            surfaceContainer = Color(0xFFEFEEE9),
            surfaceContainerHigh = Color(0xFFE8E7E1),
            surfaceContainerHighest = Color(0xFFDFDED7),
            inverseSurface = Sumi,
            inverseOnSurface = Paper,
            inversePrimary = Color(0xFFEDEBE6),
            scrim = Color.Black,
        ),
        deco = DecoColors(
            band = Paper,
            onBand = Sumi,
            bandLine = Color.Transparent,
            action = Sumi,
            onAction = Paper,
            actionEdge = Color.Transparent,
            chip = Color.White,
            onChip = Sumi,
            chipEdge = Sumi,
            paperLine = Color.Transparent,
            seal = Color(0xFFD4351C),
            onSeal = Color.White,
            title = Color.Transparent,
            onTitle = Sumi,
            accent = Color(0xFFD4351C),
            ink = Sumi,
        ),
        state = StateColors(
            live = Color(0xFFD4351C),
            onLive = Color.White,
            liveContainer = Color(0xFFFBDCD4),
            onLiveContainer = Color(0xFF48100A),
            busy = Color(0xFF8A6200),
            busyContainer = Color(0xFFF4E0AE),
            onBusyContainer = Color(0xFF2E2000),
            ok = Color(0xFF2F6B45),
            okContainer = Color(0xFFCFE6CF),
            onOkContainer = Color(0xFF0A2613),
        ),
    ),
    dark = Palette(
        scheme = darkColorScheme(
            primary = Color(0xFFEDEBE6),
            onPrimary = Color(0xFF111110),
            primaryContainer = Color(0xFF3A3A37),
            onPrimaryContainer = Color(0xFFEDEBE6),
            secondary = Color(0xFFB5B2AA),
            onSecondary = Color(0xFF1C1B19),
            secondaryContainer = Color(0xFF2D2D2A),
            onSecondaryContainer = Color(0xFFE8E7E1),
            tertiary = Color(0xFFFF6B52),
            onTertiary = Color(0xFF3D0A02),
            tertiaryContainer = Color(0xFF6A2418),
            onTertiaryContainer = Color(0xFFFFD9D1),
            error = Color(0xFFF2A7AE),
            onError = Color(0xFF4F0F1A),
            errorContainer = Color(0xFF5A1F29),
            onErrorContainer = Color(0xFFFFD9DC),
            background = Color(0xFF111110),
            onBackground = Color(0xFFEDEBE6),
            surface = Color(0xFF111110),
            onSurface = Color(0xFFEDEBE6),
            surfaceVariant = Color(0xFF2D2D2A),
            onSurfaceVariant = Color(0xFFB5B2AA),
            outline = Color(0xFF7F7C75),
            outlineVariant = Color(0xFF383835),
            surfaceContainerLowest = Color(0xFF181817),
            surfaceContainerLow = Color(0xFF171716),
            surfaceContainer = Color(0xFF1C1C1A),
            surfaceContainerHigh = Color(0xFF242422),
            surfaceContainerHighest = Color(0xFF2D2D2A),
            inverseSurface = Color(0xFFEDEBE6),
            inverseOnSurface = Color(0xFF111110),
            inversePrimary = Sumi,
            scrim = Color.Black,
        ),
        deco = DecoColors(
            band = Color(0xFF111110),
            onBand = Color(0xFFEDEBE6),
            bandLine = Color.Transparent,
            action = Color(0xFFEDEBE6),
            onAction = Color(0xFF111110),
            actionEdge = Color.Transparent,
            chip = Color(0xFF1C1C1A),
            onChip = Color(0xFFEDEBE6),
            chipEdge = Color(0x99EDEBE6),
            paperLine = Color.Transparent,
            seal = Color(0xFFE8492F),
            onSeal = Color.White,
            title = Color.Transparent,
            onTitle = Color(0xFFEDEBE6),
            accent = Color(0xFFFF6B52),
            ink = Color(0xFFEDEBE6),
        ),
        state = StateColors(
            live = Color(0xFFE8492F),
            onLive = Color.White,
            liveContainer = Color(0xFF6A2418),
            onLiveContainer = Color(0xFFFFD9D1),
            busy = Color(0xFFF0BE5A),
            busyContainer = Color(0xFF5A4208),
            onBusyContainer = Color(0xFFFBE5B0),
            ok = Color(0xFF9BD3A0),
            okContainer = Color(0xFF1F4A2C),
            onOkContainer = Color(0xFFCFEBD0),
        ),
    ),
    typography = typographyOf(Mincho, FontWeight.Black, FontWeight.Bold, 1.sp),
)

// ── 零件 ──────────────────────────────────────────────────────────

/** 和頁面同色，只用一條粗的墨線和內容隔開。 */
@Composable
internal fun MagazineBand(modifier: Modifier, hem: Hem, content: @Composable BoxScope.() -> Unit) {
    val d = deco
    Box(
        modifier
            .background(d.band)
            .drawBehind {
                val t = 2.dp.toPx()
                when (hem) {
                    Hem.BOTTOM -> drawRect(d.ink, Offset(0f, size.height - t), Size(size.width, t))
                    Hem.TOP -> drawRect(d.ink, Offset.Zero, Size(size.width, t))
                    Hem.NONE -> {}
                }
            },
    ) {
        CompositionLocalProvider(LocalContentColor provides d.onBand) { content() }
    }
}

/** 頁名：直書的明體大字，左邊一條朱線。 */
@Composable
internal fun MagazineTitle(text: String, modifier: Modifier) {
    val d = deco
    Box(
        modifier
            .drawBehind { drawRect(d.seal, size = Size(3.dp.toPx(), size.height)) }
            .padding(start = 9.dp, end = 2.dp),
    ) {
        VerticalText(text, style = TextStyle(fontFamily = Mincho, fontWeight = FontWeight.Black, fontSize = 18.sp), color = d.onTitle)
    }
}

/** 標籤：[filled] 是朱色（或指定顏色）的小色塊；否則只有字，下面畫一條同色的線。 */
@Composable
internal fun MagazineSeal(text: String, modifier: Modifier, color: Color?, filled: Boolean, onColor: Color?, style: TextStyle) {
    val d = deco
    val ground = color ?: d.seal
    val label = style.copy(fontFamily = FontFamily.Default, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
    if (filled) {
        Box(modifier.background(ground).padding(horizontal = 8.dp, vertical = 3.dp), contentAlignment = Alignment.Center) {
            Text(text, style = label, color = onColor ?: (if (color == null) d.onSeal else Color.White), maxLines = 1)
        }
    } else {
        Box(
            modifier
                .drawBehind { drawRect(ground, Offset(0f, size.height - 1.5.dp.toPx()), Size(size.width, 1.5.dp.toPx())) }
                .padding(start = 1.dp, end = 1.dp, bottom = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, style = label, color = ground, maxLines = 1)
        }
    }
}

/** 分頁的記號：一個明體大字；選到的上面有一顆朱色的點。 */
@Composable
internal fun MagazineTabMark(char: String, selected: Boolean, size: Dp) {
    val d = deco
    val on by animateFloatAsState(if (selected) 1f else 0f, tween(180), label = "tab")
    Column(Modifier.height(size).width(size), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(5.dp).alpha(on).background(d.seal, CircleShape))
        Spacer(Modifier.height(2.dp))
        Text(
            char,
            Modifier.clearAndSetSemantics { },
            style = TextStyle(fontFamily = Mincho, fontWeight = FontWeight.Black, fontSize = (size.value * 0.6f).sp, lineHeight = (size.value * 0.75f).sp),
            color = d.onBand.copy(alpha = 0.42f + 0.58f * on),
        )
    }
}

/** 小節的標題：明體字，後面拉一條墨線到底。 */
@Composable
internal fun MagazineSectionTitle(text: String, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f).height(1.dp).background(deco.ink))
    }
}
