package tw.jptranslator.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.camera.CameraScreen
import tw.jptranslator.ui.camera.CameraViewModel
import tw.jptranslator.ui.common.CrashReportDialog
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.Messenger
import tw.jptranslator.ui.conversation.ConversationScreen
import tw.jptranslator.ui.conversation.ConversationViewModel
import tw.jptranslator.ui.models.ModelDetailScreen
import tw.jptranslator.ui.models.ModelLibraryScreen
import tw.jptranslator.ui.models.ModelsScreen
import tw.jptranslator.ui.nav.AppNav
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.nav.LocalUseCase
import tw.jptranslator.ui.nav.Page
import tw.jptranslator.ui.nav.Route
import tw.jptranslator.ui.nav.Tab
import tw.jptranslator.ui.onboarding.OnboardingScreen
import tw.jptranslator.ui.onboarding.WhatsNewDialog
import tw.jptranslator.ui.screen.ScreenTranslateScreen
import tw.jptranslator.ui.settings.AboutScreen
import tw.jptranslator.ui.settings.AppearanceScreen
import tw.jptranslator.ui.settings.DiagnosticsScreen
import tw.jptranslator.ui.settings.EngineSettingsScreen
import tw.jptranslator.ui.settings.LanguageSettingsScreen
import tw.jptranslator.ui.settings.PerformanceScreen
import tw.jptranslator.ui.settings.SettingsHome
import tw.jptranslator.ui.settings.SpeechSettingsScreen
import tw.jptranslator.ui.subtitles.SubtitlesPage
import tw.jptranslator.ui.subtitles.SubtitlesScreen
import tw.jptranslator.ui.subtitles.VideoBusyScreen
import tw.jptranslator.ui.text.TextScreen
import tw.jptranslator.ui.text.TextViewModel

private val RouteStackSaver = listSaver<SnapshotStateList<Route>, String>(
    save = { it.map(Route::encode) },
    restore = { it.mapNotNull(Route::decode).toMutableStateList() },
)

/** 目前顯示的是第幾層的哪一頁（0 = 底部導覽的功能頁）。換頁動畫靠它判斷是推進去還是退回來。 */
private data class Shown(val depth: Int, val route: Route?)

/**
 * App 的外殼：第一次使用的導引 → 底部導覽的五個功能頁；設定、模型是推進去的全螢幕頁面。
 */
