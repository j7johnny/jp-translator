package tw.jptranslator.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CutCornerShape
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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * 電競 HUD：配 ROG 手機的樣子。
 * - 純黑的底，上面很淡的格線；每頁最上面、最下面是黑色的面板，有掃描線。
 * - 紅色是「動作」（頁名牌、大按鈕、進行中），青色是「選取與資訊」（選中的項目、標籤、進度）。
 * - 面板、按鈕、標籤都是斜切的對角。面板左上角有一小段亮線。
 * - 淺色主題是白色機甲：冷灰的底、白色面板，橫條仍然是黑的。
 * - 出錯用橘色，和紅色的「進行中」分得開。
 */

internal val HudSpec = StyleSpec(
    light = Palette(
        scheme = lightColorScheme(
            primary = Color(0xFF006C7A),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFBDEFF7),
            onPrimaryContainer = Color(0xFF00252B),
            secondary = Color(0xFF3F4752),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFD5DAE2),
            onSecondaryContainer = Color(0xFF14171D),
            tertiary = Color(0xFFC8002A),
            onTertiary = Color.White,
            tertiaryContainer = Color(0xFFFFD9DE),
            onTertiaryContainer = Color(0xFF40000D),
            error = Color(0xFFA34100),
            onError = Color.White,
            errorContainer = Color(0xFFFFDBC8),
            onErrorContainer = Color(0xFF3A1400),
            background = Color(0xFFE9ECEF),
            onBackground = Color(0xFF0B0D10),
            surface = Color(0xFFE9ECEF),
            onSurface = Color(0xFF0B0D10),
            surfaceVariant = Color(0xFFD9DEE4),
            onSurfaceVariant = Color(0xFF434B57),
            outline = Color(0xFF6B7480),
            outlineVariant = Color(0xFFBCC3CC),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFF4F6F8),
            surfaceContainer = Color(0xFFE1E5E9),
            surfaceContainerHigh = Color(0xFFD8DDE2),
            surfaceContainerHighest = Color(0xFFCDD3DA),
            inverseSurface = Color(0xFF0B0D10),
            inverseOnSurface = Color(0xFFE9ECEF),
            inversePrimary = Color(0xFF00E5FF),
            scrim = Color.Black,
        ),
        deco = DecoColors(
            band = Color(0xFF0B0D10),
            onBand = Color(0xFFF2F4F6),
            bandLine = Color(0x12FFFFFF),
            action = Color(0xFFD5002F),
            onAction = Color.White,
            actionEdge = Color.Transparent,
            chip = Color(0xFFF2F4F6),
            onChip = Color(0xFF0B0D10),
            chipEdge = Color.Transparent,
            paperLine = Color(0x0D0B0D10),
            seal = Color(0xFF006C7A),
            onSeal = Color.White,
            title = Color(0xFFD5002F),
            onTitle = Color.White,
            accent = Color(0xFF006C7A),
            ink = Color(0xFF0B0D10),
        ),
        state = StateColors(
            live = Color(0xFFD5002F),
            onLive = Color.White,
            liveContainer = Color(0xFFFFD9DE),
            onLiveContainer = Color(0xFF40000D),
            busy = Color(0xFF8A6100),
            busyContainer = Color(0xFFFFE7A8),
            onBusyContainer = Color(0xFF2B1D00),
            ok = Color(0xFF00704A),
            okContainer = Color(0xFFBFF0DA),
            onOkContainer = Color(0xFF002115),
        ),
    ),
    dark = Palette(
        scheme = darkColorScheme(
            primary = Color(0xFF00E5FF),
            onPrimary = Color(0xFF001F26),
            primaryContainer = Color(0xFF00363F),
            onPrimaryContainer = Color(0xFFA6F4FF),
            secondary = Color(0xFF9BA3AF),
            onSecondary = Color(0xFF14171D),
            secondaryContainer = Color(0xFF1F242D),
            onSecondaryContainer = Color(0xFFD5DAE2),
            tertiary = Color(0xFFFF4D6A),
            onTertiary = Color(0xFF3A0010),
            tertiaryContainer = Color(0xFF5A0A1E),
            onTertiaryContainer = Color(0xFFFFD9DE),
            error = Color(0xFFFF9A5C),
            onError = Color(0xFF3A1400),
            errorContainer = Color(0xFF5A2600),
            onErrorContainer = Color(0xFFFFDCC7),
            background = Color(0xFF050608),
            onBackground = Color(0xFFE8EAED),
            surface = Color(0xFF050608),
            onSurface = Color(0xFFE8EAED),
            surfaceVariant = Color(0xFF1C2028),
            onSurfaceVariant = Color(0xFF9BA3AF),
            outline = Color(0xFF5A6270),
            outlineVariant = Color(0xFF262B34),
            surfaceContainerLowest = Color(0xFF0B0D11),
            surfaceContainerLow = Color(0xFF0F1216),
            surfaceContainer = Color(0xFF14171D),
            surfaceContainerHigh = Color(0xFF1A1E26),
            surfaceContainerHighest = Color(0xFF222731),
            inverseSurface = Color(0xFFE8EAED),
            inverseOnSurface = Color(0xFF101318),
            inversePrimary = Color(0xFF006876),
            scrim = Color.Black,
        ),
        deco = DecoColors(
            band = Color.Black,
            onBand = Color(0xFFE8EAED),
            bandLine = Color(0x0FFFFFFF),
            action = Color(0xFFE0002D),
            onAction = Color.White,
            actionEdge = Color(0x80FF6B85),
            chip = Color(0xFF14171D),
            onChip = Color(0xFFE8EAED),
            chipEdge = Color(0x5900E5FF),
            paperLine = Color(0x0B00E5FF),
            seal = Color(0xFF00E5FF),
            onSeal = Color(0xFF001F26),
            title = Color(0xFFE0002D),
            onTitle = Color.White,
            accent = Color(0xFF00E5FF),
            ink = Color(0xFF6B7480),
        ),
        state = StateColors(
            live = Color(0xFFE0002D),
            onLive = Color.White,
            liveContainer = Color(0xFF4A0012),
            onLiveContainer = Color(0xFFFFD9DE),
            busy = Color(0xFFFFD23F),
            busyContainer = Color(0xFF4A3A00),
            onBusyContainer = Color(0xFFFFEFB0),
            ok = Color(0xFF22E39A),
            okContainer = Color(0xFF003D27),
            onOkContainer = Color(0xFFB5F5DC),
        ),
    ),
    typography = typographyOf(FontFamily.Default, FontWeight.Bold, FontWeight.Bold, 1.2.sp),
)

