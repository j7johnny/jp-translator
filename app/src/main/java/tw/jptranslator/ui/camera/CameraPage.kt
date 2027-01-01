package tw.jptranslator.ui.camera

import tw.jptranslator.ui.components.display
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.TouchApp
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconToggleButton
import tw.jptranslator.ui.components.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledIconButton
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.vision.OverlayGeometry
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.DebugBlock
import tw.jptranslator.ui.components.DebugLine
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PermissionGuide
import tw.jptranslator.ui.components.PermissionNeed
import tw.jptranslator.ui.components.PermissionState
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.PulsingDot
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.statusBarInsets
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.theme.OnImage
import tw.jptranslator.ui.theme.forLang

// 相機頁「拿狀態就能畫」的部分（設計規格 S3）：不碰相機、權限、檔案，截圖測試可以直接畫。
// 接上相機和 ViewModel 的是 CameraScreen。

/**
 * 相機頁上的操作。畫面只管呼叫，不知道後面接的是誰（測試時全部用預設的空動作就能畫）。
 * [onSave] 的參數是「一個 dp 等於照片上幾個像素」：存成圖片要和畫面上用同一個數字，存出來才會和看到的一樣。
 * [sentenceInfo]：某一句原文的除錯資訊（專業模式放大時顯示），沒有就回傳 null。
 */
internal class CameraActions(
    val onSource: (Lang) -> Unit = {},
    val onPick: () -> Unit = {},
    val onShutter: () -> Unit = {},
    val onHoldStart: () -> Unit = {},
    val onHoldEnd: () -> Unit = {},
    val onResume: () -> Unit = {},
    val onCloud: () -> Unit = {},
    val onSave: (dp: Float) -> Unit = {},
    val onHoldMode: (Boolean) -> Unit = {},
    val onTorch: (Boolean) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onCloudSettings: () -> Unit = {},
    val onOverlayMeasured: (ms: Float, count: Int) -> Unit = { _, _ -> },
    val sentenceInfo: (original: String) -> String? = { null },
)

/** 要放大的一句：譯文＋原文；[info] 是專業模式多顯示的那一行。 */
internal data class Sentence(val text: String, val lang: Lang, val original: String, val originalLang: Lang, val info: String? = null)

/**
 * 相機頁的暫時訊息（「改成按住才翻…」「沒有找到文字…」「已存到相簿」）：顯示在左上角，幾秒後自己消失。
 * 每一則都是新的物件，同一句話連續出現兩次也會重新計時。
 */
internal class CameraNote(val text: String, val actionLabel: String? = null, val onAction: (() -> Unit)? = null) {
    /** 顯示多久：有按鈕、或字比較多的久一點。 */
    val millis: Long get() = if (actionLabel != null || text.length > 30) 6000 else if (text.length > 14) 4000 else 2500
}

