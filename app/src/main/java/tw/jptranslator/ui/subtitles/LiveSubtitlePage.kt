package tw.jptranslator.ui.subtitles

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
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.QuickTiles
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.service.SubtitleService
import tw.jptranslator.service.SubtitleSource
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceCard
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.SliderItem
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.findActivity
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.forLang

/*
 * 「字幕 → 即時字幕」：擷取手機播放的聲音（或麥克風），邊聽邊翻，字幕浮在其他 App 上面。
 * 真正的工作在 SubtitleService；這裡負責選來源和語言、要權限、開始和停止，以及在頁面上顯示同一份字幕。
 *
 * 這一頁的東西分散在骨架的四個位置（標題列的動作、情境列、內容、貼底的按鈕），
 * 所以狀態先收在 [LiveSubtitleState]，再由 [SubtitlesScreen] 放到各個位置。
 */

/**
 * 沒選「自動偵測」時聽的語言。設定裡只記「自動／不自動」（Settings.subtitleAutoLang），不自動時就是聽這一種。
 */
private val FIXED_LANG = Lang.JA

/** 按了開始卻被擋下來的原因：留在頁面上，帶一顆處理的按鈕。 */
internal enum class LiveIssue {
    /** 沒有錄音權限（擷取手機播放的聲音也需要） */
    MIC_DENIED,

    /** 沒有同意「螢幕錄製／投放」，拿不到手機播放的聲音 */
    CAPTURE_DENIED,
}

internal class LiveSubtitleState(
    val running: Boolean,
    val useMic: Boolean,
    /** 聽哪一種語言；null 是自動偵測 */
    val lang: Lang?,
    val hasAsr: Boolean,
    val canOverlay: Boolean,
    val issue: LiveIssue?,
    val listState: LazyListState,
    val start: () -> Unit,
    val stop: () -> Unit,
    val setUseMic: (Boolean) -> Unit,
    val setLang: (Lang?) -> Unit,
    val openOverlaySettings: () -> Unit,
    val grantMic: () -> Unit,
)

/**
 * [autoStart]：從捷徑或快速設定方塊進來時，打開這一頁就直接開始。
 */
@Composable
internal fun rememberLiveSubtitleState(autoStart: Boolean, onAutoStartConsumed: () -> Unit): LiveSubtitleState {
    val context = LocalContext.current
    val g = App.graph
    val nav = LocalAppNav.current
    val messenger = LocalMessenger.current
    val running by SubtitleBus.running.collectAsState()
    val lines by SubtitleBus.lines.collectAsState()
    val partial by SubtitleBus.partial.collectAsState()
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()

    // 來源和語言記在設定裡：下次、或從快速設定方塊開始時，用的是上次的選擇
    val source = if (settings.subtitleUseMic) SubtitleSource.MIC else SubtitleSource.PLAYBACK
    val autoLang = settings.subtitleAutoLang
    var issue by remember { mutableStateOf<LiveIssue?>(null) }
    // 從捷徑、快速設定方塊開始的：開始之後自動退到背景，回到原本在看的 App
    var leaveAfterStart by remember { mutableStateOf(false) }
    fun started() {
        issue = null
        if (leaveAfterStart) {
            leaveAfterStart = false
            context.findActivity()?.moveTaskToBack(true)
        }
    }
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    // 從系統設定回來時重新檢查懸浮視窗權限
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            canOverlay = Settings.canDrawOverlays(context)
            // 在系統設定裡補了錄音權限：提醒不用留著
            if (issue == LiveIssue.MIC_DENIED && context.granted(Manifest.permission.RECORD_AUDIO)) issue = null
        }
    }

    val lang: Lang? = if (autoLang) null else FIXED_LANG
    val hasAsr = remember(states, settings, autoLang) { g.asr.hasLocalModel(lang, UseCase.LIVE_SUBTITLE) || settings.cloudAsrEnabled }

    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            SubtitleService.start(context, SubtitleSource.PLAYBACK, lang, result.resultCode, result.data)
            started()
        } else {
            leaveAfterStart = false
            issue = LiveIssue.CAPTURE_DENIED
        }
    }

    fun launch() {
        if (source == SubtitleSource.PLAYBACK) {
            val mpm = context.getSystemService(MediaProjectionManager::class.java)
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
            projectionLauncher.launch(intent)
        } else {
            SubtitleService.start(context, SubtitleSource.MIC, lang)
            started()
        }
    }

    // 通知只是用來顯示「字幕執行中」；沒給也照樣開始
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { launch() }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            leaveAfterStart = false
            issue = LiveIssue.MIC_DENIED
        } else if (!context.granted(Manifest.permission.POST_NOTIFICATIONS)) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launch()
        }
    }

    fun start() {
        when {
            !hasAsr -> nav.openModels(ModelKind.ASR)
            !context.granted(Manifest.permission.RECORD_AUDIO) -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
            !context.granted(Manifest.permission.POST_NOTIFICATIONS) -> notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> launch()
        }
    }

    LaunchedEffect(autoStart) {
        if (autoStart) {
            onAutoStartConsumed()
            if (!SubtitleBus.running.value) {
                // 沒有懸浮視窗權限時字幕只會顯示在這一頁，那就留在 App 裡
                leaveAfterStart = hasAsr && Settings.canDrawOverlays(context)
                start()
            }
        }
    }

    val listState = rememberLazyListState()
    // 有新字幕時自動捲到最下面；但使用者自己往上捲之後就不要一直拉回來，
    // 等他捲回最下面才繼續跟
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        // 只有手指真的拖動清單才算「使用者往上捲」；自動捲動被下一句字幕打斷不算
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false }
    }
    LaunchedEffect(listState) {
        snapshotFlow { !listState.isScrollInProgress && !listState.canScrollForward }
            .collect { restingAtBottom -> if (restingAtBottom) follow = true }
    }
    LaunchedEffect(running) { if (running) follow = true }
    LaunchedEffect(lines.size, lines.lastOrNull()?.translation, partial) {
        val count = listState.layoutInfo.totalItemsCount
        if (running && follow && count > 0) listState.animateScrollToItem(count - 1)
    }

    return LiveSubtitleState(
        running = running,
        useMic = settings.subtitleUseMic,
        lang = lang,
        hasAsr = hasAsr,
        canOverlay = canOverlay,
        issue = issue,
        listState = listState,
        start = { start() },
        stop = { SubtitleService.stop(context) },
        setUseMic = { mic ->
            issue = null
            g.settings.update { it.copy(subtitleUseMic = mic) }
        },
        setLang = { picked ->
            g.settings.update { it.copy(subtitleAutoLang = picked != FIXED_LANG) }
            if (picked != null && picked != FIXED_LANG) {
                messenger.show("${picked.label}的聲音要用「自動偵測」才聽得懂，已經切換")
            }
        },
        openOverlaySettings = {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                )
            }
        },
        grantMic = {
            // 拒絕過兩次之後系統不會再問，只能到系統設定裡開
            val activity = context.findActivity()
            if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)) {
                start()
            } else {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                    )
                }
            }
        },
    )
}

