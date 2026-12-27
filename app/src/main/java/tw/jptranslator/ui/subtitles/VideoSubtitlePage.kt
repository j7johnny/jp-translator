package tw.jptranslator.ui.subtitles

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.canExport
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.Messenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.forLang

/*
 * 「字幕 → 影片轉字幕」：選手機裡的影片，在背景慢慢辨識、翻譯，做成 .srt 字幕檔。
 * 這一頁只負責選影片、看進度、拿結果；真正的工作在 [VideoSubtitleService]。
 *
 * 和即時字幕一樣，這一頁的東西分散在骨架的四個位置，狀態收在 [VideoPageState]，由 [SubtitlesScreen] 放到各個位置。
 */

/** 日文影片建議的語音模型。 */
private const val FAST_ASR = "haas-ja-v1.5"

/** 下一批影片要用的選項。預設和 1.x 一樣：只要譯文、日文影片、語音照這個功能選的模型。 */
@Stable
internal class VideoOptionsState(mode: SrtMode = SrtMode.ZH_ONLY, lang: Lang? = Lang.JA, fast: Boolean = false) {
    /** 字幕檔裡放什麼 */
    var mode by mutableStateOf(mode)

    /** 影片的語言；null 是自動判斷 */
    var lang by mutableStateOf(lang)

    /** 這一批改用 Haas v1.5（只會日文）；平常照這個功能選的模型（下載了就會自動用它） */
    var fast by mutableStateOf(fast)

    /** 翻譯的來源語言（自動判斷時以日文為主） */
    val from: Lang get() = lang ?: Lang.JA

    companion object {
        val Saver: Saver<VideoOptionsState, Any> = listSaver<VideoOptionsState, Any>(
            save = { listOf(it.mode.name, it.lang?.name.orEmpty(), it.fast) },
            restore = { saved ->
                VideoOptionsState(
                    mode = SrtMode.entries.firstOrNull { it.name == saved[0] } ?: SrtMode.ZH_ONLY,
                    lang = Lang.entries.firstOrNull { it.name == saved[1] },
                    fast = saved[2] as Boolean,
                )
            },
        )
    }
}

/** 照 [VideoOptionsState] 開始之前還差什麼：有沒有語音模型、翻不翻得了、要不要先下載 Haas v1.5。 */
internal class VideoReadiness(
    val hasAsr: Boolean,
    val canTranslate: Boolean,
    /** 有翻譯模型，但不會翻這個方向（只會日翻中的模型遇到中文影片） */
    val wrongDirection: Boolean,
    /** 這個功能平常用的語音模型 */
    val normalAsr: ModelSpec?,
    val quick: ModelSpec?,
    /** 可以選要不要改用 Haas v1.5（日文影片，而且平常用的不是它） */
    val canSwitch: Boolean,
    val useFast: Boolean,
    val quickInstalled: Boolean,
    /** 要用 Haas v1.5，但還沒下載好 */
    val needQuick: Boolean,
    /** Haas v1.5 的下載進度 0～1；沒在下載是 null */
    val quickProgress: Float?,
) {
    val quickName: String get() = quick?.shortName ?: "Haas v1.5"
}

@Composable
internal fun rememberVideoReadiness(options: VideoOptionsState): VideoReadiness {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val lang = options.lang
    val from = options.from
    val quick = remember { g.models.spec(FAST_ASR) }
    val useFast = options.fast && lang == Lang.JA && quick != null
    val quickState = states[FAST_ASR]
    val hasAsr = remember(states, settings, lang) { g.asr.hasLocalModel(lang, UseCase.VIDEO_SUBTITLE) || settings.cloudAsrEnabled }
    val canTranslate = remember(states, settings, from) { g.translator.localModel(UseCase.VIDEO_SUBTITLE, from) != null || settings.cloudReady }
    val anyLocal = remember(states, settings) { g.translator.localModel(UseCase.VIDEO_SUBTITLE) != null }
    val normal = remember(states, settings, lang) { g.asr.modelFor(lang, UseCase.VIDEO_SUBTITLE) }
    return VideoReadiness(
        hasAsr = hasAsr,
        canTranslate = canTranslate,
        wrongDirection = !canTranslate && anyLocal,
        normalAsr = normal,
        quick = quick,
        // 本來就用 Haas v1.5 時沒有什麼好選的
        canSwitch = lang == Lang.JA && quick != null && normal?.id != FAST_ASR,
        useFast = useFast,
        quickInstalled = quickState is InstallState.Installed,
        needQuick = useFast && quickState !is InstallState.Installed,
        quickProgress = (quickState as? InstallState.Downloading)?.fraction,
    )
}

