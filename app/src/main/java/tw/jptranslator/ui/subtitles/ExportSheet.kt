package tw.jptranslator.ui.subtitles

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.SavedSubtitle
import tw.jptranslator.engine.video.SubtitleComposer
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.SubtitleLayout
import tw.jptranslator.engine.video.SubtitleTrack
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.tracks
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.common.Button
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.common.TextButton
import tw.jptranslator.ui.theme.forLang
import tw.jptranslator.ui.theme.plain

/** 「匯出字幕」：用留下來的日文和每一份譯文，選組合存成字幕檔。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExportSheet(job: VideoJob, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) { ExportContent(job) }
}

@Composable
internal fun ExportContent(job: VideoJob) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val tracks = remember(job.edition, job.versions, job.translatorName) { job.tracks() }
    val names = remember(tracks) { tracks.toMap() }

    // 一開始就是現在這部影片存的那一種
    val initial = remember(tracks) { job.options.outputMode.layout }
    var top by remember(tracks) { mutableStateOf(initial.top.takeIf { it in names } ?: tracks.first().first) }
    var bottom by remember(tracks) { mutableStateOf(initial.bottom?.takeIf { it in names }) }
    var separate by remember(tracks) { mutableStateOf(initial.separate) }
    var replace by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    val under = bottom?.takeIf { it != top }
    val layout = SubtitleLayout(top, under, separate && under != null)

    var data by remember(tracks) { mutableStateOf<Pair<List<SubtitleCue>, SubtitleComposer>?>(null) }
    LaunchedEffect(tracks) {
        data = withContext(Dispatchers.IO) {
            val store = VideoSubtitleBus.store
            val cues = store.exportCues(job)
            cues to SubtitleComposer(cues, job.versions.associate { it.id to store.loadTranslations(job.id, it.id) })
        }
    }

    var saving by remember { mutableStateOf<String?>(null) }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        val name = saving
        if (uri != null && name != null) {
            scope.launch {
                val ok = VideoSubtitleService.saveCopyTo(context, job.id, uri, name)
                Toast.makeText(context, if (ok) "已另存字幕檔" else "另存失敗", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("匯出字幕", style = MaterialTheme.typography.titleLarge)
        Text(
            "辨識好的語音和每一份譯文都留著，可以隨意搭配，不用重新辨識或翻譯。",
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            GroupLabel("上面一行", Modifier.weight(1f))
            if (under != null) TextButton(onClick = { val t = top; top = under; bottom = t }) { Text("上下對調") }
        }
        SegmentedChoice(tracks, top, { top = it; if (bottom == it) bottom = null }, Modifier.horizontalScroll(rememberScrollState()))
        if (tracks.size > 1) {
            GroupLabel("下面一行")
            SegmentedChoice(
                listOf<Pair<SubtitleTrack?, String>>(null to "不放") + tracks.filter { it.first != top },
                under, { bottom = it }, Modifier.horizontalScroll(rememberScrollState()),
            )
        }
        if (under != null) {
            SegmentedChoice(
                listOf(false to "合成一個檔", true to "各存一個檔"), separate, { separate = it },
                Modifier.fillMaxWidth().padding(top = 4.dp), fill = true,
            )
        }

        data?.let { (cues, composer) -> Preview(cues, composer, layout, names, job.options.to) }

        GroupLabel("怎麼存")
        SegmentedChoice(
            listOf(true to "取代原本的", false to "另外多存"), replace, { replace = it }, Modifier.fillMaxWidth(), fill = true,
        )
        Text(
            if (replace) {
                if (layout.files.size == 1) "和影片同名，播放器會自動載入。原本的字幕檔會被換掉。" else "兩個檔放在一起，在播放器裡切換。原本的字幕檔會被換掉。"
            } else {
                "原本的字幕檔不動，另外存成檔名後面有註明內容的檔，在播放器裡手動選。"
            },
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )
        Button(
            onClick = {
                working = true
                scope.launch {
                    val saved = runCatching { VideoSubtitleService.export(context, job.id, layout, replace) }.getOrNull()
                    working = false
                    Toast.makeText(
                        context, if (saved.isNullOrEmpty()) "匯出失敗，請再試一次" else "已匯出：${saved.joinToString("、") { it.fileName }}", Toast.LENGTH_LONG,
                    ).show()
                }
            },
            enabled = !working && data?.first?.isNotEmpty() == true,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (working) "匯出中…" else "匯出") }

        if (job.outputs.isNotEmpty()) {
            GroupLabel("已經存好的")
            for (o in job.outputs) {
                SavedFile(
                    o,
                    onShare = {
                        val intent = VideoSubtitleService.shareIntent(context, job.id, o.fileName)
                        if (intent == null || runCatching { context.startActivity(intent) }.isFailure) {
                            Toast.makeText(context, "無法分享這個檔案", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onSaveAs = { saving = o.fileName; saveAs.launch(o.fileName) },
                    onDelete = if (o.extra) ({ scope.launch { VideoSubtitleService.deleteExport(context, job.id, o.fileName) } }) else null,
                )
            }
        }
    }
}

/** 挑一句看看存出來的樣子，並說明有幾句沒有內容。 */
@Composable
private fun Preview(cues: List<SubtitleCue>, composer: SubtitleComposer, layout: SubtitleLayout, names: Map<SubtitleTrack, String>, to: Lang) {
    val scheme = MaterialTheme.colorScheme
    val used = layout.files.flatten()
    val sample = remember(cues, layout) { cues.firstOrNull { c -> used.all { composer.text(it, c).isNotBlank() } } ?: cues.firstOrNull() } ?: return
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp).clip(MaterialTheme.shapes.small).background(scheme.surfaceContainer).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        layout.files.forEachIndexed { i, tracks ->
            if (layout.files.size > 1) {
                Text("第 ${i + 1} 個檔", Modifier.padding(top = if (i > 0) 6.dp else 0.dp), style = MaterialTheme.typography.labelMedium, color = scheme.outline)
            }
            for (line in composer.lines(tracks, sample)) {
                val lang = if (line == sample.source.trim()) Lang.fromCode(sample.lang) ?: to.other else to
                Text(line, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge.forLang(lang), textAlign = TextAlign.Center)
            }
        }
    }
    val missing = remember(cues, layout) { used.map { it to composer.missing(it) }.filter { it.second > 0 } }
    if (missing.isNotEmpty()) {
        Text(
            missing.joinToString("、") { (t, n) -> "${names[t]} 有 $n 句沒有譯文" } + "，這幾句" + if (layout.files.all { it.size > 1 }) "只放另一行。" else "用原文。",
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SavedFile(o: SavedSubtitle, onShare: () -> Unit, onSaveAs: () -> Unit, onDelete: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Text(o.fileName, style = MaterialTheme.typography.bodyMedium.plain())
        Text(
            listOfNotNull(o.label.ifBlank { o.kind.label }, if (o.extra) "另外多存的" else null, if (o.exportedPath == null) "只存在 App 裡" else null).joinToString("・"),
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onShare) { Text("分享") }
            TextButton(onClick = onSaveAs) { Text("另存到…") }
            if (onDelete != null) TextButton(onClick = onDelete) { Text("刪除") }
        }
    }
}
