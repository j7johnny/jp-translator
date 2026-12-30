package tw.jptranslator.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.hardware.input.InputManager
import android.text.TextPaint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager

/**
 * 把譯文畫在螢幕上對應的位置；[background] 不是 null 時先畫上暫停的畫面（按住翻譯）。
 * 譯文怎麼畫（起霧蓋住原文、用原文的字色寫上去、沒有外框、直排照直排）在 [OverlayRenderer]，和相機共用同一份；
 * 這裡只負責把它放到浮動視窗上，加上最上面那一行提示。
 * 用一般的 View 自己畫，避免在 Service 裡處理 Compose 的生命週期。
 */
@SuppressLint("ViewConstructor")
class ScreenOverlayView(context: Context) : View(context) {

    // 不能叫 density：TextPaint 自己有同名欄位，在 apply { } 裡會被它蓋掉
    private val dpScale = resources.displayMetrics.density
    private val renderer = OverlayRenderer(dpScale)
    private var sheet: OverlayRenderer.Sheet? = null
    private var background: Bitmap? = null
    private var hint: String = ""
    private val location = IntArray(2)
    private val hintRect = RectF()

    private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OverlayPalette.SCRIM }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OverlayPalette.ON_SCRIM
        textSize = 15f * dpScale
        textAlign = Paint.Align.CENTER
    }

    /** 只能在主執行緒呼叫。[background] 由呼叫端負責回收（換掉或清掉之後才能 recycle）。 */
    fun setContent(background: Bitmap?, items: List<OverlayItem>, hint: String = "") {
        this.background = background
        this.hint = hint
        sheet = renderer.lay(items)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        // 視窗不一定剛好從螢幕左上角開始（瀏海、系統列），換算成螢幕座標再畫
        getLocationOnScreen(location)
        canvas.save()
        canvas.translate(-location[0].toFloat(), -location[1].toFloat())
        background?.takeIf { !it.isRecycled }?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        sheet?.let { renderer.draw(canvas, it) }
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

    /** 視窗多不透明：不到 1 的話，底下的原文會透出來（取樣時要先扣掉，見 [tw.jptranslator.engine.vision.Veil]）。 */
    val windowAlpha: Float = if (!passThrough) 1f else runCatching {
        context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
    }.getOrDefault(0.8f).coerceIn(0.3f, 0.8f)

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
        alpha = windowAlpha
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
