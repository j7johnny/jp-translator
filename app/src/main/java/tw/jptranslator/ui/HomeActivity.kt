package tw.jptranslator.ui

import tw.jptranslator.ui.components.DarkBars
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.Flavors
import tw.jptranslator.core.StartupGuard
import tw.jptranslator.service.AppShortcuts
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.nav.Tab
import tw.jptranslator.ui.translate.TranslateViewModel
import tw.jptranslator.ui.theme.AppTheme
import tw.jptranslator.ui.theme.isAppDark

class HomeActivity : ComponentActivity() {

    /** 從其他 App 分享或選取文字過來要翻譯的內容。 */
    private val incomingText = MutableStateFlow<String?>(null)
    private val requestedTab = MutableStateFlow<String?>(null)

    /** 從捷徑或快速設定方塊進來：打開分頁後直接開始（「screen」或「subtitles」）。 */
    private val requestedStart = MutableStateFlow<String?>(null)

    /** 畫面出現後要接著處理的影片工作，和 App 是不是剛為了它重新開啟。 */
    private var continueVideo: Pair<String, Boolean>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 上次一打開就閃退（或這次建立元件失敗）：只顯示原因
        if (StartupGuard.safeMode) {
            SafeMode.show(this)
            return
        }
        enableEdgeToEdge()
        // 有畫面了才開始在背景載入模型（見 App.onCreate 的說明）
        App.graph.warmUp()
        App.graph.scope.launch {
            runCatching { Flavors.repair(applicationContext) }
            AppShortcuts.publish(applicationContext)
        }
        if (savedInstanceState == null) {
            handleIntent(intent)
        } else {
            // App 自己收掉之後又打開（見 LeaveWatch）：翻譯頁的卡片放回去
            App.graph.takeLeftPage()?.let { ViewModelProvider(this)[TranslateViewModel::class.java].putBack(it) }
        }
        setContent {
            val settings by App.graph.settings.state.collectAsState()
            AppTheme(settings.themeMode, settings.dynamicColor, settings.skin) {
                // 內容一路鋪到狀態列、導覽列後面；系統圖示的深淺跟著 App 的主題（不是系統的）
                val dark = isAppDark
                // 有些包裝的標題列、導覽列是深色的：淺色主題也要用白的圖示
                val header = dark || DarkBars.header > 0
                val nav = dark || DarkBars.nav > 0
                DisposableEffect(header, nav) {
                    fun style(dark: Boolean) = if (dark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = style(header), navigationBarStyle = style(nav))
                    onDispose { }
                }
                AppRoot(incomingText, requestedTab, requestedStart)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (StartupGuard.safeMode) return
        // 上次下載到一半 App 被關掉的，接著下載（從已經下載好的地方接著傳）
        runCatching { App.graph.models.resumePending() }
        // 前景服務要在畫面真的出現之後才能啟動
        val (id, restarted) = continueVideo ?: return
        continueVideo = null
        if (VideoSubtitleService.resume(this, id, restarted, withPaused = true) && restarted) {
            Toast.makeText(this, "App 重新開啟了，接著處理影片", Toast.LENGTH_SHORT).show()
        }
    }

    /** 從這裡打開的其他畫面（檔案選擇器、擷取螢幕的詢問、系統設定、瀏覽器）都會經過這裡：等一下會回來，不要太快把 App 收掉。 */
    @Deprecated("Deprecated in Java")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        if (!StartupGuard.safeMode) App.graph.leave.openedOther()
        @Suppress("DEPRECATION")
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onNewIntent(intent: Intent) {
        if (StartupGuard.safeMode) {
            super.onNewIntent(intent)
            return
        }
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        // 從「最近使用的 App」重新打開時，系統會把當初的 Intent 再送一次：
        // 那時不要再翻譯一次分享進來的文字，也不要再自動開始螢幕翻譯
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val text = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }
        if (!text.isNullOrBlank()) {
            incomingText.value = text.take(2000)
            requestedTab.value = Tab.TRANSLATE.key
        }
        intent.getStringExtra(EXTRA_TAB)?.let { requestedTab.value = it }
        intent.getStringExtra(EXTRA_START)?.let {
            requestedTab.value = it
            // 只有 App 自己發的（方塊、捷徑，帶著這次安裝專屬的代碼）才直接開始；
            // 其他 App 送來的 Intent 只會打開分頁，不能叫 App 自己開始收音或擷取
            if (intent.getStringExtra(EXTRA_TOKEN) == App.graph.settings.launchToken) requestedStart.value = it
            // 同一個 Intent 之後又被送進來（例如畫面重建）時不要再開始一次
            intent.removeExtra(EXTRA_START)
        }
        intent.getStringExtra(EXTRA_CONTINUE)?.let {
            if (intent.getStringExtra(EXTRA_TOKEN) == App.graph.settings.launchToken) {
                continueVideo = it to intent.getBooleanExtra(EXTRA_RESTARTED, false)
            }
            intent.removeExtra(EXTRA_CONTINUE)
        }
    }

    companion object {
        const val EXTRA_TAB = "tab"

        /** [EXTRA_TAB] 的值：實驗「溫度比較」（為了它重新開啟 App 之後，直接回到那一頁）。 */
        const val TAB_HEAT = "heat"

        /** 值是分頁的 key（「screen」或「subtitles」）：打開那個分頁並直接開始。 */
        const val EXTRA_START = "start"

        /** 搭配 [EXTRA_START]：值要等於 SettingsStore.launchToken 才會直接開始。 */
        const val EXTRA_TOKEN = "token"

        /** 影片工作的 id：打開影片轉字幕，接著處理它（一樣要有 [EXTRA_TOKEN]）。 */
        private const val EXTRA_CONTINUE = "continueVideo"
        private const val EXTRA_RESTARTED = "restarted"

        /** 讓 [intent] 打開 App 後接著處理影片 [jobId]。[restarted]：App 就是為了它重新開啟的，不要再來一次。 */
        fun continueVideo(intent: Intent, jobId: String, restarted: Boolean = false): Intent = intent
            .putExtra(EXTRA_TAB, VideoSubtitleService.NOTIFICATION_TAB)
            .putExtra(EXTRA_CONTINUE, jobId)
            .putExtra(EXTRA_RESTARTED, restarted)
            .putExtra(EXTRA_TOKEN, App.graph.settings.launchToken)
    }
}
