package tw.jptranslator.ui.theme

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/*
 * 和風・藍染：藍染的布、生成色的和紙、浮世繪的朱色題箋。
 * - 底是生成色的和紙（深色是藍染的夜色，不是純黑），帶一點纖維。
 * - 每一頁最上面、最下面各有一條藍染的布，上面是青海波的紋樣，用金線收邊。
 * - 朱色只留給「正在進行」的東西和日文，像蓋上去的朱印一樣醒目；出錯用臙脂色。
 * - 標題用明體。形狀方正：紙片、木牌、印章，圓角只留一點點。
 * 全部用程式畫，不帶圖檔。
 */

internal val WafuSpec = StyleSpec(
    light = Palette(
        scheme = lightColorScheme(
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
        ),
        deco = DecoColors(
            band = Color(0xFF1B3358),
            onBand = Color(0xFFF4EDDD),
            bandLine = Color(0x24F4EDDD),
            action = Color(0xFF1B3358),
            onAction = Color(0xFFF4EDDD),
            actionEdge = Color(0x8CB8860B),
            chip = Color(0xFFFCF8EE),
            onChip = Color(0xFF1E1A16),
            chipEdge = Color.Transparent,
            paperLine = Color(0x121B3358),
            seal = Color(0xFFC23B22),
            onSeal = Color(0xFFFFF8EE),
            title = Color(0xFFC23B22),
            onTitle = Color(0xFFFFF8EE),
            accent = Color(0xFFB8860B),
            ink = Color(0xFF3A332A),
        ),
        state = StateColors(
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
        ),
    ),
    dark = Palette(
        scheme = darkColorScheme(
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
        ),
        deco = DecoColors(
            band = Color(0xFF16233D),
            onBand = Color(0xFFEDE4D0),
            bandLine = Color(0x1FA9C3E6),
            // 深色時布條和底色很接近，按鈕要亮一階才看得出來
            action = Color(0xFF2C4C80),
            onAction = Color(0xFFEDE4D0),
            actionEdge = Color(0x8CE9B85B),
            chip = Color(0xFF273654),
            onChip = Color(0xFFEDE4D0),
            chipEdge = Color.Transparent,
            paperLine = Color(0x14A9C3E6),
            seal = Color(0xFFE0553B),
            onSeal = Color(0xFFFFF8EE),
            title = Color(0xFFE0553B),
            onTitle = Color(0xFFFFF8EE),
            accent = Color(0xFFE9B85B),
            ink = Color(0xFF8E9AB2),
        ),
        state = StateColors(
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
        ),
    ),
    typography = typographyOf(Mincho, FontWeight.Black, FontWeight.Bold, 0.5.sp),
)

// ── 紋樣 ──────────────────────────────────────────────────────────

/**
 * 青海波：一排一排交疊的同心圓弧，像海浪。畫在藍染的布條上。
 * [ground] 是布的顏色（每一片浪要用它蓋住上一排的下半部），[line] 是線的顏色。
 */
internal fun Modifier.seigaiha(line: Color, ground: Color, radius: Dp = 15.dp, rings: Int = 3): Modifier = drawWithCache {
    val r = radius.toPx()
    val stroke = Stroke(width = 1.dp.toPx())
    onDrawBehind {
        drawRect(ground)
        clipRect {
            var row = 0
            var cy = 0f
            while (cy - r < size.height) {
                var cx = if (row % 2 == 0) 0f else r
                while (cx - r < size.width) {
                    val center = Offset(cx, cy)
                    drawCircle(ground, r, center)
                    for (k in 0 until rings) {
                        drawCircle(line, r * (rings - k) / rings - stroke.width / 2, center, style = stroke)
                    }
                    cx += 2 * r
                }
                cy += r / 2
                row++
            }
        }
    }
}

/**
 * 麻葉：正三角形的格子，每個三角形再從中心連到三個角。很淡地畫在和紙上。
 */
internal fun Modifier.asanoha(line: Color, side: Dp = 40.dp): Modifier = drawWithCache {
    val s = side.toPx()
    val h = s * 0.8660254f
    val path = Path()
    fun triangle(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float) {
        val mx = (ax + bx + cx) / 3
        val my = (ay + by + cy) / 3
        path.moveTo(ax, ay); path.lineTo(bx, by); path.lineTo(cx, cy); path.close()
        path.moveTo(mx, my); path.lineTo(ax, ay)
        path.moveTo(mx, my); path.lineTo(bx, by)
        path.moveTo(mx, my); path.lineTo(cx, cy)
    }
    val rows = ceil(size.height / h).toInt() + 1
    val cols = ceil(size.width / s).toInt() + 1
    for (j in 0..rows) {
        val y = j * h
        val shift = if (j % 2 == 1) s / 2 else 0f
        for (i in -1..cols) {
            val x = i * s + shift
            triangle(x, y, x + s, y, x + s / 2, y + h)
            triangle(x, y, x + s, y, x + s / 2, y - h)
        }
    }
    val stroke = Stroke(width = 1.dp.toPx())
    onDrawBehind { clipRect { drawPath(path, line, style = stroke) } }
}

private const val WASHI_TILE = 192

