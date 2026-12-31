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
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.ui.nav.toolPage
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.camera.CameraScreen
import tw.jptranslator.ui.camera.CameraViewModel
import tw.jptranslator.ui.common.CrashReportDialog
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.Messenger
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
import tw.jptranslator.ui.screen.BubbleLookPanel
import tw.jptranslator.ui.screen.ScreenTranslateScreen
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.settings.AboutScreen
import tw.jptranslator.ui.settings.AppearanceScreen
import tw.jptranslator.ui.settings.DiagnosticsScreen
import tw.jptranslator.ui.settings.HeatScreen
import tw.jptranslator.ui.settings.EngineSettingsScreen
import tw.jptranslator.ui.settings.FlavorScreen
import tw.jptranslator.ui.settings.LanguageSettingsScreen
import tw.jptranslator.ui.settings.PerformanceScreen
import tw.jptranslator.ui.settings.QairtScreen
import tw.jptranslator.ui.settings.SettingsHome
import tw.jptranslator.ui.settings.SpeechSettingsScreen
import tw.jptranslator.ui.subtitles.SubtitlesScreen
import tw.jptranslator.ui.translate.TranslateScreen
import tw.jptranslator.ui.translate.PhrasesScreen
import tw.jptranslator.ui.more.MoreScreen
import tw.jptranslator.ui.models.DownloadsScreen
import tw.jptranslator.ui.settings.MemorySettingsScreen
import tw.jptranslator.ui.settings.NpuScreen
import tw.jptranslator.ui.settings.LogScreen
import tw.jptranslator.ui.subtitles.VideoSubtitleScreen
import tw.jptranslator.ui.subtitles.VideoBusyScreen

private val RouteStackSaver = listSaver<SnapshotStateList<Route>, String>(
    save = { it.map(Route::encode) },
    restore = { it.mapNotNull(Route::decode).toMutableStateList() },
)

/** 直接打開「溫度比較」時，返回鍵照樣一層一層退回去。 */
private val HEAT_ROUTES = arrayOf(Route(Page.SETTINGS), Route(Page.DIAGNOSTICS), Route(Page.HEAT))
private val QAIRT_ROUTES = arrayOf(Route(Page.SETTINGS), Route(Page.DIAGNOSTICS), Route(Page.QAIRT))

/** 目前顯示的是第幾層的哪一頁（0 = 底部導覽的功能頁）。換頁動畫靠它判斷是推進去還是退回來。 */
private data class Shown(val depth: Int, val route: Route?)

