package tw.jptranslator.ui.theme.skin

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import tw.jptranslator.R
import tw.jptranslator.core.UiSkin
import kotlin.math.min

/** 漫畫：墨線、網點、對話框。 */
internal class MangaKit(dark: Boolean) : SkinKit(UiSkin.MANGA, dark) {
    val ink = if (dark) Color(0xFFF6F6F8) else Color(0xFF111113)
    val paper = if (dark) Color(0xFF0E0E11) else Color.White
    val pink = if (dark) Color(0xFFFF8DB6) else Color(0xFFFFB3CF)
    val onPink = Color(0xFF111113)
    val dim = if (dark) Color(0xFFBDBDC6) else Color(0xFF4A4A50)

    override val scheme = schemeOf(
        Ink(
            bg = paper, on = ink, dim = dim, main = ink, onMain = paper, soft = pink, onSoft = onPink, second = pink, onSecond = onPink,
            mark = ink, onMark = paper, box = paper,
            high = if (dark) Color(0xFF222228) else Color(0xFFF0F0F3), highest = if (dark) Color(0xFF34343C) else Color(0xFFE2E2E7), line = ink,
        ),
        dark,
    )
    override val shapes = shapesOf(RoundedCornerShape(3.dp), RoundedCornerShape(4.dp))
    override val font by lazy { fontOf(R.font.skin_manga) }
    override val glyphs get() = SkinGlyphs.MANGA
    override val titleSize = 36f
    override val sectionSize = 15f
    override val actionSize = 21f
    override val link = if (dark) Color(0xFFFF9CC0) else Color(0xFFB8135A)

    private val pill = RoundedCornerShape(50)
    private val box = RoundedCornerShape(3.dp)

    private fun framed(shape: androidx.compose.ui.graphics.Shape, fill: Color, content: Color, dim: Color = content, width: Float = LINE, pad: PaddingValues = pad(), decor: Decor? = null) =
        Look(shape, fill, content, dim, ink, width, pad = pad, decor = decor)

    /** 網點。 */
    fun dots(scope: CacheDrawScope): Brush = scope.pattern(8f, 8f) { drawCircle(pink, 2.3f, Offset(4f, 4f)) }

    override fun make(part: Part): Look = when (part) {
        Part.MINE -> framed(balloon(right = true), pink, onPink, Color(0xFF3A2A31), pad = BALLOON_PAD)
        Part.THEIRS -> framed(balloon(right = false), paper, ink, dim, pad = BALLOON_PAD)
        Part.DRAFT -> Look(
            DpShape { w, h -> Path().apply { addRoundRect(RoundRect(Rect(0f, 0f, w, h - THOUGHT), CornerRadius(min(30f, (h - THOUGHT) / 2)))) } },
            paper, ink, dim, ink, LINE, Look.Dash.DOTTED, PaddingValues(start = 8.dp, end = 8.dp, bottom = THOUGHT.dp), clip = false,
            // 想像的泡泡：右下角兩顆越來越小的圈
            decor = { w, h ->
                paint {
                    for ((r, x, y) in listOf(Triple(6f, w - 40, h - THOUGHT + 7), Triple(4f, w - 25, h - 5))) {
                        drawCircle(paper, r, Offset(x, y))
                        drawCircle(ink, r - LINE / 2, Offset(x, y), style = Stroke(LINE))
                    }
                }
            },
        )
        Part.PRIMARY, Part.SEND -> framed(pill, ink, paper)
        Part.TONAL -> framed(pill, paper, ink)
        Part.OUTLINED -> framed(pill, paper, ink)
        Part.STOP -> framed(pill, pink, onPink)
        Part.ACTION -> framed(box, ink, paper, decor = burst(paper))
        Part.ACTION_STOP -> framed(box, pink, onPink, decor = burst(onPink))
        Part.MIC_MINE -> framed(pill, pink, onPink)
        Part.MIC_THEIRS -> framed(pill, paper, ink)
        Part.GROUP, Part.CARD -> framed(box, paper, ink, dim)
        Part.BANNER -> framed(box, paper, ink, dim, pad = pad(10f, 10f)) { w, h ->
            val dots = dots(this)
            paint {
                fillPattern(dots, 0f, 0f, w, h)
                val r = CornerRadius(min(22f, (h - 20) / 2))
                drawRoundRect(paper, Offset(10f, 10f), Size(w - 20, h - 20), r)
                drawRoundRect(ink, Offset(11.25f, 11.25f), Size(w - 22.5f, h - 22.5f), r, Stroke(LINE))
            }
        }
        Part.CHIP -> framed(pill, pink, onPink)
        Part.TAG -> framed(pill, paper, ink)
        Part.CHOICE_ON, Part.MODE_ON -> framed(box, pink, onPink, width = 4f)
        Part.CHOICE_OFF, Part.MODE_OFF -> framed(box, paper, ink, dim)
        Part.FIELD -> framed(RoundedCornerShape(4.dp), paper, ink, dim)
        Part.BAR -> Look(RectangleShape, paper, ink, dim) { w, _ -> { drawRect(ink, size = Size(w, 3f)) } }
        Part.CONTEXT -> Look(RectangleShape, paper, ink, dim, pad = pad(0f, 8f)) { w, h -> { drawRect(ink, Offset(0f, h - LINE), Size(w, LINE)) } }
        Part.LATEST -> framed(box, paper, ink, dim, width = 4f, pad = pad(30f, 24f)) { w, h ->
            val lines = rays(w, h, w / 2 - 20, h / 2 - 14, 120, 7, square = 5f)
            paint { drawPath(lines, ink) }
        }
        Part.RECENT -> framed(box, paper, ink, dim, pad = pad(16f, 12f))
        Part.PARTIAL -> Look(RoundedCornerShape(22.dp), paper, dim, dim, ink, LINE, Look.Dash.DOTTED, pad(18f, 9f))
        Part.STATUS -> Look(
            DpShape { w, h -> Path().apply { moveTo(8f, 0f); lineTo(w, 0f); lineTo(w - 8, h); lineTo(0f, h); close() } },
            ink, paper, pink, pad = pad(14f, 8f),
        )
    }

