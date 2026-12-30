package tw.jptranslator.ui.theme.skin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** 底色上面、內容下面的裝飾：給寬高（dp），先算好路徑，回傳真正畫的動作（畫布單位也是 dp）。 */
internal typealias Decor = CacheDrawScope.(w: Float, h: Float) -> (DrawScope.() -> Unit)

/** 裝飾最後要回傳的「怎麼畫」。直接寫一對大括號的話，Kotlin 會當成上一行的參數。 */
internal fun paint(draw: DrawScope.() -> Unit): DrawScope.() -> Unit = draw

/**
 * 一種零件的樣子（卡片、按鈕、晶片…）：形狀、底色、字的顏色、邊線、裝飾。
 * 每種包裝的每個零件只建立一次（見 SkinKit.look），畫的時候才會照大小快取。
 */
internal class Look(
    val shape: Shape,
    val fill: Color,
    val content: Color,
    /** 次要的字（原文、說明）。 */
    val dim: Color = content,
    val line: Color = Color.Unspecified,
    val lineWidth: Float = 0f,
    val dash: Dash? = null,
    /** 形狀多出來的部分（對話框的尾巴…）或裝飾要留的空間。 */
    val pad: PaddingValues = PaddingValues(0.dp),
    /** 裝飾要不要切齊形狀。 */
    val clip: Boolean = true,
    val decor: Decor? = null,
) {
    enum class Dash { DASHED, DOTTED }

    /** 固定同一個實例，重新組合時不用重算路徑。 */
    val block: CacheDrawScope.() -> DrawResult = block@{
        if (size.width < 2f || size.height < 2f) return@block onDrawBehind { }
        val k = density
        val lw = lineWidth * k
        // 線畫在框的裡面：形狀先往內縮半條線
        val path = Path().apply {
            addOutline(shape.createOutline(Size(size.width - lw, size.height - lw), layoutDirection, this@block))
            if (lw > 0) translate(Offset(lw / 2, lw / 2))
        }
        val more = decor?.invoke(this, size.width / k, size.height / k)
        val stroke = if (lw <= 0f) null else Stroke(
            lw,
            cap = if (dash == Dash.DOTTED) StrokeCap.Round else StrokeCap.Butt,
            join = if (dash == null) StrokeJoin.Miter else StrokeJoin.Round,
            pathEffect = when (dash) {
                null -> null
                Dash.DASHED -> PathEffect.dashPathEffect(floatArrayOf(6 * k, 4 * k))
                Dash.DOTTED -> PathEffect.dashPathEffect(floatArrayOf(.1f, 5.5f * k))
            },
        )
        onDrawBehind {
            if (fill != Color.Transparent) drawPath(path, fill)
            if (more != null) {
                if (clip) clipPath(path) { scale(k, k, Offset.Zero) { more() } } else scale(k, k, Offset.Zero) { more() }
            }
            if (stroke != null) drawPath(path, line, style = stroke)
        }
    }
}

/** 用 dp 算出路徑的形狀。 */
internal class DpShape(private val build: (w: Float, h: Float) -> Path) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val k = density.density
        val path = build(size.width / k, size.height / k)
        path.transform(androidx.compose.ui.graphics.Matrix().apply { scale(k, k) })
        return Outline.Generic(path)
    }
}

/** 在 dp 畫布上鋪一塊 [pattern] 做出來的筆刷：左上角在（[x]、[y]），花紋從那裡開始排。 */
internal fun DrawScope.fillPattern(brush: Brush, x: Float, y: Float, w: Float, h: Float) {
    val k = density
    clipRect(x, y, x + w, y + h) {
        scale(1 / k, 1 / k, Offset.Zero) { translate(x * k, y * k) { drawRect(brush, size = Size(w * k, h * k)) } }
    }
}

/** 一針一針的線：沿著框往內縮 [off] 畫虛線。 */
internal fun DrawScope.stitch(color: Color, w: Float, h: Float, off: Float, corner: Float = 2f) = drawRoundRect(
    color,
    Offset(off, off),
    Size(w - 2 * off, h - 2 * off),
    androidx.compose.ui.geometry.CornerRadius(corner),
    Stroke(1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))),
)

/** 目前在哪個零件裡面；裡面的文字按鈕要跟著換成看得見的顏色。 */
internal val LocalLook = compositionLocalOf<Look?> { null }

/** 把底畫成 [look]。 */
internal fun Modifier.look(look: Look): Modifier = drawWithCache(look.block)

/** 零件裡面的顏色：字、次要的字、圖示都換成在這個底色上看得清楚的。 */
@Composable
internal fun InLook(look: Look, content: @Composable () -> Unit) {
    val outer = MaterialTheme.colorScheme
    val scheme = remember(outer, look) {
        if (look.content == outer.onSurface) outer else outer.copy(
            onSurface = look.content,
            onSurfaceVariant = look.dim,
            primary = look.content,
            error = look.content,
            outline = look.dim,
            outlineVariant = look.dim,
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(LocalContentColor provides look.content, LocalLook provides look, content = content)
    }
}

/** 一個零件：畫底、留好邊距、換好裡面的顏色。[selected] 給了就是單選的一格。 */
@Composable
internal fun LookBox(
    look: Look,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean? = null,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .look(look)
            .then(
                when {
                    onClick == null -> Modifier
                    selected != null -> Modifier.clip(look.shape).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
                    else -> Modifier.clip(look.shape).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                },
            )
            .padding(look.pad),
        propagateMinConstraints = true,
    ) { InLook(look) { content() } }
}
