package tw.jptranslator.ui.subtitles

import tw.jptranslator.ui.components.ChoiceSurface
import tw.jptranslator.ui.components.ActionText
import tw.jptranslator.ui.theme.skin.LookBox
import tw.jptranslator.ui.theme.skin.look
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.LocalSkin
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Stop
import tw.jptranslator.ui.components.Button
import tw.jptranslator.ui.components.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.QuickTiles
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.service.SubtitleService
import tw.jptranslator.service.SubtitleSource
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.ContextEnd
import tw.jptranslator.ui.components.DebugLine
import tw.jptranslator.ui.components.FailureCard
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PermissionGuide
import tw.jptranslator.ui.components.PermissionNeed
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.findActivity
import tw.jptranslator.ui.components.rememberResumeTick
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.forLang

/*
 * 「字幕」頁（設計規格 S5）：擷取手機播放的聲音（或麥克風），邊聽邊翻，字幕浮在其他 App 上面。
 * 真正的工作在 SubtitleService；這裡負責選來源和語言、權限、開始和停止，以及在頁面上顯示最近的字幕。
 *
 * 分三層：
 * - [rememberLiveSubtitleState]：碰 Android 的部分（權限、系統的擷取詢問、服務），整理成 [LiveUi]＋[LiveCalls]。
 * - [LiveContextBar]、[LiveContent]、[LiveActionBar]、[LivePermissionGuide]：拿狀態就能畫，放在頁面骨架的各個位置。
 * - [SubtitlesScreen]：把上面兩層接起來。
 */

/**
 * 沒選「自動偵測」時聽的語言。設定裡只記「自動／不自動」（Settings.subtitleAutoLang），不自動時就是聽這一種。
 */
private val FIXED_LANG = Lang.JA

/** 這一頁要畫的東西。 */
internal data class LiveUi(
    val running: Boolean = false,
    /** 聲音來源是麥克風。還沒開始時是選的那一個；執行中是實際在聽的（中途可能改用麥克風）。 */
    val useMic: Boolean = false,
    /** 聽哪一種語言；null 是自動偵測。 */
    val lang: Lang? = Lang.JA,
    /** 語音辨識模型和翻譯模型都有了，可以開始。缺什麼由上面的準備卡說明。 */
    val ready: Boolean = true,
    /** 還不能開始時，主要按鈕先處理的那件事；[ready] 時是 null。 */
    val fix: LiveFix? = null,
    /** 正在等系統的擷取詢問：按鈕先停用，免得連按兩次。 */
    val asking: Boolean = false,
    /** 服務留下的狀態文字：正常聆聽中的說明，或出了什麼事（見 [isLiveProblem]）。 */
    val status: String = "",
    /** 按了開始，但沒有同意系統的擷取詢問。 */
    val captureDenied: Boolean = false,
    /** 聽的是手機播放的聲音，已經連續 10 秒收不到任何聲音。 */
    val silent: Boolean = false,
    val lines: List<SubtitleLine> = emptyList(),
    /** 還沒說完的那一句（辨識到一半）。 */
    val partial: String = "",
    val showOriginal: Boolean = true,
    /** 顯示「加到快速設定面板」的小提示。 */
    val tileHint: Boolean = false,
    /** 專業模式：這一次用了幾次紀錄（「新翻 3・這一次 1・跨次 0」）。 */
    val memory: String? = null,
)

/** 這一頁上的操作。 */
internal class LiveCalls(
    val onStart: () -> Unit = {},
    val onStop: () -> Unit = {},
    /** 還不能開始時按主要按鈕（[LiveUi.fix]）：下載、設定雲端，或去下載內容。 */
    val onFix: (LiveFix) -> Unit = {},
    /** 還沒開始時選聲音來源（true＝麥克風）。 */
    val onUseMic: (Boolean) -> Unit = {},
    /** 執行中直接改用麥克風（和浮動字幕上那一顆做同一件事）。 */
    val onSwitchToMic: () -> Unit = {},
    val onLang: (Lang?) -> Unit = {},
    val onClear: () -> Unit = {},
    val onAddTile: () -> Unit = {},
    val onDismissTile: () -> Unit = {},
    /** 專業模式：點沒翻成那一句的除錯資訊，跳到紀錄檔的那一行。 */
    val onOpenLog: (Long) -> Unit = {},
)

