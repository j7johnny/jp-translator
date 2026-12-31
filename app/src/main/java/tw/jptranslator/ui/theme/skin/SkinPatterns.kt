package tw.jptranslator.ui.theme.skin

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/*
 * 四種包裝用的花紋和筆觸，全部用程式畫（沒有圖檔）。
 * 座標一律用 dp：畫的時候外面先把畫布放大成螢幕密度（見 Look）。帶亂數的都給固定的種子，每次畫出來一樣。
 */

// ── 花紋（一小塊重複鋪滿）────────────────────────────────────

/** 把一小塊 [w]×[h]（dp）的圖做成可以重複鋪滿的筆刷；回傳的筆刷是像素座標，要在沒有放大的畫布上用。 */
internal fun CacheDrawScope.pattern(w: Float, h: Float, draw: DrawScope.() -> Unit): Brush {
    val pw = max(1, (w * density).roundToInt())
    val ph = max(1, (h * density).roundToInt())
    val bitmap = ImageBitmap(pw, ph)
    CanvasDrawScope().draw(this, layoutDirection, Canvas(bitmap), Size(pw.toFloat(), ph.toFloat())) {
        scale(pw / w, ph / h, Offset.Zero) { draw() }
    }
    return ShaderBrush(ImageShader(bitmap, TileMode.Repeated, TileMode.Repeated))
}

/** 青海波：一層一層疊起來的扇形。一塊是 2r × r。 */
internal fun DrawScope.seigaihaCell(base: Color, line: Color, r: Float, width: Float) {
    drawRect(base, size = Size(2 * r, r))
    for (k in 0..4) {
        val y = k * r / 2
        for (x in if (k % 2 == 0) floatArrayOf(0f, 2 * r) else floatArrayOf(r)) {
            for (q in floatArrayOf(1f, .72f, .44f, .16f)) {
                drawCircle(base, r * q - .6f, Offset(x, y))
                drawCircle(line, r * q - .6f, Offset(x, y), style = Stroke(width))
            }
        }
    }
}

/** 麻葉紋一塊的高：寬是 [s]，高是兩排正三角形。 */
internal fun asanohaHeight(s: Float): Float = s * sqrt(3f)

/** 麻葉：正三角形的格子，每一格從中心連到三個角。 */
internal fun DrawScope.asanohaCell(base: Color, line: Color, s: Float, width: Float) {
    val h = s * sqrt(3f) / 2
    val p = Path()
    fun tri(a: Offset, b: Offset, c: Offset) {
        val g = (a + b + c) / 3f
        for (v in arrayOf(a, b, c)) {
            p.moveTo(g.x, g.y)
            p.lineTo(v.x, v.y)
        }
        p.moveTo(a.x, a.y)
        p.lineTo(b.x, b.y)
        p.lineTo(c.x, c.y)
        p.close()
    }
    for (row in 0..1) {
        val y0 = row * h
        val y1 = y0 + h
        val o = if (row == 0) 0f else -s / 2
        for (i in -1..2) {
            val a = Offset(o + i * s, y0)
            val b = Offset(o + (i + 1) * s, y0)
            val c = Offset(o + (i + .5f) * s, y1)
            tri(a, b, c)
            tri(b, c, Offset(o + (i + 1.5f) * s, y1))
        }
    }
    drawRect(base, size = Size(s, 2 * h))
    drawPath(p, line, style = Stroke(width))
}

/** 一塊花磚的五個顏色。 */
internal class TileColors(val base: Color, val ring: Color, val petal: Color, val core: Color, val grout: Color = Color.White)

/** 一塊花磚：四個角的圓環拼起來是一整圈，中間一朵四瓣花。 */
internal fun DrawScope.tile(z: Float, c: TileColors) {
    val q = z / 2
    val mid = Offset(q, q)
    drawRect(c.base, size = Size(z, z))
    for (x in floatArrayOf(0f, z)) for (y in floatArrayOf(0f, z)) {
        drawCircle(c.ring, z * .34f, Offset(x, y))
        drawCircle(c.base, z * .25f, Offset(x, y))
        drawCircle(c.core, z * .17f, Offset(x, y))
    }
    val petal = Path().apply {
        moveTo(q, q)
        cubicTo(q - z * .2f, q - z * .16f, q - z * .13f, q - z * .38f, q, q - z * .4f)
        cubicTo(q + z * .13f, q - z * .38f, q + z * .2f, q - z * .16f, q, q)
        close()
    }
    for (k in 0..3) {
        rotate(k * 90f, mid) {
            drawPath(petal, c.petal)
            drawLine(c.grout, Offset(q, q - z * .12f), Offset(q, q - z * .3f), z * .03f, StrokeCap.Round)
        }
        rotate(k * 90f + 45f, mid) {
            drawOval(c.ring, Offset(q - z * .045f, q - z * .32f), Size(z * .09f, z * .2f))
        }
    }
    drawCircle(c.core, z * .085f, mid)
    val g = min(1.5f, z * .045f)
    drawRect(c.grout, Offset(g / 2, g / 2), Size(z - g, z - g), style = Stroke(g))
}

