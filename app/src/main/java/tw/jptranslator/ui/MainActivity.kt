package tw.jptranslator.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.ui.common.CrashReportDialog
import tw.jptranslator.ui.camera.CameraScreen
import tw.jptranslator.ui.conversation.ConversationScreen
import tw.jptranslator.ui.models.ModelsScreen
import tw.jptranslator.ui.settings.SettingsScreen
import tw.jptranslator.ui.subtitles.SubtitlesScreen
import tw.jptranslator.ui.theme.JpTranslatorTheme

enum class Tab(val key: String, val label: String, val icon: ImageVector) {
    CONVERSATION("conversation", "對話", Icons.Outlined.Forum),
    CAMERA("camera", "相機", Icons.Outlined.CameraAlt),
    SUBTITLES("subtitles", "字幕", Icons.Outlined.ClosedCaption),
    MODELS("models", "模型", Icons.Outlined.Memory),
    SETTINGS("settings", "設定", Icons.Outlined.Settings),
}

class MainActivity : ComponentActivity() {

    /** 從其他 App 分享或選取文字過來要翻譯的內容。 */
    private val incomingText = MutableStateFlow<String?>(null)
    private val requestedTab = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            JpTranslatorTheme {
                AppRoot(incomingText, requestedTab)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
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
    }

    companion object {
        const val EXTRA_TAB = "tab"
    }
}

@Composable
private fun AppRoot(incoming: MutableStateFlow<String?>, requestedTab: MutableStateFlow<String?>) {
    var tab by rememberSaveable { mutableStateOf(Tab.CONVERSATION) }
    val requested by requestedTab.collectAsState()
    val incomingText by incoming.collectAsState()

    LaunchedEffect(requested) {
        requested?.let { key ->
            Tab.entries.firstOrNull { it.key == key }?.let { tab = it }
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

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (tab) {
                Tab.CONVERSATION -> ConversationScreen(conversationVm, incomingText) { incoming.value = null }
                Tab.CAMERA -> CameraScreen(cameraVm)
                Tab.SUBTITLES -> SubtitlesScreen(onOpenModels = { tab = Tab.MODELS })
                Tab.MODELS -> ModelsScreen()
                Tab.SETTINGS -> SettingsScreen()
            }
        }
    }
}