internal class VideoPageState(
    val options: VideoOptionsState,
    val ready: VideoReadiness,
    val listState: LazyListState,
    /** 正在看逐句內容的工作 */
    val openId: String?,
    val open: (String?) -> Unit,
    /** 選好了、還沒按開始的影片有幾部 */
    val pending: Int,
    val optionsOpen: Boolean,
    val showOptions: () -> Unit,
    val dismissOptions: () -> Unit,
    /** 打開選檔畫面。[direct]：選完直接開始，不再問選項。 */
    val pick: (direct: Boolean) -> Unit,
    /** 用現在的選項開始處理選好的影片 */
    val confirm: () -> Unit,
)

/** 選好的影片存成字串（Uri 本身不能直接放進存檔的清單）。 */
private val UriListSaver: Saver<List<Uri>, Any> = listSaver<List<Uri>, String>(
    save = { list -> list.map { it.toString() } },
    restore = { list -> list.map(Uri::parse) },
)

@Composable
internal fun rememberVideoPageState(): VideoPageState {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val options = rememberSaveable(saver = VideoOptionsState.Saver) { VideoOptionsState() }
    val ready = rememberVideoReadiness(options)
    val listState = rememberLazyListState()
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    // 選好了、還在選項面板上等使用者按「開始」的影片
    var pending by rememberSaveable(stateSaver = UriListSaver) { mutableStateOf<List<Uri>>(emptyList()) }
    // 從選項面板按「選擇影片」的：選項才剛看過，選完直接開始，不用再確認一次
    var direct by rememberSaveable { mutableStateOf(false) }

    // 進度顯示在通知列；沒給通知權限也照樣處理，只是看不到通知
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun enqueue(uris: List<Uri>) {
        if (uris.isEmpty()) return
        for (uri in uris) {
            VideoSubtitleService.enqueue(
                context, uri,
                VideoJobOptions(sourceLang = options.lang, outputMode = options.mode, asrModelId = if (ready.useFast) FAST_ASR else null),
            )
        }
        messenger.show("已加入 ${uris.size} 部影片，會在背景處理")
        // 先排進去再問通知權限：問的時候畫面被系統重建，選好的影片也不會不見
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    // 用「開啟文件」選影片：App 被關掉後還讀得到，工作才能接著做
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        if (direct) {
            enqueue(uris)
        } else {
            pending = uris
            optionsOpen = true
        }
    }

    return VideoPageState(
        options = options,
        ready = ready,
        listState = listState,
        openId = openId,
        open = { openId = it },
        pending = pending.size,
        optionsOpen = optionsOpen,
        showOptions = { optionsOpen = true },
        dismissOptions = {
            optionsOpen = false
            if (pending.isNotEmpty()) {
                pending = emptyList()
                messenger.show("沒有加入影片")
            }
        },
        pick = { fromOptions ->
            direct = fromOptions
            optionsOpen = false
            pending = emptyList()
            picker.launch(arrayOf("video/*", "audio/*"))
        },
        confirm = {
            val uris = pending
            pending = emptyList()
            optionsOpen = false
            enqueue(uris)
        },
    )
}

private fun modeLabel(mode: SrtMode, from: Lang): String = when (mode) {
    SrtMode.ZH_ONLY -> "只有${from.other.label}"
    SrtMode.BILINGUAL -> "${from.other.short}${from.short}對照"
    SrtMode.TWO_FILES -> "${from.other.short}、${from.short}各一檔"
    SrtMode.SOURCE_FIRST -> "${from.short}${from.other.short}對照"
    SrtMode.SOURCE_ONLY -> "只有${from.label}"
}

