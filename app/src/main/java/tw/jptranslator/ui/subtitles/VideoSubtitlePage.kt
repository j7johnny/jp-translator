package tw.jptranslator.ui.subtitles

import tw.jptranslator.ui.components.ActionText
import tw.jptranslator.ui.components.FilledTonalIconButton
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.AlertDialog
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.engine.video.SubtitleExporter
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.SubtitleFiles
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.FolderOpen
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.ContextEnd
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.HelpGuide
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.HelpTopic
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.Messenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PermissionCard
import tw.jptranslator.ui.components.PermissionNeed
import tw.jptranslator.ui.components.PermissionState
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.components.rememberResumeTick
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.nav.LocalAppNav

/*
 * 「更多 → 影片轉字幕」（設計規格 S7）：選手機裡的影片，放著讓它在背景辨識、翻譯，做成 .srt 字幕檔。
 * 這一頁只負責選影片、看進度、拿結果；真正的工作在 [VideoSubtitleService]。
 *
 * 狀態收在 [VideoPageState]，由 [VideoSubtitleScreen] 放到骨架的各個位置（情境列、內容、貼底的主要按鈕、選項面板）。
 * 工作卡片在 VideoJobCard.kt，進度怎麼畫在 VideoMeters.kt。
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

/** 開始之前要先處理的事。主要按鈕會換成它，所以分得出缺的是語音辨識還是翻譯。 */
internal enum class VideoBlocker {
    /** 這一批要用 Haas v1.5，還沒下載 */
    QUICK_ASR,

    /** 沒有語音辨識模型 */
    ASR,

    /** 沒有翻得了這個方向的翻譯模型 */
    TRANSLATOR,

    /** 翻譯來源是「只用雲端」，雲端還沒設定 */
    CLOUD,
}

/** 照 [VideoOptionsState] 開始之前還差什麼：有沒有語音模型、翻不翻得了、要不要先下載 Haas v1.5。 */
internal class VideoReadiness(
    /** 專業模式：才能替這一批影片另外指定語音模型 */
    val pro: Boolean,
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
    /** 翻譯來源是「只用雲端」 */
    val cloudOnly: Boolean = false,
) {
    val quickName: String get() = quick?.shortName ?: "Haas v1.5"

    /** 現在還不能開始的原因；可以開始是 null。 */
    val blocker: VideoBlocker?
        get() = when {
            needQuick -> VideoBlocker.QUICK_ASR
            !useFast && !hasAsr -> VideoBlocker.ASR
            !canTranslate -> if (cloudOnly) VideoBlocker.CLOUD else VideoBlocker.TRANSLATOR
            else -> null
        }
}

@Composable
internal fun rememberVideoReadiness(options: VideoOptionsState, kind: JobKind = JobKind.VIDEO): VideoReadiness {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val lang = options.lang
    val from = options.from
    val quick = remember { g.models.spec(FAST_ASR) }
    val pro = settings.proMode
    // 替這一批另外指定語音模型是專業模式的事：簡易模式照組合裡的模型（畫面上也不出現模型名稱）
    // 字幕檔、文件不用聽聲音：語音模型有沒有都沒關係
    val useFast = pro && options.fast && lang == Lang.JA && quick != null && !kind.imported
    val quickState = states[FAST_ASR]
    val hasAsr = remember(states, settings, lang, kind) {
        kind.imported || g.asr.hasLocalModel(lang, UseCase.VIDEO_SUBTITLE) || settings.cloudAsrUsable
    }
    val canTranslate = remember(states, settings, from) {
        val local = g.translator.localModel(UseCase.VIDEO_SUBTITLE, from) != null
        when (settings.engineMode) {
            EngineMode.LOCAL_ONLY -> local
            EngineMode.CLOUD_ONLY -> settings.cloudReady
            else -> local || settings.cloudReady
        }
    }
    val anyLocal = remember(states, settings) { g.translator.localModel(UseCase.VIDEO_SUBTITLE) != null }
    val normal = remember(states, settings, lang) { g.asr.modelFor(lang, UseCase.VIDEO_SUBTITLE) }
    return VideoReadiness(
        pro = pro,
        hasAsr = hasAsr,
        canTranslate = canTranslate,
        wrongDirection = !canTranslate && anyLocal && settings.engineMode != EngineMode.CLOUD_ONLY,
        normalAsr = normal,
        quick = quick,
        // 本來就用 Haas v1.5 時沒有什麼好選的
        canSwitch = pro && lang == Lang.JA && quick != null && normal?.id != FAST_ASR && !kind.imported,
        useFast = useFast,
        quickInstalled = quickState is InstallState.Installed,
        needQuick = useFast && quickState !is InstallState.Installed,
        quickProgress = (quickState as? InstallState.Downloading)?.fraction,
        cloudOnly = settings.engineMode == EngineMode.CLOUD_ONLY,
    )
}

