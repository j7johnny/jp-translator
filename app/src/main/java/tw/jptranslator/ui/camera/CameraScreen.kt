package tw.jptranslator.ui.camera

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.ui.components.BigTextDialog
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.ContextEnd
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PulsingDot
import tw.jptranslator.ui.components.SegmentedChoice
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.OnImage
import tw.jptranslator.ui.theme.forLang

/** 畫在影像上的一塊譯文。座標是影像像素。 */
private data class Overlay(val box: Rect, val text: String, val number: Int? = null)

/** 要放大給對方看的一句：譯文＋原文。 */
private data class BigText(val text: String, val lang: Lang, val sub: String, val subLang: Lang)

/** 讓「拍照」按鈕拿到目前預覽畫面的 Bitmap（相機畫面開著時才有）。 */
private class FrameGrabber {
    var grab: (() -> Bitmap?)? = null
}

/**
 * 雲端精翻的方向：送給雲端的提示目前固定是這個語言翻成另一個（見 engine/cloud 的 SignPhoto），不跟這一頁選的方向走。
 * 清單的字形、放大後朗讀用的語言要照這個，不然會用錯語言的語音去念。
 */
private val CLOUD_PHOTO_FROM = Lang.JA

/**
 * 「相機」頁：鏡頭對著文字即時翻譯（或按住才翻）、拍下來完整翻譯、翻相簿裡的照片、把照片交給雲端精翻。
 */
@Composable
fun CameraScreen(vm: CameraViewModel) {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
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

    var hasPermission by remember { mutableStateOf(hasCameraPermission(context)) }
    // 被拒絕過：多給一顆「開啟設定」（拒絕兩次以後系統不會再跳詢問，只能到設定裡開）
    var denied by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission = granted
        denied = !granted
    }
    // 第一次進這一頁就問一次相機權限（進來就是要用相機）；之後切回這一頁不再自己跳，要按畫面上的按鈕
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!hasPermission && !asked) {
            asked = true
            permission.launch(Manifest.permission.CAMERA)
        }
    }
    // 從系統設定開了權限再回來：馬上換成相機畫面
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hasPermission = hasCameraPermission(context) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.loadImage(it) }
    }
    val grabber = remember { FrameGrabber() }
    var big by remember { mutableStateOf<BigText?>(null) }
    var listOpen by rememberSaveable { mutableStateOf(true) }

    val frozen = ui.frozen
    // 「按住翻譯」按著的時候畫面也是暫停的，但那不算「在看照片」：放開就回到即時畫面
    val showingPhoto = frozen != null && !ui.holding

    fun copy(text: String, what: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("譯文", text))
        messenger.show("已複製$what")
    }

    FeaturePage(
        "相機",
        context = {
            ContextBar {
                LanguagePair(ui.source, { it?.let(vm::setSource) })
                ContextEnd { EngineChip() }
            }
        },
        bottomBar = {
            CameraActions(
                showingPhoto = showingPhoto,
                holdMode = holdMode,
                cameraReady = hasPermission,
                cloudBusy = ui.cloudBusy,
                onMode = vm::setHoldToTranslate,
                onPick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onShutter = { grabber.grab?.invoke()?.let(vm::freeze) },
                onHoldStart = { vm.holdStart(grabber.grab?.invoke()) },
                onHoldEnd = vm::holdEnd,
                onResume = vm::unfreeze,
                onCloud = {
                    // 還沒設定雲端服務：直接帶去設定的地方，不用自己找
                    if (settings.cloudReady) {
                        vm.cloudTranslate()
                    } else {
                        messenger.show("雲端精翻要先設定雲端服務", "去設定") { nav.openEngine() }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = PagePadding)
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SetupCard()

            val cameraOn = hasPermission && (frozen == null || ui.holding)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    // 相機畫面、照片四周留黑；還沒有權限時是一般的說明底色
                    .background(if (cameraOn || frozen != null) MaterialTheme.colorScheme.scrim else MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                // 「按住翻譯」暫停畫面時相機不關，放開按鈕馬上就能回到即時畫面
                if (cameraOn) {
                    LiveCamera(vm, ui, holdMode, grabber)
                } else if (frozen == null) {
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                        EmptyState(
                            Icons.Outlined.CameraAlt,
                            "需要相機權限",
                            body = "允許後，鏡頭對準文字就會翻譯。相簿裡的照片不用權限也能翻。",
                            actionLabel = "允許使用相機",
                            onAction = { permission.launch(Manifest.permission.CAMERA) },
                            secondaryLabel = if (denied) "開啟設定" else null,
                            onSecondary = { openAppSettings(context) },
                        )
                    }
                }
                if (frozen != null) {
                    val overlays = remember(ui.frozenBlocks, ui.translations, ui.cloud) {
                        val cloud = ui.cloud
                        if (cloud != null) {
                            val sx = frozen.width.toFloat() / cloud.width
                            val sy = frozen.height.toFloat() / cloud.height
                            cloud.result.items.mapIndexed { i, it ->
                                Overlay(
                                    Rect((it.x1 * sx).toInt(), (it.y1 * sy).toInt(), (it.x2 * sx).toInt(), (it.y2 * sy).toInt()),
                                    it.translation, i + 1,
                                )
                            }
                        } else {
                            ui.frozenBlocks.mapNotNull { b -> ui.translations[b.text]?.let { Overlay(b.box, it) } }
                        }
                    }
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim)) {
                        ImageWithOverlays(frozen, overlays, if (ui.cloud != null) CLOUD_PHOTO_FROM.other else ui.source.other)
                    }
                }
                // 目前在做什麼：疊在畫面左上角（右上角留給手電筒）
                if (hasPermission || frozen != null) {
                    val (kind, label) = cameraState(ui, holdMode)
                    StatusChip(kind, label, Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 12.dp, end = 64.dp), onImage = true)
                }
            }

            // 拍照後的文字清單（按住翻譯時不顯示，畫面才不會跳動）
            if (showingPhoto) {
                ResultPanel(
                    ui,
                    expanded = listOpen,
                    onToggle = { listOpen = !listOpen },
                    onPick = { big = it },
                    onCopy = { copy(it, "譯文") },
                    onCopyAll = { copy(it, "全部譯文") },
                    onRetry = vm::retryFailed,
                    // 收起來時只剩標題那一列，把高度還給照片
                    modifier = if (listOpen) Modifier.weight(0.6f) else Modifier,
                )
            }
        }
    }

    big?.let { b -> BigTextDialog(b.text, b.lang, b.sub, b.subLang) { big = null } }
}

