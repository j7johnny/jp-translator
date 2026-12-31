package tw.jptranslator.ui.theme.skin

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import tw.jptranslator.R
import tw.jptranslator.core.UiSkin

/** 花磚：老屋的磁磚和鐵窗花。只有淺色。 */
internal class TileKit : SkinKit(UiSkin.TILE, dark = false) {
    val on = Color(0xFF0F2E2F)
    val dim = Color(0xFF40595A)
    val teal = Color(0xFF0A6563)
    val brick = Color(0xFFA9331F)
    val yellow = Color(0xFFF3C24B)
    val rose = Color(0xFFE2788A)
    val grout = Color(0xFFB4C7C4)
    private val terra = Color(0xFFF4DDD2)
    private val bg = Color(0xFFE9F0EE)

    val tealTile = TileColors(teal, yellow, rose, yellow)
    val whiteTile = TileColors(Color.White, teal, brick, yellow)

    override val scheme = schemeOf(
        Ink(
            bg = bg, on = on, dim = dim, main = teal, onMain = Color.White, soft = Color(0xFFCDE3DE), onSoft = on, second = yellow, onSecond = on,
            mark = on, onMark = Color.White, box = Color.White, high = Color(0xFFDDE8E5), highest = Color(0xFFCEDDD9), line = grout,
        ),
        dark = false,
    )
    override val shapes = shapesOf(notch(6), notch(12))
    override val font by lazy { fontOf(R.font.skin_tile) }
    override val glyphs get() = SkinGlyphs.TILE
    override val titleSize = 40f
    override val sectionSize = 24f
    override val actionSize = 25f
    override val link = Color(0xFF9A2C1A)
    override val darkHeader = true

    /** 四角內凹的牌子，邊線 2dp。 */
    fun plaque(fill: Color, content: Color, line: Color = fill, r: Int = 7, dim: Color = content, pad: PaddingValues = pad(), decor: Decor? = null) =
        Look(notch(r), fill, content, dim, line, 2f, pad = pad, decor = decor)

    override fun make(part: Part): Look = when (part) {
        Part.MINE -> plaque(teal, Color.White, yellow, 10, Color(0xFFD5EAE6), pad(4f, 3f))
        Part.THEIRS -> plaque(Color.White, on, teal, 10, dim, pad(4f, 3f))
        Part.DRAFT -> Look(RectangleShape, terra, Color(0xFF3A1D15), Color(0xFF5C4038), brick, 2f, Look.Dash.DASHED, pad(4f, 1f))
        Part.PRIMARY, Part.SEND -> plaque(brick, Color.White)
        Part.TONAL -> plaque(yellow, on)
        Part.OUTLINED, Part.MIC_THEIRS -> plaque(Color.White, on, teal)
        Part.STOP -> plaque(yellow, on, brick)
        Part.ACTION -> action(brick, yellow, Color.White)
        Part.ACTION_STOP -> action(yellow, yellow, on)
        Part.MIC_MINE -> plaque(teal, Color.White, yellow)
        Part.GROUP -> plaque(Color.White, on, teal, 10, dim)
        Part.CARD -> plaque(Color.White, on, grout, 9, dim)
        Part.BANNER -> plaque(yellow, on, brick, 10, on, pad(3f, 1f))
        Part.CHIP -> plaque(yellow, on)
        Part.TAG -> plaque(Color.White, on, teal)
        Part.CHOICE_ON -> plaque(teal, Color.White, yellow, 9, Color(0xFFD5EAE6))
        Part.CHOICE_OFF, Part.MODE_OFF -> plaque(Color.White, on, grout, 9, dim)
        // 選中的那一格右邊貼一小塊磚
        Part.MODE_ON -> plaque(teal, Color.White, yellow, 9, pad = PaddingValues(end = 17.dp)) { w, h ->
            val z = 17f
            paint { if (w > 150) translate(w - z - 8, (h - z) / 2) { tile(z, whiteTile) } }
        }
        Part.FIELD -> plaque(bg, on, teal, 8, dim)
        Part.BAR -> Look(RectangleShape, Color.White, on, dim) { w, _ -> { drawRect(teal, size = Size(w, 3f)) } }
        Part.CONTEXT -> Look(RectangleShape, Color.White, on, dim, pad = PaddingValues(top = 8.dp, bottom = 11.dp)) { w, h ->
            paint { drawRect(teal, Offset(0f, h - 3), Size(w, 3f)) }
        }
        // 上下各一排小磚
        Part.LATEST -> Look(RectangleShape, Color.White, on, dim, teal, 3f, pad = pad(20f, 36f)) { w, h ->
            val z = w / (w / 22f).toInt().coerceAtLeast(1)
            val brush = pattern(z, z) { tile(z, tealTile) }
            paint {
                fillPattern(brush, 0f, 0f, w, z)
                fillPattern(brush, 0f, h - z, w, z)
            }
        }
        Part.RECENT -> plaque(Color.White, on, grout, 9, dim, pad(18f, 12f))
        Part.PARTIAL -> Look(RectangleShape, terra, Color(0xFF5C4038), Color(0xFF5C4038), brick, 2f, Look.Dash.DASHED, pad(16f, 9f))
        Part.STATUS -> plaque(brick, Color.White, yellow, 7, pad = pad(16f, 9f))
    }

    /** 大按鈕：左右各一塊磚，中間是牌子；太窄就只有牌子。 */
    private fun action(fill: Color, line: Color, content: Color) = Look(RectangleShape, Color.Transparent, content) { w, h ->
        val side = if (w < 250) 0f else h + 4
        val shape = notch(9)
        val plate = androidx.compose.ui.graphics.Path().apply {
            addOutline(shape.createOutline(Size(w - 2 * side - 2, h - 2), LayoutDirection.Ltr, Density(1f)))
            translate(Offset(side + 1, 1f))
        }
        paint {
            drawPath(plate, fill)
            drawPath(plate, line, style = Stroke(2f))
            if (side > 0) {
                tile(h, tealTile)
                translate(w - h, 0f) { tile(h, tealTile) }
            }
        }
    }

    companion object {
        fun notch(r: Int) = NotchedShape(CornerSize(r.dp))
    }
}