internal class VideoPageState(
    /** 這一頁是哪個工具（影片轉字幕、字幕檔翻譯、錄音轉逐字稿、文件翻譯） */
    val kind: JobKind,
    /** 錄音的面板開著（錄音轉逐字稿才有） */
    val recording: Boolean,
    val record: () -> Unit,
    val stopRecording: () -> Unit,
    /** 錄好了：加進清單開始處理 */
    val recorded: (Uri) -> Unit,
    val options: VideoOptionsState,
    val ready: VideoReadiness,
    val listState: LazyListState,
    /** 正在看逐句內容的工作 */
    val openId: String?,
    val open: (String?) -> Unit,
    /** 正在對照所有版本的工作（專業模式）；蓋在清單或逐句內容上面，關掉就回到原本那一頁 */
    val compareId: String?,
    val compare: (String?) -> Unit,
    /** 選好了、還沒按開始的影片有幾部 */
    val pending: Int,
    val optionsOpen: Boolean,
    val showOptions: () -> Unit,
    val dismissOptions: () -> Unit,
    /** 打開選檔畫面。[direct]：選完直接開始，不再問選項。 */
    val pick: (direct: Boolean) -> Unit,
    /** 用現在的選項開始處理選好的影片 */
    val confirm: () -> Unit,
    /** 通知權限還沒給時的那張卡片（不給也能跑，所以不擋這一頁）；已經允許是 null */
    val notification: PermissionNeed?,
)

/** 選好的影片存成字串（Uri 本身不能直接放進存檔的清單）。 */
private val UriListSaver: Saver<List<Uri>, Any> = listSaver<List<Uri>, String>(
    save = { list -> list.map { it.toString() } },
    restore = { list -> list.map(Uri::parse) },
)

