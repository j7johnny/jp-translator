package tw.jptranslator.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import tw.jptranslator.R
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * 螢幕翻譯的浮動按鈕（浮在其他 App 上面）。
 *
 * - 「按住翻譯」：按住大按鈕 → [onHoldStart]，放開 → [onHoldEnd]。
 * - 「即時翻譯」：點一下大按鈕 → [onTap]（暫停／繼續）。
 * - 點大按鈕下面的標籤 → [onSwitchMode]（即時 ⇄ 按住），不用回到 App 裡切換。
 * - 兩種模式都可以拖曳大按鈕移動位置；按最下面的 ✕ → [onClose]。
 *
 * 樣子像一顆朱色的印章：朱色＝待命／進行中，深朱＝按著，灰色＝暫停。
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

    /** 目前按鈕在螢幕上的位置（辨識文字時要避開它）。可以從任何執行緒讀。 */
    @Volatile
    var bounds: Rect = Rect()
        private set

    private val mainBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(COLOR_IDLE)
        setStroke(dp(2), COLOR_PAPER)
    }

    private val mainView = TextView(context).apply {
        text = "譯"
        gravity = Gravity.CENTER
        setTextColor(COLOR_PAPER)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 23f)
        // 像一顆朱印：明體的字。字型載不到就用系統的粗體
        typeface = runCatching { ResourcesCompat.getFont(context, R.font.noto_serif_tc_black) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        includeFontPadding = false
        background = mainBg
    }

    /** 目前的模式；點一下換另一種（後面的 ⇄ 提示可以點）。 */
    private val labelView = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        minHeight = dp(26)
        setPadding(dp(8), dp(2), dp(8), dp(3))
        background = GradientDrawable().apply {
            cornerRadius = dp(4).toFloat()
            setColor(Color.argb(225, 22, 35, 61))
            setStroke(dp(1), Color.argb(120, 233, 184, 91))
        }
        setOnClickListener { onSwitchMode() }
    }

    private val closeView = TextView(context).apply {
        text = "✕"
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(170, 0, 0, 0))
        }
        setOnClickListener { onClose() }
    }

    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        alpha = ALPHA_IDLE
        addView(mainView, LinearLayout.LayoutParams(dp(54), dp(54)))
        addView(
            labelView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            },
        )
        addView(closeView, LinearLayout.LayoutParams(dp(30), dp(30)).apply { topMargin = dp(6) })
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
        // 預設放在右側中間偏下，單手按得到
        params.x = safe.right - dp(64 + 10)
        params.y = safe.top + (safe.height() * 0.55f).toInt()
        refreshLabel()

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var down = false
        // 按下時的模式：按著的途中模式被切換，這次手勢仍照按下時的模式收尾
        var holdGesture = false
        mainView.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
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
                    }
                    if (dragging) moveTo(startX + dx.toInt(), startY + dy.toInt())
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!down) return@setOnTouchListener true
                    down = false
                    setPressed(false)
                    if (!dragging) {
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

    private fun moveTo(x: Int, y: Int) {
        val safe = safeArea()
        params.x = x.coerceIn(safe.left, (safe.right - root.width).coerceAtLeast(safe.left))
        params.y = y.coerceIn(safe.top, (safe.bottom - root.height).coerceAtLeast(safe.top))
        runCatching { wm.updateViewLayout(root, params) }
        updateBounds()
    }

    private fun updateBounds() {
        if (root.width > 0) bounds = Rect(params.x, params.y, params.x + root.width, params.y + root.height)
    }

    /** 螢幕旋轉後確保按鈕還在畫面裡。 */
    fun keepOnScreen() {
        if (attached) moveTo(params.x, params.y)
    }

    private fun setPressed(pressed: Boolean) {
        mainBg.setColor(if (pressed) COLOR_PRESSED else if (paused) COLOR_PAUSED else COLOR_IDLE)
        root.alpha = if (pressed) 1f else ALPHA_IDLE
    }

    fun setMode(hold: Boolean) {
        holdMode = hold
        refreshLabel()
    }

    /** 即時翻譯暫停中（按鈕變灰）。 */
    fun setPaused(value: Boolean) {
        paused = value
        mainBg.setColor(if (value) COLOR_PAUSED else COLOR_IDLE)
        refreshLabel()
    }

    private fun refreshLabel() {
        labelView.text = if (holdMode) "按住 ⇄" else "即時 ⇄"
        labelView.contentDescription = if (holdMode) "目前是按住翻譯，點一下改成即時翻譯" else "目前是即時翻譯，點一下改成按住翻譯"
        // 暫停時大按鈕上直接寫「暫停」，不用看下面的小字
        val pausedNow = paused && !holdMode
        mainView.text = if (pausedNow) "暫停" else "譯"
        mainView.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (pausedNow) 15f else 22f)
        mainView.contentDescription = when {
            holdMode -> "按住翻譯畫面"
            pausedNow -> "即時翻譯已暫停，點一下繼續"
            else -> "即時翻譯中，點一下暫停"
        }
    }

    fun remove() {
        if (attached) {
            runCatching { wm.removeView(root) }
            attached = false
        }
    }

    companion object {
        private const val ALPHA_IDLE = 0.82f
        // 和 App 裡「進行中」的朱色一致
        private val COLOR_IDLE = Color.rgb(194, 59, 34)
        private val COLOR_PAPER = Color.rgb(255, 248, 238)
        private val COLOR_PRESSED = Color.rgb(122, 31, 16)
        private val COLOR_PAUSED = Color.rgb(104, 102, 98)
    }
}