internal class LiveSubtitleState(
    val ui: LiveUi,
    val calls: LiveCalls,
    val perms: LivePerms,
    val listState: LazyListState,
    val grantMic: () -> Unit,
    val grantOverlay: () -> Unit,
    val grantNotify: () -> Unit,
)

/**
 * [autoStart]：從捷徑或快速設定方塊進來時，打開這一頁就直接開始（權限、模型都齊了才會）。
 */
@Composable
internal fun rememberLiveSubtitleState(autoStart: Boolean, onAutoStartConsumed: () -> Unit): LiveSubtitleState {
    val context = LocalContext.current
    val g = App.graph
    val nav = LocalAppNav.current
    val messenger = LocalMessenger.current
    val running by SubtitleBus.running.collectAsState()
    val status by SubtitleBus.status.collectAsState()
    val lines by SubtitleBus.lines.collectAsState()
    val partial by SubtitleBus.partial.collectAsState()
    val liveSource by SubtitleBus.source.collectAsState()
    val silent by SubtitleBus.silent.collectAsState()
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()

    // 來源和語言記在設定裡：下次、或從快速設定方塊開始時，用的是上次的選擇
    val source = if (settings.subtitleUseMic) SubtitleSource.MIC else SubtitleSource.PLAYBACK
    val autoLang = settings.subtitleAutoLang
    val lang: Lang? = if (autoLang) null else FIXED_LANG

    // ── 權限：從系統設定、系統的詢問視窗回來時重新檢查 ──
    val resumed = rememberResumeTick()
    var answered by remember { mutableIntStateOf(0) }
    val perms = remember(resumed, answered) {
        LivePerms(
            mic = context.granted(Manifest.permission.RECORD_AUDIO),
            overlay = Settings.canDrawOverlays(context),
            notify = context.granted(Manifest.permission.POST_NOTIFICATIONS),
        )
    }
    val grantMic = rememberAsk(Manifest.permission.RECORD_AUDIO) { answered++ }
    val grantNotify = rememberAsk(Manifest.permission.POST_NOTIFICATIONS) { answered++ }

    // ── 模型：語音辨識和翻譯都要有 ──
    val hasAsr = remember(states, settings, autoLang) { g.asr.hasLocalModel(lang, UseCase.LIVE_SUBTITLE) || settings.cloudAsrEnabled }
    val canTranslate = remember(states, settings) {
        val local = g.translator.localModel(UseCase.LIVE_SUBTITLE) != null
        when (settings.engineMode) {
            EngineMode.CLOUD_ONLY -> settings.cloudReady
            EngineMode.LOCAL_ONLY -> local
            else -> local || settings.cloudReady
        }
    }
    val ready = hasAsr && canTranslate
    // 還不能開始時，主要按鈕先處理哪件事
    val catalog by g.models.models.collectAsState()
    val recommended = remember(settings.pack, catalog) { Recommended.ids(UseCase.LIVE_SUBTITLE) }
    val fix = remember(ready, states, settings, recommended) {
        val missing = g.models.missing(recommended)
        liveFix(
            ready = ready,
            cloudBlocked = settings.engineMode == EngineMode.CLOUD_ONLY && !settings.cloudReady,
            missing = missing.isNotEmpty(),
            downloading = missing.any { states[it.id] is InstallState.Downloading },
        )
    }

    var captureDenied by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    // 從捷徑、快速設定方塊開始的：開始之後自動退到背景，回到原本在看的 App
    var leaveAfterStart by remember { mutableStateOf(false) }
    fun started() {
        captureDenied = false
        if (leaveAfterStart) {
            leaveAfterStart = false
            context.findActivity()?.moveTaskToBack(true)
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        asking = false
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            SubtitleService.start(context, SubtitleSource.PLAYBACK, lang, result.resultCode, result.data)
            started()
        } else {
            leaveAfterStart = false
            captureDenied = true
        }
    }

    fun start() {
        // 缺權限時整頁是引導、缺模型時按鈕是停用的；這裡再擋一次是給「打開就直接開始」用
        if (!ready || !perms.allGranted || asking || SubtitleBus.running.value) {
            leaveAfterStart = false
            return
        }
        if (source == SubtitleSource.PLAYBACK) {
            val mpm = context.getSystemService(MediaProjectionManager::class.java)
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
            asking = true
            projectionLauncher.launch(intent)
        } else {
            SubtitleService.start(context, SubtitleSource.MIC, lang)
            started()
        }
    }

    LaunchedEffect(autoStart) {
        if (autoStart) {
            onAutoStartConsumed()
            leaveAfterStart = true
            start()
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

    // 每多一句就重新讀一次計數（計數在記憶體裡，讀一下很便宜）
    val memory = remember(running, lines, settings.showDebug) {
        if (running && settings.showDebug) g.memory.counts(UseCase.LIVE_SUBTITLE).label() else null
    }

    val ui = LiveUi(
        running = running,
        useMic = if (running) (liveSource ?: source) == SubtitleSource.MIC else settings.subtitleUseMic,
        lang = lang,
        ready = ready,
        fix = fix,
        asking = asking,
        status = status,
        captureDenied = captureDenied,
        silent = silent,
        lines = lines,
        partial = partial,
        showOriginal = settings.subtitleShowOriginal,
        // 小提示只在沒有別的事要處理時出現：一次只講一件事
        tileHint = !running && !settings.subtitleTileAdded && ready && !captureDenied && !isLiveProblem(status),
        memory = memory,
    )
    val calls = LiveCalls(
        onStart = { start() },
        onStop = { SubtitleService.stop(context) },
        onFix = { what ->
            when (what) {
                LiveFix.DOWNLOAD -> g.models.downloadAll(recommended)
                LiveFix.CLOUD -> nav.openEngine()
                LiveFix.MANAGE -> nav.openDownloads()
                LiveFix.DOWNLOADING -> {}
            }
        },
        onUseMic = { mic ->
            captureDenied = false
            g.settings.update { it.copy(subtitleUseMic = mic) }
        },
        onSwitchToMic = { SubtitleService.useMic(context) },
        onLang = { picked ->
            g.settings.update { it.copy(subtitleAutoLang = picked != FIXED_LANG) }
            if (picked != null && picked != FIXED_LANG) {
                messenger.show("${picked.label}的聲音要用「自動偵測」才聽得懂，已經切換")
            }
        },
        onClear = { SubtitleBus.clear() },
        onAddTile = {
            QuickTiles.requestAdd(context, screen = false) {
                g.settings.update { it.copy(subtitleTileAdded = true) }
            }
        },
        onDismissTile = { g.settings.update { it.copy(subtitleTileAdded = true) } },
        onOpenLog = { nav.openLog(it) },
    )
    return LiveSubtitleState(
        ui = ui,
        calls = calls,
        perms = perms,
        listState = listState,
        grantMic = grantMic,
        grantOverlay = {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                )
            }
        },
        grantNotify = grantNotify,
    )
}

