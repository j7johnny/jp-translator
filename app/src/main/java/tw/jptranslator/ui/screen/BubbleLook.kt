package tw.jptranslator.ui.screen

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.view.View
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Layers
import tw.jptranslator.ui.components.Button
import tw.jptranslator.ui.components.FilledTonalButton
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.BubblePull
import tw.jptranslator.core.BubbleSize
import tw.jptranslator.core.BubbleTuck
import tw.jptranslator.service.BubbleSnap
import tw.jptranslator.service.BubbleStyle
import tw.jptranslator.service.OverlayPalette
import tw.jptranslator.service.ScreenBubble
import tw.jptranslator.service.ScreenBubbleTrial
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PermissionCard
import tw.jptranslator.ui.components.PermissionNeed
import tw.jptranslator.ui.components.PermissionState
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.SegmentedChoice
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.rememberResumeTick
import kotlin.math.roundToInt

/*
 * 「浮動按鈕外觀」（設計規格 S4 的外觀面板）：上面是預覽，下面是選項，再下面可以把真的按鈕叫出來試。
 * 內容比一個螢幕長、預覽又要能拖，所以是推進去的一頁（外面那一層在 ScreenTranslateScreen.kt），不是下方的面板。
 */

/** 預覽區的底圖：浮動按鈕會蓋在各種 App 上面，淺的、深的、漫畫都看看清不清楚。 */
internal enum class PreviewBackdrop(val label: String) {
    LIGHT("淺色畫面"),
    DARK("深色畫面"),
    MANGA("漫畫"),
}

/** 浮動按鈕現在的樣子（設定裡的那五項）。 */
internal data class BubbleLook(
    val size: BubbleSize = BubbleSize.MEDIUM,
    val tuck: BubbleTuck = BubbleTuck.SOME,
    val pull: BubblePull = BubblePull.MEDIUM,
    val holder: Boolean = false,
    val hints: Boolean = true,
) {
    val style: BubbleStyle get() = BubbleStyle(sealDp = size.sealDp, tuck = tuck, holder = holder, pullDp = pull.dp, hints = hints)
}

/** 「在螢幕上試試看」那張卡現在的狀態。 */
internal enum class TrialState {
    /** 還沒叫出來：〔顯示〕。 */
    OFF,

    /** 試用的按鈕在螢幕上：〔收起〕。 */
    ON,

    /** 螢幕翻譯正在執行：螢幕上那顆就是真的，不用試用。 */
    RUNNING,

    /** 還沒有「顯示在其他 App 上層」的權限：先引導去允許。 */
    NEEDS_PERMISSION,
}

/**
 * 外觀頁的內容，自己接設定和試用的按鈕（放在推進去的那一頁裡）。
 * 試用的按鈕是浮在所有 App 上面的視窗：離開這一頁、App 退到背景、真的開始螢幕翻譯時都要收起來。
 */
@Composable
internal fun BubbleLookPanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val running by ScreenTranslateBus.running.collectAsState()
    // 從系統設定允許完回來要重新檢查
    val tick = rememberResumeTick()
    val canOverlay = remember(tick) { AndroidSettings.canDrawOverlays(context) }
    var trialOn by remember { mutableStateOf(false) }
    val mode by rememberUpdatedState(settings.screenMode)
    val trial = remember {
        ScreenBubbleTrial(
            context,
            onGesture = { hold -> trialMessage(mode, hold)?.let { messenger.show(it) } },
            // 選單是真的：選了就換（和在螢幕頁選一樣），只是現在不會開始翻譯
            onModeChosen = { m -> g.settings.update { it.copy(screenMode = m) } },
            onClosed = { trialOn = false },
        )
    }
    val style = BubbleStyle.from(settings)

    // 選項一改，試用的按鈕馬上跟著變
    LaunchedEffect(style, settings.screenMode) { trial.update(style, settings.screenMode) }
    // 真的開始了（螢幕上會有真的那一顆）、或權限被收回：收起來
    LaunchedEffect(running, canOverlay) {
        if (running || !canOverlay) {
            trial.hide()
            trialOn = false
        }
    }
    // 螢幕旋轉：留在原本那一邊
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration) { trial.keepOnScreen() }
    // 離開這一頁、App 退到背景：收起來（不然它會留在別的 App 上面，又沒有地方可以關）
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                trial.hide()
                trialOn = false
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            trial.hide()
        }
    }

    BubbleLookContent(
        look = BubbleLook(settings.bubbleSize, settings.bubbleTuck, settings.bubblePull, settings.bubbleHolder, settings.bubbleHints),
        trial = when {
            running -> TrialState.RUNNING
            !canOverlay -> TrialState.NEEDS_PERMISSION
            trialOn -> TrialState.ON
            else -> TrialState.OFF
        },
        onLook = { v ->
            g.settings.update {
                it.copy(bubbleSize = v.size, bubbleTuck = v.tuck, bubblePull = v.pull, bubbleHolder = v.holder, bubbleHints = v.hints)
            }
        },
        onTrial = {
            if (trialOn) {
                trial.hide()
                trialOn = false
            } else {
                trialOn = trial.show(style, settings.screenMode)
                if (!trialOn) messenger.show("沒辦法把按鈕放到螢幕上，請確認已經允許「顯示在其他 App 上層」")
            }
        },
        onGrantOverlay = {
            runCatching {
                context.startActivity(
                    Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                )
            }
        },
        modifier = modifier,
    )
}

