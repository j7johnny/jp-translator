package tw.jptranslator.service

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.Fog
import tw.jptranslator.engine.vision.OverlayGeometry
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.engine.vision.Veil
import tw.jptranslator.engine.vision.VerticalText

/**
 * 畫在畫面上的一塊譯文。座標是影像的像素座標（螢幕翻譯是整個螢幕，相機是那一格畫面或那張照片）。
 * [ink] 是原文的樣子：譯文用模糊過的原背景（純色的就用同樣的底色）蓋住原文、用同樣顏色的字寫上去，原文直排的話譯文也直排；
 * 不知道就用淺色底、深色字橫排（[OverlayPalette] 淺色的面）。
 * [note]：漫畫狀聲詞旁邊的小字，不起霧，字外面描一圈底色。
 */
data class OverlayItem(val box: Rect, val text: String, val ink: TextInk? = null, val note: Boolean = false)

/**
 * 譯文疊圖的畫法（設計規格 §9）：**螢幕翻譯和相機共用這一份**，兩邊看起來一樣，要調整也只調這裡。
 *
 * 和系統「畫圈搜尋」的翻譯一樣：原文的地方起一層霧（抹掉筆畫、模糊過的原畫面，邊緣向外淡出），
 * 再用原文的字色寫上譯文；沒有外框、不描邊、不加陰影。原文直排，譯文就直排（一欄一欄由右到左）。
 * 顏色都來自畫面本身，不跟 App 的深淺色主題。
 *
 * 用法：[lay] 把一組譯文排好（找字級、斷行），[draw] 把排好的結果畫到 Canvas 上（Canvas 的座標要先對到影像的座標）。
 * - 螢幕翻譯：[ScreenOverlayView] 在 onDraw 裡畫。
 * - 相機：Compose 的 Canvas 拿原生的 Canvas 來畫；存成圖片時用 [flatten] 畫到照片上。
 *
 * [dp]：一個 dp 等於幾個影像像素（見 [OverlayGeometry]）。
 * 同一個物件不能同時在兩條執行緒上用（裡面的筆和快取是共用的）；排過的字、做過的筆刷會留著，重畫時不用重做。
 */
class OverlayRenderer(private val dp: Float) {

    /** 排好的一塊譯文：橫排用 [layout]（往下移 [dy] 置中），直排用 [vertical]。 */
    internal class Laid(val box: Rect, /** 譯文排在哪裡，見 [OverlayGeometry.textArea]。 */ val area: Rect, val layout: StaticLayout?, val dy: Float, val ink: TextInk?, val vertical: Vertical? = null, val note: Boolean = false)

    /** 直排：每一格的字和位置（第幾欄、第幾格），整組欄的右上角在 [right]、[top]。 */
    internal class Vertical(
        val cells: List<String>,
        val positions: List<Pair<Int, Int>>,
        val grid: VerticalText.Grid,
        val right: Float,
        val top: Float,
    )

    /** [lay] 排好的一組譯文，交給 [draw]。 */
    class Sheet internal constructor(internal val laid: List<Laid>, internal val shaders: Map<Any, BitmapShader>) {
        val size: Int get() = laid.size
    }

    /** 排版結果的快取：每翻好一塊就會重畫一次，已經排過的不用重排。 */
    private data class FitKey(val text: String, val width: Int, val height: Int, val maxSize: Int, val pitch: Int)

    private var fitted: Map<FitKey, StaticLayout> = emptyMap()

    /** 上次每一塊譯文的大小（譯文 → 字級），見 [OverlayGeometry.evenSizes]。 */
    private var sizesBefore: Map<String, Float> = emptyMap()

    /** 每一塊霧放大來畫的筆刷：同一塊譯文重畫時不用重做。 */
    private var shaders: Map<Any, BitmapShader> = emptyMap()

