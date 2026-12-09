package tw.jptranslator.ui

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.service.AppShortcuts
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.ui.camera.CameraScreen
import tw.jptranslator.ui.common.AppNav
import tw.jptranslator.ui.common.CrashReportDialog
import tw.jptranslator.ui.common.LocalAppNav
import tw.jptranslator.ui.conversation.ConversationScreen
import tw.jptranslator.ui.screen.ScreenTranslateScreen
import tw.jptranslator.ui.settings.SettingsPage
import tw.jptranslator.ui.settings.SettingsTab
import tw.jptranslator.ui.subtitles.SubtitlesScreen
import tw.jptranslator.ui.theme.JpTranslatorTheme
import tw.jptranslator.ui.theme.isAppDark
import tw.jptranslator.ui.theme.stateColors

/** 下方的分頁。順序照使用頻率排：相機、螢幕、字幕最常用，對話其次，設定最後。 */
enum class Tab(val key: String, val label: String, val icon: ImageVector) {
    CAMERA("camera", "相機", Icons.Outlined.CameraAlt),
    SCREEN("screen", "螢幕", Icons.AutoMirrored.Outlined.ScreenShare),
    SUBTITLES("subtitles", "字幕", Icons.Outlined.ClosedCaption),
    CONVERSATION("conversation", "對話", Icons.Outlined.Forum),
    SETTINGS("settings", "設定", Icons.Outlined.Tune);

    companion object {
        /** 「models」是舊版的模型分頁，現在併在設定裡。 */
        fun fromKey(key: String?): Tab? = when (key) {
            "models" -> SETTINGS
            else -> entries.firstOrNull { it.key == key }
        }
    }
}

class MainActivity : ComponentActivity() {

    /** 從其他 App 分享或選取文字過來要翻譯的內容。 */
    private val incomingText = MutableStateFlow<String?>(null)
    private val requestedTab = MutableStateFlow<String?>(null)

    /** 從捷徑或快速設定方塊進來：打開分頁後直接開始（「screen」或「subtitles」）。 */
    private val requestedStart = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 有畫面了才開始在背景載入模型（見 App.onCreate 的說明）
        App.graph.warmUp()
        App.graph.scope.launch { AppShortcuts.publish(applicationContext) }
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            val settings by App.graph.settings.state.collectAsState()
            JpTranslatorTheme(settings.themeMode) {
                // 狀態列、導覽列上的圖示顏色要跟著 App 的深淺色（不一定和系統相同）
                val dark = isAppDark
                DisposableEffect(dark) {
                    val style = if (dark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                    onDispose { }
                }
                AppRoot(incomingText, requestedTab, requestedStart)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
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
            requestedTab.value = Tab.CONVERSATION.key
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
    }

    companion object {
        const val EXTRA_TAB = "tab"

        /** 值是分頁的 key（「screen」或「subtitles」）：打開那個分頁並直接開始。 */
        const val EXTRA_START = "start"

        /** 搭配 [EXTRA_START]：值要等於 SettingsStore.launchToken 才會直接開始。 */
        const val EXTRA_TOKEN = "token"
    }
}

@Composable
internal fun AppRoot(
    incoming: MutableStateFlow<String?>,
    requestedTab: MutableStateFlow<String?>,
    requestedStart: MutableStateFlow<String?>,
) {
    val g = App.graph
    // 打開 App 時回到上次用的分頁；如果是被指定分頁叫起來的（通知、捷徑、方塊），一開始就停在那一頁，
    // 不要先閃一下別的分頁（相機頁一出現就會要相機權限）
    var tab by rememberSaveable {
        mutableStateOf(Tab.fromKey(requestedTab.value) ?: Tab.fromKey(g.settings.current.lastTab) ?: Tab.CAMERA)
    }
    var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.TRANSLATE_MODELS) }
    val requested by requestedTab.collectAsState()
    val start by requestedStart.collectAsState()
    val incomingText by incoming.collectAsState()

    fun go(t: Tab) {
        tab = t
        if (g.settings.current.lastTab != t.key) g.settings.update { it.copy(lastTab = t.key) }
    }

    LaunchedEffect(requested) {
        requested?.let { key ->
            if (key == "models") settingsPage = SettingsPage.TRANSLATE_MODELS
            Tab.fromKey(key)?.let { go(it) }
            requestedTab.value = null
        }
    }

    // 上次意外關閉的原因：顯示一次，讓使用者可以複製給開發者
    val context = LocalContext.current
    var crashes by remember { mutableStateOf<List<CrashReporter.Report>>(emptyList()) }
    LaunchedEffect(Unit) {
        crashes = withContext(Dispatchers.IO) { runCatching { CrashReporter.unseen(context) }.getOrDefault(emptyList()) }
    }
    if (crashes.isNotEmpty()) {
        CrashReportDialog(crashes, title = "上次 App 意外關閉") {
            CrashReporter.markSeen(context)
            crashes = emptyList()
        }
    }

    // ViewModel 放在 Activity 層級，切換分頁時對話與相機的狀態不會不見
    val conversationVm: tw.jptranslator.ui.conversation.ConversationViewModel = viewModel()
    val cameraVm: tw.jptranslator.ui.camera.CameraViewModel = viewModel()

    val screenRunning by ScreenTranslateBus.running.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()

    val nav = remember {
        AppNav(
            openModels = { settingsPage = SettingsPage.TRANSLATE_MODELS; go(Tab.SETTINGS) },
            openSpeechModels = { settingsPage = SettingsPage.SPEECH_MODELS; go(Tab.SETTINGS) },
            openSettings = { settingsPage = SettingsPage.GENERAL; go(Tab.SETTINGS) },
        )
    }

    CompositionLocalProvider(LocalAppNav provides nav) {
        Scaffold(
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    Tab.entries.forEach { t ->
                        val running = (t == Tab.SCREEN && screenRunning) || (t == Tab.SUBTITLES && subtitlesRunning)
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { go(t) },
                            icon = {
                                // 螢幕翻譯、字幕正在執行時，分頁上有一個朱色的點
                                BadgedBox(badge = {
                                    if (running) {
                                        Badge(
                                            Modifier.semantics { contentDescription = "執行中" },
                                            containerColor = stateColors.live,
                                        )
                                    }
                                }) { Icon(t.icon, null) }
                            },
                            label = { Text(t.label) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                            ),
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                when (tab) {
                    Tab.CAMERA -> CameraScreen(cameraVm)
                    Tab.SCREEN -> ScreenTranslateScreen(
                        cameraVm,
                        autoStart = start == Tab.SCREEN.key,
                        onAutoStartConsumed = { requestedStart.value = null },
                    )
                    Tab.SUBTITLES -> SubtitlesScreen(
                        autoStart = start == Tab.SUBTITLES.key,
                        onAutoStartConsumed = { requestedStart.value = null },
                    )
                    Tab.CONVERSATION -> ConversationScreen(conversationVm, incomingText) { incoming.value = null }
                    Tab.SETTINGS -> SettingsTab(settingsPage) { settingsPage = it }
                }
            }
        }
    }
}