/**
 * 外觀頁的內容（拿狀態就能畫）：預覽、預覽的底圖、大小、靠邊時、「在螢幕上試試看」，以及要用真的按鈕才感覺得出來的幾項。
 * [backdrop]：預覽一開始用哪一種底圖（使用者可以再切換）。
 */
@Composable
internal fun BubbleLookContent(
    look: BubbleLook,
    trial: TrialState,
    onLook: (BubbleLook) -> Unit,
    onTrial: () -> Unit,
    onGrantOverlay: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: PreviewBackdrop = PreviewBackdrop.LIGHT,
) {
    var shownBackdrop by rememberSaveable { mutableStateOf(backdrop) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BubblePreview(
            look.style,
            shownBackdrop,
            Modifier.padding(horizontal = PagePadding).fillMaxWidth().height(PREVIEW_HEIGHT),
        )
        HelpText("預覽：按鈕可以直接拖，放開會吸到比較近的那一邊；下面的選項一改就跟著變。", Modifier.padding(horizontal = PagePadding))
        SegmentedChoice(
            PreviewBackdrop.entries.map { it to it.label },
            shownBackdrop,
            { shownBackdrop = it },
            Modifier.fillMaxWidth().padding(horizontal = PagePadding),
        )
        ChoiceItem("大小", BubbleSize.entries.map { it to it.label }, look.size, { onLook(look.copy(size = it)) })
        ChoiceItem("靠邊時", BubbleTuck.entries.map { it to it.label }, look.tuck, { onLook(look.copy(tuck = it)) })
        TrialCard(trial, onTrial, onGrantOverlay, Modifier.padding(horizontal = PagePadding))

        // 下面這幾項在預覽裡看不出差別（拉選單、拖曳時的提示），或比較少用
        SectionHeader("拖曳和選單", Modifier.padding(top = 8.dp))
        ChoiceItem(
            "拉多遠打開選單",
            BubblePull.entries.map { it to it.label },
            look.pull,
            { onLook(look.copy(pull = it)) },
            body = "把按鈕從邊上往畫面內側拉出來，放開就打開選單",
        )
        SwitchItem(
            "靠邊時加半圓襯底",
            look.holder,
            { onLook(look.copy(holder = it)) },
            body = "按鈕後面多一塊貼著螢幕邊的半圓。選「藏一點」「藏多一點」時不加也看得出靠在邊上，畫面比較乾淨",
        )
        SwitchItem(
            "拖曳時顯示文字提示",
            look.hints,
            { onLook(look.copy(hints = it)) },
            body = "拉出來時的「放開打開選單」、✕ 下面的「結束」。熟悉之後可以關掉",
        )
    }
}

private val PREVIEW_HEIGHT = 160.dp

/**
 * 「在螢幕上試試看」：把真的浮動按鈕叫到這一頁上（不擷取、不翻譯），可以拖到邊緣、拉出選單。
 * 沒有「顯示在其他 App 上層」的權限時，這裡換成那一項的權限卡。
 */
