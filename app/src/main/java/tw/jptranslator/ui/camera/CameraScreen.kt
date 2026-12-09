package tw.jptranslator.ui.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Rect
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Camera
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.ui.common.BigTextDialog
import tw.jptranslator.ui.common.EngineStatusBar
import tw.jptranslator.ui.common.Pill
import tw.jptranslator.ui.theme.forLang

/** 畫在影像上的一塊譯文。座標是影像像素。 */
private data class Overlay(val box: Rect, val text: String, val number: Int? = null)

@Composable
fun CameraScreen(vm: CameraViewModel) {
    val context = LocalContext.current
    val ui by vm.ui.collectAsState()
    val settings by App.graph.settings.state.collectAsState()
    val holdMode = settings.holdToTranslate

    LaunchedEffect(ui.message) {
        ui.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.consumeMessage()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 狀態列可以用到右邊按鈕以外的全部寬度（載入中的說明比較長）
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { EngineStatusBar() }
            Pill("日→中", ui.source == Lang.JA, { vm.setSource(Lang.JA) })
            Pill("中→日", ui.source == Lang.ZH, { vm.setSource(Lang.ZH) })
        }
        // 翻譯哪裡的畫面、怎麼翻（字體放大時放不下可以左右滑）
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VisionInput.entries.forEach { input ->
                Pill(input.label, ui.input == input, { vm.setInput(input) })
            }
            Spacer(Modifier.width(8.dp))
            Pill("即時翻譯", !holdMode, { vm.setHoldToTranslate(false) })
            Pill("按住翻譯", holdMode, { vm.setHoldToTranslate(true) })
        }

        if (ui.input == VisionInput.SCREEN) {
            ScreenTranslatePanel(holdMode, Modifier.weight(1f))
        } else {
            CameraBody(vm, ui, holdMode)
        }
    }
}

@Composable
private fun ColumnScope.CameraBody(vm: CameraViewModel, ui: CameraUi, holdMode: Boolean) {
    val context = LocalContext.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasPermission = it }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.loadImage(it) }
    }
    var big by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(Unit) { if (!hasPermission) permission.launch(Manifest.permission.CAMERA) }

    Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
        val frozen = ui.frozen
        // 「按住翻譯」暫停畫面時相機不關，放開按鈕馬上就能回到即時畫面
        if (hasPermission && (frozen == null || ui.holding)) {
            LiveCamera(vm, ui, holdMode)
        } else if (frozen == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("需要相機權限才能翻譯畫面上的文字", color = Color.White)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("允許使用相機") }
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
            Box(Modifier.fillMaxSize().background(Color.Black)) { ImageWithOverlays(frozen, overlays) }

            // 目前進度（辨識中、翻譯中、可以放開了）
            val translatable = ui.frozenBlocks.count { it.translatable }
            val done = ui.frozenBlocks.count { it.translatable && it.text in ui.translations }
            val (label, busy) = when {
                ui.cloudBusy -> "雲端精翻中…已找到 ${ui.cloudProgress} 項" to true
                ui.analyzing -> "辨識文字中…" to true
                !ui.holding -> null to false
                translatable == 0 -> "沒有找到文字，放開按鈕再試一次" to false
                done < translatable -> "翻譯中 $done/$translatable…" to true
                else -> "翻譯完成，放開按鈕回到即時畫面" to false
            }
            if (label != null) {
                Surface(
                    Modifier.align(Alignment.TopCenter).padding(12.dp),
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.7f),
                ) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }

    // 拍照後的文字清單（按住翻譯時不顯示，畫面才不會跳動）
    if (ui.frozen != null && !ui.holding) {
        ResultList(ui, onClick = { src, dst -> big = src to dst }, onRetry = vm::retryFailed)
    }

    Row(
        Modifier.fillMaxWidth().padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        IconButton(onClick = {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Icon(Icons.Outlined.PhotoLibrary, "從相簿選照片") }

        when {
            ui.frozen != null && !ui.holding -> FilledIconButton(
                onClick = vm::unfreeze,
                modifier = Modifier.size(68.dp),
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.secondary),
            ) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "回到即時翻譯", Modifier.size(30.dp)) }

            holdMode -> HoldButton(
                enabled = hasPermission,
                onDown = { vm.holdStart(CameraHolder.capture?.invoke()) },
                onUp = vm::holdEnd,
            )

            else -> FilledIconButton(
                onClick = { CameraHolder.capture?.invoke()?.let(vm::freeze) },
                modifier = Modifier.size(68.dp),
                shape = CircleShape,
                enabled = hasPermission,
            ) { Icon(Icons.Outlined.Camera, "拍下來完整翻譯", Modifier.size(32.dp)) }
        }

        FilledTonalButton(
            onClick = vm::cloudTranslate,
            enabled = ui.frozen != null && !ui.holding && !ui.cloudBusy,
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) {
            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("雲端精翻")
        }
    }

    big?.let { (src, dst) ->
        BigTextDialog(dst, ui.source.other, src, ui.source) { big = null }
    }
}

/** 「按住翻譯」的按鈕：按下去呼叫 [onDown]，所有手指放開時呼叫 [onUp]。 */
@Composable
private fun HoldButton(enabled: Boolean, onDown: () -> Unit, onUp: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnDown by rememberUpdatedState(onDown)
    val currentOnUp by rememberUpdatedState(onUp)
    val scheme = MaterialTheme.colorScheme
    val color = when {
        !enabled -> scheme.onSurface.copy(alpha = 0.12f)
        pressed -> scheme.secondary
        else -> scheme.primary
    }
    val scale by animateFloatAsState(if (pressed) 1.14f else 1f, label = "hold")
    Box(
        Modifier
            .size(68.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(color)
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
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (pressed) Icons.Outlined.Pause else Icons.Outlined.TouchApp,
            "按住暫停畫面並翻譯，放開繼續",
            Modifier.size(32.dp),
            tint = if (enabled) scheme.onPrimary else scheme.onSurface.copy(alpha = 0.38f),
        )
    }
}

