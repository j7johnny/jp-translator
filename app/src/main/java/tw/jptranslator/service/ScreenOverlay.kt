package tw.jptranslator.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import tw.jptranslator.engine.vision.Fog
import tw.jptranslator.engine.vision.ScreenLiveTracker
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.engine.vision.VerticalText

/**
 * 畫在螢幕上的一塊譯文。座標是整個螢幕的像素座標（和擷取到的畫面相同）。
 * [ink] 是原文的樣子：譯文用模糊過的原背景（純色的就用同樣的底色）蓋住原文、用同樣顏色的字寫上去，原文直排的話譯文也直排；
 * 不知道就用米白底黑字橫排。
 */
data class OverlayItem(val box: Rect, val text: String, val ink: TextInk? = null)

/**
 * 把譯文畫在螢幕上對應的位置；[background] 不是 null 時先畫上暫停的畫面（按住翻譯）。
 * 和系統「畫圈搜尋」的翻譯一樣，原文的地方起一層霧（模糊過的背景，邊緣淡出）再用原文的字色寫上譯文，不另外加框。
 * 用一般的 View 自己畫，避免在 Service 裡處理 Compose 的生命週期。
 */
@SuppressLint("ViewConstructor")
class ScreenOverlayView(context: Context) : View(context) {

    /** 排好的一塊譯文：橫排用 [layout]（往下移 [dy] 置中），直排用 [vertical]。 */
    private class Laid(val box: Rect, val layout: StaticLayout?, val dy: Float, val ink: TextInk?, val vertical: Vertical? = null)

    /** 直排：每一格的字和位置（第幾欄、第幾格），整組欄的右上角在 [right]、[top]。 */
    private class Vertical(
        val cells: List<String>,
        val positions: List<Pair<Int, Int>>,
        val grid: VerticalText.Grid,
        val right: Float,
        val top: Float,
    )

    /** 排版結果的快取：按住翻譯時每翻好一塊就會重畫一次，已經排過的不用重排。 */
    private data class FitKey(val text: String, val width: Int, val height: Int, val maxSize: Int)

    private var fitted: Map<FitKey, StaticLayout> = emptyMap()

