package tw.jptranslator.ui.screen

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.outlined.AdsClick
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.QuickTiles
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.ScreenTranslateService
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.ui.camera.CameraViewModel
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceCard
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.ContextEnd
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.findActivity
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.EngineSheet
import tw.jptranslator.ui.engine.SetupCard

/** 這一頁打開的面板（bottom sheet）。 */
private enum class Panel { NONE, HELP, LOOK, SPEED, ENGINE }

/** 請服務啟動之後最多等多久。通常不到一秒就有結果（開始執行，或留下失敗的原因）。 */
private const val START_WAIT_MS = 4000L

private fun canPostNotifications(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/**
 * 「螢幕」頁：翻譯其他 App 的畫面。這一頁只負責選方式、開始和停止；
 * 真正的翻譯在 [ScreenTranslateService] 裡，用浮動按鈕操作。
 *
 * [autoStart]：從捷徑或快速設定方塊進來時，打開這一頁就直接開始。
 */
@Composable
fun ScreenTranslateScreen(vm: CameraViewModel, autoStart: Boolean = false, onAutoStartConsumed: () -> Unit = {}) {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val g = App.graph
    val ui by vm.ui.collectAsState()
    val settings by g.settings.state.collectAsState()
    val mode = settings.screenMode
    val running by ScreenTranslateBus.running.collectAsState()
    val status by ScreenTranslateBus.status.collectAsState()
    val timing by ScreenTranslateBus.timing.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var canNotify by remember { mutableStateOf(canPostNotifications(context)) }
    var notifyHintOff by rememberSaveable { mutableStateOf(false) }
    var panel by rememberSaveable { mutableStateOf(Panel.NONE) }
    // 從捷徑、快速設定方塊開始的：開始之後自動退到背景，回到原本在看的 App
    var leaveAfterStart by remember { mutableStateOf(false) }
    // 正在問系統的權限（通知、螢幕擷取）：按鈕先停用，免得連按兩次
    var asking by remember { mutableStateOf(false) }
    // 已經請服務啟動、還在等結果。記下當時的狀態文字，之後才分得出「新的失敗原因」和上一次留下來的；null＝沒有在等
    var startingFrom by remember { mutableStateOf<String?>(null) }

    // 從系統設定回來時重新檢查懸浮視窗權限（通知權限也一起）
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            canOverlay = Settings.canDrawOverlays(context)
            canNotify = canPostNotifications(context)
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        asking = false
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            startingFrom = ScreenTranslateBus.status.value
            ScreenTranslateService.start(context, result.resultCode, data)
            if (leaveAfterStart) {
                leaveAfterStart = false
                context.findActivity()?.moveTaskToBack(true)
            }
        } else {
            leaveAfterStart = false
            messenger.show("需要允許「螢幕錄製／投放」才能讀取螢幕上的文字")
        }
    }

    fun launch() {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        // 一定要擷取整個螢幕（不是單一 App），譯文的位置才對得上
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        asking = true
        projectionLauncher.launch(intent)
    }

    // 通知權限給不給都繼續（不給只是通知列沒有「停止」，執行中會用橫幅提醒）
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { launch() }

    fun openOverlaySettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            )
        }
    }

    fun openNotificationSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
            )
        }
    }

    fun start() {
        if (!Settings.canDrawOverlays(context)) {
            openOverlaySettings()
        } else if (!canPostNotifications(context)) {
            asking = true
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launch()
        }
    }

    LaunchedEffect(autoStart) {
        if (autoStart) {
            onAutoStartConsumed()
            if (!ScreenTranslateBus.running.value) {
                // 還缺懸浮視窗權限時會先跳去系統設定，那就不要自動離開
                leaveAfterStart = Settings.canDrawOverlays(context)
                start()
            }
        }
    }

    // 服務啟動成功會變成執行中；失敗會留下原因然後自己結束。等到其中一種就放開按鈕
    LaunchedEffect(startingFrom) {
        val before = startingFrom ?: return@LaunchedEffect
        withTimeoutOrNull(START_WAIT_MS) {
            combine(ScreenTranslateBus.running, ScreenTranslateBus.status) { on, text ->
                on || (text.isNotBlank() && text != before)
            }.first { it }
        }
        startingFrom = null
    }

    // 服務回報的狀態不是平常那幾句，就是出了問題（例如翻譯失敗）
    val paused = running && status.startsWith("即時翻譯已暫停")
    val usual = status.isBlank() || status.startsWith("按住") || status.startsWith("點一下") || status.startsWith("即時翻譯中")
    val problem = status.isNotBlank() && !paused && !(running && usual)
    val busy = asking || startingFrom != null
    val tileLabel = stringResource(R.string.tile_screen)

    FeaturePage(
        "螢幕",
        actions = {
            IconButton(onClick = { panel = Panel.HELP }) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "使用說明") }
        },
        context = {
            ContextBar {
                // 螢幕上文字的語言；相機頁用的是同一個（服務執行中也可以換）
                LanguagePair(ui.source, { lang -> if (lang != null) vm.setSource(lang) })
                ContextEnd { EngineChip() }
            }
        },
        bottomBar = {
            PrimaryActionBar {
                if (running) {
                    FilledTonalButton(
                        onClick = { ScreenTranslateService.stop(context) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    ) {
                        Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("停止螢幕翻譯")
                    }
                } else {
                    Button(onClick = ::start, modifier = Modifier.weight(1f), enabled = !busy) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.AutoMirrored.Outlined.ScreenShare, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                asking -> "等待授權…"
                                startingFrom != null -> "啟動中…"
                                else -> "開始螢幕翻譯"
                            },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val inset = Modifier.padding(horizontal = PagePadding)

            SetupCard(inset)

            // 現在的狀態：沒開、執行中、暫停，或是出了什麼問題
            when {
                paused -> StatusCard(StatusKind.IDLE, "已暫停", body = status, footnote = speedSummary(timing), modifier = inset)
                running && problem -> StatusCard(
                    StatusKind.ERROR, "執行中・出了問題",
                    body = status, footnote = speedSummary(timing), modifier = inset,
                )
                running -> StatusCard(
                    StatusKind.LIVE, "執行中",
                    title = "切到其他 App 就能翻譯",
                    body = status.ifBlank { mode.blurb },
                    footnote = speedSummary(timing),
                    modifier = inset,
                )
                else -> StatusCard(
                    if (busy) StatusKind.BUSY else StatusKind.IDLE,
                    when {
                        asking -> "等待授權"
                        busy -> "啟動中"
                        else -> "還沒開始"
                    },
                    title = intro(mode),
                    modifier = inset,
                )
            }

            // 需要處理的事（沒問題時這一段完全不出現）
            if (!running && problem) {
                // 啟動失敗、被系統停掉的原因；下次開始時服務會清掉
                Banner(status, inset, tone = if (status.startsWith("螢幕翻譯已停止")) Tone.WARNING else Tone.ERROR)
            }
            if (!canOverlay) {
                Banner(
                    "要先開啟「顯示在其他應用程式上層」，浮動按鈕和譯文才能顯示在其他 App 上面。",
                    inset,
                    title = "還缺一個權限",
                    actionLabel = "去開啟",
                    onAction = ::openOverlaySettings,
                )
            }
            if (running && !canNotify && !notifyHintOff) {
                Banner(
                    "通知列不會有「停止」。要結束請回到這一頁，或用浮動按鈕的選單。",
                    inset,
                    title = "通知沒有開啟",
                    secondaryLabel = "去開啟",
                    onSecondary = ::openNotificationSettings,
                    onDismiss = { notifyHintOff = true },
                )
            }
            if (subtitlesRunning && !running) {
                Banner(
                    "「字幕」正在擷取手機播放的聲音。Android 同時間只允許一個螢幕擷取，開始螢幕翻譯後那邊會停止。",
                    inset,
                    tone = Tone.WARNING,
                )
            }

            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("翻譯方式", Modifier.padding(horizontal = 8.dp))
                ModeGrid(mode, { m -> g.settings.update { it.copy(screenMode = m) } }, inset)
                HelpText(
                    "${mode.label}${mode.suits}。" + if (running) "執行中也可以從浮動按鈕的選單換。" else "",
                    Modifier.padding(horizontal = PagePadding + 8.dp),
                )
            }

            // 用哪一套引擎找出畫面上的字（相機頁也是同一套）
            val states by g.models.states.collectAsState()
            val ocrError by g.ocr.paddleError.collectAsState()
            val ocr = remember(settings, states, ocrError) { g.ocr.active(UseCase.SCREEN) }
            SettingsGroup("選項") {
                SettingsItem(
                    "浮動按鈕的外觀",
                    body = "大小、靠邊時的樣子、選單要拉多遠、文字提示",
                    onClick = { panel = Panel.LOOK },
                )
                // 漫畫的對話框：直排的欄合併成一句再翻，句子才通順、也翻得快
                SwitchItem(
                    "合併直排文字",
                    settings.mergeVertical,
                    { on -> g.settings.update { it.copy(mergeVertical = on) } },
                    body = "看漫畫時把同一個對話框的每一欄接成一句再翻。合併錯了可以關掉",
                )
                SettingsItem(
                    "文字辨識引擎",
                    body = if (ocr.bundled) {
                        "${ocr.shortName}。直排的漫畫、遊戲文字讀得亂的話，可以換成漫畫版"
                    } else {
                        "${ocr.shortName}。直排文字比較準；覺得慢或有問題可以換回內建的"
                    },
                    onClick = { panel = Panel.ENGINE },
                )
                SettingsItem(
                    "翻譯速度",
                    body = "辨識、翻譯各花了多久",
                    value = speedSummary(timing) ?: if (running) "還沒有資料" else null,
                    onClick = { panel = Panel.SPEED },
                )
            }

            if (!running && !settings.screenTileAdded) {
                Banner(
                    "把「$tileLabel」加到快速設定面板：在任何 App 裡從上方往下拉，點一下就能開始或停止，不用先回到這裡。",
                    inset,
                    title = "更快開始",
                    icon = Icons.Outlined.Lightbulb,
                    // 只是建議，用文字按鈕就好，不要和底下的「開始」搶
                    secondaryLabel = "加入",
                    onSecondary = {
                        QuickTiles.requestAdd(context, screen = true) {
                            g.settings.update { it.copy(screenTileAdded = true) }
                        }
                    },
                    // 關掉＝不再提醒（這個設定只用來決定要不要顯示這張提示）
                    onDismiss = {
                        g.settings.update { it.copy(screenTileAdded = true) }
                        messenger.show("之後想加：下拉快速設定面板 → 編輯，把「$tileLabel」拖進去")
                    },
                )
            }
        }
    }

    when (panel) {
        Panel.NONE -> Unit
        Panel.HELP -> PanelSheet({ panel = Panel.NONE }) { ScreenHelpContent() }
        Panel.LOOK -> PanelSheet({ panel = Panel.NONE }) { BubbleLookPanel() }
        Panel.SPEED -> PanelSheet({ panel = Panel.NONE }) { SpeedPanel(running) }
        Panel.ENGINE -> EngineSheet(UseCase.SCREEN, onDismiss = { panel = Panel.NONE })
    }
}