@Composable
internal fun rememberVideoPageState(kind: JobKind = JobKind.VIDEO): VideoPageState {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val words = kind.text
    val options = rememberSaveable(saver = VideoOptionsState.Saver) { VideoOptionsState(mode = words.modes.first().first) }
    val ready = rememberVideoReadiness(options, kind)
    var recording by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var compareId by rememberSaveable { mutableStateOf<String?>(null) }
    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    // 選好了、還在選項面板上等使用者按「開始」的影片
    var pending by rememberSaveable(stateSaver = UriListSaver) { mutableStateOf<List<Uri>>(emptyList()) }
    // 從選項面板按「選擇影片」的：選項才剛看過，選完直接開始，不用再確認一次
    var direct by rememberSaveable { mutableStateOf(false) }

    // 進度顯示在通知列；沒給通知權限也照樣處理，只是看不到通知。從系統設定回來、問完之後都重新檢查一次
    val resumed = rememberResumeTick()
    var asked by remember { mutableIntStateOf(0) }
    val notifGranted = remember(resumed, asked) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    // 按卡片上的「去允許」是什麼時候（0＝不是從卡片問的）
    var askedAt by remember { mutableLongStateOf(0L) }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asked++
        // 拒絕過兩次之後系統不會再跳出詢問，馬上就回來說「沒有」：這時帶去系統的通知設定
        val silent = askedAt > 0 && SystemClock.elapsedRealtime() - askedAt < SILENT_DENIAL_MS
        askedAt = 0
        if (!granted && silent) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            if (runCatching { context.startActivity(intent) }.isFailure) messenger.show("請到系統設定允許這個 App 的通知")
        }
    }
    fun enqueue(picked: List<Uri>) {
        // 字幕檔和文件是靠副檔名認的：選到不支援的先說，不要排進去才失敗
        val (uris, rejected) = picked.partition { accepts(context, kind, it) }
        if (rejected.isNotEmpty()) {
            val name = SubtitleExporter(context).displayName(rejected[0]) ?: "選的檔案"
            val more = if (rejected.size > 1) "等 ${rejected.size} 個" else ""
            val can = if (kind == JobKind.SUBTITLE) ".srt、.vtt、.ass" else "txt、epub、Word 的 .docx、PDF"
            messenger.show("「$name」${more}不是支援的檔案（支援 $can）")
        }
        if (uris.isEmpty()) return
        for (uri in uris) {
            VideoSubtitleService.enqueue(
                context, uri,
                VideoJobOptions(
                    // 讀檔案裡的字沒辦法「自動判斷」是哪一種語言，當成日文
                    sourceLang = if (kind.imported) options.from else options.lang,
                    outputMode = options.mode,
                    asrModelId = if (ready.useFast) FAST_ASR else null,
                ),
                kind,
            )
        }
        messenger.show("已加入 ${words.count(uris.size)}，會在背景處理")
        // 先排進去再問通知權限：問的時候畫面被系統重建，選好的影片也不會不見
        if (!notifGranted) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    // 用「開啟文件」選影片：App 只讀得到選的那幾個檔；App 被關掉後還讀得到，工作才能接著做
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
        kind = kind,
        recording = recording,
        record = { recording = true },
        stopRecording = { recording = false },
        recorded = { uri ->
            recording = false
            enqueue(listOf(uri))
        },
        options = options,
        ready = ready,
        listState = listState,
        openId = openId,
        open = { openId = it },
        compareId = compareId,
        compare = { compareId = it },
        pending = pending.size,
        optionsOpen = optionsOpen,
        showOptions = { optionsOpen = true },
        dismissOptions = {
            optionsOpen = false
            if (pending.isNotEmpty()) {
                pending = emptyList()
                messenger.show("沒有加入${words.item}")
            }
        },
        pick = { fromOptions ->
            direct = fromOptions
            optionsOpen = false
            pending = emptyList()
            picker.launch(words.mimes.toTypedArray())
        },
        confirm = {
            val uris = pending
            pending = emptyList()
            optionsOpen = false
            enqueue(uris)
        },
        notification = if (notifGranted) null else notificationNeed {
            askedAt = SystemClock.elapsedRealtime()
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        },
    )
}

/** 系統沒有跳出詢問就直接回「沒有」，會在這麼短的時間內回來。 */
private const val SILENT_DENIAL_MS = 400L

/** 通知權限的那張卡片（設計規格 S12：影片轉字幕只要通知，而且不給也能跑）。 */
internal fun notificationNeed(onGrant: () -> Unit = {}) = PermissionNeed(
    Icons.Outlined.Notifications,
    "通知",
    "在通知列顯示進度，做完會告訴你。不允許也照樣能轉。",
    PermissionState.OPTIONAL,
    onGrant,
)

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
internal fun VideoActions(kind: JobKind = JobKind.VIDEO) {
    var showHelp by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { showHelp = true }) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "${kind.text.title}的說明") }
    if (showHelp) {
        ModalBottomSheet(onDismissRequest = { showHelp = false }) { if (kind == JobKind.VIDEO) VideoHelpContent() else ToolHelpContent(kind) }
    }
}

private val VIDEO_STEPS = listOf(
    "按「選擇影片」，挑手機裡的影片或錄音，可以一次選很多部。",
    "放著讓它跑。螢幕關掉、切到別的 App 都會繼續，進度在通知列看得到。",
    "做好的字幕存在影片旁邊（同名的 .srt），多數播放器會自動載入。",
)

private val VIDEO_NOTES = listOf(
    "處理時這個 App 的其他功能會先停用：按「暫停」就能用，之後再繼續。",
    "手機變熱會自動放慢，太熱就先停下來降溫，涼了自己繼續。",
    "想要只有中文、或中文和原文一起的字幕：做好之後按「匯出」換別的組合。",
)