private fun hasCameraPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** 打開系統設定裡這個 App 的頁面（權限被拒絕到不再詢問時，只能從那裡開）。 */
private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** 相機畫面左上角那顆狀態晶片要顯示什麼。 */
private fun cameraState(ui: CameraUi, holdMode: Boolean): Pair<StatusKind, String> {
    val cloud = ui.cloud
    return when {
        ui.cloudBusy -> StatusKind.BUSY to "雲端精翻中・找到 ${ui.cloudProgress} 項"
        ui.analyzing -> StatusKind.BUSY to "辨識文字中…"
        ui.frozen != null -> {
            val total = ui.frozenBlocks.count { it.translatable }
            val done = ui.frozenBlocks.count { it.translatable && it.text in ui.translations }
            when {
                cloud != null -> StatusKind.DONE to "雲端精翻完成・${cloud.result.items.size} 項"
                total == 0 -> StatusKind.IDLE to if (ui.holding) "沒有找到文字，放開再試一次" else "沒有找到文字"
                done < total -> StatusKind.BUSY to "翻譯中 $done/$total"
                ui.holding -> StatusKind.DONE to "翻譯完成・放開繼續"
                else -> StatusKind.DONE to "翻譯完成・$total 段"
            }
        }
        holdMode -> StatusKind.IDLE to "對準文字，按住下方按鈕"
        else -> {
            // 只看到一次、還沒確認的字不算進去（晃動時認錯的字下一張就不見了，算進去數字會一直跳）
            val done = ui.liveItems.count { it.translation(ui.translations) != null }
            val total = ui.liveItems.count { it.stable || it.translation(ui.translations) != null }
            when {
                ui.liveItems.isEmpty() -> StatusKind.LIVE to "即時翻譯中・對準文字"
                total == 0 -> StatusKind.BUSY to "辨識文字中…"
                done < total -> StatusKind.BUSY to "翻譯中 $done/$total"
                else -> StatusKind.DONE to "已翻譯 $done 段"
            }
        }
    }
}