/**
 * 相機頁的操作畫面（S3）。滿版：沒有標題列，影像鋪滿整頁（延伸到狀態列底下），其他東西都浮在影像上——
 * 左上語言、右上狀態、下方一條半透明的操作列；沒有任何固定佔位的橫條。
 *
 * - 即時（[ui] 沒有定格的畫面）：下方是「相簿、快門、雲端精翻」；譯文跟著畫面上的字。
 * - 定格（拍下來或從相簿選的）：下方是「存成圖片、回到即時、雲端精翻」。
 * - 快門上方「譯文 N 句」：點一下或往上拉，展開逐句清單。點畫面上的一塊譯文：放大那一句和原文。
 *
 * [holdMode]：相機設成「按住才翻」（平常不自己辨識，按住快門才翻）。[cloudReady]：雲端金鑰設定好了沒。
 * [cameraOn]：相機開著（有權限，而且不是在看照片）。[preview]：相機的預覽畫面；
 * [backdrop]：沒有相機時當底的一張圖（截圖測試用，App 裡不會給）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CameraPage(
    ui: CameraUi,
    holdMode: Boolean,
    cloudReady: Boolean,
    actions: CameraActions,
    modifier: Modifier = Modifier,
    cameraOn: Boolean = true,
    torch: Boolean = false,
    debug: CameraDebug = CameraDebug(),
    backdrop: Bitmap? = null,
    note: CameraNote? = null,
    onNoteDismiss: () -> Unit = {},
    preview: @Composable () -> Unit = {},
) {
    val messenger = LocalMessenger.current
    val clipboard = LocalClipboardManager.current
    val photo = ui.frozen
    // 「按住才翻」按著的時候畫面也是暫停的，但那不算「在看照片」：放開就回到即時畫面
    val showingPhoto = photo != null && !ui.holding
    // 畫面上畫的和存成圖片存的是同一份
    val blocks = remember(ui.frozen, ui.cloud, ui.liveItems, ui.liveInks, ui.frozenBlocks, ui.frozenInks, ui.translations) { ui.overlayBlocks() }
    val count = ui.sentenceCount()
    val translatedLang = if (ui.cloud != null) CLOUD_PHOTO_FROM.other else ui.source.other
    val originalLang = translatedLang.other

    var listOpen by rememberSaveable { mutableStateOf(false) }
    var cloudHelp by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    var big by remember { mutableStateOf<Sentence?>(null) }

    fun copy(text: String, what: String) {
        clipboard.setText(AnnotatedString(text))
        messenger.show("已複製$what")
    }

    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim)) {
        val density = LocalDensity.current.density
        val viewW = constraints.maxWidth.toFloat()
        val viewH = constraints.maxHeight.toFloat()
        // 拍下來的那一格和畫面一樣大（倍率 1）；相簿的照片等比例縮放、四周留黑
        val fit = remember(photo, viewW, viewH) {
            if (photo != null) OverlayGeometry.fit(photo.width, photo.height, viewW, viewH) else OverlayGeometry.Fit()
        }

        // 按住才翻暫停畫面時相機不關，放開馬上就能回到即時畫面
        if (cameraOn) preview()
        if (backdrop != null) Image(remember(backdrop) { backdrop.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (photo != null) {
            Image(
                remember(photo) { photo.asImageBitmap() },
                "定格的畫面",
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim),
                contentScale = ContentScale.Fit,
            )
        }
        // 沒有字、還沒翻好：什麼都不畫
        TranslationOverlay(
            blocks,
            fit,
            imageSize = photo?.let { IntSize(it.width, it.height) },
            onMeasured = actions.onOverlayMeasured,
        ) { b ->
            // 雲端精翻的句子不是本機翻的，沒有那一行除錯資訊
            big = Sentence(b.text, translatedLang, b.original, originalLang, if (ui.cloud == null) actions.sentenceInfo(b.original) else null)
        }

        CameraTop(
            ui = ui,
            holdMode = holdMode,
            showTorch = cameraOn && !showingPhoto,
            showMode = !showingPhoto,
            torch = torch,
            debugLines = debug.lines(),
            note = note,
            onNoteDismiss = onNoteDismiss,
            onSource = actions.onSource,
            onTorch = actions.onTorch,
            onHoldMode = { hold ->
                actions.onHoldMode(hold)
                messenger.show(if (hold) "改成按住才翻：按住快門才辨識和翻譯，比較省電" else "改成即時翻譯：鏡頭對著字就會翻")
            },
            onHelp = { help = true },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        CameraBottom(
            showingPhoto = showingPhoto,
            holdMode = holdMode,
            cameraOn = cameraOn,
            cloudReady = cloudReady,
            cloudBusy = ui.cloudBusy,
            saving = ui.saving,
            count = count,
            onList = { listOpen = true },
            onPick = actions.onPick,
            onShutter = actions.onShutter,
            onHoldStart = actions.onHoldStart,
            onHoldEnd = actions.onHoldEnd,
            onResume = actions.onResume,
            onSave = { actions.onSave(density / fit.scale) },
            onCloud = {
                when {
                    // 沒有金鑰：說明為什麼不能用、去哪裡設定
                    !cloudReady -> cloudHelp = true
                    // 雲端精翻是把整張照片送出去，所以要先有照片
                    !showingPhoto -> messenger.show("先按快門定格，或從相簿選一張照片，再用雲端精翻")
                    !ui.cloudBusy -> actions.onCloud()
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (listOpen) {
        ModalBottomSheet(onDismissRequest = { listOpen = false }) {
            CameraListContent(
                ui,
                onPick = { big = it },
                onCopy = { copy(it, "原文和譯文") },
                onCopyAll = { copy(it, "全部原文和譯文") },
                onRetry = actions.onRetry,
                sentenceInfo = actions.sentenceInfo,
            )
        }
    }
    if (help) {
        ModalBottomSheet(onDismissRequest = { help = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            CameraHelpContent()
        }
    }
    if (cloudHelp) {
        ModalBottomSheet(onDismissRequest = { cloudHelp = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            CloudKeyHelpContent(
                onDismiss = { cloudHelp = false },
                onSettings = {
                    cloudHelp = false
                    actions.onCloudSettings()
                },
            )
        }
    }
    big?.let { SentenceDialog(it, onCopy = { text -> copy(text, "原文和譯文") }) { big = null } }
}

/**
 * 浮在影像上方的那一區：第一列左邊語言、右邊狀態；第二列左邊是專業模式的引擎晶片和除錯資訊（都是小號的，盡量不擋畫面）、
 * 再來是暫時的訊息，右邊是手電筒、「即時／按住才翻」和使用說明；最下面是缺模型時的浮動提示。都是浮動的，沒有佔滿一整條。
 * 訊息放在左上角而不是最下面：下面是快門那一排，蓋住了就不能操作。
 */