private val VIDEO_TOPICS = listOf(
    HelpTopic(
        "處理的時候",
        listOf(
            "一部一部處理。手機的其他 App 照常使用。",
            "隨時可以暫停，之後再繼續。",
            "電量低於 ${LOW_BATTERY}% 而且沒在充電時會先停下來。",
        ),
    ),
    HelpTopic(
        "字幕檔",
        listOf(
            "存成和影片同名的 .srt，放在影片旁邊，多數播放器會自動載入。",
            "做好之後還可以在「匯出」換別的組合。",
        ),
    ),
    HelpTopic("隱私", listOf("影片用系統的檔案選擇器挑，App 只讀得到你選的檔案。")),
)

/** 使用說明：先是三個步驟和常遇到的事，詳細的一段一段收著。 */
@Composable
internal fun VideoHelpContent(expanded: Set<Int> = emptySet()) {
    SheetColumn { HelpGuide("影片轉字幕", VIDEO_STEPS, VIDEO_NOTES, VIDEO_TOPICS, expanded = expanded) }
}

/** 情境列：下一批影片的語言＋引擎晶片（專業模式才有）。每個工作各自記住開始時的語言，改這裡不影響清單裡的。 */
@Composable
internal fun VideoContextBar(state: VideoPageState, modifier: Modifier = Modifier) {
    ContextBar(modifier) {
        if (state.kind.imported) {
            LanguagePair(state.options.from, { state.options.lang = it }, allowAuto = false)
        } else {
            LanguagePair(state.options.lang, { state.options.lang = it }, allowAuto = true, autoLabel = "自動判斷")
        }
        // 這一頁是推進來的，外層沒有告訴引擎晶片現在是哪個功能，要自己說
        ContextEnd { EngineChip(useCase = UseCase.VIDEO_SUBTITLE) }
    }
}

/** 這一頁的內容：缺什麼的提醒在最上面，再來是工作清單。這一層去拿狀態，畫的是 [VideoListContent]。 */
@Composable
internal fun VideoContent(state: VideoPageState, padding: PaddingValues) {
    val g = App.graph
    val nav = LocalAppNav.current
    val all by VideoSubtitleBus.jobs.collectAsState()
    val kind = state.kind
    val words = kind.text
    // 四個工具共用一條佇列，一次只跑一個；每一頁只列自己那一種
    val jobs = remember(all, kind) { all.filter { it.kind == kind } }
    val elsewhere = all.firstOrNull { it.kind != kind && it.phase.running }
    val running by VideoSubtitleBus.running.collectAsState()
    val settings by g.settings.state.collectAsState()
    val ready = state.ready
    val from = state.options.from
    // NPU 不能用時，開始前先說：改用 CPU 會慢很多、也燙很多
    val trouble = if (running || !ready.canTranslate) null else g.videoNpuTrouble(from)
    // 過熱放慢時提一句 NPU：只給還沒檢測過、手機又可能支援的人看（設計規格 S10）
    val npuHint = settings.npuCheck == NpuCheckState.NONE && remember { g.npuMaybe }

    VideoListContent(
        jobs, padding,
        listState = state.listState,
        pro = settings.proMode,
        npuHint = npuHint,
        notification = state.notification,
        onOpen = state.open,
        onCompare = state.compare,
        kind = kind,
        allJobs = all,
    ) { side ->
        if (elsewhere != null) {
            Banner(
                "「${elsewhere.kind.text.title}」正在處理「${elsewhere.displayName}」。一次只處理一個，這裡加入的會排在它後面。",
                side,
                actionLabel = "去看看",
                onAction = { nav.openTool(elsewhere.kind) },
            )
        }
        // 準備卡講的是翻譯模型（和雲端），語音辨識模型另外一張：缺哪一種看得出來
        // 字幕檔、文件不用聽聲音：只問翻譯模型，不提語音辨識模型
        if (kind.imported) SetupCard(side, useCase = UseCase.VIDEO_SUBTITLE, slots = listOf(ModelSlot.LLM)) else SetupCard(side, useCase = UseCase.VIDEO_SUBTITLE)
        if (!ready.hasAsr) {
            AsrMissingBanner(UseCase.VIDEO_SUBTITLE, side)
        } else if (ready.wrongDirection) {
            Banner(
                "${from.label}翻${from.other.label}要用兩個方向都會的翻譯模型，或設定雲端服務。",
                side,
                title = "還不能翻${from.label}的${words.item}",
                actionLabel = if (settings.proMode) "選擇模型" else "去下載內容",
                onAction = { if (settings.proMode) nav.openModels(ModelKind.LLM) else nav.openDownloads() },
                secondaryLabel = "設定雲端",
                onSecondary = { nav.openEngine() },
            )
        }
        if (trouble != null) {
            Banner(
                "$trouble，會改用 CPU 翻譯，比較慢也比較燙。重新開啟 App 再開始會好很多，暫停中的不會不見。",
                side,
                tone = Tone.WARNING,
                title = "建議先重新開啟 App",
                actionLabel = "重新開啟",
                onAction = { g.restartApp() },
            )
        }
    }
}