@Composable
private fun TrialCard(state: TrialState, onTrial: () -> Unit, onGrantOverlay: () -> Unit, modifier: Modifier = Modifier) {
    if (state == TrialState.NEEDS_PERMISSION) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HelpText("想把真的按鈕叫到螢幕上試試看，要先允許這一項：")
            PermissionCard(
                PermissionNeed(Icons.Outlined.Layers, OVERLAY_NAME, OVERLAY_WHY, PermissionState.NEEDED, onGrantOverlay),
            )
        }
        return
    }
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Layers, null, Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("在螢幕上試試看", style = MaterialTheme.typography.titleSmall)
                Text(
                    when (state) {
                        TrialState.ON -> "按鈕已經在螢幕邊上：拖拖看、往內拉出來打開選單。離開這一頁就收起來。"
                        TrialState.RUNNING -> "螢幕翻譯正在執行，螢幕上那一顆就是真的；這裡改了馬上套用。"
                        else -> "真的浮動按鈕會出現在這一頁上，可以拖、可以點。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            when (state) {
                TrialState.OFF -> {
                    Spacer(Modifier.width(12.dp))
                    Button(onClick = onTrial) { Text("顯示") }
                }
                TrialState.ON -> {
                    Spacer(Modifier.width(12.dp))
                    FilledTonalButton(onClick = onTrial) { Text("收起") }
                }
                else -> Unit
            }
        }
    }
}

/**
 * 預覽：一小塊假的畫面，上面是和真的一模一樣的浮動按鈕（直接拿 [ScreenBubble.SealView] 來畫），預覽區的左右邊當成螢幕邊。
 * 按鈕可以拖；放開後照 [BubbleSnap] 吸到比較近的那一邊，和真的按鈕用同一份算法。
 * 大小、吃進邊緣多少、底座一改就重畫。
 */
@Composable
private fun BubblePreview(style: BubbleStyle, backdrop: PreviewBackdrop, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val seal = remember(context, density) { ScreenBubble.SealView(context, density) }
    val shape = MaterialTheme.shapes.large

    BoxWithConstraints(
        modifier
            .clip(shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .semantics { contentDescription = "浮動按鈕的預覽，可以拖曳按鈕" },
    ) {
        val area = BubbleSnap.Area(0f, 0f, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        // 按鈕視窗的邊長、靠邊時圓心離邊多遠（像素）
        val sealPx = (style.windowDp * density).roundToInt()
        val dock = style.dockDp * density

        // 平常靠在哪一邊、多高（按鈕中心在預覽區高度的幾成）；拖曳和吸過去的途中另外記目前的位置
        var onRight by rememberSaveable { mutableStateOf(true) }
        var centerY by rememberSaveable { mutableStateOf(0.55f) }
        var moving by remember { mutableStateOf<Offset?>(null) }
        var pressed by remember { mutableStateOf(false) }
        var snapping by remember { mutableStateOf<Job?>(null) }

        val restY = BubbleSnap.clampY((centerY * area.bottom - sealPx / 2f).roundToInt(), area, sealPx)
        val at = moving ?: Offset(BubbleSnap.edgeX(area, onRight, dock, sealPx).toFloat(), restY.toFloat())
        val current by rememberUpdatedState(at)

        Canvas(Modifier.fillMaxSize()) { drawBackdrop(backdrop) }
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(sealPx, dock, area) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val start = current
                        // 沒按在按鈕上：不處理，讓這一頁照常捲動
                        val hit = down.position.x in start.x..start.x + sealPx && down.position.y in start.y..start.y + sealPx
                        if (!hit) return@awaitEachGesture
                        down.consume()
                        // 還在吸過去的途中又按住：從現在的位置接著拖
                        snapping?.cancel()
                        pressed = true
                        var pos = start
                        moving = pos
                        drag(down.id) { change ->
                            val d = change.positionChange()
                            change.consume()
                            pos = Offset(
                                BubbleSnap.clampX((pos.x + d.x).roundToInt(), area, dock, sealPx).toFloat(),
                                BubbleSnap.clampY((pos.y + d.y).roundToInt(), area, sealPx).toFloat(),
                            )
                            moving = pos
                        }
                        pressed = false
                        // 放開：吸到比較近的那一邊（高度不變）
                        val rest = BubbleSnap.rest(pos.x.roundToInt(), pos.y.roundToInt(), area, dock, sealPx)
                        onRight = rest.right
                        centerY = (rest.y + sealPx / 2f) / area.bottom
                        snapping = scope.launch {
                            animate(pos.x, rest.x.toFloat(), animationSpec = tween(SNAP_MS)) { x, _ -> moving = Offset(x, rest.y.toFloat()) }
                            moving = null
                        }
                    }
                },
        ) {
            if (seal.width != sealPx) {
                val spec = View.MeasureSpec.makeMeasureSpec(sealPx, View.MeasureSpec.EXACTLY)
                seal.measure(spec, spec)
                seal.layout(0, 0, sealPx, sealPx)
            }
            seal.style = style
            seal.pressedNow = pressed
            // 離哪一邊比較近、多近：靠邊時底座才出現（和真的按鈕一樣）
            val cx = at.x + sealPx / 2f
            val right = BubbleSnap.towardRight(cx, area)
            seal.setEdge(right, if (right) area.right - cx else cx - area.left)
            drawIntoCanvas { canvas ->
                val c = canvas.nativeCanvas
                c.save()
                c.translate(at.x, at.y)
                seal.draw(c)
                c.restore()
            }
        }
    }
}