@Composable
private fun CameraTop(
    ui: CameraUi,
    holdMode: Boolean,
    showTorch: Boolean,
    showMode: Boolean,
    torch: Boolean,
    debugLines: List<String>,
    note: CameraNote?,
    onNoteDismiss: () -> Unit,
    onSource: (Lang) -> Unit,
    onTorch: (Boolean) -> Unit,
    onHoldMode: (Boolean) -> Unit,
    onHelp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (kind, label) = cameraStatus(ui.progress(), holdMode)
    Column(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(statusBarInsets)
            .padding(horizontal = PagePadding)
            .padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LanguageChip(ui.source, onSource)
            Spacer(Modifier.weight(1f).widthIn(min = 8.dp))
            StatusChip(kind, label, onImage = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // 專業模式才有（簡易模式這兩個自己不會畫出來）：現在用的模型，和這一格畫面每一步花的時間
                EngineChip(useCase = UseCase.CAMERA, onImage = true)
                DebugBlock(debugLines, onImage = true)
                if (note != null) NotePill(note, onNoteDismiss)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (showTorch) {
                    // 開著時反白，在亮的、暗的畫面上都看得出來
                    OnImageToggle(
                        checked = torch,
                        onChange = onTorch,
                        icon = if (torch) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff,
                        description = if (torch) "關閉手電筒" else "開啟手電筒",
                    )
                }
                if (showMode) {
                    OnImageToggle(
                        checked = !holdMode,
                        onChange = { live -> onHoldMode(!live) },
                        icon = if (holdMode) Icons.Outlined.TouchApp else Icons.Outlined.Autorenew,
                        description = if (holdMode) "現在是按住才翻。點一下改成即時翻譯" else "現在是即時翻譯。點一下改成按住才翻",
                    )
                }
                // 一直都在最下面：定格時上面兩顆收起來，它還在
                FilledIconButton(
                    onClick = onHelp,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = OnImage.scrim, contentColor = OnImage.content),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.HelpOutline, "使用說明")
                }
            }
        }
        SetupNotice()
    }
}

/** 左上角的一則暫時訊息：深底白字的一小塊，最寬到畫面的一半多一點；點一下就收掉，有按鈕的（「查看」）按鈕在後面。 */
@Composable
private fun NotePill(note: CameraNote, onDismiss: () -> Unit) {
    Surface(
        onClick = onDismiss,
        modifier = Modifier.widthIn(max = 248.dp).semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.small,
        color = Color.Black.copy(alpha = 0.86f),
        contentColor = OnImage.content,
    ) {
        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(note.text, Modifier.weight(1f, fill = false).padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
            if (note.actionLabel != null) {
                // 不用一般的按鈕：那個至少 48dp 高，這一塊會變得很大
                Text(
                    note.actionLabel,
                    Modifier
                        .padding(start = 12.dp)
                        .clickable(role = Role.Button) {
                            onDismiss()
                            note.onAction?.invoke()
                        }
                        .padding(vertical = 6.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.inversePrimary,
                )
            }
        }
    }
}

/** 疊在影像上的開關按鈕（手電筒、即時翻譯）：固定深底白字，開著時反白。 */
@Composable
private fun OnImageToggle(checked: Boolean, onChange: (Boolean) -> Unit, icon: ImageVector, description: String) {
    FilledIconToggleButton(
        checked = checked,
        onCheckedChange = onChange,
        colors = IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = OnImage.scrim,
            contentColor = OnImage.content,
            checkedContainerColor = OnImage.content,
            checkedContentColor = OnImage.scrim.copy(alpha = 1f),
        ),
    ) {
        Icon(icon, description)
    }
}

