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
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.EngineMode
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.QuickTiles
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.ScreenTranslateService
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.ui.camera.CameraViewModel
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.nav.Page
import tw.jptranslator.ui.nav.Route
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.blocked
import tw.jptranslator.ui.components.findActivity
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.components.rememberResumeTick
import tw.jptranslator.ui.engine.EngineSheet

/** 這一頁打開的東西：下方的面板（說明、速度、辨識引擎），或推進去的「浮動按鈕外觀」。 */
private enum class Panel { NONE, HELP, SPEED, ENGINE }

/** 請服務啟動之後最多等多久。通常不到一秒就有結果（開始執行，或留下失敗的原因）。 */
private const val START_WAIT_MS = 4000L

/** 系統的權限視窗有跳出來的話，使用者再快也要這麼久才按得到；比這更快回來就是系統根本沒問。 */
private const val NO_DIALOG_MS = 350L

private fun canPostNotifications(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/**
 * 「螢幕」頁（設計規格 S4）：翻譯其他 App 的畫面。這一頁只負責選方式、開始和停止、調整浮動按鈕；
 * 真正的翻譯在 [ScreenTranslateService] 裡，用浮動按鈕操作。
 *
 * 這個函式處理 Android 的事（權限、螢幕擷取的授權、啟動服務），畫面交給：
 * - [ScreenPermissionPage]：「顯示在其他 App 上層」或「通知」還沒允許時，整頁只有引導；
 * - [ScreenPage]：操作畫面；
 * - [BubbleLookPanel]：浮動按鈕外觀（推進去的一頁）。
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
    val running by ScreenTranslateBus.running.collectAsState()
    val status by ScreenTranslateBus.status.collectAsState()
    val timing by ScreenTranslateBus.timing.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()
    val pro = isProMode()
    var notifyHintOff by rememberSaveable { mutableStateOf(false) }
    var panel by rememberSaveable { mutableStateOf(Panel.NONE) }
    val nav = LocalAppNav.current
    // 從捷徑、快速設定方塊開始的：開始之後自動退到背景，回到原本在看的 App
    var leaveAfterStart by remember { mutableStateOf(false) }
    // 從捷徑、快速設定方塊進來但權限還沒給齊：先走引導，全部允許後接著開始
    var startWhenAllowed by remember { mutableStateOf(false) }
    // 系統正在問要不要擷取螢幕：按鈕先停用，免得連按兩次
    var asking by remember { mutableStateOf(false) }
    // 已經請服務啟動、還在等結果。記下當時的狀態文字，之後才分得出「新的失敗原因」和上一次留下來的；null＝沒有在等
    var startingFrom by remember { mutableStateOf<String?>(null) }

    // 每次回到這個畫面（從系統設定、系統的權限視窗回來）都重新檢查
    val tick = rememberResumeTick()
    val canOverlay = remember(tick) { Settings.canDrawOverlays(context) }
    var canNotify by remember(tick) { mutableStateOf(canPostNotifications(context)) }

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

    // 通知：先用系統的視窗問。拒絕過兩次之後系統不會再跳視窗（要求一送出就被拒絕），那就直接帶到系統設定
    var notifyAskedAt by remember { mutableStateOf(0L) }
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        canNotify = granted
        if (granted) return@rememberLauncherForActivityResult
        val activity = context.findActivity()
        val canAskAgain = activity != null &&
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        if (canAskAgain) return@rememberLauncherForActivityResult
        if (SystemClock.elapsedRealtime() - notifyAskedAt < NO_DIALOG_MS) {
            // 系統沒有跳視窗就直接說不行：只能到系統設定開
            openNotificationSettings()
        } else {
            messenger.show("還沒允許通知。也可以到系統設定開啟", "去設定") { openNotificationSettings() }
        }
    }

    val needs = screenPermissionNeeds(
        canOverlay = canOverlay,
        canNotify = canNotify,
        onOverlay = ::openOverlaySettings,
        onNotify = {
            notifyAskedAt = SystemClock.elapsedRealtime()
            notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        },
    )
    val blocked = needs.blocked()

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
            messenger.show("要允許擷取螢幕，才看得到畫面上的字")
        }
    }

    fun start() {
        // 權限沒給齊時畫面上是引導、沒有開始鈕；這裡只是保險
        if (!Settings.canDrawOverlays(context) || !canPostNotifications(context)) return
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

    LaunchedEffect(autoStart) {
        if (autoStart) {
            onAutoStartConsumed()
            if (!ScreenTranslateBus.running.value) {
                if (Settings.canDrawOverlays(context) && canPostNotifications(context)) {
                    leaveAfterStart = true
                    start()
                } else {
                    // 還要先去允許權限：允許完接著開始，但那時就不自動離開了（使用者人在這個 App 裡）
                    startWhenAllowed = true
                }
            }
        }
    }
    LaunchedEffect(blocked, startWhenAllowed) {
        if (startWhenAllowed && !blocked) {
            startWhenAllowed = false
            if (!ScreenTranslateBus.running.value) start()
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

    val tileLabel = stringResource(R.string.tile_screen)
    // 用哪一套引擎找出畫面上的字（相機頁也是同一套）。只有專業模式顯示，所以可以寫名稱
    val states by g.models.states.collectAsState()
    val ocrError by g.ocr.paddleError.collectAsState()
    // 有能用的本機翻譯模型，或可以用雲端（和準備卡判斷「還不能翻譯」是同一件事）
    val canTranslate = remember(settings, states, ui.source) {
        val local = g.translator.localModel(UseCase.SCREEN, ui.source) != null
        when (settings.engineMode) {
            EngineMode.CLOUD_ONLY -> settings.cloudReady
            EngineMode.LOCAL_ONLY -> local
            else -> local || settings.cloudReady
        }
    }
    val ocrEngine = remember(settings, states, ocrError, pro) {
        if (!pro) "" else g.ocr.active(UseCase.SCREEN).let { ocr ->
            if (ocr.bundled) "${ocr.shortName}。直排的漫畫、遊戲文字讀得亂的話，可以換成漫畫版"
            else "${ocr.shortName}。直排文字比較準；覺得慢或有問題可以換回內建的"
        }
    }

    when {
        // 執行中一定要看得到「停止」：就算權限中途被收回，也不換成引導
        blocked && !running -> ScreenPermissionPage(needs)
        else -> ScreenPage(
            ScreenPageState(
                source = ui.source,
                mode = settings.screenMode,
                running = running,
                status = status,
                timing = timing,
                step = when {
                    asking -> StartStep.ASKING
                    startingFrom != null -> StartStep.STARTING
                    else -> StartStep.IDLE
                },
                look = lookSummary(settings.bubbleSize, settings.bubbleTuck),
                mergeVertical = settings.mergeVertical,
                pro = pro,
                ocrEngine = ocrEngine,
                notifyMissing = !canNotify && !notifyHintOff,
                subtitlesRunning = subtitlesRunning,
                tileTip = !settings.screenTileAdded,
                canTranslate = canTranslate,
            ),
            ScreenPageActions(
                onSource = vm::setSource,
                onMode = { m -> g.settings.update { it.copy(screenMode = m) } },
                onStart = ::start,
                onStop = { ScreenTranslateService.stop(context) },
                onHelp = { panel = Panel.HELP },
                onLook = { nav.open(Route(Page.BUBBLE_LOOK)) },
                onMergeVertical = { on -> g.settings.update { it.copy(mergeVertical = on) } },
                onEngine = { panel = Panel.ENGINE },
                onSpeed = { panel = Panel.SPEED },
                onNotifySettings = ::openNotificationSettings,
                onNotifyHintDismiss = { notifyHintOff = true },
                onAddTile = {
                    QuickTiles.requestAdd(context, screen = true) {
                        g.settings.update { it.copy(screenTileAdded = true) }
                    }
                },
                // 關掉＝不再提醒（這個設定只用來決定要不要顯示這張提示）
                onDismissTile = {
                    g.settings.update { it.copy(screenTileAdded = true) }
                    messenger.show("之後想加：下拉快速設定面板 → 編輯，把「$tileLabel」拖進去")
                },
            ),
        )
    }

    when (panel) {
        Panel.NONE -> Unit
        Panel.HELP -> PanelSheet({ panel = Panel.NONE }) { ScreenHelpContent() }
        // 下面兩個只有專業模式有入口
        Panel.SPEED -> PanelSheet({ panel = Panel.NONE }) { SpeedPanel(running) }
        Panel.ENGINE -> EngineSheet(UseCase.SCREEN, onDismiss = { panel = Panel.NONE })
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