/**
 * 貼底的操作區：上面是「即時／按住」的切換（像相機 App 切換「照片／影片」一樣，放在快門上方），
 * 下面一列中間是最主要的那顆，兩邊是相簿和雲端精翻。
 */
@Composable
private fun CameraActions(
    showingPhoto: Boolean,
    holdMode: Boolean,
    cameraReady: Boolean,
    cloudBusy: Boolean,
    onMode: (Boolean) -> Unit,
    onPick: () -> Unit,
    onShutter: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onResume: () -> Unit,
    onCloud: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.padding(horizontal = PagePadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 看照片時切換沒有意義，先收起來
            if (!showingPhoto) {
                SegmentedChoice(listOf(false to "即時翻譯", true to "按住才翻"), holdMode, onMode, Modifier.fillMaxWidth())
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 相簿的照片不需要相機權限，所以永遠可以按
                SideAction(Icons.Outlined.PhotoLibrary, "相簿", "從相簿選照片來翻譯", onClick = onPick)
                val main = Modifier.weight(1f).height(MAIN_BUTTON_HEIGHT)
                when {
                    showingPhoto -> FilledTonalButton(onClick = onResume, modifier = main) {
                        MainLabel(Icons.Outlined.Videocam, "回到相機")
                    }
                    holdMode -> HoldButton(enabled = cameraReady, onDown = onHoldStart, onUp = onHoldEnd, modifier = main)
                    else -> Button(onClick = onShutter, modifier = main, enabled = cameraReady) {
                        MainLabel(Icons.Outlined.CameraAlt, "拍照翻譯")
                    }
                }
                // 雲端精翻是把整張照片送出去，所以要先有照片
                SideAction(
                    Icons.Outlined.AutoAwesome, "雲端精翻", "把這張照片交給雲端翻譯，會附上說明",
                    onClick = onCloud,
                    enabled = showingPhoto && !cloudBusy,
                )
            }
        }
    }
}

private val MAIN_BUTTON_HEIGHT = 56.dp

/** 主要按鈕裡的圖示＋文字。 */
@Composable
private fun MainLabel(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.size(20.dp))
    Spacer(Modifier.width(8.dp))
    Text(text, style = MaterialTheme.typography.titleMedium, maxLines = 1)
}

/** 主要按鈕兩邊的次要動作：圖示在上、文字在下，和主要按鈕一樣高。 */
@Composable
private fun SideAction(icon: ImageVector, label: String, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.width(72.dp).height(MAIN_BUTTON_HEIGHT).semantics { contentDescription = description },
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 4.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Icon(icon, null, Modifier.size(24.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** 「按住翻譯」的按鈕：按下去呼叫 [onDown]，所有手指放開時呼叫 [onUp]。 */
@Composable
private fun HoldButton(enabled: Boolean, onDown: () -> Unit, onUp: () -> Unit, modifier: Modifier = Modifier) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnDown by rememberUpdatedState(onDown)
    val currentOnUp by rememberUpdatedState(onUp)
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "按住暫停畫面並翻譯，放開繼續"
                if (!enabled) disabled()
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    currentOnDown()
                    try {
                        // 手指稍微滑出按鈕也不算放開，全部手指離開螢幕才算
                        do {
                            val event = awaitPointerEvent()
                        } while (event.changes.any { it.pressed })
                    } finally {
                        // 按鈕在按著的時候被換掉（例如切到別的分頁）也一定要放開
                        pressed = false
                        currentOnUp()
                    }
                }
            },
        shape = ButtonDefaults.shape,
        // 和一般的 Button 同一套顏色（含不能按的樣子）
        color = if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.12f),
        contentColor = if (enabled) scheme.onPrimary else scheme.onSurface.copy(alpha = 0.38f),
    ) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (pressed) {
                // 按著＝進行中：閃動的點
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { PulsingDot(scheme.onPrimary) }
                Spacer(Modifier.width(8.dp))
                Text("放開繼續", style = MaterialTheme.typography.titleMedium, maxLines = 1)
            } else {
                MainLabel(Icons.Outlined.TouchApp, "按住翻譯")
            }
        }
    }
}