/**
 * 語言晶片：「日本語 → 中文」，點開選方向。疊在影像上，所以不用共用的 LanguagePair（那個跟著主題的顏色、也比較寬）。
 * 選項從語言清單產生，之後加語言這裡不用改。
 */
@Composable
private fun LanguageChip(source: Lang, onSource: (Lang) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { open = true },
            modifier = Modifier.semantics { contentDescription = "翻譯方向：${source.label}翻成${source.other.label}。點一下更換" },
            shape = MaterialTheme.shapes.small,
            color = OnImage.scrim,
            contentColor = OnImage.content,
        ) {
            Row(Modifier.heightIn(min = 40.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(source.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.padding(horizontal = 4.dp).size(16.dp))
                Text(source.other.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(20.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Lang.entries.forEach { lang ->
                DropdownMenuItem(
                    text = { Text("${lang.label} → ${lang.other.label}") },
                    onClick = {
                        open = false
                        if (lang != source) onSource(lang)
                    },
                    trailingIcon = if (lang == source) ({ Icon(Icons.Outlined.Check, "已選取") }) else null,
                )
            }
        }
    }
}

/**
 * 缺翻譯模型或文字辨識模型時，浮在畫面上方的提示（可以關）。內容是共用的準備卡（缺哪一種、多大、下載）；
 * 它沒有東西要說的時候什麼都不畫，這裡也就整個不見。
 */
@Composable
private fun SetupNotice(modifier: Modifier = Modifier) {
    var dismissed by rememberSaveable { mutableStateOf(false) }
    if (dismissed) return
    // 準備卡有沒有畫出東西只有它自己知道，所以看它畫出來的高度
    var shown by remember { mutableStateOf(false) }
    Surface(
        modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (shown) MaterialTheme.colorScheme.surface else Color.Transparent,
        shadowElevation = if (shown) 6.dp else 0.dp,
    ) {
        Column(Modifier.padding(if (shown) 4.dp else 0.dp)) {
            Box(Modifier.onSizeChanged { shown = it.height > 0 }) { SetupCard(useCase = UseCase.CAMERA) }
            if (shown) {
                TextButton(onClick = { dismissed = true }, Modifier.align(Alignment.End)) {
                    Icon(Icons.Outlined.Close, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("關閉提示")
                }
            }
        }
    }
}

/** 快門那一排的高度。 */
private val SHUTTER_SIZE = 72.dp

/**
 * 浮在影像下方的那一區：「譯文 N 句」（有譯文才有），和一條半透明的操作列。
 * 中間是最主要的那顆：即時是快門（按住才翻時是按住的按鈕），定格是回到即時；兩邊是相簿／存成圖片、雲端精翻。
 */
@Composable
private fun CameraBottom(
    showingPhoto: Boolean,
    holdMode: Boolean,
    cameraOn: Boolean,
    cloudReady: Boolean,
    cloudBusy: Boolean,
    saving: Boolean,
    count: Int,
    onList: () -> Unit,
    onPick: () -> Unit,
    onShutter: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onResume: () -> Unit,
    onSave: () -> Unit,
    onCloud: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (count > 0) SentencesPill(count, onList)
        Surface(Modifier.fillMaxWidth(), color = OnImage.scrim, contentColor = OnImage.content) {
            Row(Modifier.padding(horizontal = PagePadding, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (showingPhoto) {
                        // 存的是現在看到的這一張：照片加上疊好的譯文
                        SideAction(Icons.Outlined.SaveAlt, "存成圖片", "把這張照片和上面的譯文存進相簿", onClick = onSave, busy = saving)
                    } else {
                        // 相簿用系統的照片選擇器，不需要權限，所以永遠可以按
                        SideAction(Icons.Outlined.PhotoLibrary, "相簿", "從相簿選照片來翻譯", onClick = onPick)
                    }
                }
                when {
                    showingPhoto -> ResumeButton(onResume)
                    holdMode -> HoldButton(enabled = cameraOn, onDown = onHoldStart, onUp = onHoldEnd)
                    else -> ShutterButton(enabled = cameraOn, onClick = onShutter)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val usable = cloudReady && showingPhoto && !cloudBusy
                    SideAction(
                        Icons.Outlined.CloudUpload,
                        "雲端精翻",
                        when {
                            !cloudReady -> "雲端精翻：還沒設定 API 金鑰，點一下看說明"
                            !showingPhoto -> "雲端精翻：定格之後才能用"
                            cloudBusy -> "雲端精翻中"
                            else -> "把這張照片送到雲端重新翻一次"
                        },
                        onClick = onCloud,
                        dim = !usable,
                        locked = !cloudReady,
                        busy = cloudBusy,
                    )
                }
            }
        }
    }
}

/**
 * 「譯文 N 句」：點一下或往上拉，展開逐句清單。
 */
@Composable
private fun SentencesPill(count: Int, onOpen: () -> Unit) {
    val open by rememberUpdatedState(onOpen)
    Surface(
        onClick = onOpen,
        modifier = Modifier
            .padding(bottom = 4.dp)
            .pointerInput(Unit) {
                // 往上拉超過一小段就展開（一次手勢只展開一次）
                var pulled = 0f
                var fired = false
                detectVerticalDragGestures(
                    onDragStart = {
                        pulled = 0f
                        fired = false
                    },
                ) { _, dy ->
                    pulled += dy
                    if (!fired && pulled < -24.dp.toPx()) {
                        fired = true
                        open()
                    }
                }
            }
            .semantics { contentDescription = "譯文 $count 句。點一下或往上拉，看逐句清單" },
        shape = CircleShape,
        color = OnImage.scrim,
        contentColor = OnImage.content,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("譯文 $count 句", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Icon(Icons.Outlined.KeyboardArrowUp, null, Modifier.size(20.dp))
        }
    }
}

/**
 * 操作列兩邊的動作：圖示在上、文字在下。[dim]：現在不能用（看得出來，但點了會說明原因）；[locked]：右上角加一把鎖；
 * [busy]：正在做，圖示換成轉圈。
 */
@Composable
private fun SideAction(
    icon: ImageVector,
    label: String,
    description: String,
    onClick: () -> Unit,
    dim: Boolean = false,
    locked: Boolean = false,
    busy: Boolean = false,
) {
    val tint = if (dim) OnImage.content.copy(alpha = 0.5f) else OnImage.content
    Surface(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = description },
        shape = MaterialTheme.shapes.medium,
        color = Color.Transparent,
        contentColor = tint,
    ) {
        Column(
            Modifier.widthIn(min = 72.dp).heightIn(min = 56.dp).padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = tint, strokeWidth = 2.dp)
                } else {
                    Icon(icon, null, Modifier.size(24.dp))
                }
                if (locked) {
                    Box(
                        Modifier.align(Alignment.TopEnd).size(16.dp).clip(CircleShape).background(OnImage.content),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Lock, null, Modifier.size(11.dp), tint = OnImage.scrim.copy(alpha = 1f))
                    }
                }
            }
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** 快門：定格目前的畫面，譯文留著。 */
@Composable
private fun ShutterButton(enabled: Boolean, onClick: () -> Unit) {
    val ring = if (enabled) OnImage.content else OnImage.content.copy(alpha = 0.38f)
    Surface(
        onClick = onClick,
        modifier = Modifier.size(SHUTTER_SIZE).semantics { contentDescription = "定格：停在目前的畫面並翻譯" },
        enabled = enabled,
        shape = CircleShape,
        color = Color.Transparent,
        border = BorderStroke(4.dp, ring),
    ) {
        Box(Modifier.padding(8.dp).clip(CircleShape).background(ring))
    }
}