// ── 紋樣 ──────────────────────────────────────────────────────────

/** 掃描線：一條一條很淡的橫線。 */
internal fun Modifier.scanlines(line: Color, gap: Dp = 3.dp): Modifier = drawBehind {
    val step = gap.toPx()
    val h = 1.dp.toPx() * 0.6f
    var y = 0f
    while (y < size.height) {
        drawRect(line, Offset(0f, y), Size(size.width, h))
        y += step
    }
}

/** 格線：很淡的方格，鋪在頁面的底上。 */
internal fun Modifier.hudGrid(line: Color, cell: Dp = 32.dp): Modifier = drawBehind {
    val step = cell.toPx()
    val t = 1.dp.toPx()
    var x = step
    while (x < size.width) {
        drawRect(line, Offset(x, 0f), Size(t, size.height))
        x += step
    }
    var y = step
    while (y < size.height) {
        drawRect(line, Offset(0f, y), Size(size.width, t))
        y += step
    }
}

/** 斜的條紋（警示帶的樣子），畫在大按鈕上。 */
internal fun Modifier.hazard(line: Color, gap: Dp = 14.dp): Modifier = drawBehind {
    val step = gap.toPx()
    val stroke = step * 0.42f
    clipRect {
        var x = -size.height
        while (x < size.width) {
            drawLine(line, Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = stroke)
            x += step
        }
    }
}

// ── 零件 ──────────────────────────────────────────────────────────

/** 黑色的面板，有掃描線；邊緣一條紅線，開頭一小段是亮的青色。 */
@Composable
internal fun HudBand(modifier: Modifier, hem: Hem, content: @Composable BoxScope.() -> Unit) {
    val d = deco
    Box(
        modifier
            .background(d.band)
            .scanlines(d.bandLine)
            .drawBehind {
                if (hem == Hem.NONE) return@drawBehind
                val t = 2.dp.toPx()
                val y = if (hem == Hem.BOTTOM) size.height - t else 0f
                drawRect(d.title, Offset(0f, y), Size(size.width, t))
                drawRect(d.accent, Offset(0f, y), Size(56.dp.toPx(), t))
            },
    ) {
        CompositionLocalProvider(LocalContentColor provides d.onBand) { content() }
    }
}

/** 頁名牌：紅色的斜切角牌子，直書白字。 */
@Composable
internal fun HudTitle(text: String, modifier: Modifier) {
    val d = deco
    Box(
        modifier
            .clip(CutCornerShape(topStart = 7.dp, bottomEnd = 7.dp))
            .background(d.title)
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) {
        VerticalText(text, style = TextStyle(fontWeight = FontWeight.Black, fontSize = 15.sp), color = d.onTitle)
    }
}

/** 標籤：斜切角。沒指定顏色時是青色；[filled] 是整塊填滿，否則只有框和字。 */
@Composable
internal fun HudSeal(text: String, modifier: Modifier, color: Color?, filled: Boolean, onColor: Color?, style: TextStyle) {
    val d = deco
    val shape = CutCornerShape(topStart = 5.dp, bottomEnd = 5.dp)
    val ground = color ?: d.seal
    Box(
        modifier
            .then(if (filled) Modifier.background(ground, shape) else Modifier.border(1.dp, ground, shape))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = style.copy(fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp),
            color = if (filled) onColor ?: (if (color == null) d.onSeal else Color.White) else ground,
            maxLines = 1,
        )
    }
}

/** 分頁的記號：八角形的框裡一個圖示；選到的整塊紅色，下面一條青色的亮線。 */
@Composable
internal fun HudTabMark(icon: ImageVector, selected: Boolean, size: Dp) {
    val d = deco
    val shape = CutCornerShape(9.dp)
    val fill by animateColorAsState(if (selected) d.title else Color.Transparent, tween(160), label = "fill")
    Box(
        Modifier
            .size(size)
            .drawBehind {
                if (selected) drawRect(d.accent, Offset(size.toPx() * 0.25f, this.size.height - 1.5.dp.toPx()), Size(size.toPx() * 0.5f, 1.5.dp.toPx()))
            }
            .padding(bottom = 3.dp)
            .clip(shape)
            .background(fill)
            .border(1.dp, if (selected) Color.Transparent else d.onBand.copy(alpha = 0.32f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(size * 0.5f), tint = if (selected) d.onTitle else d.onBand.copy(alpha = 0.75f))
    }
}

/** 分隔線：細線，開頭一小段是亮的。 */
@Composable
internal fun HudRule(modifier: Modifier, color: Color) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(28.dp).height(2.dp).background(deco.accent))
        Box(Modifier.weight(1f).height(1.dp).background(color))
    }
}

/** 小節的標題：青色的「//」＋寬字距的粗體字，後面拉一條細線。 */
@Composable
internal fun HudSectionTitle(text: String, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            "//",
            style = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp),
            color = deco.accent,
        )
        Spacer(Modifier.width(7.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
    }
}