/** 和紙的纖維：一小塊可以無縫拼接的圖，[dark] 時纖維是亮的。 */
private fun washiTile(dark: Boolean): ImageBitmap {
    val bitmap = ImageBitmap(WASHI_TILE, WASHI_TILE)
    val canvas = Canvas(bitmap)
    val random = java.util.Random(7)
    val base = if (dark) Color(0xFFBFD0EA) else Color(0xFF5A4A2A)
    val paint = Paint().apply { isAntiAlias = true }
    val shifts = floatArrayOf(-WASHI_TILE.toFloat(), 0f, WASHI_TILE.toFloat())
    repeat(70) {
        val x = random.nextFloat() * WASHI_TILE
        val y = random.nextFloat() * WASHI_TILE
        val length = 5f + random.nextFloat() * 20f
        val angle = random.nextFloat() * PI.toFloat()
        val dx = cos(angle) * length
        val dy = sin(angle) * length
        paint.style = PaintingStyle.Stroke
        paint.strokeWidth = 0.6f + random.nextFloat() * 0.7f
        paint.color = base.copy(alpha = 0.03f + random.nextFloat() * 0.05f)
        // 超出邊界的部分在另一側補畫，拼起來才沒有接縫
        for (sx in shifts) for (sy in shifts) {
            canvas.drawLine(Offset(x + sx, y + sy), Offset(x + dx + sx, y + dy + sy), paint)
        }
    }
    repeat(110) {
        paint.style = PaintingStyle.Fill
        paint.color = base.copy(alpha = 0.03f + random.nextFloat() * 0.05f)
        canvas.drawCircle(
            Offset(random.nextFloat() * WASHI_TILE, random.nextFloat() * WASHI_TILE),
            0.5f + random.nextFloat() * 0.8f,
            paint,
        )
    }
    return bitmap
}

private val washiLight by lazy { ShaderBrush(ImageShader(washiTile(false), TileMode.Repeated, TileMode.Repeated)) }
private val washiDark by lazy { ShaderBrush(ImageShader(washiTile(true), TileMode.Repeated, TileMode.Repeated)) }

/** 在底色上面加一層和紙的纖維（很淡）。要放在 background 之後。 */
internal fun Modifier.washi(dark: Boolean): Modifier {
    val brush = if (dark) washiDark else washiLight
    return drawBehind { drawRect(brush) }
}

// ── 零件 ──────────────────────────────────────────────────────────

/** 藍染的布條（青海波紋樣），用金線收邊。 */
@Composable
internal fun WafuBand(modifier: Modifier, hem: Hem, content: @Composable BoxScope.() -> Unit) {
    val d = deco
    Box(
        modifier
            .seigaiha(line = d.bandLine, ground = d.band)
            .drawBehind {
                val t = 1.5.dp.toPx()
                when (hem) {
                    Hem.BOTTOM -> drawRect(d.accent.copy(alpha = 0.75f), Offset(0f, size.height - t), Size(size.width, t))
                    Hem.TOP -> drawRect(d.accent.copy(alpha = 0.75f), Offset.Zero, Size(size.width, t))
                    Hem.NONE -> {}
                }
            },
    ) {
        CompositionLocalProvider(LocalContentColor provides d.onBand) { content() }
    }
}

/** 題箋：浮世繪角落那塊朱色的直書標題。 */
@Composable
internal fun WafuTitle(text: String, modifier: Modifier) {
    val d = deco
    Box(
        modifier
            .clip(RoundedCornerShape(2.dp))
            .background(d.title)
            .padding(2.dp)
            .border(0.75.dp, d.onTitle.copy(alpha = 0.55f), RoundedCornerShape(1.dp))
            .padding(horizontal = 4.dp, vertical = 3.dp),
    ) {
        VerticalText(
            text,
            style = TextStyle(fontFamily = Mincho, fontWeight = FontWeight.Black, fontSize = 16.sp),
            color = d.onTitle,
        )
    }
}

/** 朱印：方方的印章。[filled] 是整塊蓋滿，否則只有框和字，像蓋在紙上的印；可以歪一點。 */
@Composable
internal fun WafuSeal(text: String, modifier: Modifier, color: Color, filled: Boolean, onColor: Color, tilt: Float, style: TextStyle) {
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier
            .rotate(tilt)
            .then(if (filled) Modifier.background(color, shape) else Modifier.border(1.5.dp, color, shape))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = style.copy(fontFamily = Mincho, fontWeight = FontWeight.Black, letterSpacing = 1.sp),
            color = if (filled) onColor else color,
            maxLines = 1,
        )
    }
}

/** 家紋：圓圈裡一個字，當作分頁的記號。畫在藍染的布條上。 */
@Composable
internal fun Kamon(char: String, selected: Boolean, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val d = deco
    val fill by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "kamon")
    Box(
        modifier
            .size(size)
            .drawBehind {
                val r = this.size.minDimension / 2
                // 外圈細線；選到時裡面填滿紙色
                drawCircle(d.onBand.copy(alpha = 0.35f + 0.65f * fill), r - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                if (fill > 0f) drawCircle(d.onBand.copy(alpha = fill), (r - 3.5.dp.toPx()) * (0.6f + 0.4f * fill))
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            char,
            Modifier.clearAndSetSemantics { },
            style = TextStyle(fontFamily = Mincho, fontWeight = FontWeight.Black, fontSize = (size.value * 0.46f).sp),
            color = if (selected) d.band else d.onBand.copy(alpha = 0.82f),
        )
    }
}

/** 分隔線：細線中間一顆小菱形。 */
@Composable
internal fun WafuRule(modifier: Modifier, color: Color) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).height(1.dp).background(color))
        Box(Modifier.size(5.dp).rotate(45f).background(deco.accent.copy(alpha = 0.8f)))
        Box(Modifier.weight(1f).height(1.dp).background(color))
    }
}

/** 小節的標題：朱色小菱形＋明體字，後面拉一條細線。 */
@Composable
internal fun WafuSectionTitle(text: String, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).rotate(45f).background(deco.seal))
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
    }
}