private const val SNAP_MS = 220

// 預覽的底圖畫的是「別的 App 的畫面」，和浮動視窗一樣不跟著主題變（深色主題下也要看得到淺色的畫面），
// 所以顏色拿浮動視窗那一組固定的（OverlayPalette），不用主題的。
private val Paper = Color(OverlayPalette.SURFACE)
private val PaperLine = Color(OverlayPalette.OUTLINE_VARIANT)
private val Night = Color(OverlayPalette.SCRIM).copy(alpha = 1f)
private val NightLine = Color(OverlayPalette.ON_SURFACE_VARIANT)
private val Page = Color(OverlayPalette.ON_PRIMARY)
private val Ink = Color(OverlayPalette.ON_SURFACE)

private fun DrawScope.drawBackdrop(backdrop: PreviewBackdrop) {
    when (backdrop) {
        PreviewBackdrop.LIGHT -> drawArticle(Paper, PaperLine)
        PreviewBackdrop.DARK -> drawArticle(Night, NightLine)
        PreviewBackdrop.MANGA -> drawManga()
    }
}

/** 一般 App 的樣子：一行一行長短不一的字（用色塊代表）。 */
private fun DrawScope.drawArticle(background: Color, line: Color) {
    drawRect(background)
    val left = 16.dp.toPx()
    val height = 8.dp.toPx()
    val step = 24.dp.toPx()
    val widths = floatArrayOf(0.72f, 0.72f, 0.46f, 0.72f, 0.46f, 0.72f)
    var y = 16.dp.toPx()
    var i = 0
    while (y + height < size.height - 8.dp.toPx()) {
        drawRoundRect(line, Offset(left, y), Size(size.width * widths[i % widths.size], height), CornerRadius(height / 2f))
        y += step
        i++
    }
}

/** 漫畫的樣子：白底、黑框的分格、對話框裡直排的字、一塊灰色的網點。 */
private fun DrawScope.drawManga() {
    drawRect(Page)
    val stroke = Stroke(2.dp.toPx())
    val gap = 8.dp.toPx()
    val w = size.width
    val h = size.height
    val split = w * 0.56f
    val mid = h * 0.52f
    // 三格：左邊一大格，右邊上下兩格
    drawRect(Ink, Offset(gap, gap), Size(split - gap * 1.5f, h - gap * 2), style = stroke)
    drawRect(PaperLine, Offset(split + gap / 2, gap), Size(w - split - gap * 1.5f, mid - gap * 1.5f))
    drawRect(Ink, Offset(split + gap / 2, gap), Size(w - split - gap * 1.5f, mid - gap * 1.5f), style = stroke)
    drawRect(Ink, Offset(split + gap / 2, mid + gap / 2), Size(w - split - gap * 1.5f, h - mid - gap * 1.5f), style = stroke)
    // 對話框：橢圓，裡面幾欄直排的字
    balloon(Offset(split * 0.34f, h * 0.36f), Size(split * 0.36f, h * 0.5f), columns = 3, stroke)
    balloon(Offset(split + (w - split) * 0.46f, mid + (h - mid) * 0.5f), Size((w - split) * 0.42f, (h - mid) * 0.62f), columns = 2, stroke)
}

private fun DrawScope.balloon(center: Offset, extent: Size, columns: Int, stroke: Stroke) {
    val topLeft = Offset(center.x - extent.width / 2f, center.y - extent.height / 2f)
    drawOval(Page, topLeft, extent)
    drawOval(Ink, topLeft, extent, style = stroke)
    val bar = 4.dp.toPx()
    val step = 8.dp.toPx()
    val total = columns * bar + (columns - 1) * (step - bar)
    for (i in 0 until columns) {
        // 直排由右往左，越左邊的欄越短
        val length = extent.height * (0.56f - 0.1f * i)
        val x = center.x + total / 2f - bar - i * step
        drawRoundRect(Ink, Offset(x, center.y - extent.height * 0.28f), Size(bar, length), CornerRadius(bar / 2f))
    }
}