/**
 * 工作清單。拿狀態就能畫（截圖測試直接用）：
 * [setup] 是最上面「要先處理的事」（準備卡、缺語音辨識模型…），拿到的 Modifier 帶著左右邊距；
 * 沒有工作時是一句說明（主要按鈕「選擇影片」貼在頁面底部）；[notification] 有給就在最下面放通知權限的卡片。
 */
@Composable
internal fun VideoListContent(
    jobs: List<VideoJob>,
    padding: PaddingValues,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    pro: Boolean = isProMode(),
    npuHint: Boolean = false,
    notification: PermissionNeed? = null,
    onOpen: (String) -> Unit = {},
    onCompare: (String) -> Unit = {},
    kind: JobKind = JobKind.VIDEO,
    /** 所有工具的工作（排第幾個要看全部的）；沒給就是 [jobs] */
    allJobs: List<VideoJob> = jobs,
    setup: @Composable (Modifier) -> Unit = {},
) {
    val side = Modifier.padding(horizontal = PagePadding)
    val order = remember(allJobs) { queueOrder(allJobs) }
    val words = kind.text
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 要處理的事放在同一個項目裡：沒有東西要顯示的卡片（例如準備卡）才不會留下空隙
        item(key = "setup") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) { setup(side) }
        }

        if (jobs.isEmpty()) {
            item(key = "empty") {
                EmptyState(words.icon, words.emptyTitle, Modifier.padding(top = 24.dp), body = words.emptyBody)
            }
        }
        items(ordered(jobs), key = { it.id }) { job ->
            JobCardHost(job, pro, npuHint, order[job.id], onOpen = { onOpen(job.id) }, onCompare = { onCompare(job.id) }, modifier = side)
        }

        if (notification != null) {
            item(key = "notification") {
                Column(side.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PermissionCard(notification)
                    HelpText("${words.item}用系統的檔案選擇器挑，App 只讀得到你選的檔案。")
                }
            }
        }
    }
}

