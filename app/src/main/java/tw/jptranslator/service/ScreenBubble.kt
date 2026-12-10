package tw.jptranslator.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import tw.jptranslator.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * 浮動按鈕上顯示的進度：正在辨識文字（[ocr]），或這一輪要翻 [total] 句、翻好了 [done] 句。
 * 都沒有就是閒著，按鈕上不畫進度。
 */
data class BubbleProgress(val ocr: Boolean = false, val done: Int = 0, val total: Int = 0) {
    val idle: Boolean get() = !ocr && done >= total
    val remaining: Int get() = (total - done).coerceAtLeast(0)
}

/**
 * 螢幕翻譯的浮動按鈕（浮在其他 App 上面），只有一顆朱印「譯」。
 *
 * - 即時翻譯：點一下 → [onTap]（暫停／繼續）。
 * - 按住翻譯：按住 → [onHoldStart]，放開 → [onHoldEnd]。
 * - 拖曳：移動位置，放開會吸到最近的左邊或右邊。拖曳時畫面下方出現兩個目標：
 *   拖到「⇄」換成另一種方式（[onSwitchMode]），拖到「✕」結束（[onClose]）。不常用的操作藏在這裡，平常只有一顆按鈕。
 * - 外圈是進度：轉圈＝正在辨識文字；一圈慢慢填滿＝這一輪翻好幾句了，旁邊的小數字是還剩幾句。閒著時沒有外圈。
 *
 * 顏色：朱色＝待命／進行中，深朱＝按著，灰色＝暫停。
 */