private fun Context.granted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/**
 * 〔去允許〕：先請系統跳出詢問。拒絕過兩次之後系統不會再問、馬上就回「不允許」——
 * 那種情況直接帶去系統設定的 App 頁面，不然按了什麼都沒發生。[onAnswer]：有結果了（重新檢查權限）。
 */
@Composable
private fun rememberAsk(permission: String, onAnswer: () -> Unit): () -> Unit {
    val context = LocalContext.current
    var askedAt by remember { mutableLongStateOf(0L) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onAnswer()
        // 系統的詢問視窗有出現的話，人按得再快也要半秒以上
        if (!granted && SystemClock.elapsedRealtime() - askedAt < 500) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
                )
            }
        }
    }
    return {
        askedAt = SystemClock.elapsedRealtime()
        launcher.launch(permission)
    }
}

/**
 * 權限引導（設計規格 S12）：麥克風、顯示在其他 App 上層、通知還沒給齊時，整頁只有它。
 * 擷取螢幕沒辦法事先允許，列出來說明、標「開始時詢問」。
 */
@Composable
internal fun LivePermissionGuide(
    perms: LivePerms,
    onMic: () -> Unit,
    onOverlay: () -> Unit,
    onNotify: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val needs = LivePermission.entries.map { p ->
        PermissionNeed(
            icon = when (p) {
                LivePermission.MIC -> Icons.Outlined.Mic
                LivePermission.OVERLAY -> Icons.Outlined.Layers
                LivePermission.NOTIFY -> Icons.Outlined.Notifications
                LivePermission.CAPTURE -> Icons.AutoMirrored.Outlined.ScreenShare
            },
            name = p.title,
            why = p.why,
            state = perms.state(p),
            onGrant = when (p) {
                LivePermission.MIC -> onMic
                LivePermission.OVERLAY -> onOverlay
                LivePermission.NOTIFY -> onNotify
                LivePermission.CAPTURE -> ({})
            },
        )
    }
    PermissionGuide(LiveText.PERMISSION_LEAD, needs, LiveText.PERMISSION_FOOTER, modifier)
}