private fun Context.granted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** 標題列上的動作：字幕樣式。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveActions() {
    var showStyle by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { showStyle = true }) { Icon(Icons.Outlined.FormatSize, "字幕樣式") }
    if (showStyle) {
        ModalBottomSheet(onDismissRequest = { showStyle = false }) { SubtitleStyleContent() }
    }
}

/** 浮動字幕的樣子。字幕顯示中也可以調整，馬上看得到效果。 */
@Composable
internal fun SubtitleStyleContent() {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    SheetColumn {
        SheetHeader("字幕樣式", "字幕顯示中也可以調整，馬上看得到效果。")
        SliderItem(
            "字幕大小",
            value = settings.subtitleFontSp.toFloat(),
            onValueChange = { v -> g.settings.update { it.copy(subtitleFontSp = v.roundToInt()) } },
            valueRange = 14f..40f,
            valueLabel = "${settings.subtitleFontSp} sp",
            steps = 25,
        )
        SliderItem(
            "背景不透明度",
            value = settings.subtitleOpacity,
            onValueChange = { v -> g.settings.update { it.copy(subtitleOpacity = v) } },
            valueRange = 0.2f..1f,
            valueLabel = "${(settings.subtitleOpacity * 100).toInt()}%",
        )
        SwitchItem(
            "同時顯示原文",
            checked = settings.subtitleShowOriginal,
            onCheckedChange = { v -> g.settings.update { it.copy(subtitleShowOriginal = v) } },
            body = "譯文上面多一行聽到的原文。",
        )
    }
}

/** 情境列：聽哪一種語言（或自動偵測）＋引擎晶片。字幕顯示中不能換語言。 */
@Composable
internal fun LiveContextBar(state: LiveSubtitleState, modifier: Modifier = Modifier) {
    ContextBar(modifier) {
        LanguagePair(state.lang, state.setLang, allowAuto = true, enabled = !state.running, swappable = false)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { EngineChip() }
    }
}

