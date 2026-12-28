package tw.jptranslator.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import tw.jptranslator.core.BubbleTuck
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.core.Settings
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 浮動按鈕上顯示的進度：正在辨識文字（[ocr]），或這一輪要翻 [total] 句、翻好了 [done] 句。
 * 都沒有就是閒著，按鈕上不畫進度。
 */
data class BubbleProgress(val ocr: Boolean = false, val done: Int = 0, val total: Int = 0) {
    val idle: Boolean get() = !ocr && done >= total
    val remaining: Int get() = (total - done).coerceAtLeast(0)
}

/**
 * 浮動按鈕的樣子（設定裡可以調）：圓圈的直徑 [sealDp]（含外圈的進度）、靠邊時吃進螢幕邊多少 [tuck]、
 * 靠邊時要不要畫底座 [holder]、從邊上往內拉多遠放開才打開選單 [pullDp]、拖曳時要不要顯示文字提示 [hints]。
 */
data class BubbleStyle(
    val sealDp: Float = 60f,
    val tuck: BubbleTuck = BubbleTuck.SOME,
    val holder: Boolean = false,
    val pullDp: Float = 56f,
    val hints: Boolean = true,
) {
    val radiusDp: Float get() = sealDp / 2f

    /** 圓圈外面留的空間：有底座時底座比圓圈大一圈。 */
    val marginDp: Float get() = if (holder) HOLDER_EXTRA_DP + 1f else 2f

    /** 按鈕視窗的邊長。 */
    val windowDp: Float get() = sealDp + marginDp * 2f

    /** 靠邊時圓心離螢幕邊多遠：整顆露出時視窗剛好貼著邊；吃進去時比半徑還近，有一小塊在螢幕外面。 */
    val dockDp: Float get() = when (tuck) {
        BubbleTuck.NONE -> radiusDp + marginDp
        BubbleTuck.SOME -> radiusDp * 0.6f
        BubbleTuck.MORE -> radiusDp * 0.4f
    }

    /** 中間實心圓的半徑（外面一圈留給進度）。 */
    val discDp: Float get() = radiusDp - 6f

    companion object {
        /** 底座比圓圈大多少。 */
        const val HOLDER_EXTRA_DP = 4f

        /** 設定裡選的樣子（真的按鈕、外觀頁的預覽和試用都從這裡拿）。 */
        fun from(s: Settings) = BubbleStyle(
            sealDp = s.bubbleSize.sealDp, tuck = s.bubbleTuck, holder = s.bubbleHolder, pullDp = s.bubblePull.dp,
            hints = s.bubbleHints,
        )
    }
}

