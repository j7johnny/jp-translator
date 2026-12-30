package tw.jptranslator.service

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.TextView

/**
 * 螢幕翻譯浮在別的 App 上時的「除錯資訊」：貼在螢幕最上緣（狀態列下面）的一行小字（設計規格 S14）。
 * 只有專業模式、而且在浮動按鈕的選單打開「顯示除錯資訊」才會出現；預設不顯示，免得擋住畫面。
 * 內容由 [ScreenDebug.line] 排好再給進來。
 *
 * 兩件要注意的事：
 * - 這一行是我們自己畫在螢幕上的字，擷取到的畫面裡也會有它。[bounds] 給辨識、比對畫面時避開，
 *   不然會把它當成畫面上的文字拿去翻，而且它每一輪都在變，畫面永遠「停不下來」。
 * - 它不接收觸控，也照 Android 12 的規定不能太不透明（最多 80%），底下的 App 才點得到。
 *   但螢幕上同時有譯文時（譯文那一層也是 80%），兩層疊在一起超過上限，這一條的範圍會點不到底下的 App——
 *   所以只給找問題時暫時打開，而且盡量矮（最多兩行）。
 */
internal class ScreenDebugBar(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val view = TextView(context).apply {
        setTextColor(OverlayPalette.ON_SCRIM)
        // 視窗本身已經是半透明的，底用不透明的深色，字才看得清楚
        setBackgroundColor(OverlayPalette.SCRIM or OPAQUE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        typeface = Typeface.MONOSPACE
        includeFontPadding = false
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(8), dp(2), dp(8), dp(2))
        // 位置、高度一變（字從一行變兩行、螢幕旋轉）就更新要避開的範圍；這時新的樣子還沒畫到螢幕上
        addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> measured(v) }
    }

    private val params = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // 不用 FLAG_LAYOUT_IN_SCREEN：讓系統把它排在狀態列下面（全螢幕的 App 把狀態列藏起來時就貼著螢幕頂端）
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        alpha = runCatching {
            context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        }.getOrDefault(0.8f).coerceIn(0.3f, 0.8f)
    }

    private var attached = false

    @Volatile
    private var area: Rect? = null

    @Volatile
    private var goneAt = 0L

    /**
     * 這一行在螢幕上的位置（整個螢幕的座標），沒有顯示就是 null。可以從任何執行緒讀。
     * 剛收起來的一小段時間還會回傳原本的位置：擷取到的上一張畫面裡可能還有它。
     */
    fun bounds(now: Long = SystemClock.uptimeMillis()): Rect? {
        val r = area ?: return null
        return if (attached || now - goneAt < QUIET_AFTER_MS) r else null
    }

    fun setText(text: String) {
        if (view.text?.toString() != text) view.text = text
    }

    fun show() {
        if (attached) return
        // 還沒排好之前先估一個位置（狀態列下面、整個螢幕寬），第一張擷取到的畫面就避得開
        val metrics = wm.currentWindowMetrics
        val top = metrics.windowInsets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
        val width = metrics.bounds.width()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        area = Rect(0, top, width, top + view.measuredHeight)
        attached = runCatching { wm.addView(view, params) }.isSuccess
        if (!attached) area = null
    }

    fun hide() {
        if (!attached) return
        goneAt = SystemClock.uptimeMillis()
        attached = false
        runCatching { wm.removeView(view) }
    }

    private fun measured(v: View) {
        if (!attached || v.width == 0) return
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val now = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
        // 字從兩行變回一行時不縮小：變矮的那一刻，螢幕上（和擷取到的畫面裡）可能還留著第二行
        val old = area
        if (old != null && old.left == now.left && old.top == now.top && old.right == now.right) now.bottom = maxOf(now.bottom, old.bottom)
        area = now
    }

    private companion object {
        const val OPAQUE = 0xFF000000.toInt()

        /** 收起來之後，等這麼久才相信擷取到的畫面上已經沒有它。 */
        const val QUIET_AFTER_MS = 300L
    }
}