/** 情境列：聽哪一種語言（或自動偵測）；專業模式右邊多引擎晶片。字幕顯示中不能換語言。 */
@Composable
internal fun LiveContextBar(ui: LiveUi, onLang: (Lang?) -> Unit, modifier: Modifier = Modifier) {
    ContextBar(modifier) {
        LanguagePair(ui.lang, onLang, allowAuto = true, enabled = !ui.running, swappable = false)
        ContextEnd { EngineChip(useCase = UseCase.LIVE_SUBTITLE) }
    }
}

/**
 * 缺模型時最上面的卡片：準備卡（翻譯模型、建議的模型）和「還缺語音辨識模型」。
 * 兩張都是「沒事就什麼都不畫」，所以不另外包一層：包了的話沒事時也會多佔一格間距。
 */
@Composable
internal fun LiveSetup(modifier: Modifier = Modifier) {
    SetupCard(modifier, useCase = UseCase.LIVE_SUBTITLE)
    // 語音辨識能用（本機模型或雲端）就沒有要提醒的：提醒自己不知道這一頁選的是哪種語言，要在這裡先看
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val hasAsr = remember(states, settings) {
        g.asr.hasLocalModel(if (settings.subtitleAutoLang) null else FIXED_LANG, UseCase.LIVE_SUBTITLE) || settings.cloudAsrEnabled
    }
    if (!hasAsr) AsrMissingBanner(UseCase.LIVE_SUBTITLE, modifier)
}

/**
 * 這一頁的內容。還沒開始：聲音來源兩張卡＋Netflix 的說明；執行中：狀態＋最近兩句字幕。
 * [setup]：缺模型時最上面的卡片（[LiveSetup]）；畫面測試可以換成別的或不給。
 */
