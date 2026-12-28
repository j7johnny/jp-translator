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
import kotlin.math.abs

/**
 * 浮在其他 App 上方的字幕視窗。可以拖曳移動，點一下切換是否顯示原文，按 ✕ 停止。
 * 用一般的 View 而不是 Compose，避免在 Service 裡處理 Compose 的生命週期。
 *
 * 除了字幕，還有兩樣平常看不到的東西：
 * - 「收不到聲音」的提示（[setSilentHint]）：一句話＋〔改用麥克風〕，按了由服務直接換來源，不用回 App。
 * - 專業模式的選單（⋮）：打開或關掉字幕下面那一行除錯資訊。簡易模式沒有這顆按鈕，也沒有那一行。
 *
 * 樣子（大小、透明度、顯示原文、除錯資訊）跟著設定走：[setLook] 可以在顯示中隨時呼叫。
 */
class SubtitleOverlay(
    private val context: Context,
    look: SubtitleLook,
    private val actions: Actions = Actions(),
) {
    /** 浮動字幕上的操作，都交給服務處理。 */
    class Actions(
        val onClose: () -> Unit = {},
        /** 按了「改用麥克風」。 */
        val onUseMic: () -> Unit = {},
        /** 點一下字幕（或選單裡）切換顯示原文：要存回設定，App 裡的「字幕樣式」才會一致。 */
        val onShowOriginal: (Boolean) -> Unit = {},
        /** 選單裡打開或關掉除錯資訊那一行。 */
        val onDebugLine: (Boolean) -> Unit = {},
    )

    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private var look = look
    private var attached = false

    private val sourceView = TextView(context).apply {
        setTextColor(OverlayPalette.ON_SCRIM_DIM)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.START
        setShadowLayer(4f, 0f, 1f, Color.BLACK)
    }

    private val textView = TextView(context).apply {
        setTextColor(OverlayPalette.ON_SCRIM)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 4
        ellipsize = TextUtils.TruncateAt.START
        setShadowLayer(6f, 0f, 2f, Color.BLACK)
        setLineSpacing(0f, 1.1f)
    }

    /** 最新那一句的除錯資訊（專業模式在選單打開才顯示）。 */
    private val debugView = TextView(context).apply {
        setTextColor(OverlayPalette.ON_SCRIM_DIM)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        typeface = Typeface.MONOSPACE
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    private val hintText = TextView(context).apply {
        text = SILENT_HINT
        setTextColor(OverlayPalette.ON_SCRIM)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    }

    private val micButton = TextView(context).apply {
        text = USE_MIC
        setTextColor(OverlayPalette.PRIMARY_DARK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(16), 0, dp(16), 0)
        background = pill(OverlayPalette.LIVE)
        setOnClickListener { actions.onUseMic() }
    }

    /** 「收不到聲音？…」＋〔改用麥克風〕。 */
    private val hintRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        addView(hintText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(
            micButton,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) },
        )
    }

    private val originalChip = chip { toggleOriginal() }
    private val debugChip = chip {
        val on = !this.look.debugLine
        setLook(this.look.copy(debugLine = on))
        actions.onDebugLine(on)
    }

    /** 選單：一排可以開關的選項，接在字幕下面（不另外開視窗，免得擋住更多畫面）。 */
    private val menuRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        visibility = View.GONE
        addView(originalChip)
        addView(
            debugChip,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) },
        )
    }

    private val closeView = cornerButton("✕", "停止字幕") { actions.onClose() }

    private val menuView = cornerButton("⋮", "字幕選項") {
        menuRow.visibility = if (menuRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(sourceView)
        addView(textView)
        addView(debugView, spaced(4))
        addView(hintRow, spaced(8))
        addView(menuRow, spaced(8))
    }

    private val corner = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(menuView, LinearLayout.LayoutParams(dp(CORNER_DP), dp(CORNER_DP)))
        addView(closeView, LinearLayout.LayoutParams(dp(CORNER_DP), dp(CORNER_DP)))
    }

    private val backdrop = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }

    private val root = FrameLayout(context).apply {
        background = backdrop
        addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(
            corner,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END),
        )
    }

    /** 整個字幕視窗的 View（畫面測試直接畫這個）。 */
    internal val view: View get() = root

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

    init {
        setLook(look)
    }

    /** [initial]：還沒有字幕時先顯示的一句（正在聽什麼）。 */
    @SuppressLint("ClickableViewAccessibility")
    fun show(initial: String) {
        if (attached) return
        layoutForScreen(resetY = true)
        setTexts("", initial)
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
                    if (!moved) toggleOriginal()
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

    /** 設定改了（字幕樣式、專業模式的開關）：顯示中的字幕馬上跟著變。 */
    fun setLook(look: SubtitleLook) {
        this.look = look
        sourceView.setTextSize(TypedValue.COMPLEX_UNIT_SP, look.fontSp * 0.68f)
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, look.fontSp.toFloat())
        // 底色固定用深色（不透明度是使用者調的）：底下的影片是深是淺，白色的字都看得清楚
        backdrop.setColor(ColorUtils.setAlphaComponent(OverlayPalette.SCRIM, (look.opacity * 255).toInt().coerceIn(0, 255)))
        // 簡易模式沒有選單：按鈕不在，文字就可以寬一點
        menuView.visibility = if (look.debugMenu) View.VISIBLE else View.GONE
        if (!look.debugMenu) menuRow.visibility = View.GONE
        column.setPadding(dp(14), dp(8), dp(if (look.debugMenu) CORNER_DP * 2 else CORNER_DP), dp(10))
        styleChip(originalChip, "顯示原文", look.showOriginal)
        styleChip(debugChip, "除錯資訊", look.debugLine)
        refresh()
    }

    /** [debug]：這一句的除錯資訊（一行）；只有專業模式在選單打開那一行時才看得到。 */
    fun setTexts(source: String, translation: String, debug: String? = null) {
        sourceView.text = source
        textView.text = translation
        debugView.text = debug.orEmpty()
        refresh()
    }

    /** 顯示或收起「收不到聲音？這個 App 可能不讓擷取」〔改用麥克風〕。 */
    fun setSilentHint(show: Boolean) {
        hintRow.visibility = if (show) View.VISIBLE else View.GONE
    }

    fun remove() {
        if (attached) {
            runCatching { wm.removeView(root) }
            attached = false
        }
    }

    private fun toggleOriginal() {
        val on = !look.showOriginal
        setLook(look.copy(showOriginal = on))
        actions.onShowOriginal(on)
    }

    /** 沒有內容的那幾行不佔位置。 */
    private fun refresh() {
        sourceView.visibility = if (look.showOriginal && sourceView.text.isNotEmpty()) View.VISIBLE else View.GONE
        debugView.visibility = if (look.debugLine && debugView.text.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun spaced(topDp: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(topDp) }

    private fun pill(color: Int) = GradientDrawable().apply {
        cornerRadius = dp(24).toFloat()
        setColor(color)
    }

    /** 右上角的小按鈕（✕、⋮）。 */
    private fun cornerButton(glyph: String, description: String, onClick: () -> Unit) = TextView(context).apply {
        text = glyph
        contentDescription = description
        setTextColor(OverlayPalette.ON_SCRIM_DIM)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    private fun chip(onClick: () -> Unit) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(16), 0, dp(16), 0)
        setOnClickListener { onClick() }
    }

    /** 開著的選項：亮色底加打勾（不只靠顏色）；關著的只有外框。 */
    private fun styleChip(v: TextView, label: String, on: Boolean) {
        v.text = if (on) "✓ $label" else label
        v.setTextColor(if (on) OverlayPalette.PRIMARY_DARK else OverlayPalette.ON_SCRIM)
        v.background = if (on) {
            pill(OverlayPalette.LIVE)
        } else {
            pill(Color.TRANSPARENT).apply { setStroke(dp(1), OverlayPalette.ON_SCRIM_DIM) }
        }
    }

    companion object {
        /** 設計規格 S5 的原句。 */
        const val SILENT_HINT = "收不到聲音？這個 App 可能不讓擷取"
        const val USE_MIC = "改用麥克風"

        /** 右上角按鈕的邊長。比一般的 48dp 小一點：字幕浮在影片上，佔的地方越少越好。 */
        private const val CORNER_DP = 40
    }
}