/** 清單裡的一張卡片：畫的是 [VideoJobCard]，這一層把按鈕接到背景服務，並管面板、確認視窗、展開和收起。 */
@Composable
private fun JobCardHost(
    job: VideoJob,
    pro: Boolean,
    npuHint: Boolean,
    queuePosition: Int?,
    onOpen: () -> Unit,
    onCompare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val nav = LocalAppNav.current
    var retranslate by remember { mutableStateOf(false) }
    if (retranslate) RetranslateSheet(job) { retranslate = false }
    var export by remember { mutableStateOf(false) }
    if (export) {
        // 影片和字幕檔匯出的是 .srt，可以挑哪幾份譯文、怎麼排；錄音和文件是另一種檔，選項也不一樣
        if (job.kind == JobKind.VIDEO || job.kind == JobKind.SUBTITLE) ExportSheet(job) { export = false } else FileExportSheet(job) { export = false }
    }
    var confirmRemove by remember { mutableStateOf(false) }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("移除這${job.kind.text.unit}${job.kind.text.item}？") },
            text = {
                Text(
                    (if (job.kind.imported) "翻譯的紀錄會一起刪除。" else "辨識和翻譯的紀錄會一起刪除。") +
                        "已經存到手機裡的${job.kind.text.result}不會刪，原本的檔案也不會動。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    VideoSubtitleService.remove(context, job.id)
                }) { Text("移除") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("取消") } },
        )
    }
    // 正在處理的那一部預設展開，其他的收著；使用者自己按過就照他的
    var expandedByUser by rememberSaveable(job.id) { mutableStateOf<Boolean?>(null) }

    VideoJobCard(
        job,
        modifier,
        pro = pro,
        queuePosition = queuePosition,
        npuHint = npuHint,
        heatLimits = App.graph.settings.current.heatLimits,
        expanded = expandedByUser ?: job.phase.running,
        onExpand = { expandedByUser = it },
        actions = JobActions(
            onOpen = onOpen,
            onPause = { VideoSubtitleService.pause() },
            onResume = { VideoSubtitleService.resume(context, job.id) },
            onCancel = { VideoSubtitleService.cancel(job.id) },
            onRemove = { confirmRemove = true },
            onExport = { export = true },
            onShare = { launch(context, messenger, VideoSubtitleService.shareIntent(context, job.id), "沒有可以分享的 App") },
            onWatch = {
                if (job.kind == JobKind.DOCUMENT) {
                    launch(context, messenger, VideoSubtitleService.openOutputIntent(context, job.id), "找不到可以開這種檔案的 App")
                } else {
                    launch(context, messenger, VideoSubtitleService.openVideoIntent(context, job.id), "找不到可以播放的 App")
                }
            },
            onRetranslate = { retranslate = true },
            onCompare = onCompare,
            // 處理影片時「NPU 加速」那一頁是鎖著的，會先請使用者暫停影片
            onNpuCheck = { nav.openNpu() },
        ),
    )
}

/** 貼底的主要按鈕：選擇影片；旁邊是下一批影片的選項。這一頁下面沒有底部導覽列，自己避開系統的導覽列。 */
@Composable
internal fun VideoActionBar(state: VideoPageState) {
    val words = state.kind.text
    PrimaryActionBar(aboveNavBar = true) {
        if (state.kind == JobKind.RECORDING) {
            // 錄音轉逐字稿：最常用的是現場錄，選現成的檔放旁邊
            VideoStartButton(state.ready, "開始錄音", Icons.Outlined.Mic, onReady = state.record, modifier = Modifier.weight(1f))
            FilledTonalIconButton(onClick = { state.pick(false) }) { Icon(Icons.Outlined.FolderOpen, words.pick) }
        } else {
            VideoStartButton(state.ready, words.pick, words.icon, onReady = { state.pick(false) }, modifier = Modifier.weight(1f))
        }
        FilledTonalIconButton(onClick = state.showOptions) { Icon(Icons.Outlined.Tune, "新${words.item}的選項") }
    }
}

/**
 * 開始的按鈕。還缺東西時先處理那件事（[VideoBlocker]：下載語音辨識模型、下載翻譯模型、設定雲端…），都好了才是 [label]。
 * 底部的主要按鈕和選項面板的確認鍵共用。簡易模式不認得模型，缺模型就帶去「下載內容」；專業模式帶去那一類的模型庫。
 */