/** 定格時中間的那顆：回到即時畫面。 */
@Composable
private fun ResumeButton(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.size(SHUTTER_SIZE),
        shape = CircleShape,
        color = OnImage.content,
        contentColor = OnImage.scrim.copy(alpha = 1f),
        border = BorderStroke(4.dp, OnImage.contentDim),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "回到即時", Modifier.size(28.dp)) }
    }
}

/** 「按住才翻」的快門：按下去呼叫 [onDown]（暫停畫面並翻譯），所有手指放開時呼叫 [onUp]（回到即時）。 */
@Composable
private fun HoldButton(enabled: Boolean, onDown: () -> Unit, onUp: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnDown by rememberUpdatedState(onDown)
    val currentOnUp by rememberUpdatedState(onUp)
    val ring = if (enabled) OnImage.content else OnImage.content.copy(alpha = 0.38f)
    Surface(
        modifier = Modifier
            .size(SHUTTER_SIZE)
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
        shape = CircleShape,
        color = if (pressed) ring else Color.Transparent,
        contentColor = if (pressed) OnImage.scrim.copy(alpha = 1f) else ring,
        border = BorderStroke(4.dp, ring),
    ) {
        Box(contentAlignment = Alignment.Center) {
            // 按著＝進行中：閃動的點
            if (pressed) PulsingDot(OnImage.scrim.copy(alpha = 1f)) else Icon(Icons.Outlined.TouchApp, null, Modifier.size(28.dp))
        }
    }
}

