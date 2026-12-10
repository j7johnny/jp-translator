package tw.jptranslator.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/*
 * 和風的小零件：紋樣（青海波、麻葉）、和紙的纖維、朱印、直書的題箋、家紋。
 * 全部用程式畫，不帶圖檔。
 */

// ── 紋樣 ──────────────────────────────────────────────────────────

/**
 * 青海波：一排一排交疊的同心圓弧，像海浪。畫在藍染的布條上。
 * [ground] 是布的顏色（每一片浪要用它蓋住上一排的下半部），[line] 是線的顏色。
 */
fun Modifier.seigaiha(line: Color, ground: Color, radius: Dp = 15.dp, rings: Int = 3): Modifier = drawWithCache {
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
fun Modifier.asanoha(line: Color, side: Dp = 40.dp): Modifier = drawWithCache {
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
@Composable
fun Modifier.washi(): Modifier {
    val brush = if (isAppDark) washiDark else washiLight
    return drawBehind { drawRect(brush) }
}

/** 紙卡片：比底色亮一點的紙，細細的框線。 */
@Composable
fun Modifier.paper(
    color: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    border: Color = MaterialTheme.colorScheme.outlineVariant,
    corner: Dp = 6.dp,
): Modifier {
    val shape = RoundedCornerShape(corner)
    return clip(shape).background(color).border(1.dp, border, shape)
}

// ── 藍染的布條 ────────────────────────────────────────────────────

/** 藍染的布條（青海波紋樣），裡面的文字、圖示預設用布上的顏色。[hem]：在哪一邊畫一條金線收邊。 */
@Composable
fun Band(
    modifier: Modifier = Modifier,
    hem: Hem = Hem.BOTTOM,
    content: @Composable BoxScope.() -> Unit,
) {
    val w = wafu
    Box(
        modifier
            .seigaiha(line = w.bandLine, ground = w.band)
            .drawBehind {
                val t = 1.5.dp.toPx()
                when (hem) {
                    Hem.BOTTOM -> drawRect(w.gold.copy(alpha = 0.75f), Offset(0f, size.height - t), Size(size.width, t))
                    Hem.TOP -> drawRect(w.gold.copy(alpha = 0.75f), Offset.Zero, Size(size.width, t))
                    Hem.NONE -> {}
                }
            },
    ) {
        CompositionLocalProvider(LocalContentColor provides w.onBand) { content() }
    }
}

enum class Hem { TOP, BOTTOM, NONE }

// ── 文字的零件 ────────────────────────────────────────────────────

/** 直書：一個字一行往下排。 */
@Composable
fun VerticalText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val tight = style.copy(
        lineHeight = style.fontSize * 1.12f,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
    Column(
        modifier.semantics(mergeDescendants = true) { contentDescription = text },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (ch in text) {
            Text(ch.toString(), Modifier.clearAndSetSemantics { }, style = tight, color = color)
        }
    }
}

/** 題箋：浮世繪角落那塊朱色的直書標題。 */
@Composable
fun TitlePlate(text: String, modifier: Modifier = Modifier) {
    val w = wafu
    Box(
        modifier
            .clip(RoundedCornerShape(2.dp))
            .background(w.seal)
            .padding(2.dp)
            .border(0.75.dp, w.onSeal.copy(alpha = 0.55f), RoundedCornerShape(1.dp))
            .padding(horizontal = 4.dp, vertical = 3.dp),
    ) {
        VerticalText(
            text,
            style = TextStyle(fontFamily = Mincho, fontWeight = FontWeight.Black, fontSize = 16.sp),
            color = w.onSeal,
        )
    }
}

/**
 * 朱印：方方的印章。[filled] 是整塊蓋滿（白字），否則只有框和字，像蓋在紙上的印。
 */
@Composable
fun Seal(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = wafu.seal,
    filled: Boolean = false,
    onColor: Color = wafu.onSeal,
    tilt: Float = 0f,
    style: TextStyle = MaterialTheme.typography.labelLarge,
) {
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
fun Kamon(char: String, selected: Boolean, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val w = wafu
    val fill by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "kamon")
    Box(
        modifier
            .size(size)
            .drawBehind {
                val r = this.size.minDimension / 2
                // 外圈細線；選到時裡面填滿紙色
                drawCircle(w.onBand.copy(alpha = 0.35f + 0.65f * fill), r - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                if (fill > 0f) drawCircle(w.onBand.copy(alpha = fill), (r - 3.5.dp.toPx()) * (0.6f + 0.4f * fill))
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            char,
            Modifier.clearAndSetSemantics { },
            style = TextStyle(fontFamily = Mincho, fontWeight = FontWeight.Black, fontSize = (size.value * 0.46f).sp),
            color = if (selected) w.band else w.onBand.copy(alpha = 0.82f),
        )
    }
}

/** 分隔線：細線中間一顆小菱形。 */
@Composable
fun InkRule(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.outlineVariant) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).height(1.dp).background(color))
        Box(Modifier.size(5.dp).rotate(45f).background(wafu.gold.copy(alpha = 0.8f)))
        Box(Modifier.weight(1f).height(1.dp).background(color))
    }
}

/** 小節的標題：朱色小方塊＋明體字，後面拉一條細線。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).rotate(45f).background(wafu.seal))
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
    }
}

// ── 動態 ──────────────────────────────────────────────────────────

/** 蓋印章的動作：從大一點的地方「啪」地落下來。[key] 變了就再蓋一次。 */
@Composable
fun Modifier.stampIn(key: Any? = Unit): Modifier {
    val scale = remember(key) { Animatable(1.45f) }
    val alpha = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        launch { alpha.animateTo(1f, tween(110)) }
        scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium))
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        this.alpha = alpha.value
    }
}

/** 按下去時微微縮小，放開彈回來。 */
@Composable
fun Modifier.pressScale(source: InteractionSource, pressed: Float = 0.96f): Modifier {
    val isPressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
        label = "press",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** 一閃一閃的圓點旁邊常用的圓形底。 */
internal val Dot = CircleShape