/** 標題列上的動作：這個功能怎麼運作的說明。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoActions() {
    var showHelp by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { showHelp = true }) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "影片轉字幕的說明") }
    if (showHelp) {
        ModalBottomSheet(onDismissRequest = { showHelp = false }) { VideoHelpContent() }
    }
}

/** 第一次用的人想知道的事：會不會佔住手機、會不會燙、字幕存在哪裡。 */
@Composable
internal fun VideoHelpContent() {
    SheetColumn {
        SheetHeader("影片轉字幕", "選手機裡的影片或錄音，在背景辨識、翻譯，做成 .srt 字幕檔。")
        SettingsItem(
            "可以放著慢慢跑",
            icon = Icons.Outlined.Notifications,
            body = "螢幕關掉、切到別的 App 都會繼續；進度在通知列看得到，隨時可以暫停。",
        )
        SettingsItem(
            "一次可以排很多部",
            icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
            body = "一部一部處理。處理時手機的其他 App 照常使用，這個 App 的其他功能會先停用，按「暫停」就能用。",
        )
        SettingsItem(
            "手機變熱會自動放慢",
            icon = Icons.Outlined.LocalFireDepartment,
            body = "太熱就先停下來降溫，涼了自己繼續。",
        )
        SettingsItem(
            "字幕存在影片旁邊",
            icon = Icons.Outlined.FolderCopy,
            body = "存成和影片同名的 .srt，多數播放器會自動載入。做好之後還可以在「匯出字幕」換別的組合。",
        )
    }
}

/** 情境列：下一批影片的語言＋引擎晶片。每個工作各自記住開始時的語言，改這裡不影響清單裡的。 */
@Composable
internal fun VideoContextBar(state: VideoPageState, modifier: Modifier = Modifier) {
    ContextBar(modifier) {
        LanguagePair(state.options.lang, { state.options.lang = it }, allowAuto = true, autoLabel = "自動判斷")
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { EngineChip() }
    }
}

@Composable
internal fun VideoContent(state: VideoPageState, padding: PaddingValues) {
    val g = App.graph
    val nav = LocalAppNav.current
    val jobs by VideoSubtitleBus.jobs.collectAsState()
    val running by VideoSubtitleBus.running.collectAsState()
    val ready = state.ready
    val from = state.options.from
    val side = Modifier.padding(horizontal = PagePadding)
    // NPU 不能用時，開始前先說：改用 CPU 會慢很多、也燙很多
    val trouble = if (running || !ready.canTranslate) null else g.videoNpuTrouble(from)

    LazyColumn(
        state = state.listState,
        modifier = Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 要處理的事放在同一個項目裡：沒有東西要顯示的卡片（例如準備卡）才不會留下空隙
        item(key = "setup") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SetupCard(side)
                if (!ready.hasAsr) {
                    AsrMissingBanner(UseCase.VIDEO_SUBTITLE, side)
                } else if (ready.wrongDirection) {
                    Banner(
                        "${from.label}翻${from.other.label}要用兩個方向都會的翻譯模型，或設定雲端服務。",
                        side,
                        title = "還不能翻${from.label}的影片",
                        actionLabel = "選擇模型",
                        onAction = { nav.openModels(ModelKind.LLM) },
                        secondaryLabel = "設定雲端",
                        onSecondary = { nav.openEngine() },
                    )
                }
                if (trouble != null) {
                    Banner(
                        "$trouble，影片會改用 CPU 翻譯，比較慢也比較燙。重新開啟 App 再開始會好很多，暫停中的影片不會不見。",
                        side,
                        tone = Tone.WARNING,
                        title = "建議先重新開啟 App",
                        actionLabel = "重新開啟",
                        onAction = { g.restartApp() },
                    )
                }
            }
        }

        if (jobs.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    Icons.Outlined.Movie,
                    "把影片轉成字幕檔",
                    Modifier.padding(top = 24.dp),
                    body = "選手機裡的影片，在背景辨識、翻譯，做成 .srt 字幕檔。可以一次排很多部，螢幕關掉也會繼續。",
                )
            }
        }
        items(ordered(jobs), key = { it.id }) { job -> JobCard(job, onOpen = { state.open(job.id) }, modifier = side) }
    }
}

/** 貼底的主要按鈕：選擇影片；旁邊是下一批影片的選項。 */
@Composable
internal fun VideoActionBar(state: VideoPageState) {
    PrimaryActionBar {
        VideoStartButton(state.ready, "選擇影片", Icons.Outlined.VideoFile, onReady = { state.pick(false) }, modifier = Modifier.weight(1f))
        FilledTonalIconButton(onClick = state.showOptions) { Icon(Icons.Outlined.Tune, "新影片的選項") }
    }
}