/** 鐵窗花的捲線，74 × 22。 */
internal val ironScroll: Path by lazy {
    parse("M0 11H26M26 11C26 3 38 1 40 8C41 13 34 14 33 10M26 11C26 19 38 21 40 14M40 11H52M52 11C52 5 60 4 61 9M52 11C52 17 60 18 61 13M61 11H74")
}

/** 飯糰吉祥物的三個部分（100 × 92）：身體、海苔、海苔上的兩條線。 */
internal val onigiriBody: Path by lazy { parse("M50 3C60 3 66 11 73 23L95 63C101 77 93 89 79 89H21C7 89 -1 77 5 63L27 23C34 11 40 3 50 3Z") }
internal val onigiriNori: Path by lazy { parse("M34 49H66Q77 49 77 60V74Q82 80 88 80Q82 84 76 82Q74 89 66 89H34Q25 89 25 80V60Q25 49 34 49Z") }

private fun parse(d: String): Path = PathParser().parsePathString(d).toPath()

// ── 漫畫 ─────────────────────────────────────────────────────

/**
 * 集中線：從四周往中間收的尖刺，中間留一塊放字。[rx]、[ry] 是留白的半徑；
 * [square] 是 2 時留白是橢圓，越大越接近方形（字排滿一整塊時用，四個角才不會被線蓋到）。
 */
internal fun rays(w: Float, h: Float, rx: Float, ry: Float, n: Int, seed: Int, square: Float = 2f): Path {
    val r = Random(seed)
    val cx = w / 2
    val cy = h / 2
    val far = w + h
    return Path().apply {
        repeat(n) { k ->
            val a = 2 * PI.toFloat() * (k + r.nextFloat() * .7f) / n
            val half = .006f + r.nextFloat() * .02f
            val c = cos(a)
            val s = sin(a)
            val edge = (abs(c / rx).pow(square) + abs(s / ry).pow(square)).pow(-1 / square) * (1 + r.nextFloat() * .3f)
            moveTo(cx + c * edge, cy + s * edge)
            lineTo(cx + cos(a - half) * far, cy + sin(a - half) * far)
            lineTo(cx + cos(a + half) * far, cy + sin(a + half) * far)
            close()
        }
    }
}

// ── 水墨 ─────────────────────────────────────────────────────

/** 照順序把點連成一圈平滑的線（用兩點的中點當接點）。 */
private fun smooth(p: List<Offset>): Path = Path().apply {
    fun mid(a: Offset, b: Offset) = (a + b) / 2f
    val start = mid(p.last(), p.first())
    moveTo(start.x, start.y)
    p.forEachIndexed { i, a ->
        val m = mid(a, p[(i + 1) % p.size])
        quadraticTo(a.x, a.y, m.x, m.y)
    }
    close()
}

/** 手畫的方框：邊上每隔一小段抖一下。[amp] 是抖多少。 */
internal fun roughRect(w: Float, h: Float, amp: Float, seed: Int, step: Float = 9f, inset: Float = 3f, corner: Float = 9f): Path {
    val r = Random(seed)
    fun j() = (r.nextFloat() - .5f) * 2 * amp
    fun n(len: Float) = max(3, (len / step).toInt())
    val rad = min(corner, max(0f, min(w, h) / 2 - inset))
    val iw = w - 2 * inset - 2 * rad
    val ih = h - 2 * inset - 2 * rad
    val x0 = inset + rad
    val p = ArrayList<Offset>()
    for (k in 0..n(w)) p += Offset(x0 + iw * k / n(w), inset + j())
    for (k in 1..n(h)) p += Offset(w - inset + j(), x0 + ih * k / n(h))
    for (k in 0..n(w)) p += Offset(w - x0 - iw * k / n(w), h - inset + j())
    for (k in 1..n(h)) p += Offset(inset + j(), h - x0 - ih * k / n(h))
    return smooth(p)
}

/** 一滴墨：不太圓的圓。 */
internal fun blot(c: Offset, radius: Float, amp: Float, seed: Int, n: Int = 22): Path {
    val r = Random(seed)
    fun j() = (r.nextFloat() - .5f) * 2 * amp
    return smooth(
        List(n) { k ->
            val a = 2 * PI.toFloat() * k / n
            Offset(c.x + cos(a) * (radius + j()), c.y + sin(a) * (radius * .94f + j()))
        },
    )
}