@Composable
internal fun LiveContent(
    ui: LiveUi,
    calls: LiveCalls,
    padding: PaddingValues,
    listState: LazyListState = rememberLazyListState(),
    setup: @Composable (Modifier) -> Unit = {},
) {
    val side = Modifier.padding(horizontal = PagePadding)
    val problem = isLiveProblem(ui.status)
    // 預設只顯示最近兩句；想回頭看可以展開成全部
    var showAll by rememberSaveable { mutableStateOf(false) }
    val shown = recentLines(ui.lines, showAll)

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 要處理的事和選項放在同一個項目裡：沒有東西要顯示的卡片（例如準備卡）才不會留下空隙
        item(key = "top") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                setup(side)
                if (ui.running) {
                    StatusChip(StatusKind.LIVE, "聆聽中・" + (if (ui.useMic) SubtitleSource.MIC else SubtitleSource.PLAYBACK).label, side)
                    if (problem) FailureCard(ui.status, side)
                    if (ui.silent && !ui.useMic) {
                        Banner(
                            LiveText.SILENT_BODY,
                            side,
                            tone = Tone.WARNING,
                            title = LiveText.SILENT_TITLE,
                            actionLabel = LiveText.USE_MIC,
                            onAction = calls.onSwitchToMic,
                        )
                    }
                    HelpText(LiveText.WHILE_RUNNING, side)
                } else {
                    // 上一次為什麼停下來、為什麼沒開始成功
                    if (problem) FailureCard(ui.status, side, onRetry = if (ui.ready) calls.onStart else null)
                    if (ui.captureDenied) {
                        Banner(
                            "按開始時系統會問要不要擷取，同意了才收得到手機播放的聲音。只取聲音，不看畫面。",
                            side,
                            title = "還沒有允許擷取",
                            actionLabel = "再試一次",
                            onAction = calls.onStart,
                            secondaryLabel = LiveText.USE_MIC,
                            onSecondary = { calls.onUseMic(true) },
                        )
                    }
                    SourceChoice(ui.useMic, calls.onUseMic)
                    // 固定放在聲音來源下面：不用等收不到聲音才看到
                    Banner(LiveText.NETFLIX_BODY, side, title = LiveText.NETFLIX_TITLE)
                    HelpText(LiveText.AFTER_START, side)
                    if (ui.tileHint) {
                        Banner(
                            "加到快速設定面板：看影片時從上方往下拉，點一下就能開始或停止字幕。",
                            side,
                            title = "更快開始",
                            actionLabel = "加入",
                            onAction = calls.onAddTile,
                            onDismiss = calls.onDismissTile,
                        )
                    }
                }
            }
        }

        if (ui.running || ui.lines.isNotEmpty()) {
            item(key = "header") {
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionHeader(if (ui.running) "最近的字幕" else "上次的字幕", Modifier.weight(1f))
                        if (ui.lines.size > RECENT_LINES) {
                            TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) "只看最近 $RECENT_LINES 句" else "全部 ${ui.lines.size} 句") }
                        }
                        if (ui.lines.isNotEmpty()) TextButton(onClick = calls.onClear) { Text("清除") }
                    }
                    DebugLine(ui.memory?.let { "記住翻過的句子：$it" }, side)
                }
            }
        }
        if (ui.running && ui.lines.isEmpty() && ui.partial.isBlank()) {
            item(key = "waiting") {
                Text(
                    "聽到的話翻好之後會出現在這裡。",
                    side,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
        items(shown, key = { it.id }) { line ->
            val kit = LocalSkin.current
            if (kit == null) {
                SubtitleRow(line, ui.showOriginal, large = !showAll, calls.onOpenLog, side)
            } else {
                // 最新的一句最顯眼，前面的退一階
                val latest = line.id == ui.lines.last().id
                LookBox(kit.look(if (latest) Part.LATEST else Part.RECENT), side.fillMaxWidth()) {
                    SubtitleRow(line, ui.showOriginal, large = latest && !showAll, calls.onOpenLog)
                }
            }
        }
        if (ui.running && ui.partial.isNotBlank()) {
            item(key = "partial") {
                // 還沒說完的那一句（辨識到一半）
                val look = LocalSkin.current?.look(Part.PARTIAL)
                Text(
                    ui.partial,
                    if (look == null) side else side.fillMaxWidth().look(look).padding(look.pad),
                    style = MaterialTheme.typography.bodyMedium.forLang(ui.lang ?: FIXED_LANG),
                    color = look?.content ?: MaterialTheme.colorScheme.outline,
                )
            }
        }
        item(key = "end") { Spacer(Modifier.height(4.dp)) }
    }
}

/** 聲音來源：兩張上下排的選項卡，選一個。 */
@Composable
private fun SourceChoice(useMic: Boolean, onUseMic: (Boolean) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader("聲音來源")
        SourceCard(
            SubtitleSource.PLAYBACK.label,
            "影片、直播、Podcast；字幕浮在畫面上",
            Icons.Outlined.ClosedCaption,
            selected = !useMic,
            onClick = { onUseMic(false) },
        )
        SourceCard(
            SubtitleSource.MIC.label,
            "現場的聲音：電視、廣播、對方說的話",
            Icons.Outlined.Mic,
            selected = useMic,
            onClick = { onUseMic(true) },
        )
    }
}

