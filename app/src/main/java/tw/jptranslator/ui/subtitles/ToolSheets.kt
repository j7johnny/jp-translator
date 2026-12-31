package tw.jptranslator.ui.subtitles

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Stop
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tw.jptranslator.engine.audio.VoiceRecorder
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.DocWriter
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.TranscriptWriter
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.canExport
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpGuide
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.HelpTopic
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.isProMode

// 字幕檔翻譯、錄音轉逐字稿、文件翻譯用的面板：匯出、錄音、使用說明。（影片轉字幕自己的在 VideoSubtitlePage.kt、ExportSheet.kt。）

// ── 匯出：逐字稿、翻好的文件 ─────────────────────────────────

/** 錄音和文件的「匯出」：換一種內容或格式再存一次（不用重新辨識、翻譯），以及已經存好的檔。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileExportSheet(job: VideoJob, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        FileExportContent(job)
    }
}

@Composable
internal fun FileExportContent(job: VideoJob) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pro = isProMode()
    val side = Modifier.padding(horizontal = PagePadding)
    val doc = job.kind == JobKind.DOCUMENT
    val source = remember(job.displayName) { DocFormat.of(job.displayName) ?: DocFormat.TXT }
    val targets = remember(source) { DocWriter.targets(source) }

    var mode by remember { mutableStateOf(job.options.outputMode.takeIf { m -> job.kind.text.modes.any { it.first == m } } ?: job.kind.text.modes.first().first) }
    var target by remember { mutableStateOf(targets.firstOrNull { it.name == job.options.docTarget } ?: targets.first()) }
    var working by remember { mutableStateOf(false) }
    // 結果寫在面板裡：面板蓋在頁面上面，頁面的訊息會被擋住
    var notice by remember { mutableStateOf<Pair<Tone, String>?>(null) }

    var saving by remember { mutableStateOf<String?>(null) }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val name = saving
        if (uri != null && name != null) {
            scope.launch {
                val ok = VideoSubtitleService.saveCopyTo(context, job.id, uri, name)
                notice = if (ok) Tone.SUCCESS to "已另存" else Tone.ERROR to "另存失敗"
            }
        }
    }

    fun run(label: String, work: suspend () -> Boolean) {
        working = true
        notice = null
        scope.launch {
            val ok = runCatching { work() }.getOrDefault(false)
            working = false
            notice = if (ok) Tone.SUCCESS to label else Tone.ERROR to "存檔失敗，請再試一次"
        }
    }

    SheetColumn {
        SheetHeader(
            if (doc) "匯出文件" else "匯出逐字稿",
            if (doc) "譯文都留著，可以換一種格式或內容再存，不用重新翻譯。" else "辨識好的原文和譯文都留著，可以換一種內容再存，不用重新辨識或翻譯。",
        )
        ChoiceItem("內容", job.kind.text.modes, mode, { mode = it })
        if (doc) {
            ChoiceItem(
                "格式",
                targets.map { it to formatLabel(it, source) },
                target,
                { target = it },
                body = if (target == source && source != DocFormat.TXT) "在原本的檔案上把字換成譯文，圖片和版面都留著。" else null,
            )
        }
        Button(
            onClick = {
                if (doc) {
                    run("已存好") { !VideoSubtitleService.exportExtra(context, job.id, mode, docTarget = target.name).isNullOrEmpty() }
                } else {
                    // 逐字稿只有一份：換內容就是重存
                    run("逐字稿已更新") { VideoSubtitleService.reexport(context, job.id, mode) != null }
                }
            },
            enabled = !working && job.canExport,
            modifier = side.fillMaxWidth(),
        ) { Text(if (working) "存檔中…" else if (doc) "另外存一份" else "重新存逐字稿") }
        if (!doc) {
            OutlinedButton(
                onClick = {
                    run("已另外存成字幕檔") {
                        // 字幕檔的排法只有「誰在上面」：只有原文、只有譯文照選的；兩個都要就譯文在上
                        val srt = if (mode == SrtMode.SOURCE_FIRST) SrtMode.BILINGUAL else mode
                        !VideoSubtitleService.exportExtra(context, job.id, srt, srt = true).isNullOrEmpty()
                    }
                },
                enabled = !working && job.canExport,
                modifier = side.fillMaxWidth(),
            ) { Text("另外存成字幕檔（.srt）") }
        }
        notice?.let { (tone, text) -> Banner(text, side, tone = tone, onDismiss = { notice = null }) }

        if (job.outputs.isNotEmpty()) {
            SectionHeader("已經存好的", Modifier.padding(top = 8.dp))
            job.outputs.forEachIndexed { i, o ->
                if (i > 0) HorizontalDivider(side, color = MaterialTheme.colorScheme.outlineVariant)
                SavedFile(
                    o,
                    // 這兩種的說明裡沒有模型名稱，簡易模式也照寫（「對照・Word」「逐字稿・原文和譯文」）
                    pro = true,
                    onShare = {
                        val intent = VideoSubtitleService.shareIntent(context, job.id, o.fileName)
                        if (intent == null || runCatching { context.startActivity(intent) }.isFailure) notice = Tone.ERROR to "無法分享這個檔案"
                    },
                    onSaveAs = { saving = o.fileName; saveAs.launch(o.fileName) },
                    onDelete = if (o.extra) ({ scope.launch { VideoSubtitleService.deleteExport(context, job.id, o.fileName) } }) else null,
                )
                o.exportedPath?.let { HelpText("存在：$it", side) }
            }
        }
    }
}

/** 格式選項的名稱：和原檔一樣的那一種多寫一句。 */
internal fun formatLabel(target: DocFormat, source: DocFormat): String = when (target) {
    DocFormat.TXT -> "純文字（.txt）"
    DocFormat.DOCX -> "Word（.docx）"
    DocFormat.EPUB -> "EPUB 電子書"
    DocFormat.PDF -> "PDF"
} + if (target == source && source != DocFormat.TXT) "・和原檔一樣" else ""