/** 還沒開始時的一句話：這個功能做什麼（依翻譯方式，浮動按鈕的用法不一樣）。 */
private fun intro(mode: ScreenMode): String = "在其他 App 上面放一顆浮動按鈕「譯」，" + when (mode) {
    ScreenMode.LIVE -> "畫面上的文字會自動翻譯。"
    ScreenMode.TAP -> "點它翻譯畫面上的文字。"
    ScreenMode.HOLD -> "按住它翻譯畫面上的文字。"
    ScreenMode.TAP_HOLD -> "點它或按住它翻譯畫面上的文字。"
}

/** 這種翻譯方式適合什麼時候用（接在名稱後面）。 */
private val ScreenMode.suits: String
    get() = when (this) {
        ScreenMode.LIVE -> "適合網頁、漫畫、文章"
        ScreenMode.TAP -> "適合聊天、選單，也比較省電"
        ScreenMode.HOLD -> "適合遊戲、影片"
        ScreenMode.TAP_HOLD -> "適合有時想看一眼、有時想停下來慢慢看"
    }

private val ScreenMode.icon: ImageVector
    get() = when (this) {
        ScreenMode.LIVE -> Icons.Outlined.Bolt
        ScreenMode.TAP -> Icons.Outlined.AdsClick
        ScreenMode.HOLD -> Icons.Outlined.TouchApp
        ScreenMode.TAP_HOLD -> Icons.Outlined.Gesture
    }

/**
 * 狀態卡：一顆狀態晶片＋現在的情況。
 * [title] 是最重要的一句；[body] 是服務回報的狀態文字；[footnote] 是最近一次的速度。
 */
@Composable
private fun StatusCard(
    kind: StatusKind,
    chip: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    body: String? = null,
    footnote: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerHigh) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusChip(kind, chip)
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
            if (!body.isNullOrBlank()) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    // 出問題時原因就是重點，不要退成次要的顏色
                    color = if (kind == StatusKind.ERROR) scheme.onSurface else scheme.onSurfaceVariant,
                )
            }
            if (footnote != null) {
                Text("最近一次：$footnote", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

/** 四種翻譯方式，兩個一排；同一排的卡片一樣高。 */
@Composable
private fun ModeGrid(selected: ScreenMode, onSelect: (ScreenMode) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenMode.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { m ->
                    ChoiceCard(
                        m.label,
                        selected = m == selected,
                        onClick = { onSelect(m) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        body = m.blurb,
                        icon = m.icon,
                    )
                }
            }
        }
    }
}

/** 包面板內容的 bottom sheet：內容太長可以捲。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PanelSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            content()
        }
    }
}