/**
 * 螢幕翻譯的浮動按鈕（浮在其他 App 上面）：一顆主色的圓、中間白色的「譯」，平常靠在螢幕左邊或右邊、一小塊吃進螢幕邊裡。
 *
 * - 點一下 → [onTap]（即時翻譯：暫停／繼續；點一下翻譯：翻目前的畫面，再點一下收起來）。
 * - 按住（按住翻譯、點一下＋按住）→ [onHoldStart]，放開 → [onHoldEnd]。
 * - 叫出選單（換翻譯方式、結束）：從邊上往畫面內側拉出來再放開（拉的時候從邊上拉出一條水平的底座，像抽屜）；
 *   即時、點一下翻譯時也可以長按。
 * - 拖曳：移動位置，放開會吸到比較近的那一邊（拉過畫面中間，另一邊會顯示它要吸過去的位置）；
 *   下方出現 ✕，拖到上面就結束。
 * - [onPress]：手指一碰到按鈕就呼叫（點一下＋按住時，先把上一次點一下的譯文收掉）。
 * - 外圈是進度：轉圈＝正在辨識文字；慢慢填滿＝這一輪翻好幾句了，旁邊的小數字是還剩幾句。閒著時沒有外圈。
 *
 * 按鈕的範圍不讓系統的「返回」手勢用：從螢幕邊往內拉，本來就是返回的手勢，不排除的話系統會把手指搶走。
 *
 * [trial]：外觀頁的「在螢幕上試試看」（見 [ScreenBubbleTrial]）。按鈕、拖曳、選單都是真的，只是後面沒有螢幕翻譯：
 * 選單寫明是試用，最後一項從「結束螢幕翻譯」換成「收起」，也沒有「顯示除錯資訊」。
 * [onDebugToggle]：選單的「顯示除錯資訊」被點了（有沒有這一項、現在開著還是關著由 [setDebug] 決定）。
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
    private val trial: Boolean = false,
    private val onDebugToggle: () -> Unit = {},
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private fun dp(v: Float) = v * density
    private val handler = Handler(Looper.getMainLooper())

    private var mode = ScreenMode.LIVE
    private var paused = false
    private var attached = false

    /** 選單的「顯示除錯資訊」：null＝沒有這一項（簡易模式、或關掉了除錯資訊）；否則是現在開著還是關著。 */
    private var debug: Boolean? = null

    /** 按鈕靠在右邊。 */
    private var onRight = true
    private var snap: ValueAnimator? = null

    private var style = BubbleStyle()

    /** 按鈕視窗的邊長（正方形）。 */
    private val size: Int get() = (style.windowDp * density).roundToInt()

    /** 目前按鈕在螢幕上的位置（辨識文字時要避開它；吃進螢幕邊的那一小塊不算）。可以從任何執行緒讀。 */
    @Volatile
    var bounds: Rect = Rect()
        private set

    /** 提醒卡片（例如手機變熱了）在螢幕上的位置，沒有就是 null。辨識文字時也要避開。可以從任何執行緒讀。 */
    @Volatile
    var noticeBounds: Rect? = null
        private set
    private var notice: View? = null
    private val hideNotice = Runnable { dismissNotice() }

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
        size,
        size,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // 靠邊時有一小塊在螢幕外面
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // x、y 直接用整個螢幕的座標（和擷取到的畫面一致），不讓系統另外避開狀態列、瀏海
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }

    // ── 拖曳時的提示（拉長的底座、要吸過去的位置、下方的 ✕）：放在按鈕底下的一層，平常隱藏 ──

    private val layer = DragLayerView(context, density).apply {
        visibility = View.INVISIBLE
        if (trial) closeLabel = "收起"
    }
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
        ViewCompat.addAccessibilityAction(seal, if (trial) "收起試用的按鈕" else "結束螢幕翻譯") { _, _ -> onClose(); true }
        refresh()
    }

    /**
     * 按鈕可以放的範圍。上下扣掉狀態列、導覽列與瀏海；左右只扣掉導覽列（橫向時鏡頭的挖孔很小，
     * 按鈕蓋到一點沒關係，這樣靠邊時才會真的貼著螢幕邊，吃進去的那一塊也真的在螢幕外面）。
     */
    private fun safeArea(): Rect {
        val metrics = wm.maximumWindowMetrics
        val insets = metrics.windowInsets
        val bars = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val nav = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
        val b = metrics.bounds
        return Rect(nav.left, bars.top, b.width() - nav.right, b.height() - bars.bottom)
    }

    private fun Rect.area() = BubbleSnap.Area(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

    fun show(): Boolean {
        if (attached) return true
        params.width = size
        params.height = size
        val safe = safeArea()
        // 預設靠在右邊、中間偏下，單手按得到
        onRight = true
        moveTo(edgeX(safe, true), safe.top + (safe.height() * 0.55f).toInt())
        refresh()
        seal.setOnTouchListener(Gestures())
        // 提示層先加，按鈕才會在它上面
        layerAttached = runCatching { wm.addView(layer, layerParams) }.isSuccess
        attached = runCatching { wm.addView(seal, params) }.isSuccess
        updateBounds()
        return attached
    }

    /** 拖曳時的狀態。 */
    private enum class Pull {
        /** 一般的移動（上下移、拉到另一邊）。 */
        NONE,

        /** 從邊上往內拉，還不夠遠：放開就彈回去。 */
        PULLING,

        /** 拉得夠遠了：放開就打開選單。 */
        ARMED,
    }

    /** 手指在按鈕上的各種動作。 */
    private inner class Gestures : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var down = false
        private var dragging = false

        /** 這次按下時的模式：按著的途中模式被切換，這次手勢仍照按下時的模式收尾。 */
        private var gestureMode = ScreenMode.LIVE
        private var holding = false
        private var menuOpened = false
        private var pull = Pull.NONE
        private var towardRight = true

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
                    // 還在吸過去的途中就又按下去：直接吸到底，從邊上開始。
                    // 動畫已經結束的話不能再呼叫 end()：那會把上一次的動畫重播一次，按鈕會跳回舊的位置
                    if (snap?.isRunning == true) snap?.end()
                    dismissMenu()
                    downX = e.rawX
                    downY = e.rawY
                    startX = params.x
                    startY = params.y
                    down = true
                    dragging = false
                    holding = false
                    menuOpened = false
                    pull = Pull.NONE
                    towardRight = onRight
                    gestureMode = mode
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
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    // 按住翻譯時手指難免會抖，要拖得比較遠才算是想移動按鈕
                    val slop = dp(if (holding) 28 else 10)
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        this@ScreenBubble.dragging = true
                        updateBusy()
                        cancelPending()
                        if (holding) {
                            holding = false
                            onHoldEnd()
                        }
                    }
                    if (dragging) {
                        moveTo(startX + dx.toInt(), startY + dy.toInt())
                        updatePull(e.rawX, e.rawY)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!down) return true
                    down = false
                    cancelPending()
                    setPressed(false)
                    this@ScreenBubble.dragging = false
                    // 被系統取消（例如系統的手勢搶走了手指）時，什麼都不做，回到邊上
                    val up = e.actionMasked == MotionEvent.ACTION_UP
                    when {
                        dragging -> {
                            val close = up && hotClose
                            val open = up && !close && pull == Pull.ARMED
                            hideLayer()
                            when {
                                close -> onClose()
                                open -> {
                                    // 像抽屜一樣在這個高度橫著推回邊上，選單從旁邊出來
                                    val y = params.y
                                    springBack(y)
                                    seal.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    showMenu(y)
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

        /** 拖曳中：判斷是在「往內拉出來」還是一般的移動，並畫出對應的提示。 */
        private fun updatePull(rawX: Float, rawY: Float) {
            val safe = safeArea()
            val half = size / 2f
            val cx = params.x + half
            val cy = params.y + half
            val right = BubbleSnap.towardRight(cx, safe.area())
            val anchorX = dockCenterX(safe, onRight)
            val anchorY = startY + half
            // 從原本那一邊往內拉了多遠、上下偏了多少
            val inward = if (onRight) anchorX - cx else cx - anchorX
            val sideways = abs(cy - anchorY)
            val next = when {
                // 拉過畫面中間：放開會吸到另一邊，不是要開選單
                right != onRight -> Pull.NONE
                // 大致是橫著往內拉（斜的不超過 45 度）
                inward > dp(PULL_START_DP) && sideways <= inward -> if (inward >= dp(style.pullDp)) Pull.ARMED else Pull.PULLING
                else -> Pull.NONE
            }
            if ((next == Pull.ARMED && pull != Pull.ARMED) || right != towardRight) {
                seal.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            pull = next
            towardRight = right
            showLayer(
                safe, rawX, rawY, cx, cy, right,
                if (next == Pull.NONE) null else DragLayerView.Tether(fromRight = onRight, armed = next == Pull.ARMED),
            )
        }
    }

    /** 靠在左邊或右邊時按鈕中心的 x（離螢幕邊 [BubbleStyle.dockDp]）。 */
    private fun dockCenterX(safe: Rect, right: Boolean): Float = BubbleSnap.dockCenterX(safe.area(), right, dp(style.dockDp))

    /** 換大小、靠邊的方式、要不要底座（設定一改就套用）。 */
    fun setStyle(value: BubbleStyle) {
        if (value == style) return
        style = value
        seal.style = value
        layer.style = value
        params.width = size
        params.height = size
        if (menu != null) dismissMenu()
        // 照新的大小重新靠邊（還在原本那一邊、原本的高度）
        if (attached) snapToEdge(animate = false, keepSide = true) else moveTo(params.x, params.y)
    }

    private fun edgeX(safe: Rect, right: Boolean): Int = BubbleSnap.edgeX(safe.area(), right, dp(style.dockDp), size)

    /** [bounce]：彈回去的動畫可以稍微超過靠邊的位置（再往螢幕外面一點點）。 */
    private fun moveTo(x: Int, y: Int, bounce: Boolean = false) {
        val safe = safeArea()
        val area = safe.area()
        params.x = BubbleSnap.clampX(x, area, dp(style.dockDp), size, if (bounce) dp(BOUNCE_DP).toInt() else 0)
        params.y = BubbleSnap.clampY(y, area, size)
        if (attached) runCatching { wm.updateViewLayout(seal, params) }
        // 按鈕離哪一邊的螢幕邊比較近、多近：吃進螢幕邊時，外圈的進度只畫看得到的那一段
        val cx = params.x + size / 2f
        val right = BubbleSnap.towardRight(cx, area)
        seal.setEdge(right, if (right) safe.right - cx else cx - safe.left)
        updateBounds()
    }

    /** 吸到比較近的左邊或右邊。[keepSide] 時留在原本那一邊（螢幕旋轉）。 */
    private fun snapToEdge(animate: Boolean, keepSide: Boolean = false) {
        val rest = BubbleSnap.rest(params.x, params.y, safeArea().area(), dp(style.dockDp), size, if (keepSide) onRight else null)
        onRight = rest.right
        refresh()
        animateTo(rest.x, rest.y, animate, SNAP_MS, DecelerateInterpolator())
    }

    /** 拉出來放開：在 [y] 這個高度推回邊上（稍微彈一下）。 */
    private fun springBack(y: Int) {
        animateTo(edgeX(safeArea(), onRight), y, animate = true, SPRING_MS, OvershootInterpolator(1.2f))
    }

    private fun animateTo(toX: Int, toY: Int, animate: Boolean, duration: Long, interpolator: android.animation.TimeInterpolator) {
        snap?.cancel()
        snap = null
        if (!animate || !attached) {
            moveTo(toX, toY)
            updateBusy()
            return
        }
        val fromX = params.x
        val fromY = params.y
        snap = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            this.interpolator = interpolator
            addUpdateListener {
                val f = it.animatedValue as Float
                moveTo((fromX + (toX - fromX) * f).roundToInt(), (fromY + (toY - fromY) * f).roundToInt(), bounce = true)
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    // 停在剛好靠邊的位置（彈的時候可能超過一點點）
                    if (!canceled) moveTo(toX, toY)
                    updateBusy()
                }

                private var canceled = false

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    canceled = true
                }
            })
            start()
        }
        updateBusy()
    }

    private fun updateBounds() {
        // 吃進螢幕邊外面的那一塊不算
        val screen = wm.maximumWindowMetrics.bounds
        bounds = Rect(params.x, params.y, params.x + size, params.y + size).apply {
            if (!intersect(0, 0, screen.width(), screen.height())) setEmpty()
        }
    }

    /** 螢幕旋轉後：還靠在原本那一邊，而且在畫面裡。 */
    fun keepOnScreen() {
        if (attached) snapToEdge(animate = false, keepSide = true)
        if (menu != null) dismissMenu()
        dismissNotice()
    }

    // ── 提醒卡片 ──

    /**
     * 在按鈕旁邊（朝畫面內側）跳一張小卡片提醒，例如手機變熱了。[action] 不是 null 時有一個按鈕（按了呼叫 [onAction]），
     * 另外有「知道了」；過 [NOTICE_MS] 自己收起來。只蓋住卡片那一小塊，底下的 App 照常可以點。
     */
    fun showNotice(title: String, body: String, action: String?, onAction: () -> Unit = {}) {
        if (!attached) return
        dismissNotice()
        val safe = safeArea()
        val screen = wm.maximumWindowMetrics.bounds
        val gap = dp(8)
        val card = noticeCard(
            context, density, title, body, action,
            maxWidth = screen.width() - gap * 2,
            onAction = {
                dismissNotice()
                onAction()
            },
            onClose = { dismissNotice() },
        )
        val w = card.measuredWidth
        val h = card.measuredHeight
        val sealR = size / 2
        val dock = dockCenterX(safe, onRight).roundToInt()
        val x = (if (onRight) dock - sealR - gap - w else dock + sealR + gap).coerceIn(gap, (screen.width() - w - gap).coerceAtLeast(gap))
        val y = (params.y + size / 2 - h / 2).coerceIn(safe.top + gap, (safe.bottom - h - gap).coerceAtLeast(safe.top + gap))
        val p = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            this.x = x
            this.y = y
        }
        if (runCatching { wm.addView(card, p) }.isFailure) return
        notice = card
        noticeBounds = Rect(x, y, x + w, y + h)
        handler.postDelayed(hideNotice, NOTICE_MS)
    }

    fun dismissNotice() {
        handler.removeCallbacks(hideNotice)
        val n = notice ?: return
        notice = null
        noticeBounds = null
        runCatching { wm.removeView(n) }
    }

    // ── 拖曳時的提示 ──

    private fun showLayer(safe: Rect, rawX: Float, rawY: Float, cx: Float, cy: Float, right: Boolean, tether: DragLayerView.Tether?) {
        if (!layerAttached) return
        val nav = runCatching {
            wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        }.getOrDefault(0)
        val screen = wm.maximumWindowMetrics.bounds
        val closeX = screen.width() / 2f
        val closeY = screen.height() - nav - dp(64f)
        val hot = hypot(rawX - closeX, rawY - closeY) < dp(HOVER_DP)
        if (hot && !hotClose) seal.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        hotClose = hot
        layer.set(safe, cx, cy, right, tether, closeX, closeY, hot)
        layer.visibility = View.VISIBLE
        updateBusy()
    }

    private fun hideLayer() {
        hotClose = false
        layer.visibility = View.INVISIBLE
        updateBusy()
    }

    // ── 選單 ──

    /**
     * 在按鈕旁邊（朝畫面內側）叫出選單：換翻譯方式、結束。[dockY] 是按鈕靠邊時的高度（拉出來放開時，按鈕正在彈回去）。
     * 點選單外面、或用系統的「返回」都會收起來（不會變成底下的 App 返回上一頁）。
     */
    fun showMenu(dockY: Int = params.y) {
        if (menu != null || !attached) return
        val safe = safeArea()
        val screen = wm.maximumWindowMetrics.bounds
        val gap = dp(8)
        // 寬度固定（窄的螢幕、字放大時縮一點），說明太長就換行
        val card = menuCard(
            context, density, mode, maxWidth = screen.width() - gap * 2,
            debug = if (trial) null else debug,
            trial = trial,
            onDebug = {
                dismissMenu()
                onDebugToggle()
            },
        ) { choice ->
            dismissMenu()
            if (choice == null) onClose() else if (choice != mode) onModeChosen(choice)
        }
        val scrim = MenuScrim(context) { dismissMenu() }.apply { setBackgroundColor(OverlayPalette.DIM) }
        val w = card.measuredWidth
        val h = card.measuredHeight
        val sealR = size / 2
        val dock = dockCenterX(safe, onRight).roundToInt()
        val x = if (onRight) dock - sealR - gap - w else dock + sealR + gap
        val cy = dockY + size / 2
        val y = (cy - h / 2).coerceIn(safe.top + gap, (safe.bottom - h - gap).coerceAtLeast(safe.top + gap))
        scrim.addView(card, FrameLayout.LayoutParams(w, h).apply {
            leftMargin = x.coerceIn(gap, (screen.width() - w - gap).coerceAtLeast(gap))
            topMargin = y
        })
        val p = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // 選單開著時接收按鍵（系統的「返回」用來收起選單）；不碰鍵盤，底下 App 開著的鍵盤不會被收掉
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
        if (runCatching { wm.addView(scrim, p) }.isFailure) return
        menu = scrim
        scrim.requestFocus()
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

    /**
     * 選單後面暗下來的那一層：點它、或按系統的「返回」就收起選單。
     * App 沒有改用新的返回方式（預測返回），系統的「返回」會變成按鍵送到這裡；之後要是改用了，要改成註冊 OnBackInvokedCallback。
     */
    @SuppressLint("ViewConstructor")
    private class MenuScrim(context: Context, private val onDismiss: () -> Unit) : FrameLayout(context) {
        init {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) onDismiss()
            return true
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onDismiss()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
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

    /** 選單要不要有「顯示除錯資訊」（null＝沒有這一項），以及現在開著還是關著。 */
    fun setDebug(value: Boolean?) {
        if (value == debug) return
        debug = value
        if (menu != null) dismissMenu()
    }

    /** 即時翻譯暫停中（按鈕退成深灰、字換成「暫停」）。 */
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
        seal.alpha = if (seal.pressedNow) 1f else ALPHA_IDLE
        val more = if (mode.holds) {
            "從邊上往畫面內側拉出來再放開，可以換翻譯方式或結束；拖曳可以移動"
        } else {
            "長按、或從邊上往畫面內側拉出來再放開，可以換翻譯方式或結束；拖曳可以移動"
        }
        seal.contentDescription = if (trial) "試用的浮動按鈕，不會真的翻譯。$more" else when (mode) {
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
        dismissNotice()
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
     * 按鈕本體：實心的圓（待命是主色、按著深一階、暫停退成深灰）、中間白色的字，外面一圈進度。
     * 靠邊時有一小塊在螢幕外面（[setEdge]），這時外圈的進度只用看得到的那一段：
     * 從上面的切口沿著朝畫面內側的那半圈，畫到下面的切口。
     * 轉圈（來回掃）＝辨識文字中；慢慢填滿＝翻好幾句了（還在翻時有一小段亮光在跑，表示有在動）；
     * 小圓裡的數字＝還剩幾句。
     */
    internal class SealView(context: Context, private val density: Float) : View(context) {
        private fun px(v: Float) = v * density

        var paused = false
        var pressedNow = false

        var style = BubbleStyle()
            set(value) {
                field = value
                invalidate()
            }

        /** 離哪一邊的螢幕邊比較近（剩幾句的小數字放在另一側，朝畫面裡面）、圓心離那個邊多遠（px）。 */
        internal var edgeRight = true
            private set
        internal var edgeGap = Float.MAX_VALUE
            private set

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

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // 柔和的陰影：看得出按鈕是浮在別的 App 上面的一層（留在視窗裡：圓的外面還有進度那一圈的空間）
            setShadowLayer(px(3f), 0f, px(1.5f), OverlayPalette.DIM)
        }

        // 深色的畫面上，圓和背景分不太開：邊上描一圈很淡的亮線（淺色的畫面上幾乎看不到）
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(1f)
            color = OverlayPalette.ON_SCRIM
            alpha = EDGE_ALPHA
        }
        private val holder = Paint(Paint.ANTI_ALIAS_FLAG)
        private val holderRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(1f)
        }
        private val holderPath = Path()

        // 進度畫在一圈深色半透明的底上：底下的畫面是深是淺，亮色的進度都看得清楚
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(RING_DP)
            color = OverlayPalette.SCRIM
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(RING_DP)
            strokeCap = Paint.Cap.ROUND
            color = OverlayPalette.BUSY
        }
        private val comet = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(RING_DP)
            strokeCap = Paint.Cap.ROUND
            color = OverlayPalette.ON_SCRIM_DIM
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = OverlayPalette.ON_PRIMARY
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        // 剩幾句的小圓和進度同一個顏色，像串在外圈上的一顆珠子
        private val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OverlayPalette.BUSY }
        private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = OverlayPalette.ON_BUSY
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

        fun setEdge(right: Boolean, gap: Float) {
            if (right == edgeRight && gap == edgeGap) return
            edgeRight = right
            edgeGap = gap
            invalidate()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            // 從螢幕邊往內拉按鈕，正是系統「返回」的手勢：按鈕這一塊不讓系統搶
            systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
        }

        override fun onDetachedFromWindow() {
            spin.cancel()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val ringR = px(style.radiusDp) - px(RING_DP) / 2f - px(1f)
            val r = ringR - px(RING_DP) / 2f - px(1.5f)
            val k = style.sealDp / 60f

            // 底座：靠到邊上時才出現（只在最後幾 dp 淡入，不然底座會浮在離螢幕邊還有一段的地方）
            if (style.holder) {
                val a = (1f - (edgeGap - px(style.dockDp)) / px(3f)).coerceIn(0f, 1f)
                if (a > 0f) drawHolder(canvas, cx, cy, a)
            }

            fill.color = when {
                pressedNow -> OverlayPalette.PRIMARY_DARK
                paused -> OverlayPalette.ON_SURFACE_VARIANT
                else -> OverlayPalette.PRIMARY
            }
            canvas.drawCircle(cx, cy, r, fill)
            canvas.drawCircle(cx, cy, r - edge.strokeWidth / 2f, edge)

            val label = if (paused) "暫停" else "譯"
            text.textSize = if (paused) px(13f * k) else px(21f * k)
            canvas.drawText(label, cx, cy - (text.descent() + text.ascent()) / 2f, text)

            val p = progress
            if (paused || p.idle) return
            arc.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
            canvas.drawCircle(cx, cy, ringR, track)
            val span = visibleArc(ringR)
            if (p.ocr) {
                if (span.full) {
                    // 辨識文字中：一段弧一直轉
                    canvas.drawArc(arc, phase - 90f, 100f, false, ring)
                } else {
                    // 有一段在螢幕外面：在看得到的那段來回掃
                    val t = phase / 360f
                    val tri = if (t < 0.5f) t * 2f else 2f - t * 2f
                    canvas.drawArc(arc, span.start + span.dir * tri * (span.sweep - 100f), span.dir * 100f, false, ring)
                }
            } else if (p.total > 0) {
                // 翻好的比例填滿；剩下的那段有一小段亮光在跑，表示還在翻
                val done = span.sweep * p.done / p.total
                if (done > 0f) canvas.drawArc(arc, span.start, span.dir * done, false, ring)
                val rest = span.sweep - done
                if (rest > 24f) {
                    canvas.drawArc(arc, span.start + span.dir * (done + (phase / 360f) * (rest - 18f)), span.dir * 18f, false, comet)
                }
                drawBadge(canvas, cx, cy, ringR, p.remaining)
            }
        }

        /** 外圈看得到的那一段：從 [start] 度往 [dir] 的方向畫 [sweep] 度。 */
        private class Span(val start: Float, val dir: Float, val sweep: Float, val full: Boolean)

        private fun visibleArc(ringR: Float): Span {
            val g = edgeGap - px(1f)
            if (g >= ringR) return Span(-90f, 1f, 360f, true)
            // 圓圈超出螢幕邊的那段：以靠邊的方向為中心、左右各 hidden 度
            val hidden = Math.toDegrees(acos((g / ringR).coerceIn(-1f, 1f).toDouble())).toFloat()
            val sweep = 360f - 2f * hidden
            // 從上面的切口開始，沿著朝畫面內側的那半圈往下畫
            return if (edgeRight) Span(-hidden, -1f, sweep, false) else Span(180f + hidden, 1f, sweep, false)
        }

        /** 底座：貼著螢幕邊、把按鈕包起來的半圓，深色半透明；朝畫面內側描一圈很淡的亮線（深色的畫面上才看得出底座）。 */
        private fun drawHolder(canvas: Canvas, cx: Float, cy: Float, a: Float) {
            val hr = px(style.radiusDp + BubbleStyle.HOLDER_EXTRA_DP)
            val edge = if (edgeRight) width.toFloat() else 0f
            holderPath.reset()
            holderPath.addCircle(cx, cy, hr, Path.Direction.CW)
            if (edgeRight) holderPath.addRect(cx, cy - hr, edge, cy + hr, Path.Direction.CW)
            else holderPath.addRect(edge, cy - hr, cx, cy + hr, Path.Direction.CW)
            holder.color = OverlayPalette.SCRIM
            holder.alpha = (Color.alpha(OverlayPalette.SCRIM) * a).toInt()
            canvas.drawPath(holderPath, holder)
            holderRim.color = OverlayPalette.ON_SCRIM
            holderRim.alpha = (EDGE_ALPHA * a).toInt()
            val inset = holderRim.strokeWidth / 2f
            arc.set(cx - hr + inset, cy - hr + inset, cx + hr - inset, cy + hr - inset)
            canvas.drawArc(arc, if (edgeRight) 90f else -90f, 180f, false, holderRim)
            canvas.drawLine(cx, cy - hr + inset, edge, cy - hr + inset, holderRim)
            canvas.drawLine(cx, cy + hr - inset, edge, cy + hr - inset, holderRim)
        }

        private fun drawBadge(canvas: Canvas, cx: Float, cy: Float, ringR: Float, n: Int) {
            if (n <= 0) return
            val br = px(8.5f)
            // 外圈朝畫面內側、偏上的位置
            val d = ringR * 0.72f
            val bx = if (edgeRight) cx - d else cx + d
            val by = cy - d
            canvas.drawCircle(bx, by, br, badgeFill)
            val s = if (n > 99) "99" else n.toString()
            canvas.drawText(s, bx, by - (badgeText.descent() + badgeText.ascent()) / 2f, badgeText)
        }

    }

    /**
     * 拖曳時的提示（整個螢幕，不接收觸控）：
     * - 從邊上往內拉（[Tether]）：從邊上拉出一條水平的底座（像抽屜），拉夠遠邊框變亮，放開就打開選單；
     * - 一般的移動：要吸過去的那一邊、按鈕放開後會停的位置；
     * - 下方中間的 ✕（拖到上面就結束；靠近時變大、變成錯誤色）。
     *
     * 都是直接疊在別的 App 上的東西，所以用深色半透明的底配亮色；文字提示是一顆一顆的膠囊。
     */
    internal class DragLayerView(context: Context, private val density: Float) : View(context) {
        private fun px(v: Float) = v * density

        /** 從右邊（[fromRight]）或左邊拉出來；[armed]：拉得夠遠了，放開就打開選單。 */
        data class Tether(val fromRight: Boolean, val armed: Boolean)

        var style = BubbleStyle()

        /** ✕ 下面的文字提示（試用時拖到 ✕ 只是把按鈕收起來）。 */
        var closeLabel = "結束"

        private var safe = Rect()
        private var cx = 0f
        private var cy = 0f
        private var dockRight = true
        private var tether: Tether? = null
        private var closeX = 0f
        private var closeY = 0f
        private var hot = false
        private val loc = IntArray(2)
        private val path = Path()
        private val oval = RectF()
        private val scrimFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OverlayPalette.SCRIM }
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val slot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = OverlayPalette.LIVE }
        private val shade = Paint()
        private val closeFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val closeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(1f)
            color = OverlayPalette.ON_SCRIM
            alpha = EDGE_ALPHA
        }
        private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = px(2.4f)
            strokeCap = Paint.Cap.ROUND
            color = OverlayPalette.ON_SCRIM
        }
        private val hintFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = OverlayPalette.ON_SCRIM
            textAlign = Paint.Align.CENTER
            textSize = px(13f)
            typeface = Typeface.DEFAULT_BOLD
        }

        /**
         * [cx]、[cy]：按鈕中心；[dockRight]：放開會吸到右邊；[tether] 不是 null 時是在往內拉。
         * 座標都是整個螢幕的座標。
         */
        fun set(safe: Rect, cx: Float, cy: Float, dockRight: Boolean, tether: Tether?, closeX: Float, closeY: Float, hot: Boolean) {
            this.safe = safe
            this.cx = cx
            this.cy = cy
            this.dockRight = dockRight
            this.tether = tether
            this.closeX = closeX
            this.closeY = closeY
            this.hot = hot
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            getLocationOnScreen(loc)
            canvas.save()
            canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
            // 拖到 ✕ 上面時，放開就是結束，不用再提示別的
            if (!hot) {
                val t = tether
                if (t != null) drawTether(canvas, t) else drawDock(canvas)
            }

            // 下方漸層，讓 ✕ 在任何畫面上都看得清楚
            val top = closeY - px(110f)
            shade.shader = android.graphics.LinearGradient(
                0f, top, 0f, closeY + px(90f), Color.TRANSPARENT, OverlayPalette.SCRIM,
                android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawRect(safe.left.toFloat(), top, safe.right.toFloat(), closeY + px(200f), shade)
            val r = px(if (hot) 34f else 27f)
            val closeColor = if (hot) OverlayPalette.ERROR else OverlayPalette.SCRIM
            closeFill.color = closeColor
            canvas.drawCircle(closeX, closeY, r, closeFill)
            // 還沒拖到上面時，深色的圓在下方的漸層上不明顯，描一圈淡淡的亮線
            if (!hot) canvas.drawCircle(closeX, closeY, r, closeRim)
            val s = r * 0.36f
            canvas.drawLine(closeX - s, closeY - s, closeX + s, closeY + s, cross)
            canvas.drawLine(closeX - s, closeY + s, closeX + s, closeY - s, cross)
            if (style.hints) drawHint(canvas, closeLabel, closeX, closeY + r + px(24f), closeColor)
            canvas.restore()
        }

        /** 一顆膠囊形的文字提示：底色 [fill]，字的基線在 [baseline]、左右以 [x] 置中。 */
        private fun drawHint(canvas: Canvas, text: String, x: Float, baseline: Float, fill: Int) {
            val fm = label.fontMetrics
            val mid = baseline + (fm.ascent + fm.descent) / 2f
            val halfW = label.measureText(text) / 2f + px(HINT_PAD_DP)
            val halfH = px(HINT_HEIGHT_DP) / 2f
            oval.set(x - halfW, mid - halfH, x + halfW, mid + halfH)
            hintFill.color = fill
            canvas.drawRoundRect(oval, halfH, halfH, hintFill)
            canvas.drawText(text, x, baseline, label)
        }

        /**
         * 從邊上拉出來的底座：一條水平、粗細固定的板子，從螢幕邊（延伸到螢幕外面）一直接到按鈕底下，
         * 跟著按鈕上下移動，像從邊上拉出來的抽屜。拉夠遠了邊框變亮、提示換成主色，放開就打開選單。
         */
        private fun drawTether(canvas: Canvas, t: Tether) {
            val edge = if (t.fromRight) safe.right.toFloat() else safe.left.toFloat()
            // 粗細：有底座時和底座一樣（像把底座拉長），沒有時比按鈕細一點
            val half = px(if (style.holder) style.radiusDp + BubbleStyle.HOLDER_EXTRA_DP else style.discDp * 0.8f)
            // 靠邊那一端伸到螢幕外面；另一端的圓頭以按鈕中心為圓心（沒有底座時整個藏在按鈕底下）
            val outer = if (t.fromRight) edge + half * 2f else edge - half * 2f
            val inner = if (t.fromRight) cx - half else cx + half
            oval.set(minOf(outer, inner), cy - half, maxOf(outer, inner), cy + half)
            canvas.drawRoundRect(oval, half, half, scrimFill)
            // 邊框：拉夠遠了是亮色（放開就打開選單），還不夠是淡淡的白色
            rim.color = if (t.armed) OverlayPalette.LIVE else OverlayPalette.ON_SCRIM
            rim.alpha = if (t.armed) 255 else 140
            rim.strokeWidth = px(if (t.armed) 2f else 1.2f)
            val inset = rim.strokeWidth / 2f
            oval.inset(inset, inset)
            canvas.drawRoundRect(oval, half - inset, half - inset, rim)

            if (!style.hints) return
            val text = if (t.armed) "放開打開選單" else "往內拉出來打開選單"
            val above = cy - half - px(18f)
            val ly = if (above - px(16f) > safe.top) above else cy + half + px(30f)
            // 按鈕還靠近邊上時，提示（含膠囊的底）不要超出螢幕
            val textHalf = label.measureText(text) / 2f + px(HINT_PAD_DP + 8f)
            val lx = if (safe.width() > textHalf * 2) cx.coerceIn(safe.left + textHalf, safe.right - textHalf) else cx
            drawHint(canvas, text, lx, ly, if (t.armed) OverlayPalette.PRIMARY else OverlayPalette.SCRIM)
        }

        /** 一般的移動：放開後按鈕會停的位置（要吸過去的那一邊、按鈕現在的高度）。 */
        private fun drawDock(canvas: Canvas) {
            val edge = if (dockRight) safe.right.toFloat() else safe.left.toFloat()
            val gx = if (dockRight) edge - px(style.dockDp) else edge + px(style.dockDp)
            val r = px(style.discDp)
            if (style.holder) {
                // 有底座：畫出底座的樣子
                val hr = px(style.radiusDp + BubbleStyle.HOLDER_EXTRA_DP)
                path.reset()
                path.addCircle(gx, cy, hr, Path.Direction.CW)
                if (dockRight) path.addRect(gx, cy - hr, edge, cy + hr, Path.Direction.CW)
                else path.addRect(edge, cy - hr, gx, cy + hr, Path.Direction.CW)
                canvas.drawPath(path, scrimFill)
            } else {
                canvas.drawCircle(gx, cy, r, scrimFill)
            }
            rim.color = OverlayPalette.LIVE
            rim.alpha = 230
            rim.strokeWidth = px(1.5f)
            canvas.drawCircle(gx, cy, r, rim)
            // 螢幕邊上一小條亮色的「槽」
            val w = px(3f)
            val h = px(28f)
            oval.set(if (dockRight) edge - w else edge, cy - h, if (dockRight) edge else edge + w, cy + h)
            canvas.drawRoundRect(oval, w, w, slot)
        }
    }

    companion object {
        private const val RING_DP = 3.5f
        private const val HOVER_DP = 64f
        private const val SNAP_MS = 220L
        private const val SPRING_MS = 260L
        private const val SPIN_MS = 1100L
        private const val MENU_ANIM_MS = 140L
        private const val ALPHA_IDLE = 0.9f

        /** 長按多久叫出選單；點一下＋按住時，按多久才算「按住」。 */
        private const val LONG_PRESS_MS = 450L
        private const val HOLD_DELAY_MS = 220L

        /** 往內拉多遠開始顯示拉長的底座（拉多遠放開就打開選單在 [BubbleStyle.pullDp]）。 */
        private const val PULL_START_DP = 12f

        /** 彈回去時最多超過靠邊的位置多少。 */
        private const val BOUNCE_DP = 12f

        /** 提醒卡片過多久自己收起來。 */
        private const val NOTICE_MS = 12_000L

        /** 提示收起來之後，等這麼久才相信擷取到的畫面上已經沒有它們。 */
        private const val QUIET_AFTER_MS = 300L

        /** 深色的面邊上那一圈淡淡的亮線有多淡（0～255）。 */
        private const val EDGE_ALPHA = 70

        /** 拖曳時的文字提示（膠囊）：高度、字的左右留多少。 */
        private const val HINT_HEIGHT_DP = 28f
        private const val HINT_PAD_DP = 12f

        /** 選單上每一種方式的標記（圓裡的一、兩個字）。 */
        private fun mark(mode: ScreenMode): String = when (mode) {
            ScreenMode.LIVE -> "即"
            ScreenMode.TAP -> "點"
            ScreenMode.HOLD -> "按"
            ScreenMode.TAP_HOLD -> "點按"
        }

        /**
         * 選單的卡片：四種翻譯方式（[current] 是現在用的）和「結束螢幕翻譯」。
         * 選了一種方式就呼叫 [onPick]（結束是 null）。
         *
         * [debug] 不是 null 時多一項「顯示除錯資訊」（專業模式才有；true＝現在顯示中），點了呼叫 [onDebug]。
         * [trial]：外觀頁的試用。標題寫明是試用，最後一項換成「收起」（一樣是 [onPick] 的 null）。
         */
        internal fun menuCard(
            context: Context,
            density: Float,
            current: ScreenMode,
            maxWidth: Int = Int.MAX_VALUE,
            debug: Boolean? = null,
            trial: Boolean = false,
            onDebug: () -> Unit = {},
            onPick: (ScreenMode?) -> Unit,
        ): View {
            fun dp(v: Int) = (v * density).toInt()
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(6), dp(10), dp(6), dp(6))
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(OverlayPalette.SURFACE)
                    setStroke(dp(1), OverlayPalette.OUTLINE_VARIANT)
                }
                elevation = dp(8).toFloat()
            }
            card.addView(TextView(context).apply {
                text = if (trial) "翻譯方式（試用中，不會真的翻譯）" else "翻譯方式"
                setTextColor(OverlayPalette.ON_SURFACE_VARIANT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(12), 0, dp(12), dp(6))
            })

            fun row(
                badge: String, title: String, blurb: String?, selected: Boolean, danger: Boolean,
                tag: String = "使用中", onClick: () -> Unit,
            ): View {
                val mark = TextView(context).apply {
                    text = badge
                    gravity = Gravity.CENTER
                    // 使用中的是實心的主色、結束是錯誤色，其他的退成淡淡的主色底
                    val filled = selected || danger
                    setTextColor(if (filled) OverlayPalette.ON_PRIMARY else OverlayPalette.PRIMARY_DARK)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (badge.length > 1) 11f else 15f)
                    typeface = Typeface.DEFAULT_BOLD
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(
                            when {
                                danger -> OverlayPalette.ERROR
                                selected -> OverlayPalette.PRIMARY
                                else -> OverlayPalette.PRIMARY_CONTAINER
                            },
                        )
                    }
                }
                val texts = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply {
                        text = title
                        setTextColor(if (danger) OverlayPalette.ERROR else OverlayPalette.ON_SURFACE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = Typeface.DEFAULT_BOLD
                    })
                    if (blurb != null) addView(TextView(context).apply {
                        text = blurb
                        setTextColor(OverlayPalette.ON_SURFACE_VARIANT)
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
                        setColor(OverlayPalette.SECONDARY_CONTAINER)
                    }
                    isClickable = true
                    contentDescription = if (selected) "$title（$tag）" else title
                    setOnClickListener { onClick() }
                    addView(mark, LinearLayout.LayoutParams(dp(34), dp(34)))
                    addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        leftMargin = dp(12)
                    })
                    if (selected) addView(TextView(context).apply {
                        text = tag
                        setTextColor(OverlayPalette.PRIMARY)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        leftMargin = dp(6)
                    })
                }
            }

            for (m in ScreenMode.entries) {
                card.addView(row(mark(m), m.label, m.blurb, m == current, danger = false) { onPick(m) })
            }
            card.addView(View(context).apply { setBackgroundColor(OverlayPalette.OUTLINE_VARIANT) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                    topMargin = dp(4); bottomMargin = dp(4); leftMargin = dp(10); rightMargin = dp(10)
                })
            if (debug != null) {
                // 專業模式找問題用：螢幕最上面多一行這一輪的辨識、翻譯、疊圖時間（預設不顯示，免得擋住畫面）
                card.addView(
                    row("i", "顯示除錯資訊", "螢幕最上面多一行：辨識、翻譯、疊圖各花多久", selected = debug, danger = false, tag = "顯示中") { onDebug() },
                )
                card.addView(View(context).apply { setBackgroundColor(OverlayPalette.OUTLINE_VARIANT) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                        topMargin = dp(4); bottomMargin = dp(4); leftMargin = dp(10); rightMargin = dp(10)
                    })
            }
            if (trial) {
                card.addView(row("✕", "收起試用的按鈕", null, selected = false, danger = false) { onPick(null) })
            } else {
                card.addView(row("✕", "結束螢幕翻譯", null, selected = false, danger = true) { onPick(null) })
            }
            val width = min(dp(MENU_WIDTH_DP), maxWidth)
            card.layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            return card
        }

        private const val MENU_WIDTH_DP = 288

        /**
         * 提醒卡片：標題、說明、一個動作按鈕（[action] 是 null 就沒有）和「知道了」。
         */
        internal fun noticeCard(
            context: Context,
            density: Float,
            title: String,
            body: String,
            action: String?,
            maxWidth: Int = Int.MAX_VALUE,
            onAction: () -> Unit,
            onClose: () -> Unit,
        ): View {
            fun dp(v: Int) = (v * density).toInt()
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(12), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(OverlayPalette.SURFACE)
                    setStroke(dp(1), OverlayPalette.OUTLINE_VARIANT)
                }
                elevation = dp(8).toFloat()
            }
            card.addView(TextView(context).apply {
                text = title
                // 提醒的都是「要注意、但不是出錯」的事（手機變熱）
                setTextColor(OverlayPalette.WARNING)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.DEFAULT_BOLD
            })
            card.addView(TextView(context).apply {
                text = body
                setTextColor(OverlayPalette.ON_SURFACE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(4), dp(4), dp(4))
            })
            fun button(label: String, strong: Boolean, onClick: () -> Unit) = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(if (strong) OverlayPalette.ON_PRIMARY else OverlayPalette.PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = if (strong) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(dp(14), dp(8), dp(14), dp(8))
                minHeight = dp(40)
                if (strong) background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(OverlayPalette.PRIMARY)
                }
                isClickable = true
                setOnClickListener { onClick() }
            }
            card.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, 0)
                addView(button("知道了", strong = false, onClose))
                if (action != null) {
                    addView(button(action, strong = true, onAction), LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { leftMargin = dp(6) })
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val width = min(dp(NOTICE_WIDTH_DP), maxWidth)
            card.layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
            card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            return card
        }

        private const val NOTICE_WIDTH_DP = 280
    }
}