/**
 * 選項卡（設計規格 §7）：單選；選中的有主色框和淺底。圓鈕在左、圖示在右，整張都可以點。
 * 共用的 ChoiceCard 是並排用的直式卡片、選中沒有主色框，這裡要整列寬的橫式，所以先寫在這一頁。
 */
@Composable
private fun SourceCard(title: String, body: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    ChoiceSurface(
        selected, onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = PagePadding).semantics { role = Role.RadioButton },
        color = if (selected) scheme.primaryContainer else scheme.surface,
        contentColor = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
        border = if (selected) BorderStroke(2.dp, scheme.primary) else BorderStroke(1.dp, scheme.outlineVariant),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(body, style = MaterialTheme.typography.bodySmall, color = if (LocalSkin.current != null) MaterialTheme.colorScheme.onSurfaceVariant else if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Icon(icon, null, Modifier.size(24.dp), tint = if (LocalSkin.current != null) MaterialTheme.colorScheme.onSurface else if (selected) scheme.primary else scheme.onSurfaceVariant)
        }
    }
}

/**
 * 一句字幕：譯文是重點，原文退一階。專業模式下面多一行除錯資訊（語音、翻譯各用什麼、花多久、延遲、新翻或紀錄）；
 * 沒翻成的那一句，點那一行直接看紀錄檔裡的原因。
 * [large]：只顯示最近兩句時字大一點；展開成全部時用一般大小。
 */
@Composable
private fun SubtitleRow(line: SubtitleLine, showOriginal: Boolean, large: Boolean, onOpenLog: (Long) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (showOriginal) {
            Text(line.source, style = type.bodyMedium.forLang(line.from), color = scheme.onSurfaceVariant)
        }
        Text(
            line.translation.ifEmpty { "翻譯中…" },
            style = when {
                line.error -> type.bodyMedium
                large -> type.titleLarge
                else -> type.titleMedium
            }.forLang(line.from.other),
            color = when {
                line.error -> scheme.error
                line.translation.isEmpty() -> scheme.outline
                else -> scheme.onSurface
            },
        )
        val errorId = line.trace?.errorId
        DebugLine(line.trace?.line(), maxLines = 2, onClick = if (errorId != null) ({ onOpenLog(errorId) }) else null)
    }
}

/**
 * 貼底的主要按鈕：「開始字幕」／執行中「停止」。
 * 模型還沒齊時先變成處理那件事的按鈕（[LiveFix]）；缺的是什麼由內容最上面的準備卡說明。
 */
@Composable
internal fun LiveActionBar(ui: LiveUi, calls: LiveCalls) {
    PrimaryActionBar {
        if (ui.running) {
            FilledTonalButton(
                onClick = calls.onStop,
                modifier = Modifier.weight(1f),
                stop = true,
            ) {
                Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                ActionText("停止")
            }
        } else if (!ui.ready && ui.fix != null) {
            val fix = ui.fix
            Button(onClick = { calls.onFix(fix) }, modifier = Modifier.weight(1f), enabled = fix != LiveFix.DOWNLOADING) {
                if (fix == LiveFix.DOWNLOAD) {
                    Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                }
                ActionText(fix.label)
            }
        } else {
            Button(onClick = calls.onStart, modifier = Modifier.weight(1f), enabled = ui.ready && !ui.asking) {
                Icon(Icons.Outlined.ClosedCaption, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                ActionText("開始字幕")
            }
        }
    }
}
