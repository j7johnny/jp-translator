package tw.jptranslator.ui.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import tw.jptranslator.App
import androidx.compose.runtime.CompositionLocalProvider
import tw.jptranslator.ui.components.Messenger
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PermissionState
import tw.jptranslator.ui.components.findActivity
import tw.jptranslator.ui.components.rememberResumeTick
import tw.jptranslator.ui.nav.LocalAppNav

/** 讓快門拿到目前預覽畫面的 Bitmap（相機畫面開著時才有）。 */
private class FrameGrabber {
    var grab: (() -> Bitmap?)? = null
}

/**
 * 系統的權限視窗多快回來就算「根本沒有跳出來」：拒絕到系統不再詢問之後，要求權限會馬上回覆「不允許」，
 * 這時直接帶去系統設定（只能從那裡開）。
 */
private const val INSTANT_DENIAL_MS = 350L

/**
 * 「相機」頁（設計規格 S3）：鏡頭對著字，譯文直接疊在原來的位置；可以定格、存成圖片、翻相簿裡的照片、把照片交給雲端精翻。
 *
 * 這裡負責接上 Android 的東西——相機、權限、照片選擇器、存檔、「這一次使用」的開始和結束；
 * 畫面本身是 [CameraPage]（拿狀態就能畫），沒有權限時是 [CameraPermissionPage]。
 */
@Composable
fun CameraScreen(vm: CameraViewModel) {
    val context = LocalContext.current
    // 這一頁的暫時訊息不用 App 共用的那一條（它浮在最下面，會蓋住快門那一排）：改成左上角的一小塊
    var note by remember { mutableStateOf<CameraNote?>(null) }
    val messenger = remember { Messenger { text, label, action -> note = CameraNote(text, label, action) } }
    LaunchedEffect(note) {
        val shown = note ?: return@LaunchedEffect
        delay(shown.millis)
        if (note === shown) note = null
    }
    val nav = LocalAppNav.current
    val ui by vm.ui.collectAsState()
    val settings by App.graph.settings.state.collectAsState()
    val holdMode = settings.holdToTranslate

    LaunchedEffect(ui.message) {
        ui.message?.let {
            messenger.show(it)
            vm.consumeMessage()
        }
    }
    // 存成圖片存好了：下方浮出「已存到相簿」和「查看」，幾秒後自己消失
    LaunchedEffect(ui.savedPhoto) {
        ui.savedPhoto?.let { uri ->
            messenger.show("已存到相簿", "查看") {
                if (!PhotoSaver.view(context, uri)) messenger.show("這支手機上沒有可以開圖片的 App")
            }
            vm.consumeSaved()
        }
    }

    CameraSessionEffect(vm)

    // 從系統設定開了權限再回來、或權限視窗剛關掉：重新檢查
    val resumed = rememberResumeTick()
    var answered by remember { mutableIntStateOf(0) }
    val hasPermission = remember(resumed, answered) { hasCameraPermission(context) }
    var askedAt by remember { mutableStateOf(0L) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // 權限視窗關掉了：之後再被蓋住就是真的離開
        vm.session.awayEnd()
        answered++
        if (!granted && SystemClock.elapsedRealtime() - askedAt < INSTANT_DENIAL_MS) openAppSettings(context)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        vm.session.awayEnd()
        uri?.let { vm.loadImage(it) }
    }
    // 相簿用系統的照片選擇器（不需要權限）。它會蓋住 App，但不算離開相機：先說一聲再開
    val pick = {
        vm.session.awayBegin()
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    // 沒有相機權限：整頁只做引導。已經從相簿選了照片的話照樣看得到那張照片
    if (!hasPermission && ui.frozen == null) {
        CameraPermissionPage(
            state = PermissionState.NEEDED,
            onGrant = {
                vm.session.awayBegin()
                askedAt = SystemClock.elapsedRealtime()
                permission.launch(Manifest.permission.CAMERA)
            },
            onPick = pick,
        )
        return
    }

    // 「按住才翻」暫停畫面時相機不關，放開按鈕馬上就能回到即時畫面
    val cameraOn = hasPermission && (ui.frozen == null || ui.holding)
    val grabber = remember { FrameGrabber() }
    var torch by remember { mutableStateOf(false) }
    // 相機關掉（在看照片）手電筒也跟著關了，按鈕要回到沒開的樣子
    LaunchedEffect(cameraOn) { if (!cameraOn) torch = false }

    // 影像鋪到狀態列底下，而且幾乎都是深色的：狀態列的圖示改用淺色，離開這一頁再改回來
    val view = LocalView.current
    DisposableEffect(view) {
        val controller = context.findActivity()?.window?.let { WindowCompat.getInsetsController(it, view) }
        val before = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = false
        onDispose { if (before != null) controller.isAppearanceLightStatusBars = before }
    }

    // 專業模式才收除錯資訊（簡易模式不會因為它重畫）
    val debug = if (settings.showDebug) vm.debug.collectAsState().value else CameraDebug()
    val actions = remember(vm, nav) {
        CameraActions(
            onSource = vm::setSource,
            onPick = pick,
            onShutter = { grabber.grab?.invoke()?.let(vm::freeze) },
            onHoldStart = { vm.holdStart(grabber.grab?.invoke()) },
            onHoldEnd = vm::holdEnd,
            onResume = vm::unfreeze,
            onCloud = vm::cloudTranslate,
            onSave = vm::savePhoto,
            onHoldMode = vm::setHoldToTranslate,
            onTorch = { torch = it },
            onRetry = vm::retryFailed,
            onCloudSettings = { nav.openEngine() },
            onOverlayMeasured = vm::reportOverlay,
            sentenceInfo = vm::sentenceInfo,
        )
    }
    CompositionLocalProvider(LocalMessenger provides messenger) {
        CameraPage(
            ui = ui,
            holdMode = holdMode,
            cloudReady = settings.cloudReady,
            actions = actions,
            cameraOn = cameraOn,
            torch = torch,
            debug = debug,
            note = note,
            onNoteDismiss = { note = null },
        ) {
            LiveCamera(vm, holdMode, torch, grabber)
        }
    }
}

/**
 * 相機的「這一次使用」（S13）：進到相機分頁開始；切到別的分頁、或 App 退到背景就結束。
 * 開相簿選照片、系統的權限視窗不算離開——判斷在 [CameraSession]，這裡只把事件丟給它。
 */
@Composable
private fun CameraSessionEffect(vm: CameraViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val activity = context.findActivity()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.session.appStarted(SystemClock.elapsedRealtime())
                // 畫面只是重建（換深淺色、字體大小）不算退到背景
                Lifecycle.Event.ON_STOP -> if (activity?.isChangingConfigurations != true) vm.session.appStopped(SystemClock.elapsedRealtime())
                else -> {}
            }
        }
        vm.session.tabShown()
        // 加上去的當下就會補送 ON_START（App 本來就在前景），所以這一行之後就開始了
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (activity?.isChangingConfigurations != true) vm.session.tabHidden()
        }
    }
}