// ── 錄音 ────────────────────────────────────────────────────

/**
 * 錄音面板：打開就開始錄（還沒有麥克風權限先問），按「停止」把錄好的檔交給 [onDone] 去辨識、翻譯。
 * 錄音時畫面要開著（App 退到背景 Android 會關掉麥克風），所以這裡讓螢幕保持亮著；真的離開了就當作按了停止。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecordSheet(onDone: (Uri) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val recorder = remember { VoiceRecorder(context.applicationContext) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var denied by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var active by remember { mutableStateOf(false) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var seconds by remember { mutableLongStateOf(0L) }
    var level by remember { mutableFloatStateOf(0f) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        denied = !ok
    }

    fun finish(keep: Boolean) {
        val uri = if (recorder.recording) recorder.stop(keep) else null
        active = false
        when {
            uri != null -> onDone(uri)
            keep && startedAt > 0 -> {
                error = "錄得太短，沒有存起來。"
                startedAt = 0
            }
            else -> onDismiss()
        }
    }

    LaunchedEffect(granted) {
        if (!granted) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        } else if (!recorder.recording && error == null) {
            runCatching { recorder.start() }
                .onSuccess {
                    active = true
                    startedAt = System.currentTimeMillis()
                }
                .onFailure { error = "沒辦法開始錄音：${it.message ?: "麥克風可能正在被別的 App 使用"}" }
        }
    }
    LaunchedEffect(active) {
        while (active) {
            seconds = (System.currentTimeMillis() - startedAt) / 1000
            level = recorder.level()
            delay(120)
        }
    }
    DisposableEffect(active) {
        view.keepScreenOn = active
        val observer = LifecycleEventObserver { _, event ->
            // 離開畫面：麥克風會被系統關掉，先把錄到的存起來
            if (event == Lifecycle.Event.ON_STOP && recorder.recording) finish(keep = true)
        }
        lifecycle.addObserver(observer)
        onDispose {
            view.keepScreenOn = false
            lifecycle.removeObserver(observer)
        }
    }
    // 面板被收掉時還在錄（不是按按鈕結束的）：不留半截的檔
    DisposableEffect(Unit) { onDispose { if (recorder.recording) recorder.stop(keep = false) } }

    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !active })
    ModalBottomSheet(onDismissRequest = { if (!active) onDismiss() }, sheetState = sheet) {
        RecordContent(
            active = active,
            seconds = seconds,
            level = level,
            denied = denied,
            error = error,
            onStop = { finish(keep = true) },
            onCancel = { finish(keep = false) },
            onSettings = {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                runCatching { context.startActivity(intent) }
                onDismiss()
            },
        )
    }
}

/** 錄音面板的內容（拿狀態就能畫）。 */
@Composable
internal fun RecordContent(
    active: Boolean,
    seconds: Long,
    level: Float,
    denied: Boolean = false,
    error: String? = null,
    onStop: () -> Unit = {},
    onCancel: () -> Unit = {},
    onSettings: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val side = Modifier.padding(horizontal = PagePadding)
    SheetColumn {
        SheetHeader("錄音", "錄完會在背景辨識、翻譯，做成逐字稿。錄音檔也會留在手機的「Recordings/翻譯飯糰」。")
        when {
            error != null -> {
                Banner(error, side, tone = Tone.ERROR)
                TextButton(onClick = onCancel, modifier = side) { Text("關閉") }
            }
            denied -> {
                Banner("要有麥克風權限才能錄音。", side, tone = Tone.WARNING, actionLabel = "去系統設定允許", onAction = onSettings)
                TextButton(onClick = onCancel, modifier = side) { Text("關閉") }
            }
            else -> {
                Column(side.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        TranscriptWriter.clock(seconds * 1000),
                        style = MaterialTheme.typography.displaySmall,
                        color = if (active) scheme.onSurface else scheme.onSurfaceVariant,
                    )
                    LinearProgressIndicator(progress = { if (active) level else 0f }, modifier = Modifier.fillMaxWidth())
                    HelpText(if (active) "錄音時請讓這一頁開著（螢幕會保持亮著）。切到別的 App 或關螢幕會自動停止，錄到的那一段照樣會處理。" else "正在準備麥克風…")
                }
                Row(side.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onCancel) { Text("不要這段") }
                    Button(onClick = onStop, enabled = active, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("停止，做成逐字稿", maxLines = 1)
                    }
                }
            }
        }
    }
}