/**
 * 逐句清單（「譯文 N 句」展開後面板裡的內容）：一句一列，上面原文、下面譯文；點了放大，右邊可以複製（原文和譯文一起，見 [bilingual]）。
 * 即時是畫面上已經有譯文的那幾塊；定格是照片上全部要翻的（還沒翻好的寫「翻譯中…」，最下面可以重試）；
 * 雲端精翻的結果多了情境說明、讀音和補充。
 */
@Composable
internal fun CameraListContent(
    ui: CameraUi,
    onPick: (Sentence) -> Unit,
    onCopy: (String) -> Unit,
    onCopyAll: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    sentenceInfo: (String) -> String? = { null },
) {
    val scheme = MaterialTheme.colorScheme
    val cloud = ui.cloud
    val frozen = ui.frozen != null
    // 一列：原文 → 譯文（null 是還沒翻好）
    val rows: List<Pair<String, String?>> = remember(ui.frozen, ui.frozenBlocks, ui.liveItems, ui.translations) {
        if (frozen) {
            ui.frozenBlocks.filter { it.translatable }.map { it.text to ui.translations[it.text] }
        } else {
            ui.liveItems.mapNotNull { item -> item.texts.firstOrNull { it in ui.translations }?.let { it to ui.translations[it] } }
        }
    }
    val all = remember(cloud, rows) {
        cloud?.result?.items?.map { bilingual(it.original, it.translation) } ?: rows.mapNotNull { (text, zh) -> zh?.let { bilingual(text, it) } }
    }
    val title = when {
        cloud != null -> cloud.result.scene.ifBlank { "雲端精翻" }
        ui.analyzing -> "辨識中…"
        rows.isEmpty() -> "沒有可以翻譯的文字"
        else -> "譯文 ${rows.size} 句"
    }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 48.dp).padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (all.isNotEmpty()) {
                IconButton(onClick = { onCopyAll(all.joinToString("\n\n")) }) { Icon(Icons.Outlined.ContentCopy, "複製全部原文和譯文") }
            }
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (cloud != null) {
                val from = CLOUD_PHOTO_FROM
                if (cloud.result.summary.isNotBlank()) {
                    item {
                        Text(
                            cloud.result.summary,
                            Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurface,
                        )
                    }
                }
                itemsIndexed(cloud.result.items) { i, item ->
                    ListRow(
                        original = "${i + 1}. ${item.original}" + if (item.reading.isNotBlank()) "（${item.reading}）" else "",
                        originalLang = from,
                        translation = item.translation,
                        note = item.note,
                        onClick = { onPick(Sentence(item.translation, from.other, item.original, from)) },
                        onCopy = { onCopy(bilingual(item.original, item.translation)) },
                    )
                }
            } else {
                itemsIndexed(rows) { _, (original, translation) ->
                    ListRow(
                        original = original,
                        originalLang = ui.source,
                        translation = translation,
                        note = "",
                        onClick = { translation?.let { onPick(Sentence(it, ui.source.other, original, ui.source, sentenceInfo(original))) } },
                        onCopy = { translation?.let { onCopy(bilingual(original, it)) } },
                    )
                }
                // 還沒有譯文的可能是還在翻，也可能是失敗了（失敗的不會自己再試）：給一顆重試
                if (frozen && rows.any { it.second == null }) {
                    item {
                        TextButton(onClick = onRetry, Modifier.padding(horizontal = 12.dp)) {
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

/** 逐句清單的一列。[translation] 是 null 代表還沒翻好（不能點）。 */
@Composable
private fun ListRow(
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
            .clickable(enabled = translation != null, onClickLabel = "放大這一句", role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(start = 24.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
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
            IconButton(onClick = onCopy) { Icon(Icons.Outlined.ContentCopy, "複製這一句的原文和譯文") }
        } else {
            Spacer(Modifier.width(12.dp))
        }
    }
}

/**
 * 沒有金鑰時點「雲端精翻」出現的說明（面板裡的內容）：為什麼不能用、它會做什麼、去哪裡設定。
 */
@Composable
internal fun CloudKeyHelpContent(onDismiss: () -> Unit, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("雲端精翻需要你自己的 API 金鑰", style = MaterialTheme.typography.titleLarge.display("雲端精翻需要你自己的 API 金鑰"))
        Text(
            "它會把這張照片送到你選的雲端 AI 重新翻一次，通常比較準，但要網路，費用由那家服務向你收。這個 App 不提供金鑰。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            OutlinedButton(onClick = onDismiss) { Text("知道了") }
            Button(onClick = onSettings) {
                Icon(Icons.Outlined.Key, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("去設定金鑰")
            }
        }
    }
}

/**
 * 沒有相機權限時的整頁引導（S12）：這一頁只做這件事，不顯示相機的操作畫面。
 * 另一條路：相簿裡的照片不需要權限（[onPick]）。
 */
@Composable
internal fun CameraPermissionPage(state: PermissionState, onGrant: () -> Unit, onPick: () -> Unit) {
    FeaturePage(
        "相機",
        bottomBar = {
            PrimaryActionBar {
                FilledTonalButton(onClick = onPick, Modifier.weight(1f)) {
                    Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("改從相簿選照片（不需要權限）", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
    ) { padding ->
        PermissionGuide(
            lead = "鏡頭對著看不懂的字，譯文會直接疊在畫面上。",
            needs = listOf(PermissionNeed(Icons.Outlined.CameraAlt, "相機", "看到鏡頭前的字。", state, onGrant)),
            footer = "畫面只在手機裡處理，不會錄影，也不會自己存下來。相簿的照片用系統的照片選擇器挑，App 只看得到你選的那一張，所以不需要相簿權限。",
            modifier = Modifier.padding(padding),
        )
    }
}

/**
 * 放大一句：譯文大字、原文在下面，可以複製（兩種一起）、朗讀、可以轉 180° 給對面的人看。
 * 和共用的 BigTextDialog 一樣，多了專業模式的那一行（這一句是誰翻的、在哪裡算、花多久、新翻還是拿紀錄）。
 */
@Composable
internal fun SentenceDialog(sentence: Sentence, onCopy: (String) -> Unit, onDismiss: () -> Unit) {
    val g = App.graph
    val scope = rememberCoroutineScope()
    var flipped by remember { mutableStateOf(false) }
    val angle by animateFloatAsState(if (flipped) 180f else 0f, label = "flip")
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "關閉") }
                    Row {
                        IconButton(onClick = { onCopy(bilingual(sentence.original, sentence.text)) }) {
                            Icon(Icons.Outlined.ContentCopy, "複製這一句的原文和譯文")
                        }
                        IconButton(onClick = { scope.launch { g.speaker.speak(sentence.text, sentence.lang) } }) {
                            Icon(Icons.AutoMirrored.Outlined.VolumeUp, "朗讀")
                        }
                    }
                }
                Box(
                    Modifier.weight(1f).fillMaxWidth().rotate(angle).verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            sentence.text,
                            style = MaterialTheme.typography.displayMedium.forLang(sentence.lang).copy(lineHeight = 56.sp),
                            textAlign = TextAlign.Center,
                        )
                        if (sentence.original.isNotBlank()) {
                            Spacer(Modifier.height(24.dp))
                            Text(
                                sentence.original,
                                style = MaterialTheme.typography.titleLarge.forLang(sentence.originalLang),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                // 專業模式：這一句自己的資訊（簡易模式不會畫出來）
                DebugLine(sentence.info, Modifier.fillMaxWidth().padding(bottom = 8.dp), maxLines = 3)
                FilledTonalButton(onClick = { flipped = !flipped }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.ScreenRotation, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (flipped) "轉回來" else "轉 180° 給對面的人看")
                }
            }
        }
    }
}