    /** 大按鈕的集中線：只有夠寬才畫，不然線會擠到字。 */
    private fun burst(color: Color): Decor = { w, h ->
        val lines = if (w < 230) null else rays(w, h, w * .37f, h * .78f, 64, 3)
        paint { if (lines != null) drawPath(lines, color) }
    }

    /** 翻譯方式的四格：中間的直線是斜的，上下兩排斜的方向相反。[row] 是第幾排、[right] 是不是右邊那一格。 */
    fun panel(row: Int, right: Boolean, on: Boolean): Look = panels.getOrPut(Triple(row, right, on)) {
        val top = if (row % 2 == 0) 13f else -4f
        val bottom = if (row % 2 == 0) -3f else 12f
        val shape = DpShape { w, h ->
            Path().apply {
                moveTo(if (right) top + 1 else 0f, 0f)
                lineTo(if (right) w else w + top, 0f)
                lineTo(if (right) w else w + bottom, h)
                lineTo(if (right) bottom + 1 else 0f, h)
                close()
            }
        }
        framed(shape, if (on) pink else paper, if (on) onPink else ink, width = if (on) 4f else LINE)
    }

    /** 分段選擇的一格：選中的反黑。 */
    fun segment(on: Boolean): Look = if (on) segmentOn else segmentOff

    private val segmentOn by lazy { framed(box, ink, paper) }
    private val segmentOff by lazy { framed(box, paper, ink) }
    private val panels = HashMap<Triple<Int, Boolean, Boolean>, Look>()

    private fun balloon(right: Boolean) = DpShape { w, h ->
        val body = h - TAIL
        fun x(v: Float) = if (right) w - 24 - v else 24 + v
        val tail = Path().apply {
            moveTo(x(3f), body - 6)
            lineTo(x(1.5f), h)
            lineTo(x(27f), body - 6)
            close()
        }
        val round = Path().apply { addRoundRect(RoundRect(Rect(0f, 0f, w, body), CornerRadius(min(26f, body / 2), min(28f, body / 2)))) }
        Path().apply { op(round, tail, PathOperation.Union) }
    }

    companion object {
        const val LINE = 2.5f
        private const val TAIL = 15f
        private const val THOUGHT = 20f
        private val BALLOON_PAD = PaddingValues(start = 4.dp, end = 4.dp, bottom = TAIL.dp)
    }
}
