package tw.jptranslator.ui.subtitles

import tw.jptranslator.ui.components.ActionText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Subtitles
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import tw.jptranslator.ui.components.FilledTonalButton
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.VideoTranscript
import tw.jptranslator.engine.video.canExport
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.theme.forLang

/**
 * 一部影片到目前為止的全部內容：翻好的、辨識好還沒翻的都列出來，處理中也能往回看。
 * 會自動跟著最新的；手指往回拉就停住不動，按「回到最新」再繼續跟。
 *
 * 自己是一整頁（取代工作清單），有返回鍵。[onCompare]：專業模式要對照這部影片的所有版本時呼叫。
 * 這一層讀檔案、接背景服務；畫的是 [VideoTranscriptView]。
 */
@Composable
internal fun VideoTranscriptPage(job: VideoJob, onCompare: () -> Unit = {}, onClose: () -> Unit) {
    val context = LocalContext.current
    BackHandler(onBack = onClose)

    // 重翻或換成另一份時（edition 變了），整個重新讀
    val transcript = remember(job.id, job.edition) { VideoSubtitleBus.store.transcript(job.id) }
    var cues by remember(job.id, job.edition) { mutableStateOf<List<SubtitleCue>?>(null) }
    val current by rememberUpdatedState(job)
    var retranslate by remember { mutableStateOf(false) }
    if (retranslate) RetranslateSheet(job) { retranslate = false }
    var export by remember { mutableStateOf(false) }
    if (export) ExportSheet(job) { export = false }
    LaunchedEffect(job.id, job.edition) {
        // 有新的才讀，最多每秒一次
        snapshotFlow { Triple(current.recognizedCount, current.translatedCues, current.phase) }
            .distinctUntilChanged().conflate()
            .collect {
                cues = withContext(Dispatchers.IO) { transcript.read() }
                delay(1000)
            }
    }

    val active = job.phase.running
    val list = rememberLazyListState()
    var follow by remember(job.id) { mutableStateOf(true) }
    LaunchedEffect(list) {
        // 只有手指真的拖動才算，自動捲動不算
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false }
    }
    val shown = cues.orEmpty()
    LaunchedEffect(shown, follow, active) {
        // 處理中才跟；做完的從頭看
        if (active && follow && shown.isNotEmpty()) {
            val target = VideoTranscript.followIndex(shown)
            // 要跟的那一句放在畫面最下面
            val visible = list.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            list.scrollToItem((target - visible + 2).coerceAtLeast(0))
            val info = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
            if (info == null && target > 0) list.scrollToItem(target, -list.layoutInfo.viewportSize.height / 2)
        }
    }

    VideoTranscriptView(
        job, cues,
        listState = list,
        following = follow,
        onClose = onClose,
        onFollow = { follow = true },
        onPause = { VideoSubtitleService.pause() },
        onResume = { VideoSubtitleService.resume(context, job.id) },
        onExport = { export = true },
        onRetranslate = { retranslate = true },
        onCompare = onCompare,
    )
}

