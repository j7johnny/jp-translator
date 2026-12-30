package tw.jptranslator.service

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import android.view.Display
import android.view.WindowManager
import tw.jptranslator.core.ScreenMode

/**
 * 外觀頁的「在螢幕上試試看」：只把浮動按鈕放到螢幕上，讓人先拖拖看、拉出選單看看；
 * 不擷取螢幕、不啟動 [ScreenTranslateService]，所以也不需要通知和擷取螢幕的授權。
 *
 * 按鈕就是螢幕翻譯用的那一顆（[ScreenBubble] 的試用狀態），大小、靠邊的樣子、拉多遠打開選單都和真的一樣。
 * 它是浮在所有 App 上面的視窗，所以呼叫端要負責在離開那一頁、App 退到背景時呼叫 [hide]。
 *
 * - [onGesture]：點了一下（false）或按住了（true）。試用時不會翻譯，呼叫端用它說明真的開始之後會發生什麼。
 * - [onModeChosen]：在選單裡選了另一種翻譯方式。
 * - [onClosed]：使用者自己收起來了（拖到 ✕、或選單的「收起」）。
 */
class ScreenBubbleTrial(
    context: Context,
    private val onGesture: (hold: Boolean) -> Unit,
    private val onModeChosen: (ScreenMode) -> Unit,
    private val onClosed: () -> Unit,
) {
    private val app = context.applicationContext
    private var bubble: ScreenBubble? = null
    private val handler = Handler(Looper.getMainLooper())

    // 按住翻譯是手指一碰到就算按住，拖曳按鈕時也會先碰到：按著不動一下子才當成「想試按住」
    private val held = Runnable { onGesture(true) }

    val showing: Boolean get() = bubble != null

    /**
     * 把按鈕放到螢幕上。沒有「顯示在其他 App 上層」的權限、或系統不讓加視窗時回傳 false。
     * 已經顯示就只更新樣子。
     */
    fun show(style: BubbleStyle, mode: ScreenMode): Boolean {
        bubble?.let {
            update(style, mode)
            return true
        }
        if (!AndroidSettings.canDrawOverlays(app)) return false
        // 和服務一樣用專門給浮動視窗用的 Context，螢幕旋轉後拿到的大小才對
        val wc = runCatching {
            val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            app.createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        }.getOrDefault(app)
        val b = ScreenBubble(
            wc,
            onPress = {},
            onHoldStart = { handler.postDelayed(held, HOLD_MS) },
            onHoldEnd = { handler.removeCallbacks(held) },
            onTap = { onGesture(false) },
            onModeChosen = onModeChosen,
            onClose = {
                hide()
                onClosed()
            },
            trial = true,
        )
        b.setStyle(style)
        b.setMode(mode)
        if (!b.show()) {
            // 拖曳提示的那層可能已經加上去了
            b.remove()
            return false
        }
        bubble = b
        return true
    }

    /** 設定一改就套用到試用的按鈕上（沒有顯示時什麼都不做）。 */
    fun update(style: BubbleStyle, mode: ScreenMode) {
        val b = bubble ?: return
        b.setStyle(style)
        b.setMode(mode)
    }

    /** 螢幕旋轉後還靠在原本那一邊。 */
    fun keepOnScreen() {
        bubble?.keepOnScreen()
    }

    fun hide() {
        handler.removeCallbacks(held)
        bubble?.remove()
        bubble = null
    }

    private companion object {
        const val HOLD_MS = 400L
    }
}
