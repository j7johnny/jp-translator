package tw.jptranslator.ui.theme.skin

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import tw.jptranslator.R
import tw.jptranslator.core.UiSkin
import kotlin.math.min

/** 水墨：濃墨定稿，淡墨是草稿。 */
internal class SumiKit(dark: Boolean) : SkinKit(UiSkin.SUMI, dark) {
    val bg = if (dark) Color(0xFF151516) else Color(0xFFF6F6F3)
    val on = if (dark) Color(0xFFF0EFEB) else Color(0xFF161617)
    val dim = if (dark) Color(0xFFB6B5B2) else Color(0xFF55565A)

    /** 濃墨、濃墨上的字、中間、淡墨、朱印。 */
    val ink = if (dark) Color(0xFFECEBE6) else Color(0xFF1B1B1D)
    val onInk = if (dark) Color(0xFF151516) else Color.White
    val mid = if (dark) Color(0xFF9A9997) else Color(0xFF77787C)
    val pale = if (dark) Color(0xFF363638) else Color(0xFFDCDDDC)
    val seal = if (dark) Color(0xFFBE3324) else Color(0xFFA8231A)

    override val link = if (dark) Color(0xFFFF8E78) else Color(0xFFA8231A)
    override val scheme = schemeOf(
        Ink(
            bg = bg, on = on, dim = dim, main = ink, onMain = onInk, soft = pale, onSoft = on, second = pale, onSecond = on,
            mark = seal, onMark = Color.White, box = if (dark) Color(0xFF1E1E1F) else Color(0xFFFCFCFA),
            high = if (dark) Color(0xFF29292B) else Color(0xFFECECE9), highest = if (dark) Color(0xFF353537) else Color(0xFFE1E1DE),
            line = if (dark) Color(0xFF55555A) else Color(0xFFB5B6B8),
        ),
        dark,
    )
    override val shapes = shapesOf(RoundedCornerShape(3.dp), RoundedCornerShape(6.dp))
    override val font by lazy { fontOf(R.font.skin_sumi) }
    override val glyphs get() = SkinGlyphs.SUMI
    override val titleSize = 44f
    override val sectionSize = 23f
    override val actionSize = 25f

    /** 一塊墨：邊緣不整齊。 */
    private fun solid(fill: Color, content: Color, seed: Int, amp: Float = 2f, dim: Color = content.copy(alpha = .86f), pad: PaddingValues = pad(), decor: Decor? = null) =
        Look(DpShape { w, h -> roughRect(w, h, amp, seed) }, fill, content, dim, pad = pad, decor = decor)

    /** 手畫的框：粗細兩條線疊在一起。 */
    private fun outline(seed: Int, content: Color = on, dim: Color = this.dim, pad: PaddingValues = pad(), line: Color = ink) =
        Look(DpShape { w, h -> roughRect(w, h, 1.5f, seed) }, bg, content, dim, line, 2.2f, pad = pad, clip = false) { w, h ->
            val second = roughRect(w, h, 1.9f, seed + 50)
            paint { drawPath(second, line.copy(alpha = .55f), style = Stroke(.8f)) }
        }

    override fun make(part: Part): Look = when (part) {
        Part.MINE -> solid(ink, onInk, 21, 2.6f, pad = pad(3f, 3f))
        Part.THEIRS -> outline(33, pad = pad(3f, 3f))
        // 淡墨：中間再淡一點，像沾了水
        Part.DRAFT -> solid(pale, on, 44, 3.2f, if (dark) dim else Color(0xFF45464A), pad(4f, 4f)) { w, h ->
            val wash = roughRect(w, h, 4f, 61, 14f, 12f, 14f)
            paint { drawPath(wash, bg.copy(alpha = .45f)) }
        }
        Part.PRIMARY -> solid(ink, onInk, 4)
        Part.TONAL -> solid(pale, on, 71)
        Part.OUTLINED, Part.MIC_THEIRS -> outline(72)
        Part.STOP -> solid(seal, Color.White, 95, 1.6f)
        Part.ACTION -> stroke(12, seed2 = 4)
        Part.ACTION_STOP -> stroke(5, seed2 = 6, seal, Color.White)
        Part.SEND -> Look(DpShape { w, h -> blot(Offset(w / 2, h / 2), min(w, h) / 2 - 2, 1.8f, 8, 20) }, seal, Color.White)
        Part.MIC_MINE -> solid(ink, onInk, 73)
        // 一組設定只有上面一條筆線，不畫框
        Part.GROUP -> Look(RectangleShape, Color.Transparent, on, dim, pad = PaddingValues(top = 4.dp), clip = false) { w, _ ->
            val line = inkLine(w, 2f, 2, 3.2f)
            paint { drawPath(line, ink) }
        }
        Part.CARD -> outline(35)
        Part.BANNER -> solid(pale, on, 91, 3f, on, pad(2f, 2f))
        Part.CHIP -> solid(ink, onInk, 4)
        Part.TAG -> outline(6)
        Part.CHOICE_ON -> solid(ink, onInk, 57, 2.6f)
        Part.CHOICE_OFF -> outline(58, line = mid)
        Part.MODE_ON -> Look(RectangleShape, Color.Transparent, onInk) { w, h ->
            val s = brushStroke(w, h, 31, .9f)
            paint { drawPath(s, ink) }
        }
        Part.MODE_OFF -> Look(RectangleShape, Color.Transparent, on, dim) { w, h ->
            val line = inkLine(w - 24, h - 6, 41, 3.4f)
            line.translate(Offset(8f, 0f))
            paint { drawPath(line, mid) }
        }
        Part.FIELD -> outline(81)
        Part.BAR -> Look(RectangleShape, bg, on, dim, pad = PaddingValues(top = 2.dp)) { w, _ ->
            val line = inkLine(w, 2.6f, 3, 3.6f)
            paint { drawPath(line, ink) }
        }
        Part.CONTEXT -> Look(RectangleShape, Color.Transparent, on, dim, pad = pad(0f, 3f))
        Part.LATEST -> solid(ink, onInk, 57, 3.4f, pad = pad(22f, 20f))
        Part.RECENT -> Look(RectangleShape, Color.Transparent, dim, dim, pad = pad(4f, 2f))
        Part.PARTIAL -> solid(pale, on, 58, 2.4f, on, pad(16f, 11f))
        Part.STATUS -> Look(RectangleShape, Color.Transparent, on, dim)
    }

    /** 大按鈕：帶飛白的一筆；太窄時分岔會碰到字，改成一整塊墨。 */
    private fun stroke(seed: Int, seed2: Int, fill: Color = ink, content: Color = onInk) = Look(
        DpShape { w, h -> if (w < 240) roughRect(w, h, 2f, seed2) else brushStroke(w, h, seed, .8f) }, fill, content,
    )
}