@Composable
private fun VideoStartButton(ready: VideoReadiness, label: String, icon: ImageVector, onReady: () -> Unit, modifier: Modifier = Modifier) {
    val g = App.graph
    val nav = LocalAppNav.current
    val quick = ready.quick
    val blocker = ready.blocker
    Button(
        onClick = {
            when (blocker) {
                VideoBlocker.QUICK_ASR -> quick?.let(g.models::download)
                VideoBlocker.ASR -> if (ready.pro) nav.openModels(ModelKind.ASR) else nav.openDownloads()
                VideoBlocker.TRANSLATOR -> if (ready.pro) nav.openModels(ModelKind.LLM) else nav.openDownloads()
                VideoBlocker.CLOUD -> nav.openEngine()
                null -> onReady()
            }
        },
        modifier = modifier,
        enabled = !(blocker == VideoBlocker.QUICK_ASR && ready.quickProgress != null),
    ) {
        val mark = when (blocker) {
            null -> icon
            VideoBlocker.CLOUD -> Icons.Outlined.Cloud
            else -> Icons.Outlined.Download
        }
        Icon(mark, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        ActionText(
            when (blocker) {
                VideoBlocker.QUICK_ASR ->
                    if (ready.quickProgress != null) {
                        "正在下載 ${ready.quickName} ${(ready.quickProgress * 100).toInt()}%"
                    } else {
                        "下載 ${ready.quickName}" + (quick?.let { "（${ModelManager.formatBytes(it.totalBytes)}）" } ?: "")
                    }
                VideoBlocker.ASR -> "下載語音辨識模型"
                VideoBlocker.TRANSLATOR -> "下載翻譯模型"
                VideoBlocker.CLOUD -> "設定雲端服務"
                null -> label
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
            kind = state.kind,
        )
    }
}

/**
 * 選項面板的內容：影片的語言、字幕檔放什麼；專業模式多一項「這一批用哪個語音模型」。
 * [pending]：已經選好幾部影片在等（0＝只是先設定）；[onConfirm]：按了下面那顆按鈕（開始處理，或去選影片）。
 */
@Composable
internal fun VideoOptionsContent(options: VideoOptionsState, pending: Int = 0, onConfirm: () -> Unit = {}, kind: JobKind = JobKind.VIDEO) {
    val ready = rememberVideoReadiness(options, kind)
    val words = kind.text
    val lang = options.lang
    val from = options.from
    val normal = ready.normalAsr?.shortName
    val normalIsQuick = ready.normalAsr?.id == FAST_ASR
    SheetColumn {
        SheetHeader(
            if (pending > 0) "處理 ${words.count(pending)}" else "新${words.item}的選項",
            "之後選的${words.item}都照這裡的設定；已經在清單裡的不受影響。",
        )

        Column(Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${words.item}的語言", style = MaterialTheme.typography.bodyLarge)
            if (kind.imported) {
                LanguagePair(from, { options.lang = it }, allowAuto = false)
            } else {
                LanguagePair(lang, { options.lang = it }, allowAuto = true, autoLabel = "自動判斷")
            }
            if (lang == null && !kind.imported) {
                HelpText("${Lang.JA.label}的部分翻成${Lang.ZH.label}，${Lang.ZH.label}的部分照原樣。")
            }
        }

        ChoiceItem(
            words.outputLabel,
            words.modes.map { (mode, label) -> mode to label.ifEmpty { modeLabel(mode, from) } },
            options.mode,
            { options.mode = it },
            body = if (kind == JobKind.DOCUMENT) "對照是一段原文、一段譯文。預設存成和原檔一樣的格式（PDF 存成 Word），做好之後可以在「匯出」換別的。" else "做好之後可以在「匯出」換別的組合。",
        )

        // 用哪個語音模型：簡易模式照組合，不出現模型名稱
        if (ready.canSwitch) {
            SwitchItem(
                "用 ${ready.quickName} 辨識語音",
                checked = ready.useFast,
                onCheckedChange = { options.fast = it },
                body = "建議：戲劇、動畫、歌曲、有配樂時錯字都最少，也比較快、比較不燙。" +
                    (if (ready.quickInstalled) "" else ready.quick?.let { "要先下載 ${ModelManager.formatBytes(it.totalBytes)}。" }.orEmpty()) +
                    "關掉就用${normal ?: "這個功能選的模型"}。",
            )
        } else if (ready.pro) {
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
            if (pending > 0) "開始處理" else words.pick,
            words.icon,
            onReady = onConfirm,
            modifier = Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(top = 8.dp),
        )
    }
}

/** 交給其他 App（播放器、分享）；沒有 App 接得了就說一聲。 */
private fun launch(context: Context, messenger: Messenger, intent: Intent?, failure: String) {
    val ok = intent != null && runCatching { context.startActivity(intent) }.isSuccess
    if (!ok) messenger.show(failure)
}

/** 這個檔這個工具收不收：字幕檔、文件看副檔名（檔案選擇器在這兩種沒辦法只列出支援的）；影片、錄音照選擇器的。 */
private fun accepts(context: Context, kind: JobKind, uri: Uri): Boolean {
    if (!kind.imported) return true
    val name = SubtitleExporter(context).displayName(uri) ?: uri.lastPathSegment.orEmpty()
    return if (kind == JobKind.SUBTITLE) SubtitleFiles.supports(name) else DocFormat.of(name, context.contentResolver.getType(uri)) != null
}