private fun hasCameraPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** 打開系統設定裡這個 App 的頁面（權限被拒絕到不再詢問時，只能從那裡開）。 */
private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** 相機的預覽畫面，以及即時翻譯時定時取一格畫面去辨識。 */
@Composable
private fun LiveCamera(vm: CameraViewModel, holdMode: Boolean, torch: Boolean, grabber: FrameGrabber) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // 點畫面對焦、兩指縮放是 CameraController 內建的，PreviewView 接上它就有
    val controller = remember {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(CameraController.IMAGE_CAPTURE)
        }
    }
    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            this.controller = controller
        }
    }
    DisposableEffect(lifecycleOwner) {
        controller.bindToLifecycle(lifecycleOwner)
        // 預覽還沒排版好（寬或高是 0）時 CameraX 會丟例外；記憶體不足也當作拿不到
        grabber.grab = { runCatching { previewView.bitmap }.getOrNull() }
        onDispose {
            controller.unbind()
            grabber.grab = null
        }
    }
    LaunchedEffect(torch) { controller.enableTorch(torch) }
    // 即時翻譯：每隔一段時間取一張預覽畫面做文字辨識（App 在背景時暫停）。
    // 按住才翻：平常不辨識，按下按鈕才處理。
    LaunchedEffect(previewView, lifecycleOwner, holdMode) {
        if (holdMode) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                // 沒有字或剛看到新的字時最密；正在翻、已經翻好時放慢，把 CPU 讓給翻譯
                delay(vm.liveIntervalMs())
                // 上一張還沒辨識完就不要抓：抓一張預覽畫面要在主執行緒複製整張圖
                if (!vm.wantsLiveFrame()) continue
                val frame = runCatching { previewView.bitmap }.getOrNull()
                if (frame != null) vm.processLiveFrame(frame)
            }
        }
    }
    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}