// ── 使用說明 ─────────────────────────────────────────────────

private val COMMON_TOPICS = listOf(
    HelpTopic(
        "處理的時候",
        listOf(
            "這個 App 一次只處理一個檔，影片轉字幕、字幕檔翻譯、錄音轉逐字稿、文件翻譯共用同一條隊伍。",
            "處理時這個 App 的其他翻譯功能會先停用，按「暫停」就能用，之後再繼續。",
            "手機變熱會自動放慢；太熱就先停下來降溫，涼了自己繼續。",
        ),
    ),
    HelpTopic("隱私", listOf("檔案用系統的檔案選擇器挑，App 只讀得到你選的檔案。只有你自己設定用雲端翻譯時，文字才會送出去。")),
)

/** 字幕檔翻譯、錄音轉逐字稿、文件翻譯的使用說明：和其他頁一樣，先三個步驟和常遇到的事，詳細的收著。 */
@Composable
internal fun ToolHelpContent(kind: JobKind, expanded: Set<Int> = emptySet()) {
    val (steps, notes, topics) = when (kind) {
        JobKind.SUBTITLE -> Triple(
            listOf(
                "按「選擇字幕檔」，挑 .srt、.vtt 或 .ass，可以一次選很多個。",
                "放著讓它翻。螢幕關掉、切到別的 App 都會繼續。",
                "翻好的字幕存在原本的字幕檔旁邊，檔名後面多了 .zh-TW，播放器裡選它就好。",
            ),
            listOf(
                "時間完全照原本的字幕，只換文字。",
                "有幾句翻得不好：點卡片上的「看內容」可以一句一句看；專業模式可以換模型重翻、挑別份的譯文。",
                "想要原文和譯文一起：開始前在選項裡選，或做好之後按「匯出」。",
            ),
            listOf(HelpTopic("支援的字幕檔", listOf(".srt、.vtt、.ass／.ssa。特效字幕的位置、顏色不會保留，翻好的一律存成 .srt。"))),
        )
        JobKind.RECORDING -> Triple(
            listOf(
                "按「開始錄音」現場錄，或按旁邊的資料夾選手機裡的錄音檔。",
                "錄完（或選好）之後放著讓它跑：先辨識說了什麼，再翻譯。",
                "做好的逐字稿是文字檔，每一句前面有時間，可以直接分享。",
            ),
            listOf(
                "錄音時這一頁要開著：切到別的 App 或關螢幕會自動停止，錄到的那一段照樣會處理。",
                "很多人同時說話、離麥克風太遠時，辨識會漏字。",
                "也想要字幕檔：做好之後按「匯出」，可以另外存成 .srt。",
            ),
            listOf(HelpTopic("錄音檔", listOf("現場錄的存在手機的「Recordings/翻譯飯糰」，逐字稿存在「下載/翻譯飯糰」。移除清單裡的項目不會刪掉這些檔。"))),
        )
        else -> Triple(
            listOf(
                "按「選擇文件」，挑 txt、epub、Word（.docx）或 PDF。",
                "放著讓它一段一段翻。一本小說要翻一兩個小時，螢幕關掉也會繼續。",
                "翻好之後點「看內容」對照著看，或「打開」用別的 App 看存好的檔。",
            ),
            listOf(
                "epub 和 Word 會在原本的檔案上把字換成譯文，圖片和版面都留著；PDF 沒辦法這樣改，會存成 Word。",
                "掃描的 PDF（每一頁是一張圖）裡沒有文字可以讀，請改用相機頁翻譯。",
                "人名、地名想固定翻法：先到「設定 → 語言與用語」的名詞表加好再開始。",
            ),
            listOf(
                HelpTopic(
                    "支援的檔案",
                    listOf(
                        "txt：一行一段。青空文庫的注音、註記會自動拿掉。",
                        "epub：照書裡的順序一段一段翻。有 DRM 保護的書讀不了。",
                        "Word：只支援 .docx（舊的 .doc 請先另存成 .docx）。表格裡的字也會翻；頁首、頁尾、註腳不翻。",
                        "PDF：直接讀裡面的文字，不是用圖片辨識。直排、多欄的版面，段落順序可能會亂。",
                    ),
                ),
                HelpTopic("存成什麼", listOf("可以只存譯文，或一段原文、一段譯文對照。做好之後按「匯出」可以換一種再存一份：epub、Word 可以另存成純文字，txt、PDF 可以存成 Word 或純文字。")),
            ),
        )
    }
    SheetColumn { HelpGuide(kind.text.title, steps, notes, topics + COMMON_TOPICS, expanded = expanded) }
}
