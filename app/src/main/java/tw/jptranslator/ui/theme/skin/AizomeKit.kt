package tw.jptranslator.ui.theme.skin

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import tw.jptranslator.R
import tw.jptranslator.core.UiSkin

/** 藍染：暖簾、青海波、一針一針的白線。只有淺色。 */
internal class AizomeKit : SkinKit(UiSkin.AIZOME, dark = false) {
    val on = Color(0xFF10244A)
    val dim = Color(0xFF4A5D7C)

    /** 紺（最深）、縹（中間）、淺蔥（最淡）。 */
    val kon = Color(0xFF14305E)
    val han = Color(0xFF2C6A9B)
    val asa = Color(0xFFCFE3EB)
    val thread = Color(0xFFA9C8DC)
    val line = Color(0xFF9DBACB)
    private val kaki = Color(0xFFB8480F)

    override val scheme = schemeOf(
        Ink(
            bg = Color(0xFFF3F7F9), on = on, dim = dim, main = kon, onMain = Color.White, soft = asa, onSoft = on, second = asa, onSecond = on,
            mark = kon, onMark = Color.White, box = Color.White, high = Color(0xFFE3EEF3), highest = Color(0xFFD5E5EC), line = line,
        ),
        dark = false,
    )
    private val corner = RoundedCornerShape(4.dp)
    override val shapes = shapesOf(corner, RoundedCornerShape(6.dp))
    override val font by lazy { fontOf(R.font.skin_aizome) }
    override val glyphs get() = SkinGlyphs.AIZOME
    override val titleSize = 34f
    override val sectionSize = 18f
    override val actionSize = 20f
    override val link = Color(0xFF1F5C8C)
    override val darkHeader = true
    override val darkNav = true

    /** 一塊布：底色加一圈縫線。 */
    private fun cloth(fill: Color, content: Color, thread: Color?, off: Float = 4f, dim: Color = content, pad: PaddingValues = pad(), more: Decor? = null) =
        Look(corner, fill, content, dim, pad = pad) { w, h ->
            val extra = more?.invoke(this, w, h)
            paint {
                extra?.invoke(this)
                if (thread != null) stitch(thread, w, h, off)
            }
        }

    /** 麻葉紋鋪在一側或兩側，中間留給字。 */
    private fun hemp(line: Color, left: Boolean, width: Float, minWidth: Float): Decor = { w, h ->
        if (w < minWidth) {
            paint { }
        } else {
            val brush = pattern(26f, asanohaHeight(26f)) { asanohaCell(kon, line, 26f, 1.1f) }
            paint {
                if (left) fillPattern(brush, 0f, 0f, width, h)
                fillPattern(brush, w - width, 0f, width, h)
            }
        }
    }

    override fun make(part: Part): Look = when (part) {
        Part.MINE -> cloth(kon, Color.White, thread, 5f, asa, pad(3f, 3f))
        Part.THEIRS -> cloth(Color.White, on, han, 5f, dim, pad(3f, 3f))
        Part.DRAFT -> cloth(asa, on, Color.White, 4f, Color(0xFF3A4E70), pad(4f, 2f))
        Part.PRIMARY, Part.SEND, Part.MIC_MINE -> cloth(kon, Color.White, thread)
        Part.TONAL -> cloth(han, Color.White, asa)
        Part.OUTLINED, Part.MIC_THEIRS -> cloth(Color.White, on, han)
        Part.STOP -> cloth(Color.White, kaki, kaki)
        Part.ACTION -> cloth(kon, Color.White, asa, 5f, more = hemp(Color(0xFF4A74A6), left = true, width = 62f, minWidth = 250f))
        Part.ACTION_STOP -> cloth(Color.White, on, han, 5f)
        Part.GROUP -> cloth(Color.White, on, null, dim = dim)
        Part.CARD -> cloth(Color.White, on, line, 5f, dim)
        Part.BANNER -> cloth(asa, on, Color.White, 5f, Color(0xFF3A4E70), pad(2f, 2f))
        Part.CHIP -> cloth(han, Color.White, asa)
        Part.TAG -> cloth(Color.White, on, han)
        Part.CHOICE_ON -> cloth(kon, Color.White, thread, 5f, asa)
        Part.CHOICE_OFF, Part.MODE_OFF -> cloth(Color.White, on, line, 5f, dim)
        Part.MODE_ON -> cloth(kon, Color.White, Color.White, 5f, asa, PaddingValues(end = 17.dp), more = hemp(Color(0xFF456E9F), left = false, width = 30f, minWidth = 150f))
        Part.FIELD -> cloth(Color.White, on, han, 5f, dim)
        Part.BAR -> Look(RectangleShape, asa, on, Color(0xFF3A4E70))
        Part.CONTEXT -> Look(RectangleShape, Color.Transparent, on, dim, pad = PaddingValues(top = 6.dp, bottom = 4.dp))
        // 字在上面，下面一條青海波
        Part.LATEST -> cloth(kon, Color.White, asa, 6f, asa, PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 50.dp)) { w, h ->
            val wave = pattern(38f, 19f) { seigaihaCell(kon, Color(0xFF3F689A), 19f, 1.3f) }
            paint { fillPattern(wave, 0f, h - 38, w, 38f) }
        }
        Part.RECENT -> cloth(Color.White, on, line, 5f, dim, pad(17f, 13f))
        Part.PARTIAL -> cloth(asa, Color(0xFF3A4E70), null, pad = pad(17f, 11f))
        Part.STATUS -> Look(RoundedCornerShape(50), kaki, Color.White, pad = pad(14f, 8f))
    }
}