@Composable
private fun LiveCamera(vm: CameraViewModel, ui: CameraUi, holdMode: Boolean, grabber: FrameGrabber) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var torch by remember { mutableStateOf(false) }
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
    // 即時翻譯：每隔一段時間取一張預覽畫面做文字辨識（App 在背景時暫停）。
    // 按住翻譯：平常不辨識，按下按鈕才處理。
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

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        val overlays = remember(ui.liveItems, ui.translations) {
            ui.liveItems.mapNotNull { item ->
                item.translation(ui.translations)?.let { Overlay(Rect(item.box.left, item.box.top, item.box.right, item.box.bottom), it) }
            }
        }
        OverlayLayer(overlays, scale = 1f, offsetX = 0f, offsetY = 0f, lang = ui.source.other)
        // 開著時反白，在亮的、暗的畫面上都看得出來
        FilledIconToggleButton(
            checked = torch,
            onCheckedChange = {
                torch = it
                controller.enableTorch(it)
            },
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
            colors = IconButtonDefaults.filledIconToggleButtonColors(
                containerColor = OnImage.scrim,
                contentColor = OnImage.content,
                checkedContainerColor = OnImage.content,
                checkedContentColor = OnImage.scrim.copy(alpha = 1f),
            ),
        ) {
            Icon(
                if (torch) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff,
                if (torch) "關閉手電筒" else "開啟手電筒",
            )
        }
    }
}

@Composable
private fun ImageWithOverlays(bitmap: Bitmap, overlays: List<Overlay>, lang: Lang) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val scale = minOf(w / bitmap.width, h / bitmap.height)
        val ox = (w - bitmap.width * scale) / 2
        val oy = (h - bitmap.height * scale) / 2
        val image = remember(bitmap) { bitmap.asImageBitmap() }
        Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        OverlayLayer(overlays, scale, ox, oy, lang)
    }
}

/** 把譯文一塊一塊貼在原文的位置上。[lang] 是譯文的語言（決定字形）。 */
@Composable
private fun OverlayLayer(overlays: List<Overlay>, scale: Float, offsetX: Float, offsetY: Float, lang: Lang) {
    val density = LocalDensity.current
    // 貼在影像上的：底下是什麼顏色都有可能，固定用深底白字（OnImage），不跟主題走；要蓋住原文，所以底比狀態晶片再實一點
    val style = MaterialTheme.typography.bodyMedium.forLang(lang).copy(color = OnImage.content, fontWeight = FontWeight.Medium)
    val shape = MaterialTheme.shapes.extraSmall
    Box(Modifier.fillMaxSize()) {
        for (o in overlays) {
            val left = offsetX + o.box.left * scale
            val top = offsetY + o.box.top * scale
            val wDp = with(density) { (o.box.width() * scale).coerceAtLeast(24f).toDp() }
            val hDp = with(density) { (o.box.height() * scale).coerceAtLeast(16f).toDp() }
            Box(
                Modifier
                    .offset { IntOffset(left.toInt(), top.toInt()) }
                    .size(wDp, hDp)
                    .clip(shape)
                    .background(OnImage.scrim.copy(alpha = 0.92f))
                    .padding(horizontal = 2.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicText(
                    text = if (o.number != null) "${o.number}. ${o.text}" else o.text,
                    style = style,
                    autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 30.sp, stepSize = 1.sp),
                )
            }
        }
    }
}