    private val boxRect = RectF()
    private val otherRect = RectF()
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OverlayPalette.ON_SURFACE
        // 和一般 App 的內文差不多粗，比粗體自然
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
    }
    private val verticalPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        textAlign = Paint.Align.CENTER
    }

    private val pad = (OverlayGeometry.PAD_DP * dp).toInt()
    private val minSize = OverlayGeometry.MIN_SIZE_DP * dp
    private val corner = OverlayGeometry.CORNER_DP * dp

    /** 把 [items] 排好：每一塊找出放得進框裡的最大字級；原文直排的排成直排。 */
    fun lay(items: List<OverlayItem>): Sheet {
        val next = HashMap<FitKey, StaticLayout>()
        val sizes = evenSizes(items)
        val laid = items.mapIndexed { i, item ->
            if (item.note) return@mapIndexed layNote(item)
            val area = OverlayGeometry.textArea(item.box.toBox(), item.text, item.ink).let { Rect(it.left, it.top, it.right, it.bottom) }
            val w = textWidth(area, item.ink)
            val maxSize = sizes[i]
            // 原文直排（漫畫的對話框）：譯文也直排，由右往左
            if (item.ink?.vertical == true) return@mapIndexed layVertical(item, maxSize)
            val height = item.box.height()
            val glyph = item.ink?.size ?: 0
            val pitch = item.ink?.pitch ?: 0f
            val key = FitKey(item.text, w, height, maxSize.toInt(), pitch.toInt())
            val layout = fitted[key] ?: space(fit(item.text, w, height, maxSize), item.text, w, height, pitch)
            next[key] = layout
            Laid(item.box, area, layout, OverlayGeometry.textTop(height, layout.height, glyph), item.ink)
        }
        fitted = next
        shaders = items.filter { !it.note }.mapNotNull { base(it.ink, it.box) }.associateWith { shaders[it] ?: if (it is Veil) shaderOf(it) else shaderOf(it as Fog) }
        return Sheet(laid, shaders)
    }

    /**
     * 譯文可以排多寬。知道原文字級的，框剛好就是原文那幾個字的寬度，左右不再留白，還多給一點點：
     * 不然譯文和原文一樣多字（標題、按鈕很常見）就會被縮小。多出來的在霧淡出的邊緣裡。
     */
    private fun textWidth(area: Rect, ink: TextInk?): Int {
        val em = ink?.em ?: 0f
        return (if (em > 0f) area.width() + (em * WIDER).toInt() else area.width() - pad * 2).coerceAtLeast(8)
    }

    /** 每一塊譯文最大用多大的字；橫排的、原文差不多大的幾塊用同一個大小。 */
    private fun evenSizes(items: List<OverlayItem>): List<Float> {
        val out = items.map { OverlayGeometry.maxTextSize(it.ink?.size ?: 0, dp, it.ink?.em ?: 0f) }.toMutableList()
        val known = items.indices.filter { i -> items[i].ink.let { it != null && it.size > 0 && !it.vertical && !items[i].note } }
        val even = OverlayGeometry.evenSizes(known.map { i ->
            val ink = items[i].ink!!
            OverlayGeometry.Sized(out[i], items[i].box.height() / ink.size, if (ink.em > 0f) TextInk.emSlack(ink.advance) else BOX_SLACK, sizesBefore[items[i].text] ?: 0f)
        })
        known.forEachIndexed { k, i -> out[i] = even[k] }
        sizesBefore = known.associate { items[it].text to out[it] }
        return out
    }

    /** 這一塊用哪一種底：[Veil]（半透明的視窗）或 [Fog]；純色是 null。框已經移到別的位置的話，扣原文的那一份就對不上了，不用。 */
    private fun base(ink: TextInk?, box: Rect): Any? =
        ink?.veil?.takeIf { v -> v.box.left <= box.left && v.box.top <= box.top && v.box.right >= box.right && v.box.bottom >= box.bottom } ?: ink?.fog

    private fun shaderOf(veil: Veil): BitmapShader {
        val bitmap = Bitmap.createBitmap(veil.colors, veil.box.width, veil.box.height, Bitmap.Config.ARGB_8888)
        // 一個像素對一個像素，不能平滑：差半個像素，筆畫的邊緣就扣不乾淨
        return BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_NEAREST
            setLocalMatrix(Matrix().apply { setTranslate(veil.box.left.toFloat(), veil.box.top.toFloat()) })
        }
    }

    private fun shaderOf(fog: Fog): BitmapShader {
        val small = Bitmap.createBitmap(fog.colors, fog.cols, fog.rows, Bitmap.Config.ARGB_8888)
        return BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
            setLocalMatrix(Matrix().apply {
                setScale(fog.cell.toFloat(), fog.cell.toFloat())
                postTranslate(fog.box.left.toFloat(), fog.box.top.toFloat())
            })
        }
    }

    /** 小字：一行，字級就是 [TextInk.size]。 */
    private fun layNote(item: OverlayItem): Laid {
        val layout = build(item.text, item.box.width() * 2, (item.ink?.size ?: 0).toFloat().coerceAtLeast(minSize))
        return Laid(item.box, item.box, layout, (item.box.height() - layout.height) / 2f, item.ink, note = true)
    }

    private fun drawNote(canvas: Canvas, l: Laid) {
        val layout = l.layout ?: return
        val paint = layout.paint
        canvas.save()
        canvas.translate(l.area.left + (l.area.width() - layout.getLineWidth(0)) / 2f, l.box.top + l.dy)
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = paint.textSize * 0.22f
        paint.color = l.ink?.background ?: OverlayPalette.SURFACE
        layout.draw(canvas)
        paint.style = Paint.Style.FILL
        paint.color = l.ink?.text ?: OverlayPalette.ON_SURFACE
        layout.draw(canvas)
        canvas.restore()
    }

    private fun layVertical(item: OverlayItem, maxSize: Float): Laid {
        val cells = VerticalText.cells(item.text)
        val w = (item.box.width() - pad * 2f).coerceAtLeast(8f)
        val h = (item.box.height() - pad * 2f).coerceAtLeast(8f)
        val grid = VerticalText.fit(cells, w, h, minSize, maxSize)
        val positions = VerticalText.positions(cells, grid.rows)
        val longest = (positions.maxOfOrNull { it.second } ?: 0) + 1
        val at = OverlayGeometry.verticalOrigin(item.box.toBox(), pad.toFloat(), grid, longest)
        return Laid(item.box, item.box, null, 0f, item.ink, Vertical(cells, positions, grid, at.right, at.top))
    }

    /**
     * 找出放得進框裡、又不超過 [maxSize] 的最大字級。
     * 一行字的行高比字本身高（上下各有一點留白），那些留白超出框沒關係：
     * 不然只有一行的框，譯文一定會比原文小一號。字本身也可以超出一點點（[OVERFLOW]）：框的高度量得不準，
     * 差一兩個像素就縮小的話，同樣大的幾行會有大有小；超出的地方還在霧的範圍裡。
     */
    private fun fit(text: String, width: Int, height: Int, maxSize: Float): StaticLayout {
        var lo = minSize
        var hi = maxSize.coerceAtMost(height * (1 + OVERFLOW)).coerceAtLeast(lo)
        // 先試最大的：放得下就不用找了（短的譯文、一整段的框都是這樣）
        build(text, width, hi).let { if (fits(it, height)) return it }
        var best = build(text, width, lo)
        repeat(6) {
            val mid = (lo + hi) / 2
            val l = build(text, width, mid)
            if (fits(l, height)) {
                best = l
                lo = mid
            } else {
                hi = mid
            }
        }
        return best
    }

    private fun fits(l: StaticLayout, height: Int): Boolean = l.height - leading(l) <= height + l.paint.textSize * OVERFLOW

    /** 放得下的話，行距照原文的（[pitch]）：不然一整段會擠在框的上半部，下面空一大片。 */
    private fun space(l: StaticLayout, text: String, width: Int, height: Int, pitch: Float): StaticLayout {
        if (l.lineCount < 2) return l
        val extra = OverlayGeometry.extraLeading(pitch, l.height.toFloat() / l.lineCount, l.lineCount, height - (l.height - leading(l)))
        return if (extra < 1f) l else build(text, width, l.paint.textSize, extra)
    }

    /** 排好的字上下的留白一共多高：第一行的行高減掉字的大小。 */
    private fun leading(l: StaticLayout): Float =
        if (l.lineCount == 0) 0f else (l.getLineBottom(0) - l.getLineTop(0) - l.paint.textSize).coerceAtLeast(0f)

    private fun build(text: String, width: Int, size: Float, extra: Float = 0f): StaticLayout {
        // StaticLayout 畫的時候會用建立時的 TextPaint，所以每個字級各用一份
        val paint = TextPaint(textPaint).apply { textSize = size }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(extra, 1f)
            .build()
    }

    /** 把排好的 [sheet] 畫出來：每一塊先起霧蓋住原文，再寫上譯文。 */
    fun draw(canvas: Canvas, sheet: Sheet) {
        for (l in sheet.laid) {
            if (l.note) {
                drawNote(canvas, l)
                continue
            }
            drawFog(canvas, l, sheet)
            // 字可以畫到淡出的邊緣上（一行字上下的留白、逗號的尾巴），再外面才切掉
            val spill = COVER_PX + OverlayGeometry.fade(l.ink)
            boxRect.set(l.area)
            boxRect.inset(-spill, -spill)
            val v = l.vertical
            if (v != null) {
                canvas.save()
                canvas.clipRect(boxRect)
                drawVertical(canvas, v, l.ink?.text ?: OverlayPalette.ON_SURFACE)
                canvas.restore()
                continue
            }
            val layout = l.layout ?: continue
            // 字的顏色跟著原文；StaticLayout 用建立時的那支筆，畫之前把顏色換掉
            layout.paint.color = l.ink?.text ?: OverlayPalette.ON_SURFACE
            canvas.save()
            canvas.clipRect(boxRect)
            canvas.translate(l.area.left + if ((l.ink?.em ?: 0f) > 0f) 0f else pad.toFloat(), l.box.top + l.dy)
            layout.draw(canvas)
            canvas.restore()
        }
    }

    /**
     * 蓋住原文的那一塊霧。中間完全蓋住（比框大 [COVER_PX]，蓋掉字的邊緣），再往外淡出，看不到生硬的邊，也沒有外框。
     * 淡出的寬度跟著字的大小；不畫到別塊譯文上，不然別塊底下會被當成畫面變了。
     */
    private fun drawFog(canvas: Canvas, l: Laid, sheet: Sheet) {
        boxPaint.color = l.ink?.background ?: OverlayPalette.SURFACE
        boxPaint.shader = base(l.ink, l.box)?.let { sheet.shaders[it] }
        val fade = OverlayGeometry.fade(l.ink)
        canvas.save()
        boxRect.set(l.box)
        boxRect.inset(-COVER_PX - fade, -COVER_PX - fade)
        for (o in sheet.laid) {
            if (o === l) continue
            otherRect.set(o.box)
            otherRect.inset(-COVER_PX, -COVER_PX)
            if (RectF.intersects(otherRect, boxRect)) canvas.clipOutRect(otherRect)
        }
        // 一圈一圈接著畫，不重疊（疊很多層淡的顏色，誤差會累積成一條看得到的線）；關掉反鋸齒，圈和圈之間才不會有縫
        boxPaint.isAntiAlias = false
        for (d in fade downTo 1) {
            boxPaint.alpha = OverlayGeometry.fadeAlpha(d, fade)
            boxRect.set(l.box)
            boxRect.inset(-COVER_PX - d, -COVER_PX - d)
            otherRect.set(boxRect)
            otherRect.inset(1f, 1f)
            canvas.drawDoubleRoundRect(boxRect, corner + d, corner + d, otherRect, corner + d - 1, corner + d - 1, boxPaint)
        }
        boxPaint.isAntiAlias = true
        canvas.restore()
        boxPaint.alpha = 255
        boxRect.set(l.box)
        boxRect.inset(-COVER_PX, -COVER_PX)
        canvas.drawRoundRect(boxRect, corner, corner, boxPaint)
        boxPaint.shader = null
    }

    /** 直排：一格一個字，由右往左一欄一欄畫。 */
    private fun drawVertical(canvas: Canvas, v: Vertical, color: Int) {
        val g = v.grid
        verticalPaint.color = color
        verticalPaint.textSize = g.size
        val fm = verticalPaint.fontMetrics
        val lift = (fm.ascent + fm.descent) / 2f
        for ((i, cell) in v.cells.withIndex()) {
            val (col, row) = v.positions[i]
            if (col < 0) continue
            val cx = v.right - g.size / 2f - col * (g.size + g.gap)
            val cy = v.top + row * g.advance + g.advance / 2f
            // 兩位數字併成一格：太寬就壓扁一點
            val w = verticalPaint.measureText(cell)
            verticalPaint.textScaleX = if (cell.length > 1 && w > g.size * 0.95f) g.size * 0.95f / w else 1f
            canvas.drawText(cell, cx, cy - lift, verticalPaint)
        }
        verticalPaint.textScaleX = 1f
    }

    companion object {
        private const val COVER_PX = OverlayGeometry.COVER.toFloat()

        /** 只知道框高的字級，可能差幾倍。 */
        private const val BOX_SLACK = 1.15f

        /** 一行可以比框寬多少（字級的幾倍）。 */
        private const val WIDER = 0.12f

        /** 最後一行可以超出框多少（字級的幾倍）。 */
        private const val OVERFLOW = 0.12f

        /**
         * 把 [photo] 和疊好的譯文畫成一張新的圖（相機「存成圖片」）：和畫面上是同一套畫法、同一個 [dp]，
         * 所以存出來的就是看到的那一張。[photo] 不會被改動。要在背景執行緒呼叫（複製整張圖、排版都要時間）。
         */
        fun flatten(photo: Bitmap, items: List<OverlayItem>, dp: Float, windowAlpha: Float = 1f): Bitmap {
            val out = photo.copy(Bitmap.Config.ARGB_8888, true) ?: error("記憶體不足，沒辦法複製這張照片")
            val renderer = OverlayRenderer(dp)
            val canvas = Canvas(out)
            if (windowAlpha < 1f) canvas.saveLayerAlpha(null, (255 * windowAlpha).toInt())
            renderer.draw(canvas, renderer.lay(items))
            if (windowAlpha < 1f) canvas.restore()
            return out
        }

        private fun Rect.toBox() = Box(left, top, right, bottom)
    }
}
