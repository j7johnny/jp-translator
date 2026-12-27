package tw.jptranslator.ui.subtitles

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.TranslatedLine
import tw.jptranslator.engine.video.TranslationVersion
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoTranscript
import tw.jptranslator.engine.video.canExport
import tw.jptranslator.models.shortModelName
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.components.ChipChoice
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.theme.forLang

/**
 * 一部影片到目前為止的全部內容：翻好的、辨識好還沒翻的都列出來，處理中也能往回看。
 * 會自動跟著最新的；手指往回拉就停住不動，按「回到最新」再繼續跟。
 *
 * 自己是一整頁（在字幕分頁裡取代清單），有返回鍵；[compareWith]：一打開就對照這一份以前的譯文。
 */
@Composable
internal fun VideoTranscriptPage(job: VideoJob, compareWith: Int? = null, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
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

    Scaffold(
        topBar = {
            Column {
                AppTopBar(job.displayName, onBack = onClose)
                Column(
                    Modifier.fillMaxWidth().padding(start = PagePadding, end = PagePadding, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        JobStatusChip(job)
                        Spacer(Modifier.weight(1f))
                        if (job.canRetranslate) TextButton(onClick = { retranslate = true }) { Text("換模型重翻") }
                    }
                    Text(
                        if (job.phase.active) progressText(job) else "共 ${shown.size} 句，已翻 ${shown.count { it.translation.isNotBlank() }} 句",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                    translatorText(job)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
                    job.heat?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
                    if (job.versions.isNotEmpty()) {
                        ChipChoice(
                            listOf<Pair<Int?, String>>(null to "不對照") + job.versions.asReversed().map { it.id to "對照 ${versionLabel(it)}" },
                            compare?.id,
                            { compareId = it },
                            Modifier.padding(top = 4.dp),
                        )
                        // 停著的才能換回去（處理中的要先暫停）
                        if (compare != null && job.canRetranslate) {
                            OutlinedButton(onClick = { compareId = null; VideoSubtitleService.useVersion(context, job.id, compare.id) }) {
                                Text("改用 ${versionLabel(compare)} 這份")
                            }
                        }
                    }
                }
                HorizontalDivider(color = scheme.outlineVariant)
            }
        },
        bottomBar = {
            if (active || job.canResume || job.canExport) {
                PrimaryActionBar {
                    if (active) {
                        FilledTonalButton(onClick = { VideoSubtitleService.pause() }, Modifier.weight(1f)) { Text("暫停") }
                    } else {
                        if (job.canResume) {
                            Button(onClick = { VideoSubtitleService.resume(context, job.id) }, Modifier.weight(1f)) { Text(resumeLabel(job)) }
                        }
                        if (job.canExport) {
                            if (job.canResume) {
                                OutlinedButton(onClick = { export = true }) { Text("匯出字幕") }
                            } else {
                                Button(onClick = { export = true }, Modifier.weight(1f)) { Text("匯出字幕") }
                            }
                        }
                    }
                }
            }
        },
        // 下面是底部導覽列（外層已經處理），這裡只留上面和左右
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (cues != null && shown.isEmpty()) {
                EmptyState(
                    Icons.Outlined.Subtitles,
                    if (active) "還沒有辨識到內容" else "沒有內容",
                    Modifier.padding(top = 24.dp),
                    body = if (active) "辨識出來就會出現在這裡。" else null,
                )
            }
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 12.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(shown, key = { it.index }) {
                    CueRow(it, active, compare?.let { v -> versionLabel(v) }, other[it.index]?.takeIf { l -> l.source == it.source }, job.options.to)
                }
            }
            if (active && !follow) {
                ExtendedFloatingActionButton(
                    onClick = { follow = true },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
                    icon = { Icon(Icons.Outlined.KeyboardArrowDown, null) },
                    text = { Text("回到最新") },
                )
            }
        }
    }
}

/** 「Hy-MT3 7B・CPU」→「Hy-MT3 7B」 */
private fun versionLabel(v: TranslationVersion): String = shortModelName(v.name.removeSuffix("・CPU").removeSuffix("・NPU"))

/** [otherName]、[other]：正在對照的另一份譯文，和這一句在那一份裡的內容。 */
@Composable
private fun CueRow(cue: SubtitleCue, active: Boolean, otherName: String?, other: TranslatedLine?, to: Lang) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth()) {
        Text(clock(cue.startMs), Modifier.width(56.dp).padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, color = scheme.outline)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val from = Lang.fromCode(cue.lang) ?: to.other
            Text(cue.source, style = MaterialTheme.typography.bodyMedium.forLang(from), color = scheme.onSurfaceVariant)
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