    // 不能叫 density：TextPaint 自己有同名欄位，在 apply { } 裡會被它蓋掉
    private val dpScale = resources.displayMetrics.density
    private var laid: List<Laid> = emptyList()
    private var background: Bitmap? = null
    private var hint: String = ""
    private val location = IntArray(2)
    private val boxRect = RectF()
    private val hintRect = RectF()

    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** 每一塊霧放大來畫的筆刷：同一塊譯文重畫時不用重做。 */
    private var shaders: Map<Fog, BitmapShader> = emptyMap()
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK_DEFAULT
        // 和一般 App 的內文差不多粗，比粗體自然
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
    }
    private val verticalPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        textAlign = Paint.Align.CENTER
    }
    private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(225, 22, 35, 61) }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 15f * dpScale
        textAlign = Paint.Align.CENTER
    }

    /** 只能在主執行緒呼叫。[background] 由呼叫端負責回收（換掉或清掉之後才能 recycle）。 */
    fun setContent(background: Bitmap?, items: List<OverlayItem>, hint: String = "") {
        this.background = background
        this.hint = hint
        val pad = (2 * dpScale).toInt()
        val next = HashMap<FitKey, StaticLayout>()
        laid = items.map { item ->
            val w = (item.box.width() - pad * 2).coerceAtLeast(8)
            // 原文的字有多大：譯文最大就到差不多那麼大（短的譯文不會放得比原文大很多）
            val original = item.ink?.size ?: 0
            val maxSize = if (original > 0) (original * ORIGINAL_SIZE_RATIO).toInt() else (MAX_SIZE_DP * dpScale).toInt()
            // 原文直排（漫畫的對話框）：譯文也直排，由右往左
            if (item.ink?.vertical == true) return@map layVertical(item, pad.toFloat(), maxSize.toFloat())
            val key = FitKey(item.text, w, item.box.height(), maxSize)
            val layout = fitted[key] ?: fit(item.text, w, item.box.height(), maxSize.toFloat())
            next[key] = layout
            Laid(item.box, layout, ((item.box.height() - layout.height) / 2f).coerceAtLeast(0f), item.ink)
        }
        fitted = next
        shaders = items.mapNotNull { it.ink?.fog }.associateWith { shaders[it] ?: shaderOf(it) }
        invalidate()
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

    /**
     * 蓋住原文的那一塊霧。中間完全蓋住（比框大 [COVER_PX]，蓋掉字的邊緣），再往外淡出，看不到生硬的邊。
     * 淡出的寬度跟著字的大小；不畫到別塊譯文上，不然別塊底下會被當成畫面變了。
     */
    private fun drawFog(canvas: Canvas, l: Laid) {
        boxPaint.color = l.ink?.background ?: PAPER_DEFAULT
        boxPaint.shader = l.ink?.fog?.let { shaders[it] }
        val fade = ScreenLiveTracker.edge(l.ink) - ScreenLiveTracker.MASK_MARGIN
        val radius = 3 * dpScale
        canvas.save()
        boxRect.set(l.box)
        boxRect.inset(-COVER_PX - fade, -COVER_PX - fade)
        for (o in laid) {
            if (o === l) continue
            hintRect.set(o.box)
            hintRect.inset(-COVER_PX, -COVER_PX)
            if (RectF.intersects(hintRect, boxRect)) canvas.clipOutRect(hintRect)
        }
        // 一圈一圈接著畫，不重疊（疊很多層淡的顏色，誤差會累積成一條看得到的線）；關掉反鋸齒，圈和圈之間才不會有縫
        boxPaint.isAntiAlias = false
        for (d in fade downTo 1) {
            val t = 1f - d / (fade + 1f)
            boxPaint.alpha = (255 * t * t * (3 - 2 * t)).toInt()
            boxRect.set(l.box)
            boxRect.inset(-COVER_PX - d, -COVER_PX - d)
            hintRect.set(boxRect)
            hintRect.inset(1f, 1f)
            canvas.drawDoubleRoundRect(boxRect, radius + d, radius + d, hintRect, radius + d - 1, radius + d - 1, boxPaint)
        }
        boxPaint.isAntiAlias = true
        canvas.restore()
        boxPaint.alpha = 255
        boxRect.set(l.box)
        boxRect.inset(-COVER_PX, -COVER_PX)
        canvas.drawRoundRect(boxRect, radius, radius, boxPaint)
        boxPaint.shader = null
    }

    private fun layVertical(item: OverlayItem, pad: Float, maxSize: Float): Laid {
        val cells = VerticalText.cells(item.text)
        val w = (item.box.width() - pad * 2).coerceAtLeast(8f)
        val h = (item.box.height() - pad * 2).coerceAtLeast(8f)
        val grid = VerticalText.fit(cells, w, h, 7f * dpScale, maxSize)
        val positions = VerticalText.positions(cells, grid.rows)
        // 整組欄在框裡左右置中；最長的那一欄上下置中
        val longest = (positions.maxOfOrNull { it.second } ?: 0) + 1
        // 放不下時（用最小的字還是太寬）靠右對齊：直排從右邊開始讀，開頭不能被切掉
        val right = minOf(item.box.left + pad + (w + grid.width) / 2f, item.box.right - pad)
        val top = item.box.top + pad + ((h - longest * grid.advance) / 2f).coerceAtLeast(0f)
        return Laid(item.box, null, 0f, item.ink, Vertical(cells, positions, grid, right, top))
    }

    /** 找出放得進框裡、又不超過 [maxSize] 的最大字級。 */
    private fun fit(text: String, width: Int, height: Int, maxSize: Float): StaticLayout {
        var lo = 7f * dpScale
        var hi = maxSize.coerceAtMost(height.toFloat()).coerceAtLeast(lo)
        var best = build(text, width, lo)
        repeat(6) {
            val mid = (lo + hi) / 2
            val l = build(text, width, mid)
            if (l.height <= height) {
                best = l
                lo = mid
            } else {
                hi = mid
            }
        }
        return best
    }

    private fun build(text: String, width: Int, size: Float): StaticLayout {
        // StaticLayout 畫的時候會用建立時的 TextPaint，所以每個字級各用一份
        val paint = TextPaint(textPaint).apply { textSize = size }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .build()
    }

    override fun onDraw(canvas: Canvas) {
        // 視窗不一定剛好從螢幕左上角開始（瀏海、系統列），換算成螢幕座標再畫
        getLocationOnScreen(location)
        canvas.save()
        canvas.translate(-location[0].toFloat(), -location[1].toFloat())
        background?.takeIf { !it.isRecycled }?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        val pad = 2 * dpScale
        for (l in laid) {
            drawFog(canvas, l)
            boxRect.set(l.box)
            boxRect.inset(-COVER_PX, -COVER_PX)
            val v = l.vertical
            if (v != null) {
                canvas.save()
                canvas.clipRect(boxRect)
                drawVertical(canvas, v, l.ink?.text ?: INK_DEFAULT)
                canvas.restore()
                continue
            }
            val layout = l.layout ?: continue
            // 字的顏色跟著原文；StaticLayout 用建立時的那支筆，畫之前把顏色換掉
            layout.paint.color = l.ink?.text ?: INK_DEFAULT
            canvas.save()
            canvas.clipRect(boxRect)
            canvas.translate(l.box.left + pad, l.box.top + l.dy)
            layout.draw(canvas)
            canvas.restore()
        }
        canvas.restore()

        if (hint.isNotEmpty()) {
            val cx = width / 2f
            val top = 56 * dpScale
            val w = hintPaint.measureText(hint)
            val padX = 16 * dpScale
            val h = 36 * dpScale
            hintRect.set(cx - w / 2 - padX, top, cx + w / 2 + padX, top + h)
            canvas.drawRoundRect(hintRect, h / 2, h / 2, hintBgPaint)
            val fm = hintPaint.fontMetrics
            canvas.drawText(hint, cx, top + h / 2 - (fm.ascent + fm.descent) / 2, hintPaint)
        }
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

    private companion object {
        /** 不知道原文多大時，譯文最大的字級（dp）。 */
        const val MAX_SIZE_DP = 36f

        /** 原文一行的高度裡，字本身大約佔多少（辨識到的框比字大一點點）。 */
        const val ORIGINAL_SIZE_RATIO = 0.85f
        val COVER_PX = (ScreenLiveTracker.MASK_MARGIN - 1).toFloat()
        val PAPER_DEFAULT = Color.rgb(253, 250, 242)
        val INK_DEFAULT = Color.rgb(24, 20, 16)
    }
}

/**
 * 蓋滿整個螢幕、浮在其他 App 上面的視窗，裡面是一個 [ScreenOverlayView]。
 *
 * - [passThrough] = true（即時翻譯）：觸控會穿透到底下的 App。Android 12 起規定這種視窗
 *   不能太不透明（最多 80%），否則底下的 App 會收不到觸控。
 * - [passThrough] = false（按住翻譯的暫停畫面）：完全不透明，自己接收觸控；
 *   [onTouched] 在使用者碰到它時呼叫（萬一暫停畫面沒有正常關掉，點一下就能關）。
 */
@SuppressLint("ClickableViewAccessibility")
class ScreenOverlayWindow(
    private val context: Context,
    private val passThrough: Boolean,
    private val onTouched: () -> Unit = {},
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    val view = ScreenOverlayView(context)
    var attached = false
        private set

    private val params = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (passThrough) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0),
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        // 蓋到狀態列與導覽列底下，座標才會和擷取到的整個螢幕一致
        fitInsetsTypes = 0
        if (passThrough) {
            val max = runCatching {
                context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
            }.getOrDefault(0.8f)
            alpha = max.coerceIn(0.3f, 0.8f)
        }
    }

    init {
        if (!passThrough) {
            view.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_DOWN) onTouched()
                true
            }
        }
    }

    /** 加到螢幕上（已經加過就什麼都不做）。回傳是否成功。 */
    fun show(): Boolean {
        if (!attached) attached = runCatching { wm.addView(view, params) }.isSuccess
        return attached
    }

    fun hide() {
        if (attached) {
            runCatching { wm.removeView(view) }
            attached = false
        }
        view.setContent(null, emptyList())
    }
}