/**
 * 逐句內容頁的畫面，拿狀態就能畫。[cues]：到目前為止的字幕；null 是還在讀。
 * [pro]：專業模式才有「換模型重翻」「對照」和模型名稱。[following]：處理中是不是正跟著最新的一句。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoTranscriptView(
    job: VideoJob,
    cues: List<SubtitleCue>?,
    modifier: Modifier = Modifier,
    pro: Boolean = isProMode(),
    listState: LazyListState = rememberLazyListState(),
    following: Boolean = true,
    onClose: () -> Unit = {},
    onFollow: () -> Unit = {},
    onPause: () -> Unit = {},
    onResume: () -> Unit = {},
    onExport: () -> Unit = {},
    onRetranslate: () -> Unit = {},
    onCompare: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val small = MaterialTheme.typography.bodySmall
    val active = job.phase.running
    val shown = cues.orEmpty()
    Scaffold(
        modifier = modifier,
        topBar = {
            Column {
                AppTopBar(job.displayName, onBack = onClose)
                Column(
                    Modifier.fillMaxWidth().padding(start = PagePadding, end = PagePadding, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 字體放大時按鈕放不下就換到下一行
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        JobStatusChip(job, Modifier.align(Alignment.CenterVertically))
                        if (pro && job.versions.isNotEmpty()) TextButton(onClick = onCompare) { Text("對照 ${job.versions.size + 1} 份譯文") }
                        if (pro && job.canRetranslate) TextButton(onClick = onRetranslate) { Text("換模型重翻") }
                    }
                    if (job.phase != VideoJobPhase.DONE) TimelineBar(timeline(job), job.durationMs, legend = false, imported = job.kind.imported)
                    Text(
                        if (job.phase.active) progressText(job, pro) else "共 ${shown.size} 句，已翻 ${shown.count { it.translation.isNotBlank() }} 句",
                        style = small, color = scheme.onSurfaceVariant,
                    )
                    // 用什麼翻的：有模型名稱，專業模式才寫
                    if (pro) translatorText(job)?.let { Text(it, style = small, color = scheme.onSurfaceVariant) }
                    if (active) heatAdvice(job.heatLevel, job.charging)?.let { Text(it, style = small, color = scheme.onSurfaceVariant) }
                }
                HorizontalDivider(color = scheme.outlineVariant)
            }
        },
        bottomBar = {
            if (active || job.canResume || job.canExport) {
                // 推進來的頁面，下面沒有底部導覽列：自己避開系統的導覽列
                PrimaryActionBar(aboveNavBar = true) {
                    if (active) {
                        FilledTonalButton(onClick = onPause, Modifier.weight(1f)) { ActionText("暫停") }
                    } else {
                        if (job.canResume) {
                            Button(onClick = onResume, Modifier.weight(1f)) { ActionText(resumeLabel(job)) }
                        }
                        if (job.canExport) {
                            if (job.canResume) {
                                OutlinedButton(onClick = onExport) { ActionText("匯出") }
                            } else {
                                Button(onClick = onExport, Modifier.weight(1f)) { ActionText("匯出") }
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (cues != null && shown.isEmpty()) {
                EmptyState(
                    Icons.Outlined.Subtitles,
                    if (active) (if (job.kind.imported) "正在讀取檔案" else "還沒有辨識到內容") else "沒有內容",
                    Modifier.padding(top = 24.dp),
                    body = if (active) (if (job.kind.imported) "讀好就會出現在這裡。" else "辨識出來就會出現在這裡。") else null,
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 12.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(shown, key = { it.index }) { CueRow(it, active, job.options.to, timed = job.kind != JobKind.DOCUMENT) }
            }
            if (active && !following) {
                ExtendedFloatingActionButton(
                    onClick = onFollow,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                    icon = { Icon(Icons.Outlined.KeyboardArrowDown, null) },
                    text = { Text("回到最新") },
                )
            }
        }
    }
}

/** 一句：時間、原文、譯文（還沒翻、沒翻成功的照實寫）。 */
@Composable
private fun CueRow(cue: SubtitleCue, active: Boolean, to: Lang, timed: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth()) {
        // 文件沒有時間，整行都拿來放字
        if (timed) Text(clock(cue.startMs), Modifier.width(56.dp).padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, color = scheme.outline)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val from = Lang.fromCode(cue.lang) ?: to.other
            Text(cue.source, style = MaterialTheme.typography.bodyMedium.forLang(from), color = scheme.onSurfaceVariant)
            when {
                cue.translation.isNotBlank() ->
                    Text(cue.translation, style = MaterialTheme.typography.bodyLarge.forLang(to), color = scheme.onSurface)
                cue.failed -> Text("沒翻成功（用原文頂替）", style = MaterialTheme.typography.bodySmall, color = scheme.error)
                else -> Text(if (active) "等待翻譯…" else "還沒翻", style = MaterialTheme.typography.bodySmall, color = scheme.outline)
            }
        }
    }
}
