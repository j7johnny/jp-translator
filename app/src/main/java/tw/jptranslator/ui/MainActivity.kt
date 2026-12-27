package tw.jptranslator.ui

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import tw.jptranslator.core.StartupGuard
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
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.repeatOnLifecycle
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
import tw.jptranslator.ui.common.LocalUseCase
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.conversation.ConversationScreen
import tw.jptranslator.ui.screen.ScreenTranslateScreen
import tw.jptranslator.ui.settings.SettingsPage
import tw.jptranslator.ui.settings.SettingsTab
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.subtitles.VideoBusyScreen
import tw.jptranslator.ui.subtitles.SubtitlesPage
import tw.jptranslator.ui.subtitles.SubtitlesScreen
import tw.jptranslator.ui.theme.pageGround
import tw.jptranslator.ui.theme.Band
import tw.jptranslator.ui.theme.Hem
import tw.jptranslator.ui.theme.JpTranslatorTheme
import tw.jptranslator.ui.theme.LocalPageIndex
import tw.jptranslator.ui.theme.TabMark
import tw.jptranslator.ui.theme.pressScale
import tw.jptranslator.ui.theme.stateColors
import tw.jptranslator.ui.theme.deco

/** 下方的分頁。順序照使用頻率排：相機、螢幕、字幕最常用，對話其次，設定最後。 */
enum class Tab(val key: String, val label: String, val icon: ImageVector, /** 分頁列上家紋裡的那個字 */ val mark: String) {
    CAMERA("camera", "相機", Icons.Outlined.CameraAlt, "攝"),
    SCREEN("screen", "螢幕", Icons.AutoMirrored.Outlined.ScreenShare, "螢"),
    SUBTITLES("subtitles", "字幕", Icons.Outlined.ClosedCaption, "幕"),
    CONVERSATION("conversation", "對話", Icons.Outlined.Forum, "話"),
    SETTINGS("settings", "設定", Icons.Outlined.Tune, "設");