/** 讓「拍照」按鈕拿到目前預覽畫面的 Bitmap。 */
private object CameraHolder {
    var capture: (() -> android.graphics.Bitmap?)? = null
}

@Composable
private fun LiveCamera(vm: CameraViewModel, ui: CameraUi, holdMode: Boolean) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var torch by remember { mutableStateOf(false) }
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
        CameraHolder.capture = { runCatching { previewView.bitmap }.getOrNull() }
        onDispose {
            controller.unbind()
            CameraHolder.capture = null
        }
    }
    // 即時翻譯：每隔一段時間取一張預覽畫面做文字辨識（App 在背景時暫停）。
    // 按住翻譯：平常不辨識，按下按鈕才處理。
    LaunchedEffect(previewView, lifecycleOwner, holdMode) {
        if (holdMode) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(800)
                val frame = runCatching { previewView.bitmap }.getOrNull()
                if (frame != null) vm.processLiveFrame(frame)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        val overlays = remember(ui.liveBlocks, ui.translations) {
            ui.liveBlocks.mapNotNull { b -> ui.translations[b.text]?.let { Overlay(b.box, it) } }
        }
        OverlayLayer(overlays, scale = 1f, offsetX = 0f, offsetY = 0f)
        IconButton(
            onClick = { torch = !torch; controller.enableTorch(torch) },
            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
        ) {
            Icon(if (torch) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff, "手電筒", tint = Color.White)
        }
        if (ui.liveBlocks.isEmpty()) {
            Text(
                if (holdMode) {
                    "把鏡頭對準文字，按住下方的按鈕暫停畫面並翻譯\n放開就回到即時畫面"
                } else {
                    "把鏡頭對準招牌、菜單或告示\n按下快門可以完整翻譯整張照片"
                },
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun ImageWithOverlays(bitmap: android.graphics.Bitmap, overlays: List<Overlay>) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val scale = minOf(w / bitmap.width, h / bitmap.height)
        val ox = (w - bitmap.width * scale) / 2
        val oy = (h - bitmap.height * scale) / 2
        val image = remember(bitmap) { bitmap.asImageBitmap() }
        Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        OverlayLayer(overlays, scale, ox, oy)
    }
}

@Composable
private fun OverlayLayer(overlays: List<Overlay>, scale: Float, offsetX: Float, offsetY: Float) {
    val density = LocalDensity.current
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
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color.White.copy(alpha = 0.88f))
                    .border(BorderStroke(1.dp, Color(0xFFC8102E).copy(alpha = 0.6f)), RoundedCornerShape(4.dp))
                    .padding(horizontal = 2.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicText(
                    text = if (o.number != null) "${o.number}. ${o.text}" else o.text,
                    style = TextStyle(color = Color.Black, fontWeight = FontWeight.Medium),
                    autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = 30.sp, stepSize = 1.sp),
                )
            }
        }
    }
}

@Composable
private fun ResultList(ui: CameraUi, onClick: (String, String) -> Unit, onRetry: () -> Unit) {
    val cloud = ui.cloud
    Surface(color = MaterialTheme.colorScheme.surface) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.38f), contentPadding = PaddingValues(12.dp)) {
            if (cloud != null) {
                item {
                    Column(Modifier.padding(bottom = 8.dp)) {
                        if (cloud.result.scene.isNotBlank()) {
                            Text(cloud.result.scene, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        if (cloud.result.summary.isNotBlank()) {
                            Text(cloud.result.summary, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                itemsIndexed(cloud.result.items) { i, item ->
                    Column(
                        Modifier.fillMaxWidth().clickable { onClick(item.original, item.translation) }.padding(vertical = 6.dp),
                    ) {
                        Text(
                            "${i + 1}. ${item.original}" + if (item.reading.isNotBlank()) "（${item.reading}）" else "",
                            style = MaterialTheme.typography.bodyMedium.forLang(Lang.JA),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(item.translation, style = MaterialTheme.typography.titleMedium.forLang(Lang.ZH), fontWeight = FontWeight.SemiBold)
                        if (item.note.isNotBlank()) {
                            Text(item.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            } else {
                val blocks = ui.frozenBlocks.filter { it.translatable }
                if (blocks.isEmpty() && !ui.analyzing) {
                    item { Text("沒有可翻譯的文字", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                itemsIndexed(blocks) { _, b ->
                    val t = ui.translations[b.text]
                    Column(
                        Modifier.fillMaxWidth().clickable(enabled = t != null) { onClick(b.text, t!!) }.padding(vertical = 6.dp),
                    ) {
                        Text(b.text, style = MaterialTheme.typography.bodyMedium.forLang(ui.source), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            t ?: "翻譯中…",
                            style = MaterialTheme.typography.titleMedium.forLang(ui.source.other),
                            fontWeight = if (t != null) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (t != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                        )
                    }
                }
                if (blocks.any { it.text !in ui.translations }) {
                    item {
                        Text(
                            "（翻譯失敗的項目可以按這裡重試）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.clickable(onClick = onRetry).padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}
