package tw.jptranslator.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import tw.jptranslator.core.Settings
import kotlin.math.abs

/**
 * 浮在其他 App 上方的字幕視窗。可以拖曳移動，點一下切換是否顯示原文，按 ✕ 關閉。
 * 用一般的 View 而不是 Compose，避免在 Service 裡處理 Compose 的生命週期。
 */
class SubtitleOverlay(
    private val context: Context,
    settings: Settings,
    private val onClose: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private var showOriginal = settings.subtitleShowOriginal
    private var attached = false

    private val sourceView = TextView(context).apply {
        setTextColor(OverlayPalette.ON_SCRIM_DIM)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.subtitleFontSp * 0.68f)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.START
        setShadowLayer(4f, 0f, 1f, Color.BLACK)
    }

    private val textView = TextView(context).apply {
        setTextColor(OverlayPalette.ON_SCRIM)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.subtitleFontSp.toFloat())
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 4
        ellipsize = TextUtils.TruncateAt.START
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
        setLineSpacing(0f, 1.1f)
    }

    private val closeView = TextView(context).apply {
        text = "✕"
        setTextColor(OverlayPalette.ON_SCRIM_DIM)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        setOnClickListener { onClose() }
    }

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(8), dp(34), dp(10))
        addView(sourceView)
        addView(textView)
    }

    private val root = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            // 底色固定用深色（不透明度是使用者調的）：底下的影片是深是淺，白色的字都看得清楚
            setColor(ColorUtils.setAlphaComponent(OverlayPalette.SCRIM, (settings.subtitleOpacity * 255).toInt().coerceIn(0, 255)))
        }
        addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(
            closeView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END),
        )
    }

    private val params = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (attached) return
        layoutForScreen(resetY = true)
        setTexts("", "字幕已開啟，正在聽手機播放的聲音…")
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        root.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = e.rawX; downRawY = e.rawY
                    startX = params.x; startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    if (moved) {
                        params.y = (startY + dy).toInt().coerceAtLeast(0)
                        params.x = startX
                        runCatching { wm.updateViewLayout(root, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        showOriginal = !showOriginal
                        sourceView.visibility = if (showOriginal && sourceView.text.isNotEmpty()) View.VISIBLE else View.GONE
                    }
                    true
                }
                else -> false
            }
        }
        // 權限可能在檢查之後才被關掉，加不上去就只在 App 裡顯示字幕
        attached = runCatching { wm.addView(root, params) }.isSuccess
    }

    /** 螢幕旋轉時重新計算寬度與位置。 */
    fun layoutForScreen(resetY: Boolean = false) {
        val bounds = wm.currentWindowMetrics.bounds
        val margin = dp(10)
        params.width = bounds.width() - margin * 2
        params.x = margin
        if (resetY || params.y > bounds.height() - dp(120)) {
            // 預設放在畫面下方三分之一，避開影片本身的字幕與控制列
            params.y = (bounds.height() * if (bounds.width() > bounds.height()) 0.62f else 0.66f).toInt()
        }
        if (attached) runCatching { wm.updateViewLayout(root, params) }
    }

    fun setTexts(source: String, translation: String) {
        sourceView.text = source
        sourceView.visibility = if (showOriginal && source.isNotEmpty()) View.VISIBLE else View.GONE
        textView.text = translation
    }

    fun remove() {
        if (attached) {
            runCatching { wm.removeView(root) }
            attached = false
        }
    }
}