/**
 * 照片下面的結果清單：一句一列，點了放大給對方看，右邊可以複製；標題列可以把清單收起來，讓照片大一點。
 * 雲端精翻的結果多了情境說明、讀音和補充。
 */
@Composable
private fun ResultPanel(
    ui: CameraUi,
    expanded: Boolean,
    onToggle: () -> Unit,
    onPick: (BigText) -> Unit,
    onCopy: (String) -> Unit,
    onCopyAll: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val cloud = ui.cloud
    val blocks = remember(ui.frozenBlocks) { ui.frozenBlocks.filter { it.translatable } }
    val allTranslations = remember(cloud, blocks, ui.translations) {
        cloud?.result?.items?.map { it.translation } ?: blocks.mapNotNull { ui.translations[it.text] }
    }
    val title = when {
        cloud != null -> cloud.result.scene.ifBlank { "雲端精翻" }
        ui.analyzing -> "辨識文字中…"
        blocks.isEmpty() -> "沒有可以翻譯的文字"
        else -> "譯文・${blocks.size} 段"
    }
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerLow) {
        Column {
            Row(Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (allTranslations.isNotEmpty()) {
                    IconButton(onClick = { onCopyAll(allTranslations.joinToString("\n")) }) { Icon(Icons.Outlined.ContentCopy, "複製全部譯文") }
                }
                IconButton(onClick = onToggle) {
                    if (expanded) Icon(Icons.Outlined.KeyboardArrowDown, "收起清單") else Icon(Icons.Outlined.KeyboardArrowUp, "展開清單")
                }
            }
            if (expanded) {
                LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
                    if (cloud != null) {
                        val from = CLOUD_PHOTO_FROM
                        if (cloud.result.summary.isNotBlank()) {
                            item {
                                Text(
                                    cloud.result.summary,
                                    Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurface,
                                )
                            }
                        }
                        itemsIndexed(cloud.result.items) { i, item ->
                            ResultRow(
                                original = "${i + 1}. ${item.original}" + if (item.reading.isNotBlank()) "（${item.reading}）" else "",
                                originalLang = from,
                                translation = item.translation,
                                note = item.note,
                                onClick = { onPick(BigText(item.translation, from.other, item.original, from)) },
                                onCopy = { onCopy(item.translation) },
                            )
                        }
                    } else {
                        itemsIndexed(blocks) { _, b ->
                            val t = ui.translations[b.text]
                            ResultRow(
                                original = b.text,
                                originalLang = ui.source,
                                translation = t,
                                note = "",
                                onClick = { t?.let { onPick(BigText(it, ui.source.other, b.text, ui.source)) } },
                                onCopy = { t?.let(onCopy) },
                            )
                        }
                        // 還沒有譯文的可能是還在翻，也可能是失敗了（失敗的不會自己再試）：給一顆重試
                        if (blocks.any { it.text !in ui.translations }) {
                            item {
                                TextButton(onClick = onRetry, Modifier.padding(horizontal = 4.dp)) {
                                    Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("重試沒翻出來的")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 結果清單的一列。[translation] 是 null 代表還沒翻好（不能點）。 */
@Composable
private fun ResultRow(
    original: String,
    originalLang: Lang,
    translation: String?,
    note: String,
    onClick: () -> Unit,
    onCopy: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = translation != null, onClickLabel = "放大給對方看", role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(original, style = MaterialTheme.typography.bodyMedium.forLang(originalLang), color = scheme.onSurfaceVariant)
            Text(
                translation ?: "翻譯中…",
                style = MaterialTheme.typography.titleMedium.forLang(originalLang.other),
                color = if (translation != null) scheme.onSurface else scheme.onSurfaceVariant,
            )
            if (note.isNotBlank()) {
                Text(note, style = MaterialTheme.typography.bodySmall, color = scheme.secondary)
            }
        }
        if (translation != null) {
            IconButton(onClick = onCopy) { Icon(Icons.Outlined.ContentCopy, "複製這一句的譯文") }
        } else {
            Spacer(Modifier.width(12.dp))
        }
    }
}
