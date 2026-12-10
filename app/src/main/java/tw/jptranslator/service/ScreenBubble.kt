package tw.jptranslator.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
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
import tw.jptranslator.core.ScreenMode
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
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
 * 螢幕翻譯的浮動按鈕（浮在其他 App 上面）：一顆朱印「譯」，平常坐在螢幕左邊或右邊的底座上。
 *
 * - 點一下 → [onTap]（即時翻譯：暫停／繼續；點一下翻譯：翻目前的畫面，再點一下清掉）。
 * - 按住（按住翻譯、點一下＋按住）→ [onHoldStart]，放開 → [onHoldEnd]。
 * - 叫出選單（換翻譯方式、結束）：往畫面內側甩一下；即時、點一下翻譯時也可以長按。
 * - 拖曳：移動位置；拖曳時兩邊出現可以停靠的底座，放開會吸到比較近的那一邊；下方出現 ✕，拖到上面就結束。
 * - [onPress]：手指一碰到按鈕就呼叫（點一下＋按住時，先把上一次點一下的譯文收掉）。
 * - 外圈是進度：轉圈＝正在辨識文字；一圈慢慢填滿＝這一輪翻好幾句了，旁邊的小數字是還剩幾句。閒著時沒有外圈。
 */
@SuppressLint("ClickableViewAccessibility")
class ScreenBubble(
    private val context: Context,
    private val onPress: () -> Unit,
    private val onHoldStart: () -> Unit,
    private val onHoldEnd: () -> Unit,
    private val onTap: () -> Unit,
    private val onModeChosen: (ScreenMode) -> Unit,
    private val onClose: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private fun dp(v: Float) = v * density
    private val handler = Handler(Looper.getMainLooper())

    private var mode = ScreenMode.LIVE
    private var paused = false
    private var attached = false

    /** 按鈕吸在右邊（進度的小數字就放在朝畫面裡面的那一邊）。 */
    private var onRight = true
    private var snap: ValueAnimator? = null

    /** 目前按鈕在螢幕上的位置（辨識文字時要避開它）。可以從任何執行緒讀。 */
    @Volatile
    var bounds: Rect = Rect()
        private set

    /** 正在拖曳、吸過去、或選單開著：畫面上有我們自己的提示、暗下來的底。 */
    @Volatile
    private var showingUi = false

    @Volatile
    private var uiGoneAt = 0L
    private var dragging = false

    /**
     * 拖曳、選單這些畫面上的提示還在（或剛收起來、還沒從螢幕上消失）：這時擷取到的畫面不能拿來比對、辨識。
     * 可以從任何執行緒讀。
     */
    fun busy(now: Long = SystemClock.uptimeMillis()): Boolean = showingUi || now - uiGoneAt < QUIET_AFTER_MS

    private fun updateBusy() {
        val now = dragging || layer.visibility == View.VISIBLE || menu != null || snap?.isRunning == true
        if (showingUi && !now) uiGoneAt = SystemClock.uptimeMillis()
        showingUi = now
    }

    private val seal = SealView(context, density)

    private val params = WindowManager.LayoutParams(
        dp(SealView.WIDTH_DP),
        dp(SealView.HEIGHT_DP),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // x、y 直接用整個螢幕的座標（和擷取到的畫面一致），不讓系統另外避開狀態列、瀏海
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }

    // ── 拖曳時的提示（兩邊的底座、下方的 ✕）：放在按鈕底下的一層，平常隱藏 ──

    private val layer = DragLayerView(context, density).apply { visibility = View.INVISIBLE }
    private var layerAttached = false
    private val layerParams = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // 只是顯示用：手指的事件照樣給按鈕，也不擋住底下的 App
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
        // 萬一沒有隱藏好，也不會擋住底下 App 的觸控（Android 12 起太不透明的浮動視窗會擋）
        alpha = runCatching {
            context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        }.getOrDefault(0.8f).coerceIn(0.3f, 0.8f)
    }
    private var hotClose = false

    // ── 選單 ──

    private var menu: View? = null

    init {
        ViewCompat.addAccessibilityAction(seal, "選擇翻譯方式") { _, _ -> showMenu(); true }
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
        params.x = edgeX(safe, true)
        params.y = safe.top + (safe.height() * 0.55f).toInt()
        seal.docked = true
        seal.holderAlpha = 1f
        refresh()
        seal.setOnTouchListener(Gestures())
        // 提示層先加，按鈕才會在它上面
        layerAttached = runCatching { wm.addView(layer, layerParams) }.isSuccess
        attached = runCatching { wm.addView(seal, params) }.isSuccess
        updateBounds()
        return attached
    }

    /** 手指在按鈕上的各種動作。 */
    private inner class Gestures : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var downAt = 0L
        private var startX = 0
        private var startY = 0
        private var down = false
        private var dragging = false
        private var dragAt = 0L

        /** 按下時已經坐在底座上（甩一下才會叫出選單）。 */
        private var dockedAtDown = false

        /** 這次按下時的模式：按著的途中模式被切換，這次手勢仍照按下時的模式收尾。 */
        private var gestureMode = ScreenMode.LIVE
        private var holding = false
        private var menuOpened = false

        /** 最近幾個點（時間、x），算甩的速度。 */
        private val times = LongArray(SAMPLES)
        private val xs = FloatArray(SAMPLES)
        private var samples = 0

        private val longPress = Runnable {
            if (down && !dragging) {
                menuOpened = true
                seal.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                setPressed(false)
                showMenu()
            }
        }
        private val holdStart = Runnable {
            if (down && !dragging) {
                holding = true
                onHoldStart()
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 還在吸過去的途中就又按下去：直接吸到底，從底座上開始
                    snap?.end()
                    dismissMenu()
                    downX = e.rawX
                    downY = e.rawY
                    downAt = e.eventTime
                    startX = params.x
                    startY = params.y
                    down = true
                    dragging = false
                    holding = false
                    menuOpened = false
                    dockedAtDown = seal.docked
                    gestureMode = mode
                    samples = 0
                    addSample(e)
                    setPressed(true)
                    onPress()
                    when (gestureMode) {
                        // 按住翻譯：一按下就暫停畫面
                        ScreenMode.HOLD -> {
                            holding = true
                            onHoldStart()
                        }
                        // 點一下＋按住：按一下下就放開是「點一下」，按久一點才暫停畫面
                        ScreenMode.TAP_HOLD -> handler.postDelayed(holdStart, HOLD_DELAY_MS)
                        else -> handler.postDelayed(longPress, LONG_PRESS_MS)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!down || menuOpened) return true
                    addSample(e)
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    // 按住翻譯時手指難免會抖，要拖得比較遠才算是想移動按鈕
                    val slop = dp(if (holding) 28 else 10)
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        this@ScreenBubble.dragging = true
                        updateBusy()
                        dragAt = SystemClock.uptimeMillis()
                        cancelPending()
                        if (holding) {
                            holding = false
                            onHoldEnd()
                        }
                        setDocked(false)
                    }
                    if (dragging) {
                        moveTo(startX + dx.toInt(), startY + dy.toInt())
                        // 很快甩一下的話不用顯示提示，免得閃一下
                        if (SystemClock.uptimeMillis() - dragAt > SHOW_LAYER_AFTER_MS) showLayer(e.rawX, e.rawY)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!down) return true
                    down = false
                    cancelPending()
                    setPressed(false)
                    this@ScreenBubble.dragging = false
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    if (up) addSample(e)
                    when {
                        dragging -> {
                            val close = up && hotClose
                            val flick = up && dockedAtDown && isInwardFlick(e)
                            hideLayer()
                            when {
                                close -> onClose()
                                flick -> {
                                    snapToEdge(animate = true, keepSide = true)
                                    seal.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    showMenu()
                                }
                                else -> snapToEdge(animate = true)
                            }
                        }
                        menuOpened -> {}
                        holding -> {
                            holding = false
                            onHoldEnd()
                        }
                        up -> onTap()
                    }
                }
            }
            return true
        }

        private fun cancelPending() {
            handler.removeCallbacks(longPress)
            handler.removeCallbacks(holdStart)
        }

        private fun addSample(e: MotionEvent) {
            val i = samples % SAMPLES
            // 用事件發生的時間（不是處理的時間），速度才準
            times[i] = e.eventTime
            xs[i] = e.rawX
            samples++
        }

        /** 從底座往畫面內側很快地甩了一下（不是慢慢拖）。 */
        private fun isInwardFlick(e: MotionEvent): Boolean {
            val now = e.eventTime
            if (now - downAt > FLICK_MAX_MS) return false
            val inward = if (onRight) downX - e.rawX else e.rawX - downX
            if (inward < dp(FLICK_MIN_DP) || inward < abs(e.rawY - downY) * 1.2f) return false
            // 很快地甩到另一邊去：是要換邊，不是叫選單
            if (inward > dp(FLICK_MAX_DP)) return false
            // 最近一小段時間的速度（每毫秒幾 dp）
            val n = min(samples, SAMPLES)
            var oldest = (samples - 1) % SAMPLES
            for (k in 1 until n) {
                val i = (samples - 1 - k) % SAMPLES
                if (now - times[i] > VELOCITY_WINDOW_MS) break
                oldest = i
            }
            val last = (samples - 1) % SAMPLES
            val dt = (times[last] - times[oldest]).coerceAtLeast(1)
            val v = (xs[last] - xs[oldest]) / dt / density * (if (onRight) -1 else 1)
            return v >= FLICK_DP_PER_MS
        }
    }

    private fun edgeX(safe: Rect, right: Boolean): Int =
        if (right) safe.right - dp(SealView.WIDTH_DP) else safe.left

    private fun moveTo(x: Int, y: Int) {
        val safe = safeArea()
        val w = dp(SealView.WIDTH_DP)
        val h = dp(SealView.HEIGHT_DP)
        params.x = x.coerceIn(safe.left, (safe.right - w).coerceAtLeast(safe.left))
        params.y = y.coerceIn(safe.top, (safe.bottom - h).coerceAtLeast(safe.top))
        if (attached) runCatching { wm.updateViewLayout(seal, params) }
        updateBounds()
    }

    /** 吸到比較近的左邊或右邊的底座。[keepSide] 時留在原本那一邊（螢幕旋轉、甩一下叫出選單）。 */
    private fun snapToEdge(animate: Boolean, keepSide: Boolean = false) {
        snap?.cancel()
        val safe = safeArea()
        val w = dp(SealView.WIDTH_DP)
        if (!keepSide) onRight = params.x + w / 2 > (safe.left + safe.right) / 2
        refresh()
        val toX = edgeX(safe, onRight)
        if (!animate || !attached) {
            moveTo(toX, params.y)
            setDocked(true, animate = false)
            updateBusy()
            return
        }
        val fromX = params.x
        snap = ValueAnimator.ofInt(fromX, toX).apply {
            duration = SNAP_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                moveTo(it.animatedValue as Int, params.y)
                // 快到底座時底座浮出來
                if (it.animatedFraction > 0.6f) setDocked(true)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    // 被取消（又按下去）時也會走到這裡
                    setDocked(true)
                    updateBusy()
                }
            })
            start()
        }
        updateBusy()
    }

    /** 坐在底座上（[docked]）時畫出底座，拖曳時收起來。 */
    private fun setDocked(docked: Boolean, animate: Boolean = true) {
        if (seal.docked == docked) return
        seal.docked = docked
        if (!docked || !animate) {
            seal.holderAlpha = if (docked) 1f else 0f
            seal.invalidate()
            return
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = HOLDER_FADE_MS
            addUpdateListener {
                seal.holderAlpha = it.animatedValue as Float
                seal.invalidate()
            }
            start()
        }
    }

    private fun updateBounds() {
        bounds = Rect(params.x, params.y, params.x + dp(SealView.WIDTH_DP), params.y + dp(SealView.HEIGHT_DP))
    }

    /** 螢幕旋轉後：還吸在原本那一邊，而且在畫面裡。 */
    fun keepOnScreen() {
        if (attached) snapToEdge(animate = false, keepSide = true)
        if (menu != null) dismissMenu()
    }

    // ── 拖曳時的提示 ──

    private fun showLayer(rawX: Float, rawY: Float) {
        if (!layerAttached) return
        val safe = safeArea()
        val nav = runCatching {
            wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        }.getOrDefault(0)
        val cy = params.y + dp(SealView.HEIGHT_DP) / 2f
        val nearRight = params.x + dp(SealView.WIDTH_DP) / 2 > (safe.left + safe.right) / 2
        val screen = wm.maximumWindowMetrics.bounds
        val closeX = screen.width() / 2f
        val closeY = screen.height() - nav - dp(64f)
        val hot = hypot(rawX - closeX, rawY - closeY) < dp(HOVER_DP)
        if (hot && !hotClose) seal.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        hotClose = hot
        layer.set(safe, cy, nearRight, closeX, closeY, hot)
        layer.visibility = View.VISIBLE
        updateBusy()
    }

    private fun hideLayer() {
        hotClose = false
        layer.visibility = View.INVISIBLE
        updateBusy()
    }

    // ── 選單 ──

    /** 在按鈕旁邊（朝畫面內側）叫出選單：換翻譯方式、結束。 */
    fun showMenu() {
        if (menu != null || !attached) return
        val safe = safeArea()
        val screen = wm.maximumWindowMetrics.bounds
        val gap = dp(8)
        // 寬度固定（窄的螢幕、字放大時縮一點），說明太長就換行
        val card = menuCard(context, density, mode, maxWidth = screen.width() - gap * 2) { choice ->
            dismissMenu()
            if (choice == null) onClose() else if (choice != mode) onModeChosen(choice)
        }
        val scrim = object : FrameLayout(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                // 點選單外面：收起來
                if (event.actionMasked == MotionEvent.ACTION_DOWN) dismissMenu()
                return true
            }
        }.apply { setBackgroundColor(Color.argb(70, 0, 0, 0)) }
        val w = card.measuredWidth
        val h = card.measuredHeight
        val x = if (onRight) params.x - w - gap else params.x + dp(SealView.WIDTH_DP) + gap
        val cy = params.y + dp(SealView.HEIGHT_DP) / 2
        val y = (cy - h / 2).coerceIn(safe.top + gap, (safe.bottom - h - gap).coerceAtLeast(safe.top + gap))
        scrim.addView(card, FrameLayout.LayoutParams(w, h).apply {
            leftMargin = x.coerceIn(gap, (screen.width() - w - gap).coerceAtLeast(gap))
            topMargin = y
        })
        val p = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
        if (runCatching { wm.addView(scrim, p) }.isFailure) return
        menu = scrim
        updateBusy()
        card.alpha = 0f
        card.translationX = dp(if (onRight) 16f else -16f)
        card.animate().alpha(1f).translationX(0f).setDuration(MENU_ANIM_MS).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun dismissMenu() {
        val m = menu ?: return
        menu = null
        runCatching { wm.removeView(m) }
        updateBusy()
    }

    private fun setPressed(pressed: Boolean) {
        seal.pressedNow = pressed
        seal.alpha = if (pressed) 1f else ALPHA_IDLE
        seal.invalidate()
    }

    fun setMode(value: ScreenMode) {
        mode = value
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
        val pausedNow = paused && mode == ScreenMode.LIVE
        seal.paused = pausedNow
        seal.onRight = onRight
        seal.alpha = if (seal.pressedNow) 1f else ALPHA_IDLE
        val more = "往畫面內側甩一下可以換翻譯方式或結束；拖曳可以移動"
        seal.contentDescription = when (mode) {
            ScreenMode.LIVE -> if (pausedNow) "即時翻譯已暫停，點一下繼續。$more" else "即時翻譯中，點一下暫停。$more"
            ScreenMode.TAP -> "點一下翻譯目前的畫面，再點一下收起譯文。$more"
            ScreenMode.HOLD -> "按住翻譯畫面，放開收起。$more"
            ScreenMode.TAP_HOLD -> "點一下翻譯目前的畫面；按住暫停畫面看譯文。$more"
        }
        seal.invalidate()
    }

    fun remove() {
        snap?.cancel()
        handler.removeCallbacksAndMessages(null)
        dismissMenu()
        seal.setProgress(BubbleProgress())
        hideLayer()
        if (layerAttached) {
            runCatching { wm.removeView(layer) }
            layerAttached = false
        }
        if (attached) {
            runCatching { wm.removeView(seal) }
            attached = false
        }
    }

    /**
     * 按鈕本體：一顆朱印「譯」，外面一圈進度；坐在螢幕邊上時，後面有一個貼著邊的底座（[docked]）。
     * 轉圈＝辨識文字中；一圈慢慢填滿＝翻好幾句了（還在翻時有一小段亮光繞著跑，表示有在動）；
     * 小圓裡的數字＝還剩幾句。
     */
    internal class SealView(context: Context, private val density: Float) : View(context) {
        private fun px(v: Float) = v * density

        var paused = false
        var pressedNow = false

        /** 吸在右邊：底座貼右邊，剩幾句的小數字放在左上（朝畫面裡面）。 */
        var onRight = true

        /** 坐在底座上；[holderAlpha] 是底座浮出來的程度（0～1）。 */
        var docked = true
        var holderAlpha = 1f

        private var progress = BubbleProgress()
        internal var phase = 0f
        internal val spin: ValueAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = SPIN_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
        }

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val holder = Paint(Paint.ANTI_ALIAS_FLAG)
        private val holderRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(1.2f)
        }
        private val holderPath = Path()
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(2f)
            color = COLOR_PAPER
        }
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(RING_DP)
            color = Color.argb(110, 0, 0, 0)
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
        private val badgeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(1.2f)
            color = COLOR_GOLD
        }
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
            val cy = height / 2f
            val fromEdge = px(EDGE_GAP_DP + SEAL_DP / 2f)
            val cx = if (onRight) width - fromEdge else fromEdge
            val ringR = px(SEAL_DP / 2f) - px(RING_DP) / 2f - px(1f)
            val r = ringR - px(RING_DP) / 2f - px(1.5f)

            if (docked && holderAlpha > 0f) drawHolder(canvas, cx, cy)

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
                drawBadge(canvas, cx, cy, ringR, p.remaining)
            }
        }

        /** 底座：貼著螢幕邊、把按鈕包起來的半圓（像印章的座）。 */
        private fun drawHolder(canvas: Canvas, cx: Float, cy: Float) {
            val hr = px(HOLDER_R_DP)
            holderPath.reset()
            holderPath.addCircle(cx, cy, hr, Path.Direction.CW)
            if (onRight) holderPath.addRect(cx, cy - hr, width.toFloat(), cy + hr, Path.Direction.CW)
            else holderPath.addRect(0f, cy - hr, cx, cy + hr, Path.Direction.CW)
            holder.color = COLOR_INK
            holder.alpha = (HOLDER_ALPHA * holderAlpha).toInt()
            canvas.drawPath(holderPath, holder)
            // 朝畫面內側的半圓描一圈細細的金邊
            holderRim.color = COLOR_GOLD
            holderRim.alpha = (150 * holderAlpha).toInt()
            arc.set(cx - hr + px(0.6f), cy - hr + px(0.6f), cx + hr - px(0.6f), cy + hr - px(0.6f))
            canvas.drawArc(arc, if (onRight) 90f else -90f, 180f, false, holderRim)
            val edge = if (onRight) width.toFloat() else 0f
            canvas.drawLine(cx, cy - hr + px(0.6f), edge, cy - hr + px(0.6f), holderRim)
            canvas.drawLine(cx, cy + hr - px(0.6f), edge, cy + hr - px(0.6f), holderRim)
        }

        private fun drawBadge(canvas: Canvas, cx: Float, cy: Float, ringR: Float, n: Int) {
            if (n <= 0) return
            val br = px(8.5f)
            // 外圈朝畫面內側、偏上的位置
            val d = ringR * 0.72f
            val bx = if (onRight) cx - d else cx + d
            val by = cy - d
            canvas.drawCircle(bx, by, br, badgeFill)
            canvas.drawCircle(bx, by, br, badgeRim)
            val s = if (n > 99) "99" else n.toString()
            canvas.drawText(s, bx, by - (badgeText.descent() + badgeText.ascent()) / 2f, badgeText)
        }

        companion object {
            /** 按鈕（含外圈）的直徑。 */
            const val SEAL_DP = 60f

            /** 按鈕離螢幕邊多遠、底座比按鈕大一圈多少。 */
            const val EDGE_GAP_DP = 6f
            const val HOLDER_R_DP = 33f

            /** 整個視窗（含底座）的大小。 */
            const val WIDTH_DP = 72
            const val HEIGHT_DP = 72
            private const val HOLDER_ALPHA = 225
        }
    }

    /**
     * 拖曳時的提示（整個螢幕，不接收觸控）：左右兩邊會吸過去的底座（比較近的那一邊比較明顯），
     * 下方中間的 ✕（拖到上面就結束；靠近時變大、變朱色）。
     */
    internal class DragLayerView(context: Context, private val density: Float) : View(context) {
        private fun px(v: Float) = v * density

        private var safe = Rect()
        private var cy = 0f
        private var nearRight = true
        private var closeX = 0f
        private var closeY = 0f
        private var hot = false
        private val loc = IntArray(2)
        private val path = Path()
        private val ghostFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ghostLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(1.5f)
        }
        private val dash = DashPathEffect(floatArrayOf(px(5f), px(4f)), 0f)
        private val shade = Paint()
        private val closeFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val closeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(2f)
            color = COLOR_PAPER
        }
        private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(2.4f)
            strokeCap = Paint.Cap.ROUND
            color = COLOR_PAPER
        }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = px(13f)
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(px(2f), 0f, px(1f), Color.BLACK)
        }

        /** [cy]：按鈕中心的高度；[nearRight]：放開會吸到右邊。座標都是整個螢幕的座標。 */
        fun set(safe: Rect, cy: Float, nearRight: Boolean, closeX: Float, closeY: Float, hot: Boolean) {
            this.safe = safe
            this.cy = cy
            this.nearRight = nearRight
            this.closeX = closeX
            this.closeY = closeY
            this.hot = hot
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            getLocationOnScreen(loc)
            canvas.save()
            canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
            // 拖到 ✕ 上面時，放開就是結束，不用再提示會吸到哪一邊
            if (!hot) {
                ghost(canvas, right = false, near = !nearRight)
                ghost(canvas, right = true, near = nearRight)
            }

            // 下方漸層，讓 ✕ 在任何畫面上都看得清楚
            val top = closeY - px(110f)
            shade.shader = android.graphics.LinearGradient(
                0f, top, 0f, closeY + px(90f), Color.TRANSPARENT, Color.argb(150, 0, 0, 0),
                android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawRect(safe.left.toFloat(), top, safe.right.toFloat(), closeY + px(200f), shade)
            val r = px(if (hot) 34f else 27f)
            closeFill.color = if (hot) COLOR_IDLE else Color.argb(210, 22, 35, 61)
            canvas.drawCircle(closeX, closeY, r, closeFill)
            canvas.drawCircle(closeX, closeY, r, closeRim)
            val s = r * 0.36f
            canvas.drawLine(closeX - s, closeY - s, closeX + s, closeY + s, cross)
            canvas.drawLine(closeX - s, closeY + s, closeX + s, closeY - s, cross)
            canvas.drawText("結束", closeX, closeY + r + px(18f), label)
            canvas.restore()
        }

        /** 一邊的底座輪廓：放開時會吸到 [near] 的那一邊。 */
        private fun ghost(canvas: Canvas, right: Boolean, near: Boolean) {
            val hr = px(SealView.HOLDER_R_DP)
            val fromEdge = px(SealView.EDGE_GAP_DP + SealView.SEAL_DP / 2f)
            val edge = if (right) safe.right.toFloat() else safe.left.toFloat()
            val cx = if (right) edge - fromEdge else edge + fromEdge
            path.reset()
            path.addCircle(cx, cy, hr, Path.Direction.CW)
            if (right) path.addRect(cx, cy - hr, edge, cy + hr, Path.Direction.CW)
            else path.addRect(edge, cy - hr, cx, cy + hr, Path.Direction.CW)
            ghostFill.color = COLOR_INK
            ghostFill.alpha = if (near) 170 else 70
            canvas.drawPath(path, ghostFill)
            ghostLine.color = if (near) COLOR_GOLD else COLOR_PAPER
            ghostLine.alpha = if (near) 230 else 140
            ghostLine.pathEffect = if (near) null else dash
            canvas.drawCircle(cx, cy, hr, ghostLine)
        }
    }

    companion object {
        private const val RING_DP = 3.5f
        private const val HOVER_DP = 64f
        private const val SNAP_MS = 220L
        private const val HOLDER_FADE_MS = 160L
        private const val SPIN_MS = 1100L
        private const val MENU_ANIM_MS = 140L
        private const val ALPHA_IDLE = 0.9f

        /** 長按多久叫出選單；點一下＋按住時，按多久才算「按住」。 */
        private const val LONG_PRESS_MS = 450L
        private const val HOLD_DELAY_MS = 220L

        /** 拖曳超過這麼久才顯示兩邊的底座和 ✕（甩一下不顯示）。 */
        private const val SHOW_LAYER_AFTER_MS = 140L

        /** 甩一下：整個動作在這麼短的時間內、往內側至少這麼遠、而且最後的速度夠快。 */
        private const val FLICK_MAX_MS = 400L
        private const val FLICK_MIN_DP = 24f
        private const val FLICK_MAX_DP = 160f
        private const val FLICK_DP_PER_MS = 0.5f
        private const val VELOCITY_WINDOW_MS = 90L
        private const val SAMPLES = 8

        /** 提示收起來之後，等這麼久才相信擷取到的畫面上已經沒有它們。 */
        private const val QUIET_AFTER_MS = 300L

        // 和 App 裡「進行中」的朱色一致
        private val COLOR_IDLE = Color.rgb(194, 59, 34)
        private val COLOR_PAPER = Color.rgb(255, 248, 238)
        private val COLOR_PRESSED = Color.rgb(122, 31, 16)
        private val COLOR_PAUSED = Color.rgb(104, 102, 98)
        private val COLOR_GOLD = Color.rgb(233, 184, 91)
        private val COLOR_INK = Color.rgb(22, 35, 61)

        /** 選單上每一種方式的小印章。 */
        private fun seal(mode: ScreenMode): String = when (mode) {
            ScreenMode.LIVE -> "即"
            ScreenMode.TAP -> "點"
            ScreenMode.HOLD -> "按"
            ScreenMode.TAP_HOLD -> "點按"
        }

        /**
         * 選單的卡片：四種翻譯方式（[current] 是現在用的）和「結束螢幕翻譯」。
         * 選了一種方式就呼叫 [onPick]（結束是 null）。
         */
        internal fun menuCard(
            context: Context,
            density: Float,
            current: ScreenMode,
            maxWidth: Int = Int.MAX_VALUE,
            onPick: (ScreenMode?) -> Unit,
        ): View {
            fun dp(v: Int) = (v * density).toInt()
            val sealFont = runCatching { ResourcesCompat.getFont(context, R.font.noto_serif_tc_black) }.getOrNull()
                ?: Typeface.DEFAULT_BOLD
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6), dp(10), dp(6), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(Color.argb(246, 22, 35, 61))
                    setStroke(dp(1), Color.argb(90, 233, 184, 91))
                }
                elevation = dp(8).toFloat()
            }
            card.addView(TextView(context).apply {
                text = "翻譯方式"
                setTextColor(Color.argb(170, 255, 248, 238))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(12), 0, dp(12), dp(6))
            })

            fun row(badge: String, title: String, blurb: String?, selected: Boolean, danger: Boolean, onClick: () -> Unit): View {
                val mark = TextView(context).apply {
                    text = badge
                    gravity = Gravity.CENTER
                    setTextColor(COLOR_PAPER)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (badge.length > 1) 11f else 15f)
                    typeface = if (danger) Typeface.DEFAULT_BOLD else sealFont
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (selected || danger) COLOR_IDLE else Color.argb(255, 44, 60, 92))
                        setStroke(dp(1), Color.argb(if (selected) 255 else 120, 255, 248, 238))
                    }
                }
                val texts = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply {
                        text = title
                        setTextColor(if (danger) Color.rgb(255, 190, 170) else COLOR_PAPER)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    if (blurb != null) addView(TextView(context).apply {
                        text = blurb
                        setTextColor(Color.argb(175, 255, 248, 238))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                return LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(8), dp(12), dp(8))
                    minimumHeight = dp(52)
                    if (selected) background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(Color.argb(40, 255, 248, 238))
                    }
                    isClickable = true
                    contentDescription = if (selected) "$title（使用中）" else title
                    setOnClickListener { onClick() }
                    addView(mark, LinearLayout.LayoutParams(dp(34), dp(34)))
                    addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        leftMargin = dp(12)
                    })
                    if (selected) addView(TextView(context).apply {
                        text = "使用中"
                        setTextColor(COLOR_GOLD)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        leftMargin = dp(6)
                    })
                }
            }

            for (m in ScreenMode.entries) {
                card.addView(row(seal(m), m.label, m.blurb, m == current, danger = false) { onPick(m) })
            }
            card.addView(View(context).apply { setBackgroundColor(Color.argb(50, 255, 248, 238)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    topMargin = dp(4); bottomMargin = dp(4); leftMargin = dp(10); rightMargin = dp(10)
                })
            card.addView(row("✕", "結束螢幕翻譯", null, selected = false, danger = true) { onPick(null) })
            val width = min(dp(MENU_WIDTH_DP), maxWidth)
            card.layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            return card
        }

        private const val MENU_WIDTH_DP = 288
    }
}