    companion object {
        /** 「models」是舊版的模型分頁，現在併在設定裡。 */
        fun fromKey(key: String?): Tab? = when (key) {
            "models" -> SETTINGS
            "video" -> SUBTITLES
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
        App.graph.scope.launch { AppShortcuts.publish(applicationContext) }
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            val settings by App.graph.settings.state.collectAsState()
            JpTranslatorTheme(settings.themeMode, settings.style) {
                // 最上面、最下面的橫條一路鋪到狀態列、導覽列後面：橫條是深色的（大多數風格）就用淺色的系統圖示，
                // 淺色的（極簡雜誌的淺色主題）就用深色的
                val lightBand = deco.band.luminance() > 0.5f
                DisposableEffect(lightBand) {
                    val style = if (lightBand) {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    }
                    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                    onDispose { }
                }
                AppRoot(incomingText, requestedTab, requestedStart)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (StartupGuard.safeMode) return
        // 前景服務要在畫面真的出現之後才能啟動
        val (id, restarted) = continueVideo ?: return
        continueVideo = null
        if (VideoSubtitleService.resume(this, id, restarted, withPaused = true) && restarted) {
            Toast.makeText(this, "App 重新開啟了，接著處理影片", Toast.LENGTH_SHORT).show()
        }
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
        intent.getStringExtra(EXTRA_CONTINUE)?.let {
            if (intent.getStringExtra(EXTRA_TOKEN) == App.graph.settings.launchToken) {
                continueVideo = it to intent.getBooleanExtra(EXTRA_RESTARTED, false)
            }
            intent.removeExtra(EXTRA_CONTINUE)
        }
    }

    companion object {
        const val EXTRA_TAB = "tab"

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
    var settingsPage by rememberSaveable { mutableStateOf(SettingsPage.USES) }
    var subtitlesPage by rememberSaveable {
        mutableStateOf(if (requestedTab.value == "video") SubtitlesPage.VIDEO else SubtitlesPage.LIVE)
    }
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
            // 「video」是影片轉字幕的通知：打開字幕分頁的那個子頁
            if (key == "video") subtitlesPage = SubtitlesPage.VIDEO
            if (key == Tab.SUBTITLES.key) subtitlesPage = SubtitlesPage.LIVE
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
        CrashReportDialog(crashes, title = if (crashes.any { it.closed }) "上次 App 意外關閉" else "上次使用時的狀況（App 沒有關閉）") {
            CrashReporter.markSeen(context)
            crashes = emptyList()
        }
    }

    // ViewModel 放在 Activity 層級，切換分頁時對話與相機的狀態不會不見
    val conversationVm: tw.jptranslator.ui.conversation.ConversationViewModel = viewModel()
    val cameraVm: tw.jptranslator.ui.camera.CameraViewModel = viewModel()

    val screenRunning by ScreenTranslateBus.running.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()

    // 影片轉字幕處理中：其他翻譯功能先停用（暫停後就能用）
    val videoRunning by VideoSubtitleBus.running.collectAsState()
    LaunchedEffect(videoRunning, start) {
        // 從方塊、捷徑要直接開始的這次不算數，免得很久以後按了暫停才突然開始
        if (videoRunning && start != null) requestedStart.value = null
    }

    val nav = remember {
        AppNav(
            openModels = { settingsPage = SettingsPage.TRANSLATE_MODELS; go(Tab.SETTINGS) },
            openSpeechModels = { settingsPage = SettingsPage.SPEECH_MODELS; go(Tab.SETTINGS) },
            openOcrModels = { settingsPage = SettingsPage.OCR_MODELS; go(Tab.SETTINGS) },
            openSettings = { settingsPage = SettingsPage.GENERAL; go(Tab.SETTINGS) },
            openUses = { settingsPage = SettingsPage.USES; go(Tab.SETTINGS) },
            openVideo = { subtitlesPage = SubtitlesPage.VIDEO; go(Tab.SUBTITLES) },
        )
    }

    // 每一頁是哪一種用法：狀態列、快速切換面板顯示那種用法的模型；換頁時就在背景把那種用法的模型載好
    val useCase: UseCase? = when (tab) {
        Tab.CAMERA -> UseCase.CAMERA
        Tab.SCREEN -> UseCase.SCREEN
        Tab.SUBTITLES -> if (subtitlesPage == SubtitlesPage.VIDEO) UseCase.VIDEO_SUBTITLE else UseCase.LIVE_SUBTITLE
        Tab.CONVERSATION -> UseCase.CONVERSATION
        Tab.SETTINGS -> null
    }
    // 每次回到畫面都重新說一次（字幕、螢幕翻譯的服務可能在這段時間把重心換走了）
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(useCase, lifecycleOwner) {
        val u = useCase ?: return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { g.prepare(u) }
    }

    CompositionLocalProvider(LocalAppNav provides nav) {
        Scaffold(
            // 每一頁最上面的布條自己會鋪到狀態列後面
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                CompositionLocalProvider(LocalPageIndex provides tab.ordinal) {
                    TabBar(tab, ::go) { t -> (t == Tab.SCREEN && screenRunning) || (t == Tab.SUBTITLES && (subtitlesRunning || videoRunning)) }
                }
            },
        ) { padding ->
            AnimatedContent(
                targetState = tab,
                modifier = Modifier.fillMaxSize().padding(padding).pageGround(),
                transitionSpec = { fadeIn(tween(200, delayMillis = 60)) togetherWith fadeOut(tween(90)) },
                label = "tab",
            ) { current ->
                // 車站風格每個分頁有自己的路線色：這一頁裡的零件用這一頁的
                val pageUseCase = when (current) {
                    Tab.CAMERA -> UseCase.CAMERA
                    Tab.SCREEN -> UseCase.SCREEN
                    Tab.SUBTITLES -> if (subtitlesPage == SubtitlesPage.VIDEO) UseCase.VIDEO_SUBTITLE else UseCase.LIVE_SUBTITLE
                    Tab.CONVERSATION -> UseCase.CONVERSATION
                    Tab.SETTINGS -> null
                }
                CompositionLocalProvider(LocalPageIndex provides current.ordinal, LocalUseCase provides pageUseCase) {
                    when {
                        // 字幕分頁自己處理（影片轉字幕那一頁要能用）；設定也鎖：換模型、改設定會影響正在翻的影片
                        videoRunning && current != Tab.SUBTITLES ->
                            VideoBusyScreen(current.label)
                        else -> when (current) {
                            Tab.CAMERA -> CameraScreen(cameraVm)
                            Tab.SCREEN -> ScreenTranslateScreen(
                                cameraVm,
                                autoStart = start == Tab.SCREEN.key,
                                onAutoStartConsumed = { requestedStart.value = null },
                            )
                            Tab.SUBTITLES -> SubtitlesScreen(
                                autoStart = start == Tab.SUBTITLES.key,
                                onAutoStartConsumed = { requestedStart.value = null },
                                page = subtitlesPage,
                                onPage = { subtitlesPage = it },
                            )
                            Tab.CONVERSATION -> ConversationScreen(conversationVm, incomingText) { incoming.value = null }
                            Tab.SETTINGS -> SettingsTab(settingsPage) { settingsPage = it }
                        }
                    }
                }
            }
        }
    }
}

/** 最下面的分頁列：每個分頁一個記號（和風是家紋，車站是路線色的圓牌…）；正在執行的分頁右上角有一顆醒目的點。 */
@Composable
private fun TabBar(selected: Tab, onSelect: (Tab) -> Unit, running: (Tab) -> Boolean) {
    val w = deco
    val live = stateColors.live
    Band(Modifier.fillMaxWidth(), hem = Hem.TOP) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .height(70.dp)
                .selectableGroup(),
        ) {
            Tab.entries.forEachIndexed { index, t ->
                val on = t == selected
                val source = remember { MutableInteractionSource() }
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .selectable(on, source, ripple(bounded = false, radius = 36.dp, color = w.onBand), role = Role.Tab) { onSelect(t) }
                        .pressScale(source, 0.92f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box {
                        TabMark(t.mark, t.icon, index, on)
                        if (running(t)) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 3.dp, y = (-2).dp)
                                    .size(11.dp)
                                    .background(w.band, CircleShape)
                                    .padding(1.5.dp)
                                    .background(live, CircleShape)
                                    .semantics { contentDescription = "執行中" },
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        t.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        color = w.onBand.copy(alpha = if (on) 1f else 0.72f),
                    )
                }
            }
        }
    }
}