/**
 * 開始的按鈕。還缺語音模型時先處理那件事（下載 Haas v1.5、或去選一個語音模型），都好了才是 [label]。
 * 底部的主要按鈕和選項面板的確認鍵共用。
 */
@Composable
private fun VideoStartButton(ready: VideoReadiness, label: String, icon: ImageVector, onReady: () -> Unit, modifier: Modifier = Modifier) {
    val g = App.graph
    val nav = LocalAppNav.current
    val quick = ready.quick
    val needAsr = !ready.useFast && !ready.hasAsr
    Button(
        onClick = {
            when {
                ready.needQuick -> quick?.let(g.models::download)
                needAsr -> nav.openModels(ModelKind.ASR)
                else -> onReady()
            }
        },
        modifier = modifier,
        enabled = !(ready.needQuick && ready.quickProgress != null),
    ) {
        Icon(if (ready.needQuick || needAsr) Icons.Outlined.Download else icon, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            when {
                ready.needQuick && ready.quickProgress != null -> "正在下載 ${ready.quickName} ${(ready.quickProgress * 100).toInt()}%"
                ready.needQuick -> "下載 ${ready.quickName}" + (quick?.let { "（${ModelManager.formatBytes(it.totalBytes)}）" } ?: "")
                needAsr -> "下載語音辨識模型"
                else -> label
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 下一批影片的選項面板。選了影片之後（[VideoPageState.pending] > 0）會自己打開，按了才開始。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoOptionsSheet(state: VideoPageState) {
    ModalBottomSheet(onDismissRequest = state.dismissOptions, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        VideoOptionsContent(
            state.options,
            pending = state.pending,
            onConfirm = { if (state.pending > 0) state.confirm() else state.pick(true) },
        )
    }
}

/**
 * 選項面板的內容：影片的語言、字幕檔放什麼、用哪個語音模型。
 * [pending]：已經選好幾部影片在等（0＝只是先設定）；[onConfirm]：按了下面那顆按鈕（開始處理，或去選影片）。
 */
@Composable
internal fun VideoOptionsContent(options: VideoOptionsState, pending: Int = 0, onConfirm: () -> Unit = {}) {
    val ready = rememberVideoReadiness(options)
    val lang = options.lang
    val from = options.from
    val normal = ready.normalAsr?.shortName
    val normalIsQuick = ready.normalAsr?.id == FAST_ASR
    SheetColumn {
        SheetHeader(
            if (pending > 0) "處理 $pending 部影片" else "新影片的選項",
            "之後選的影片都照這裡的設定；已經在清單裡的不受影響。",
        )

        Column(Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("影片的語言", style = MaterialTheme.typography.bodyLarge)
            LanguagePair(lang, { options.lang = it }, allowAuto = true, autoLabel = "自動判斷")
            if (lang == null) {
                HelpText("${Lang.JA.label}的部分翻成${Lang.ZH.label}，${Lang.ZH.label}的部分照原樣。")
            }
        }

        ChoiceItem(
            "字幕內容",
            listOf(SrtMode.ZH_ONLY, SrtMode.BILINGUAL, SrtMode.TWO_FILES).map { it to modeLabel(it, from) },
            options.mode,
            { options.mode = it },
            body = "做好之後可以在「匯出字幕」換別的組合。",
        )

        if (ready.canSwitch) {
            SwitchItem(
                "用 ${ready.quickName} 辨識語音",
                checked = ready.useFast,
                onCheckedChange = { options.fast = it },
                body = "建議：戲劇、動畫、歌曲、有配樂時錯字都最少，也比較快、比較不燙。" +
                    (if (ready.quickInstalled) "" else ready.quick?.let { "要先下載 ${ModelManager.formatBytes(it.totalBytes)}。" }.orEmpty()) +
                    "關掉就用${normal ?: "這個功能選的模型"}。",
            )
        } else {
            SettingsItem(
                "語音辨識",
                body = when {
                    normal == null -> "還沒有可以用的語音模型。"
                    lang == null -> "用 $normal。${Lang.JA.label}的影片選「${Lang.JA.label}」，才能用最準的 ${ready.quickName}。"
                    normalIsQuick -> "用 $normal：戲劇、動畫、歌曲、有配樂時錯字都最少，也比較不燙。"
                    else -> "用 $normal。"
                } + "要換模型，點這一頁上面的引擎晶片。",
            )
        }

        VideoStartButton(
            ready,
            if (pending > 0) "開始處理" else "選擇影片",
            Icons.Outlined.VideoFile,
            onReady = onConfirm,
            modifier = Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(top = 8.dp),
        )
    }
}

/** 工作的狀態晶片（清單的卡片和逐句內容頁共用）。 */
@Composable
internal fun JobStatusChip(job: VideoJob, modifier: Modifier = Modifier) {
    val (kind, text) = when (job.phase) {
        VideoJobPhase.QUEUED -> StatusKind.IDLE to "排隊中"
        VideoJobPhase.RECOGNIZING -> StatusKind.BUSY to "辨識中"
        VideoJobPhase.TRANSLATING -> StatusKind.BUSY to "翻譯中"
        VideoJobPhase.SAVING -> StatusKind.BUSY to "儲存中"
        VideoJobPhase.PAUSED -> StatusKind.IDLE to "已暫停"
        VideoJobPhase.DONE -> StatusKind.DONE to "完成"
        VideoJobPhase.FAILED -> StatusKind.ERROR to "失敗"
        VideoJobPhase.CANCELLED -> StatusKind.IDLE to "已取消"
    }
    StatusChip(kind, text, modifier)
}

/**
 * 一部影片的工作：狀態、進度、最新幾句，以及這個狀態下能做的事。點一下看全部內容。
 * 最常用的動作是按鈕，其餘收在右上角的選單。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JobCard(job: VideoJob, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val scheme = MaterialTheme.colorScheme
    val small = MaterialTheme.typography.bodySmall
    val hasContent = job.recognizedCount > 0
    val queued = job.phase == VideoJobPhase.QUEUED
    var retranslate by remember { mutableStateOf(false) }
    if (retranslate) RetranslateSheet(job) { retranslate = false }
    var export by remember { mutableStateOf(false) }
    if (export) ExportSheet(job) { export = false }
    var confirmRemove by remember { mutableStateOf(false) }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("移除這部影片？") },
            text = { Text("辨識和翻譯的紀錄會一起刪除。已經存到影片旁邊或下載資料夾的字幕檔不會刪。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    VideoSubtitleService.remove(context, job.id)
                }) { Text("移除") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("取消") } },
        )
    }

    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerLow) {
        Column(
            Modifier
                .clickable(enabled = hasContent, onClickLabel = "看全部內容", role = Role.Button, onClick = onOpen)
                .padding(bottom = 12.dp),
        ) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                JobStatusChip(job)
                Spacer(Modifier.weight(1f))
                if (queued) {
                    // 排隊中的只有一件事能做
                    TextButton(onClick = { VideoSubtitleService.cancel(job.id) }, Modifier.padding(end = 4.dp)) { Text("取消") }
                } else {
                    JobMenu(
                        job,
                        onShare = { launch(context, messenger, VideoSubtitleService.shareIntent(context, job.id), "沒有可以分享的 App") },
                        onRetranslate = { retranslate = true },
                        onRemove = { confirmRemove = true },
                    )
                }
            }

            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(job.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)

                if (queued) {
                    // 排隊中的不用進度條，一行就夠
                    Text(progressText(job), style = small, color = scheme.onSurfaceVariant)
                    return@Column
                }
                if (job.phase.active) {
                    LinearProgressIndicator(progress = { job.overallProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text(progressText(job), style = small, color = scheme.onSurfaceVariant)
                    translatorText(job)?.let { Text(it, style = small, color = scheme.onSurfaceVariant) }
                    job.heat?.let { Text(it, style = small, color = scheme.onSurfaceVariant) }
                } else if (job.phase == VideoJobPhase.PAUSED) {
                    LinearProgressIndicator(progress = { job.overallProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "已辨識 ${job.recognizedCount} 句、翻好 ${job.translatedCues} 句，按「繼續」從這裡接著做" +
                            (translatorText(job)?.let { "\n$it" } ?: "") + heatSummary(job),
                        style = small,
                        color = scheme.onSurfaceVariant,
                    )
                } else if (job.phase == VideoJobPhase.DONE || job.outputs.isNotEmpty()) {
                    // 重翻失敗的句子時被取消或又失敗了：原本做好的字幕檔還在，照樣可以拿
                    val where = job.outputs.filter { !it.extra }.mapNotNull { it.exportedPath }.distinct()
                    val extra = job.outputs.count { it.extra }
                    Text(
                        buildString {
                            append("${job.totalCues} 句・花了 ${duration(job.elapsedMs)}")
                            job.translatorName?.let { append("・$it") }
                            if (job.failedCues > 0) append("・${job.failedCues} 句沒翻成功（保留原文）")
                            append(heatSummary(job))
                            if (where.isNotEmpty()) append("\n存在：${where.joinToString("、")}")
                            if (extra > 0) append("\n另外多存了 $extra 個字幕檔")
                        },
                        style = small,
                        color = scheme.onSurfaceVariant,
                    )
                }
                job.error?.takeIf { job.phase == VideoJobPhase.FAILED }?.let {
                    Text(it, style = small, color = scheme.error)
                }
                job.note?.let { Text(it, style = small, color = scheme.onSurfaceVariant) }

                // 最新的兩句：看得到它真的在動，也能順便確認辨識和翻譯的品質
                if (job.phase.active && job.preview.isNotEmpty()) {
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = scheme.surfaceContainerHigh) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (line in job.preview.takeLast(2)) {
                                Column {
                                    Text(
                                        "${clock(line.startMs)}　${line.source}",
                                        style = small.forLang(job.options.from),
                                        color = scheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (line.translation.isNotBlank()) {
                                        Text(
                                            line.translation,
                                            style = MaterialTheme.typography.bodyMedium.forLang(job.options.to),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (job.phase.active) {
                        FilledTonalButton(onClick = { VideoSubtitleService.pause() }) { Text("暫停") }
                    } else {
                        // 還沒做完的，最要緊的是接著做；做完的是拿去看
                        val unfinished = job.canResume && job.phase != VideoJobPhase.DONE
                        if (unfinished) {
                            Button(onClick = { VideoSubtitleService.resume(context, job.id) }) { Text(resumeLabel(job)) }
                        }
                        if (job.outputs.isNotEmpty()) {
                            val watch = { launch(context, messenger, VideoSubtitleService.openVideoIntent(context, job.id), "找不到可以播放這部影片的 App") }
                            if (unfinished) OutlinedButton(onClick = watch) { Text("看影片") } else FilledTonalButton(onClick = watch) { Text("看影片") }
                        }
                        if (job.canExport) OutlinedButton(onClick = { export = true }) { Text("匯出字幕") }
                        if (job.canResume && !unfinished) {
                            OutlinedButton(onClick = { VideoSubtitleService.resume(context, job.id) }) { Text(resumeLabel(job)) }
                        }
                    }
                    if (hasContent) TextButton(onClick = onOpen) { Text("看內容") }
                }
            }
        }
    }
}

/** 卡片右上角的選單：比較少用、或是做了不能反悔的動作。 */
@Composable
private fun JobMenu(job: VideoJob, onShare: () -> Unit, onRetranslate: () -> Unit, onRemove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val close = { open = false }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, "更多動作") }
        DropdownMenu(expanded = open, onDismissRequest = close) {
            if (job.phase.active) {
                // 已經辨識、翻譯好的會留著，之後可以按「繼續」
                MenuItem("取消這部影片", Icons.Outlined.Close, close) { VideoSubtitleService.cancel(job.id) }
            } else {
                if (job.outputs.isNotEmpty()) MenuItem("分享字幕檔", Icons.Outlined.Share, close, onShare)
                if (job.canRetranslate) MenuItem("換模型重翻", Icons.Outlined.Translate, close, onRetranslate)
                MenuItem("移除", Icons.Outlined.Delete, close, onRemove)
            }
        }
    }
}

@Composable
private fun MenuItem(text: String, icon: ImageVector, close: () -> Unit, action: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = { Icon(icon, null) },
        onClick = {
            close()
            action()
        },
    )
}

/** 交給其他 App（播放器、分享）；沒有 App 接得了就說一聲。 */
private fun launch(context: Context, messenger: Messenger, intent: Intent?, failure: String) {
    val ok = intent != null && runCatching { context.startActivity(intent) }.isSuccess
    if (!ok) messenger.show(failure)
}