/** 一筆：左邊飽滿，過了 [dry]（佔寬度的幾成）之後筆毛分岔（飛白）。 */
internal fun brushStroke(w: Float, h: Float, seed: Int, dry: Float): Path {
    val r = Random(seed)
    val n = 17
    val x0 = w * dry
    return Path().apply {
        moveTo(10f, h * .2f)
        quadraticTo(4f, h * .5f, 12f, h * .86f)
        quadraticTo(w * .3f, h * .97f, x0, h * .93f)
        lineTo(x0, h * .07f)
        quadraticTo(w * .3f, h * .02f, 26f, h * .09f)
        quadraticTo(14f, h * .1f, 10f, h * .2f)
        close()
        // 方向要和上面那一塊相同，不然疊到的地方會變成白縫
        val each = h * .88f / n
        repeat(n) { k ->
            val end = w * (dry + (1 - dry) * (.35f + .65f * r.nextFloat())) - 3
            val g = each * (.55f + .5f * r.nextFloat())
            val y = h * .06f + k * each
            moveTo(x0 - 4, y)
            lineTo(x0 - 4, y + each + .3f)
            lineTo(end - 9, y + g)
            lineTo(end, y + g / 2)
            lineTo(end - 14, y + (r.nextFloat() - .5f))
            close()
        }
    }
}

/** 毛筆畫的橫線：起筆細、中間粗、收筆尖。[y] 是中線、[t] 是最粗的粗細。 */
internal fun inkLine(w: Float, y: Float, seed: Int, t: Float): Path {
    val r = Random(seed)
    val n = 26
    val top = ArrayList<Offset>()
    val bottom = ArrayList<Offset>()
    for (k in 0..n) {
        val q = k / n.toFloat()
        val base = if (q < .6f) t * (.35f + .65f * sin(PI.toFloat() * min(1f, q * 1.5f + .12f))) else t * (1 - (q - .6f) / .4f * .8f)
        val th = base * (.75f + .5f * r.nextFloat())
        top += Offset(q * w, y - th / 2)
        bottom += Offset(q * w, y + th / 2)
    }
    return Path().apply {
        moveTo(top[0].x, top[0].y)
        (top.drop(1) + bottom.reversed()).forEach { lineTo(it.x, it.y) }
        close()
    }
}

/** 一座山峰：位置、高度、半寬。 */
internal class Peak(val x: Float, val height: Float, val half: Float)

/** 一層遠山的稜線，往下填到 [h]。山腳在 [base]。 */
internal fun ridge(w: Float, h: Float, base: Float, peaks: List<Peak>, seed: Int): Path {
    val r = Random(seed)
    val n = 60
    return Path().apply {
        moveTo(0f, h)
        for (k in 0..n) {
            val x = w * k / n
            var y = base
            for (p in peaks) y -= p.height * max(0f, 1 - abs(x - p.x) / p.half).pow(1.35f)
            lineTo(x, y + (r.nextFloat() - .5f) * 2.6f)
        }
        lineTo(w, h)
        close()
    }
}

// ── 花磚 ─────────────────────────────────────────────────────

/** 四個角往內凹的形狀（老傢俱、招牌的牌子）。用 Material 的 CornerBasedShape 做，對話框、選單、晶片也能直接用。 */
internal class NotchedShape(
    topStart: CornerSize,
    topEnd: CornerSize = topStart,
    bottomEnd: CornerSize = topStart,
    bottomStart: CornerSize = topStart,
) : CornerBasedShape(topStart, topEnd, bottomEnd, bottomStart) {
    override fun createOutline(
        size: Size, topStart: Float, topEnd: Float, bottomEnd: Float, bottomStart: Float, layoutDirection: LayoutDirection,
    ): Outline {
        val ltr = layoutDirection == LayoutDirection.Ltr
        val tl = if (ltr) topStart else topEnd
        val tr = if (ltr) topEnd else topStart
        val br = if (ltr) bottomEnd else bottomStart
        val bl = if (ltr) bottomStart else bottomEnd
        val w = size.width
        val h = size.height
        fun box(x: Float, y: Float, r: Float) = Rect(x - r, y - r, x + r, y + r)
        return Outline.Generic(
            Path().apply {
                moveTo(tl, 0f)
                lineTo(w - tr, 0f)
                if (tr > 0) arcTo(box(w, 0f, tr), 180f, -90f, false)
                lineTo(w, h - br)
                if (br > 0) arcTo(box(w, h, br), 270f, -90f, false)
                lineTo(bl, h)
                if (bl > 0) arcTo(box(0f, h, bl), 0f, -90f, false)
                lineTo(0f, tl)
                if (tl > 0) arcTo(box(0f, 0f, tl), 90f, -90f, false)
                close()
            },
        )
    }

    override fun copy(topStart: CornerSize, topEnd: CornerSize, bottomEnd: CornerSize, bottomStart: CornerSize) =
        NotchedShape(topStart, topEnd, bottomEnd, bottomStart)

    override fun equals(other: Any?) = other is NotchedShape && topStart == other.topStart && topEnd == other.topEnd &&
        bottomEnd == other.bottomEnd && bottomStart == other.bottomStart

    override fun hashCode() = listOf(topStart, topEnd, bottomEnd, bottomStart).hashCode()
}