@SuppressLint("ClickableViewAccessibility")
class ScreenBubble(
    private val context: Context,
    private val onHoldStart: () -> Unit,
    private val onHoldEnd: () -> Unit,
    private val onTap: () -> Unit,
    private val onSwitchMode: () -> Unit,
    private val onClose: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private var holdMode = false
    private var paused = false
    private var attached = false

    /** 按鈕吸在右邊（進度的小數字就放在左上角，朝畫面裡面）。 */
    private var onRight = true
    private var snap: ValueAnimator? = null

    /** 目前按鈕在螢幕上的位置（辨識文字時要避開它）。可以從任何執行緒讀。 */
    @Volatile
    var bounds: Rect = Rect()
        private set

    private val seal = SealView(context, density)

    private val root = FrameLayout(context).apply {
        addView(seal, FrameLayout.LayoutParams(dp(SIZE_DP), dp(SIZE_DP)))
        // 排版完成或移動之後，記下按鈕在螢幕上的位置
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateBounds() }
    }

    private val params = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // x、y 直接用整個螢幕的座標（和擷取到的畫面一致），不讓系統另外避開狀態列、瀏海
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }

    // ── 拖曳時出現在下方的兩個目標 ──

    private val switchTarget = Target(context, density, "⇄")
    private val closeTarget = Target(context, density, "✕")
    private var hovered: Target? = null
    private var targetsShown = false

    private val targets = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
        setPadding(dp(24), dp(16), dp(24), dp(8))
        background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(Color.argb(150, 0, 0, 0), Color.TRANSPARENT),
        )
        addView(switchTarget.view, LinearLayout.LayoutParams(dp(132), ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(closeTarget.view, LinearLayout.LayoutParams(dp(132), ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private val targetParams = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // 只是顯示用，手指的事件照樣給按鈕
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.BOTTOM or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }

    init {
        ViewCompat.addAccessibilityAction(seal, "換一種翻譯方式") { _, _ -> onSwitchMode(); true }
        ViewCompat.addAccessibilityAction(seal, "結束螢幕翻譯") { _, _ -> onClose(); true }
        refresh()
    }

    /** 按鈕可以放的範圍：整個螢幕扣掉狀態列、導覽列與瀏海。 */
    private fun safeArea(): Rect {
        val metrics = wm.maximumWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val b = metrics.bounds
        return Rect(insets.left, insets.top, b.width() - insets.right, b.height() - insets.bottom)
    }

    fun show(): Boolean {
        if (attached) return true
        val safe = safeArea()
        // 預設吸在右邊、中間偏下，單手按得到
        onRight = true
        params.x = edgeX(safe, true, dp(SIZE_DP))
        params.y = safe.top + (safe.height() * 0.55f).toInt()
        refresh()

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var down = false
        // 按下時的模式：按著的途中模式被切換，這次手勢仍照按下時的模式收尾
        var holdGesture = false
        seal.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snap?.cancel()
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    dragging = false
                    down = true
                    holdGesture = holdMode
                    setPressed(true)
                    if (holdGesture) onHoldStart()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!down) return@setOnTouchListener true
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    // 按住翻譯時手指難免會抖，要拖得比較遠才算是想移動按鈕
                    val slop = dp(if (holdGesture) 28 else 10)
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        if (holdGesture) onHoldEnd()
                        showTargets()
                    }
                    if (dragging) {
                        moveTo(startX + dx.toInt(), startY + dy.toInt())
                        updateHover(e.rawX, e.rawY)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!down) return@setOnTouchListener true
                    down = false
                    setPressed(false)
                    if (dragging) {
                        val chosen = if (e.actionMasked == MotionEvent.ACTION_UP) hovered else null
                        hideTargets()
                        when (chosen) {
                            closeTarget -> onClose()
                            switchTarget -> {
                                onSwitchMode()
                                snapToEdge(animate = true)
                            }
                            else -> snapToEdge(animate = true)
                        }
                    } else {
                        if (holdGesture) onHoldEnd()
                        else if (!holdMode && e.actionMasked == MotionEvent.ACTION_UP) onTap()
                    }
                    true
                }
                else -> false
            }
        }
        attached = runCatching { wm.addView(root, params) }.isSuccess
        return attached
    }

    private fun edgeX(safe: Rect, right: Boolean, width: Int): Int =
        if (right) safe.right - width - dp(EDGE_MARGIN_DP) else safe.left + dp(EDGE_MARGIN_DP)

    private fun moveTo(x: Int, y: Int) {
        val safe = safeArea()
        val w = root.width.takeIf { it > 0 } ?: dp(SIZE_DP)
        val h = root.height.takeIf { it > 0 } ?: dp(SIZE_DP)
        params.x = x.coerceIn(safe.left, (safe.right - w).coerceAtLeast(safe.left))
        params.y = y.coerceIn(safe.top, (safe.bottom - h).coerceAtLeast(safe.top))
        if (attached) runCatching { wm.updateViewLayout(root, params) }
        updateBounds()
    }

    /** 吸到比較近的左邊或右邊。[keepSide] 時留在原本那一邊（螢幕旋轉）。 */
    private fun snapToEdge(animate: Boolean, keepSide: Boolean = false) {
        snap?.cancel()
        val safe = safeArea()
        val w = root.width.takeIf { it > 0 } ?: dp(SIZE_DP)
        if (!keepSide) onRight = params.x + w / 2 > (safe.left + safe.right) / 2
        refresh()
        val toX = edgeX(safe, onRight, w)
        if (!animate || !attached) {
            moveTo(toX, params.y)
            return
        }
        val fromX = params.x
        snap = ValueAnimator.ofInt(fromX, toX).apply {
            duration = SNAP_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { moveTo(it.animatedValue as Int, params.y) }
            start()
        }
    }

    private fun updateBounds() {
        if (root.width > 0) bounds = Rect(params.x, params.y, params.x + root.width, params.y + root.height)
    }

    /** 螢幕旋轉後：還吸在原本那一邊，而且在畫面裡。 */
    fun keepOnScreen() {
        if (attached) snapToEdge(animate = false, keepSide = true)
    }

    private fun showTargets() {
        if (targetsShown) return
        val bottom = runCatching {
            wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        }.getOrDefault(0)
        targetParams.y = 0
        targets.setPadding(dp(24), dp(40), dp(24), bottom + dp(28))
        switchTarget.label.text = if (holdMode) "改成即時翻譯" else "改成按住翻譯"
        closeTarget.label.text = "結束"
        hovered = null
        switchTarget.setHot(false)
        closeTarget.setHot(false)
        targetsShown = runCatching { wm.addView(targets, targetParams) }.isSuccess
    }

    private fun hideTargets() {
        if (targetsShown) runCatching { wm.removeView(targets) }
        targetsShown = false
        hovered = null
    }

    /** 手指（帶著按鈕）靠近哪個目標，就把那個目標放大。 */
    private fun updateHover(rawX: Float, rawY: Float) {
        if (!targetsShown) return
        val near = listOf(switchTarget, closeTarget).firstOrNull { it.distanceTo(rawX, rawY) < dp(HOVER_DP) }
        if (near === hovered) return
        hovered?.setHot(false)
        near?.setHot(true)
        hovered = near
        if (near != null) seal.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun setPressed(pressed: Boolean) {
        seal.pressedNow = pressed
        root.alpha = if (pressed) 1f else ALPHA_IDLE
        seal.invalidate()
    }

    fun setMode(hold: Boolean) {
        holdMode = hold
        refresh()
    }

    /** 即時翻譯暫停中（按鈕變灰）。 */
    fun setPaused(value: Boolean) {
        paused = value
        refresh()
    }

    /** 顯示目前的進度（只能在主執行緒呼叫）。 */
    fun setProgress(p: BubbleProgress) {
        seal.setProgress(p)
    }

    private fun refresh() {
        val pausedNow = paused && !holdMode
        seal.paused = pausedNow
        seal.badgeOnLeft = onRight
        seal.contentDescription = when {
            holdMode -> "按住翻譯畫面。拖曳可以移動、換成即時翻譯或結束"
            pausedNow -> "即時翻譯已暫停，點一下繼續。拖曳可以移動、換成按住翻譯或結束"
            else -> "即時翻譯中，點一下暫停。拖曳可以移動、換成按住翻譯或結束"
        }
        seal.invalidate()
    }

    fun remove() {
        snap?.cancel()
        seal.setProgress(BubbleProgress())
        hideTargets()
        if (attached) {
            runCatching { wm.removeView(root) }
            attached = false
        }
    }

    /** 拖曳時下方的一個目標：一個圓（符號）＋下面一行字。 */
    private class Target(context: Context, private val density: Float, symbol: String) {
        private fun dp(v: Int) = (v * density).toInt()
        private val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(200, 22, 35, 61))
            setStroke(dp(2), COLOR_PAPER)
        }
        val icon = TextView(context).apply {
            text = symbol
            gravity = Gravity.CENTER
            setTextColor(COLOR_PAPER)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
            background = circle
        }
        val label = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // 靠近時圓圈會放大，不要被切掉
            clipChildren = false
            clipToPadding = false
            addView(icon, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(
                label,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6)
                },
            )
        }
        private val loc = IntArray(2)

        fun setHot(hot: Boolean) {
            icon.animate().scaleX(if (hot) 1.25f else 1f).scaleY(if (hot) 1.25f else 1f).setDuration(120).start()
            circle.setColor(if (hot) COLOR_IDLE else Color.argb(200, 22, 35, 61))
        }

        /** 螢幕上的一點到這個目標圓心的距離。 */
        fun distanceTo(x: Float, y: Float): Float {
            if (icon.width == 0) return Float.MAX_VALUE
            icon.getLocationOnScreen(loc)
            return hypot(x - (loc[0] + icon.width / 2f), y - (loc[1] + icon.height / 2f))
        }
    }

    /**
     * 按鈕本體：一顆朱印「譯」，外面一圈進度。
     * 轉圈＝辨識文字中；一圈慢慢填滿＝翻好幾句了（還在翻時有一小段亮光繞著跑，表示有在動）；
     * 小圓裡的數字＝還剩幾句。
     */
    internal class SealView(context: Context, private val density: Float) : View(context) {
        private fun px(v: Float) = v * density

        var paused = false
        var pressedNow = false

        /** 剩幾句的小數字放在左上（按鈕吸在右邊時）或右上。 */
        var badgeOnLeft = true

        private var progress = BubbleProgress()
        private var phase = 0f
        private val spin = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = SPIN_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
        }

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(2f)
            color = COLOR_PAPER
        }
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(RING_DP)
            color = Color.argb(90, 0, 0, 0)
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(RING_DP)
            strokeCap = Paint.Cap.ROUND
            color = COLOR_GOLD
        }
        private val comet = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(RING_DP)
            strokeCap = Paint.Cap.ROUND
            color = Color.argb(170, 255, 248, 238)
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_PAPER
            textAlign = Paint.Align.CENTER
            // 像一顆朱印：明體的字。字型載不到就用系統的粗體
            typeface = runCatching { ResourcesCompat.getFont(context, R.font.noto_serif_tc_black) }.getOrNull()
                ?: Typeface.DEFAULT_BOLD
        }
        private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_INK }
        private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = px(10.5f)
        }
        private val arc = RectF()

        fun setProgress(p: BubbleProgress) {
            if (p == progress) return
            progress = p
            if (p.idle) spin.cancel() else if (!spin.isStarted) spin.start()
            invalidate()
        }

        override fun onDetachedFromWindow() {
            spin.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val ringR = min(width, height) / 2f - px(RING_DP) / 2f - px(1f)
            val r = ringR - px(RING_DP) / 2f - px(1.5f)

            fill.color = when {
                pressedNow -> COLOR_PRESSED
                paused -> COLOR_PAUSED
                else -> COLOR_IDLE
            }
            canvas.drawCircle(cx, cy, r, fill)
            canvas.drawCircle(cx, cy, r - px(1f), border)

            val label = if (paused) "暫停" else "譯"
            text.textSize = if (paused) px(13f) else px(21f)
            canvas.drawText(label, cx, cy - (text.descent() + text.ascent()) / 2f, text)

            val p = progress
            if (paused || p.idle) return
            arc.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
            canvas.drawCircle(cx, cy, ringR, track)
            if (p.ocr) {
                // 辨識文字中：一段弧一直轉
                canvas.drawArc(arc, phase - 90f, 100f, false, ring)
            } else if (p.total > 0) {
                // 翻好的比例填滿一圈；剩下的那段有一小段亮光繞著跑，表示還在翻
                val sweep = 360f * p.done / p.total
                if (sweep > 0f) canvas.drawArc(arc, -90f, sweep, false, ring)
                val rest = 360f - sweep
                if (rest > 24f) canvas.drawArc(arc, -90f + sweep + (phase / 360f) * (rest - 18f), 18f, false, comet)
                drawBadge(canvas, p.remaining)
            }
        }

        private fun drawBadge(canvas: Canvas, n: Int) {
            if (n <= 0) return
            val br = px(8.5f)
            val bx = if (badgeOnLeft) br + px(0.5f) else width - br - px(0.5f)
            val by = br + px(0.5f)
            canvas.drawCircle(bx, by, br, badgeFill)
            val s = if (n > 99) "99" else n.toString()
            canvas.drawText(s, bx, by - (badgeText.descent() + badgeText.ascent()) / 2f, badgeText)
        }
    }

    companion object {
        /** 按鈕（含外圈）的大小。 */
        private const val SIZE_DP = 60
        private const val RING_DP = 3.5f
        private const val EDGE_MARGIN_DP = 4
        private const val HOVER_DP = 64
        private const val SNAP_MS = 220L
        private const val SPIN_MS = 1100L
        private const val ALPHA_IDLE = 0.85f

        // 和 App 裡「進行中」的朱色一致
        private val COLOR_IDLE = Color.rgb(194, 59, 34)
        private val COLOR_PAPER = Color.rgb(255, 248, 238)
        private val COLOR_PRESSED = Color.rgb(122, 31, 16)
        private val COLOR_PAUSED = Color.rgb(104, 102, 98)
        private val COLOR_GOLD = Color.rgb(233, 184, 91)
        private val COLOR_INK = Color.rgb(22, 35, 61)
    }
}