@Composable
internal fun LiveContent(state: LiveSubtitleState, padding: PaddingValues) {
    val context = LocalContext.current
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val status by SubtitleBus.status.collectAsState()
    val lines by SubtitleBus.lines.collectAsState()
    val partial by SubtitleBus.partial.collectAsState()
    val running = state.running
    // 現在的狀態：聆聽中、出錯，或是還沒開始。停止的原因（沒有授權、模型載入失敗…）服務會留在 status 裡
    val listening = running && (status.isBlank() || status.startsWith("正在聽"))
    val side = Modifier.padding(horizontal = PagePadding)

    LazyColumn(
        state = state.listState,
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 要處理的事和選項放在同一個項目裡：沒有東西要顯示的卡片（例如準備卡）才不會留下空隙
        item(key = "setup") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SetupCard(side)
                if (!state.hasAsr) AsrMissingBanner(UseCase.LIVE_SUBTITLE, side)

                if (!running) {
                    SourceChoice(state.useMic, state.setUseMic)
                    Text(
                        "開始之後，播放影音時畫面上會浮出翻譯字幕；字幕可以拖曳，點一下切換顯示原文。",
                        side,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    when (state.issue) {
                        LiveIssue.MIC_DENIED -> Banner(
                            "要有錄音權限才能擷取聲音；手機播放的聲音也一樣。",
                            side,
                            title = "需要錄音權限",
                            actionLabel = "授權",
                            onAction = state.grantMic,
                        )
                        LiveIssue.CAPTURE_DENIED -> Banner(
                            "要允許「螢幕錄製／投放」才能擷取手機播放的聲音。只會錄聲音，不會錄畫面。",
                            side,
                            title = "還沒有允許擷取聲音",
                            actionLabel = "再試一次",
                            onAction = state.start,
                            secondaryLabel = "改用麥克風",
                            onSecondary = { state.setUseMic(true) },
                        )
                        null -> {}
                    }
                    if (!state.canOverlay) {
                        Banner(
                            "開啟「顯示在其他應用程式上層」，字幕才能浮在其他 App 上面；沒開的話只會顯示在這一頁。",
                            side,
                            title = "還缺一個權限",
                            actionLabel = "去開啟",
                            onAction = state.openOverlaySettings,
                        )
                    }
                }

                when {
                    listening -> {
                        StatusChip(StatusKind.LIVE, "聆聽中・" + if (state.useMic) "麥克風" else "手機聲音", side)
                        HelpText(
                            if (state.canOverlay) {
                                "切到其他 App 也會顯示字幕；字幕可以拖曳，點一下切換顯示原文。"
                            } else {
                                "還沒開啟「顯示在其他應用程式上層」，字幕只會顯示在這一頁。"
                            },
                            side,
                        )
                    }
                    status.isNotBlank() -> Banner(status, side, tone = Tone.ERROR)
                }

                // 小提示排在最後面：還有權限、模型要處理時先不出現，一次只講一件事
                if (!running && !settings.subtitleTileAdded && state.hasAsr && state.canOverlay && state.issue == null) {
                    Banner(
                        "加到快速設定面板：看影片時從上方往下拉，點一下就能開始或停止字幕。",
                        side,
                        title = "更快開始",
                        actionLabel = "加入",
                        onAction = {
                            QuickTiles.requestAdd(context, screen = false) {
                                g.settings.update { it.copy(subtitleTileAdded = true) }
                            }
                        },
                        onDismiss = { g.settings.update { it.copy(subtitleTileAdded = true) } },
                    )
                }
            }
        }

        if (lines.isNotEmpty()) {
            item(key = "header") {
                Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionHeader(if (running) "字幕內容" else "上次的字幕", Modifier.weight(1f))
                    TextButton(onClick = { SubtitleBus.clear() }) { Text("清除") }
                }
            }
        }
        items(lines, key = { it.id }) { line -> SubtitleRow(line, settings.subtitleShowOriginal, side) }
        if (running && partial.isNotBlank()) {
            item(key = "partial") {
                // 還沒說完的那一句（辨識到一半）
                Text(
                    partial,
                    side,
                    style = MaterialTheme.typography.bodyMedium.forLang(state.lang ?: FIXED_LANG),
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
        item(key = "end") { Spacer(Modifier.height(4.dp)) }
    }
}

/** 聲音來源：兩張並排的卡片，一樣高。 */
@Composable
private fun SourceChoice(useMic: Boolean, onUseMic: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("聲音來源")
        Row(Modifier.padding(horizontal = PagePadding).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ChoiceCard(
                "手機聲音",
                selected = !useMic,
                onClick = { onUseMic(false) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                body = "影片、直播、Podcast 等任何 App 播放的聲音。",
                icon = Icons.Outlined.Smartphone,
            )
            ChoiceCard(
                "麥克風",
                selected = useMic,
                onClick = { onUseMic(true) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                body = "現場的廣播、電視、談話；不讓擷取聲音的 App 也用這個。",
                icon = Icons.Outlined.Mic,
            )
        }
    }
}

/** 一句字幕：譯文是重點，原文退一階。 */
@Composable
private fun SubtitleRow(line: SubtitleLine, showOriginal: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (showOriginal) {
            Text(line.source, style = MaterialTheme.typography.bodyMedium.forLang(line.from), color = scheme.onSurfaceVariant)
        }
        Text(
            line.translation.ifEmpty { "翻譯中…" },
            style = MaterialTheme.typography.titleMedium.forLang(line.from.other),
            color = when {
                line.error -> scheme.error
                line.translation.isEmpty() -> scheme.outline
                else -> scheme.onSurface
            },
        )
    }
}

/** 貼底的主要按鈕：開始／停止。還沒有語音模型時先帶去下載。 */
@Composable
internal fun LiveActionBar(state: LiveSubtitleState) {
    val scheme = MaterialTheme.colorScheme
    PrimaryActionBar {
        if (state.running) {
            FilledTonalButton(
                onClick = state.stop,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer),
            ) {
                Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("停止字幕")
            }
        } else {
            Button(onClick = state.start, modifier = Modifier.weight(1f)) {
                Icon(if (state.hasAsr) Icons.Outlined.ClosedCaption else Icons.Outlined.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state.hasAsr) "開始字幕" else "下載語音辨識模型")
            }
        }
    }
}