@Composable
internal fun AppRoot(
    incoming: MutableStateFlow<String?>,
    requestedTab: MutableStateFlow<String?>,
    requestedStart: MutableStateFlow<String?>,
) {
    val g = App.graph
    val settings by g.settings.state.collectAsState()

    // 打開 App 時回到上次用的分頁；如果是被指定分頁叫起來的（通知、捷徑、方塊），一開始就停在那一頁，
    // 不要先閃一下別的分頁（相機頁一出現就會要相機權限）
    var tab by rememberSaveable {
        mutableStateOf(Tab.fromKey(requestedTab.value) ?: Tab.fromKey(g.settings.current.lastTab) ?: Tab.TEXT)
    }
    var subtitlesPage by rememberSaveable {
        mutableStateOf(if (requestedTab.value == "video") SubtitlesPage.VIDEO else SubtitlesPage.LIVE)
    }
    val stack = rememberSaveable(saver = RouteStackSaver) { mutableStateListOf() }
    val requested by requestedTab.collectAsState()
    val start by requestedStart.collectAsState()
    val incomingText by incoming.collectAsState()

    fun go(t: Tab) {
        tab = t
        if (g.settings.current.lastTab != t.key) g.settings.update { it.copy(lastTab = t.key) }
    }

    LaunchedEffect(requested) {
        requested?.let { key ->
            stack.clear()
            when (key) {
                // 模型下載的通知
                "models" -> stack.add(Route(Page.MODELS))
                "settings" -> stack.add(Route(Page.SETTINGS))
                // 影片轉字幕的通知：打開字幕分頁的那個子頁
                "video" -> subtitlesPage = SubtitlesPage.VIDEO
                Tab.SUBTITLES.key -> subtitlesPage = SubtitlesPage.LIVE
            }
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

    // 暫時的訊息（Snackbar）：整個 App 共用一個
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val messenger = remember {
        Messenger { text, actionLabel, onAction ->
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val result = snackbar.showSnackbar(
                    text,
                    actionLabel,
                    withDismissAction = actionLabel == null && text.length > 30,
                    duration = if (actionLabel != null || text.length > 30) SnackbarDuration.Long else SnackbarDuration.Short,
                )
                if (result == SnackbarResult.ActionPerformed) onAction?.invoke()
            }
        }
    }

    val nav = remember {
        AppNav(
            open = { route -> if (stack.lastOrNull() != route) stack.add(route) },
            back = { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) },
            openTab = { stack.clear(); go(it) },
            openVideo = { stack.clear(); subtitlesPage = SubtitlesPage.VIDEO; go(Tab.SUBTITLES) },
        )
    }

    // 第一次使用：先問要用哪些功能、下載需要的模型
    if (!settings.onboardingDone) {
        CompositionLocalProvider(LocalAppNav provides nav, LocalMessenger provides messenger) {
            OnboardingScreen(onDone = { g.settings.update { it.copy(onboardingDone = true) } })
        }
        return
    }
    if (!settings.whatsNewSeen) {
        WhatsNewDialog(onDismiss = { g.settings.update { it.copy(whatsNewSeen = true) } })
    }

    // ViewModel 放在 Activity 層級，切換分頁時各頁的狀態不會不見
    val textVm: TextViewModel = viewModel()
    val conversationVm: ConversationViewModel = viewModel()
    val cameraVm: CameraViewModel = viewModel()

    val screenRunning by ScreenTranslateBus.running.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()

    // 影片轉字幕處理中：其他翻譯功能先停用（暫停後就能用）
    val videoRunning by VideoSubtitleBus.running.collectAsState()
    LaunchedEffect(videoRunning, start) {
        // 從方塊、捷徑要直接開始的這次不算數，免得很久以後按了暫停才突然開始
        if (videoRunning && start != null) requestedStart.value = null
    }

    fun useCaseOf(t: Tab): UseCase = when (t) {
        Tab.TEXT, Tab.CONVERSATION -> UseCase.CONVERSATION
        Tab.CAMERA -> UseCase.CAMERA
        Tab.SCREEN -> UseCase.SCREEN
        Tab.SUBTITLES -> if (subtitlesPage == SubtitlesPage.VIDEO) UseCase.VIDEO_SUBTITLE else UseCase.LIVE_SUBTITLE
    }

    // 每一頁是哪一種功能：換頁時就在背景把那種功能的模型載好。
    // 每次回到畫面都重新說一次（字幕、螢幕翻譯的服務可能在這段時間把重心換走了）
    val useCase = useCaseOf(tab)
    val inSettings = stack.isNotEmpty()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(useCase, inSettings, lifecycleOwner) {
        if (inSettings) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { g.prepare(useCase) }
    }

    BackHandler(enabled = stack.isNotEmpty()) { nav.back() }

    val holder = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalAppNav provides nav, LocalMessenger provides messenger) {
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = Shown(stack.size, stack.lastOrNull()),
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    // 推進去：新的一頁從右邊滑進來；退回來：往右邊滑出去
                    val forward = targetState.depth > initialState.depth
                    val dir = if (forward) 1 else -1
                    (slideInHorizontally(tween(260)) { dir * it / 6 } + fadeIn(tween(200, delayMillis = 60))) togetherWith
                        (slideOutHorizontally(tween(200)) { -dir * it / 6 } + fadeOut(tween(90)))
                },
                label = "route",
            ) { shown ->
                val route = shown.route
                if (route == null) {
                    Scaffold(
                        // 每一頁自己處理上面的狀態列
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        bottomBar = {
                            NavigationBar {
                                Tab.entries.forEach { t ->
                                    val running = (t == Tab.SCREEN && screenRunning) || (t == Tab.SUBTITLES && (subtitlesRunning || videoRunning))
                                    NavigationBarItem(
                                        selected = t == tab,
                                        onClick = { go(t) },
                                        icon = {
                                            BadgedBox(badge = { if (running) Badge(Modifier.semantics { contentDescription = "執行中" }) }) {
                                                Icon(if (t == tab) t.selectedIcon else t.icon, null)
                                            }
                                        },
                                        label = { Text(t.label) },
                                    )
                                }
                            }
                        },
                    ) { padding ->
                        AnimatedContent(
                            targetState = tab,
                            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                            transitionSpec = { fadeIn(tween(200, delayMillis = 60)) togetherWith fadeOut(tween(90)) },
                            label = "tab",
                        ) { current ->
                            CompositionLocalProvider(LocalUseCase provides useCaseOf(current)) {
                                holder.SaveableStateProvider("tab-${current.key}") {
                                    when {
                                        // 字幕分頁自己處理（影片轉字幕那一頁要能用）
                                        videoRunning && current != Tab.SUBTITLES -> VideoBusyScreen(current.label)
                                        else -> when (current) {
                                            Tab.TEXT -> TextScreen(textVm, incomingText) { incoming.value = null }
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
                                            Tab.CONVERSATION -> ConversationScreen(conversationVm)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        holder.SaveableStateProvider("route-${shown.depth}-${route.encode()}") {
                            RoutePage(route, videoRunning)
                        }
                    }
                }
            }
            SnackbarHost(
                snackbar,
                Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding()
                    // 功能頁：浮在底部導覽列上面
                    .padding(bottom = if (stack.isEmpty()) 80.dp else 0.dp),
            )
        }
    }
}

/** 推進去的頁面。處理影片時，會影響影片的那些頁面（模型、引擎、效能、診斷）先鎖起來。 */
@Composable
private fun RoutePage(route: Route, videoRunning: Boolean) {
    val nav = LocalAppNav.current
    val locked = videoRunning && route.page in setOf(
        Page.MODELS, Page.MODEL_LIBRARY, Page.MODEL_DETAIL, Page.ENGINE, Page.PERFORMANCE, Page.DIAGNOSTICS,
    )
    if (locked) {
        VideoBusyScreen("這一頁", onBack = nav.back)
        return
    }
    when (route.page) {
        Page.SETTINGS -> SettingsHome()
        Page.MODELS -> ModelsScreen()
        Page.MODEL_LIBRARY -> ModelLibraryScreen(ModelKind.entries.firstOrNull { it.name == route.arg } ?: ModelKind.LLM)
        Page.MODEL_DETAIL -> ModelDetailScreen(route.arg)
        Page.ENGINE -> EngineSettingsScreen()
        Page.LANGUAGE -> LanguageSettingsScreen()
        Page.SPEECH -> SpeechSettingsScreen()
        Page.APPEARANCE -> AppearanceScreen()
        Page.PERFORMANCE -> PerformanceScreen()
        Page.DIAGNOSTICS -> DiagnosticsScreen()
        Page.ABOUT -> AboutScreen()
    }
}
