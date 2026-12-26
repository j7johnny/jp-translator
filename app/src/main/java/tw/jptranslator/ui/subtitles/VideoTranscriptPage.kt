package tw.jptranslator.ui.subtitles

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.TranslatedLine
import tw.jptranslator.engine.video.TranslationVersion
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoTranscript
import tw.jptranslator.engine.video.canExport
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.common.Button
import tw.jptranslator.ui.common.OutlinedButton
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.common.TextButton
import tw.jptranslator.ui.theme.forLang
import tw.jptranslator.ui.theme.plain

/**
 * 一部影片到目前為止的全部內容：翻好的、辨識好還沒翻的都列出來，處理中也能往回看。
 * 會自動跟著最新的；手指往回拉就停住不動，按「回到最新」再繼續跟。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.VideoTranscriptPage(job: VideoJob, compareWith: Int? = null, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val context = androidx.compose.ui.platform.LocalContext.current
    BackHandler(onBack = onClose)

    // 重翻或換回舊的那一份時（edition 變了），整個重新讀
    val transcript = remember(job.id, job.edition) { VideoSubtitleBus.store.transcript(job.id) }
    var cues by remember(job.id, job.edition) { mutableStateOf<List<SubtitleCue>?>(null) }
    val current by rememberUpdatedState(job)
    var retranslate by remember { mutableStateOf(false) }
    if (retranslate) RetranslateSheet(job) { retranslate = false }
    var export by remember { mutableStateOf(false) }
    if (export) ExportSheet(job) { export = false }
    // 對照以前翻的那一份
    var compareId by remember(job.id) { mutableStateOf(compareWith) }
    val compare = job.versions.firstOrNull { it.id == compareId }
    var other by remember { mutableStateOf<Map<Int, TranslatedLine>>(emptyMap()) }
    LaunchedEffect(job.id, compare?.id) {
        other = if (compare == null) emptyMap() else withContext(Dispatchers.IO) { VideoSubtitleBus.store.loadTranslations(job.id, compare.id) }
    }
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

    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                job.displayName, Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall.plain(), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onClose) { Text("關閉") }
        }
        Text(
            if (job.phase.active) progressText(job) else "${job.phase.label}・共 ${shown.size} 句，已翻 ${shown.count { it.translation.isNotBlank() }} 句",
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )
        translatorText(job)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
        job.heat?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
        if (job.versions.isNotEmpty()) {
            SegmentedChoice(
                listOf<Pair<Int?, String>>(null to "不對照") + job.versions.asReversed().map { it.id to "對照 ${versionLabel(it)}" },
                compare?.id, { compareId = it },
                Modifier.padding(top = 4.dp).horizontalScroll(rememberScrollState()),
            )
        }
    }
    HorizontalDivider(Modifier.padding(top = 8.dp), color = scheme.outlineVariant)

    Box(Modifier.weight(1f).fillMaxWidth()) {
        if (cues != null && shown.isEmpty()) {
            Text(
                if (active) "還沒有辨識到內容，辨識出來就會出現在這裡。" else "沒有內容。",
                Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            )
        }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 64.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(shown, key = { it.index }) { CueRow(it, active, compare?.let { v -> versionLabel(v) }, other[it.index]?.takeIf { l -> l.source == it.source }, job.options.to) }
        }
        if (active && !follow) {
            Button(onClick = { follow = true }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)) { Text("回到最新") }
        }
    }

    if (active || job.canResume || job.canRetranslate || job.canExport) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (active) {
                OutlinedButton(onClick = { VideoSubtitleService.pause() }) { Text("暫停") }
            } else {
                if (job.canResume) OutlinedButton(onClick = { VideoSubtitleService.resume(context, job.id) }) { Text(resumeLabel(job)) }
                if (job.canExport) OutlinedButton(onClick = { export = true }) { Text("匯出字幕") }
                if (job.canRetranslate) {
                    OutlinedButton(onClick = { retranslate = true }) { Text("換模型重翻") }
                    if (compare != null) {
                        OutlinedButton(onClick = { compareId = null; VideoSubtitleService.useVersion(context, job.id, compare.id) }) {
                            Text("改用 ${versionLabel(compare)} 這份")
                        }
                    }
                }
            }
        }
    }
}

/** 「Hy-MT3 7B・CPU」→「Hy-MT3 7B」 */
private fun versionLabel(v: TranslationVersion): String = tw.jptranslator.models.shortModelName(v.name.removeSuffix("・CPU").removeSuffix("・NPU"))

/** [otherName]、[other]：正在對照的另一份譯文，和這一句在那一份裡的內容。 */
@Composable
private fun CueRow(cue: SubtitleCue, active: Boolean, otherName: String?, other: TranslatedLine?, to: Lang) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth()) {
        Text(clock(cue.startMs), Modifier.width(56.dp), style = MaterialTheme.typography.labelMedium.plain(), color = scheme.outline)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val from = Lang.fromCode(cue.lang) ?: to.other
            Text(cue.source, style = MaterialTheme.typography.bodySmall.forLang(from), color = scheme.onSurfaceVariant)
            when {
                cue.translation.isNotBlank() ->
                    Text(cue.translation, style = MaterialTheme.typography.bodyLarge.forLang(to), color = scheme.onSurface)
                cue.failed -> Text("沒翻成功（字幕用原文）", style = MaterialTheme.typography.bodySmall, color = scheme.error)
                else -> Text(if (active) "等待翻譯…" else "還沒翻", style = MaterialTheme.typography.bodySmall, color = scheme.outline)
            }
            if (otherName != null) {
                val text = when {
                    other == null -> "還沒翻"
                    !other.ok || other.translation.isBlank() -> "沒翻成功"
                    other.translation == cue.translation -> "一樣"
                    else -> other.translation
                }
                Text("$otherName：$text", style = MaterialTheme.typography.bodyMedium.forLang(to), color = scheme.primary)
            }
        }
    }
}