/**
 * App 的外殼：第一次使用的導引 → 底部導覽的五格（翻譯、相機、螢幕、字幕、更多）；
 * 「更多」裡的工具和管理項目（影片轉字幕、下載內容、設定…）是推進去的全螢幕頁面。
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
        mutableStateOf(Tab.fromKey(requestedTab.value) ?: Tab.fromKey(g.settings.current.lastTab) ?: Tab.TRANSLATE)
    }
    val stack = rememberSaveable(saver = RouteStackSaver) {
        // 影片轉字幕的通知：一開始就停在「更多」裡的那一頁。
        // 溫度比較也是：先出現功能頁的話，那一頁會把文字辨識放上 NPU，又不能測了
        if (requestedTab.value == HomeActivity.TAB_HEAT) mutableStateListOf(*HEAT_ROUTES) else if (requestedTab.value == HomeActivity.TAB_QAIRT) mutableStateListOf(*QAIRT_ROUTES) else VideoSubtitleService.kindOfTab(requestedTab.value)?.let { mutableStateListOf(Route(toolPage(it))) } ?: mutableStateListOf()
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
            stack.clear()
            when (key) {
                // 模型下載的通知
                "models" -> stack.add(Route(Page.DOWNLOADS))
                "settings" -> stack.add(Route(Page.SETTINGS))
                HomeActivity.TAB_HEAT -> stack.addAll(HEAT_ROUTES)
                HomeActivity.TAB_QAIRT -> stack.addAll(QAIRT_ROUTES)
                // 影片轉字幕（和其他三個工具）的通知：「更多」裡的那一頁
                else -> VideoSubtitleService.kindOfTab(key)?.let { stack.add(Route(toolPage(it))) }
            }
            (Tab.fromKey(key) ?: Tab.MORE.takeIf { key == "models" || key == "settings" })?.let { go(it) }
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
        // 裡面的「去檢測」要能跳頁：要拿得到導覽
        CompositionLocalProvider(LocalAppNav provides nav, LocalMessenger provides messenger) {
            WhatsNewDialog(onDismiss = { g.settings.update { it.copy(whatsNewSeen = true) } })
        }
    }

    // ViewModel 放在 Activity 層級，切換分頁時各頁的狀態不會不見
    val cameraVm: CameraViewModel = viewModel()

    val screenRunning by ScreenTranslateBus.running.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()

    // 影片轉字幕處理中：其他翻譯功能先停用（暫停後就能用）
    val videoRunning by VideoSubtitleBus.running.collectAsState()
    LaunchedEffect(videoRunning, start) {
        // 從方塊、捷徑要直接開始的這次不算數，免得很久以後按了暫停才突然開始
        if (videoRunning && start != null) requestedStart.value = null
    }

    fun useCaseOf(t: Tab): UseCase? = when (t) {
        Tab.TRANSLATE -> UseCase.CONVERSATION
        Tab.CAMERA -> UseCase.CAMERA
        Tab.SCREEN -> UseCase.SCREEN
        Tab.SUBTITLES -> UseCase.LIVE_SUBTITLE
        Tab.MORE -> null
    }

    // 每一頁是哪一種功能：換頁時就在背景把那種功能的模型載好。
    // 每次回到畫面都重新說一次（字幕、螢幕翻譯的服務可能在這段時間把重心換走了）
    val useCase = useCaseOf(tab)
    val inSettings = stack.isNotEmpty()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(useCase, inSettings, lifecycleOwner) {
        if (inSettings || useCase == null) return@LaunchedEffect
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
                                    // 影片轉字幕在「更多」裡：處理中時那一格有紅點
                                    val running = (t == Tab.SCREEN && screenRunning) || (t == Tab.SUBTITLES && subtitlesRunning) || (t == Tab.MORE && videoRunning)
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
                                        // 字幕分頁自己處理；「更多」照常能用（影片轉字幕在裡面）
                                        videoRunning && current != Tab.SUBTITLES && current != Tab.MORE -> VideoBusyScreen(current.label)
                                        else -> when (current) {
                                            Tab.TRANSLATE -> TranslateScreen(incomingText) { incoming.value = null }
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
                                            Tab.MORE -> MoreScreen()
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

/** 推進去的頁面。處理影片時，會影響影片的那些頁面（下載內容、模型、引擎、效能、NPU、診斷）先鎖起來。 */
@Composable
private fun RoutePage(route: Route, videoRunning: Boolean) {
    val nav = LocalAppNav.current
    val locked = videoRunning && route.page in setOf(
        Page.DOWNLOADS, Page.MODELS, Page.MODEL_LIBRARY, Page.MODEL_DETAIL, Page.ENGINE, Page.PERFORMANCE, Page.NPU, Page.DIAGNOSTICS, Page.HEAT, Page.QAIRT,
    )
    if (locked) {
        VideoBusyScreen("這一頁", onBack = nav.back)
        return
    }
    when (route.page) {
        Page.SETTINGS -> SettingsHome()
        Page.BUBBLE_LOOK -> SubPage("浮動按鈕外觀", onBack = nav.back) { BubbleLookPanel() }
        Page.VIDEO -> VideoSubtitleScreen()
        Page.SUBTITLE_FILES -> VideoSubtitleScreen(JobKind.SUBTITLE)
        Page.RECORDINGS -> VideoSubtitleScreen(JobKind.RECORDING)
        Page.DOCUMENTS -> VideoSubtitleScreen(JobKind.DOCUMENT)
        Page.PHRASES -> PhrasesScreen()
        Page.DOWNLOADS -> DownloadsScreen()
        Page.MEMORY -> MemorySettingsScreen()
        Page.NPU -> NpuScreen()
        Page.LOG -> LogScreen(route.arg.toLongOrNull())
        Page.MODELS -> ModelsScreen()
        Page.MODEL_LIBRARY -> ModelLibraryScreen(ModelKind.entries.firstOrNull { it.name == route.arg } ?: ModelKind.LLM)
        Page.MODEL_DETAIL -> ModelDetailScreen(route.arg)
        Page.ENGINE -> EngineSettingsScreen()
        Page.LANGUAGE -> LanguageSettingsScreen()
        Page.SPEECH -> SpeechSettingsScreen()
        Page.APPEARANCE -> AppearanceScreen()
        Page.FLAVOR -> FlavorScreen()
        Page.PERFORMANCE -> PerformanceScreen()
        Page.DIAGNOSTICS -> DiagnosticsScreen()
        Page.HEAT -> HeatScreen()
        Page.QAIRT -> QairtScreen()
        Page.ABOUT -> AboutScreen()
    }
}
