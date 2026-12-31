package tw.jptranslator.ui.subtitles

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import tw.jptranslator.engine.video.langName
import tw.jptranslator.engine.video.tracks
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChipChoice
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.theme.forLang

/** 「匯出字幕」：用留下來的原文和每一份譯文，選組合存成字幕檔。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExportSheet(job: VideoJob, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { ExportContent(job) }
}

/**
 * 面板上每一份內容叫什麼。專業模式用模型名稱（和存出來的檔名一樣）；
 * 簡易模式不出現模型名稱，只說是哪個語言（有好幾份譯文時加上第幾份）。
 */
internal fun exportLabels(tracks: List<Pair<SubtitleTrack, String>>, to: Lang, pro: Boolean): List<Pair<SubtitleTrack, String>> {
    if (pro) return tracks
    val translations = tracks.count { !it.first.source }
    var n = 0
    return tracks.map { (track, name) ->
        when {
            track.source -> track to name
            translations == 1 -> track to langName(to)
            else -> track to "${langName(to)} ${++n}"
        }
    }
}

@Composable
internal fun ExportContent(job: VideoJob) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pro = isProMode()
    val tracks = remember(job.edition, job.versions, job.translatorName, pro) { exportLabels(job.tracks(), job.options.to, pro) }
    val names = remember(tracks) { tracks.toMap() }
    val side = Modifier.padding(horizontal = PagePadding)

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

    // 結果寫在面板裡：面板蓋在頁面上面，頁面底下的訊息條會被擋住
    var notice by remember { mutableStateOf<Pair<Tone, String>?>(null) }

    var saving by remember { mutableStateOf<String?>(null) }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        val name = saving
        if (uri != null && name != null) {
            scope.launch {
                val ok = VideoSubtitleService.saveCopyTo(context, job.id, uri, name)
                notice = if (ok) Tone.SUCCESS to "已另存字幕檔" else Tone.ERROR to "另存失敗"
            }
        }
    }

    SheetColumn {
        SheetHeader("匯出字幕", "辨識好的原文和譯文都留著，可以換別的組合再存，不用重新辨識或翻譯。")

        Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionHeader("上面一行", Modifier.weight(1f))
            if (under != null) TextButton(onClick = { val t = top; top = under; bottom = t }) { Text("上下對調") }
        }
        ChipChoice(tracks, top, { top = it; if (bottom == it) bottom = null }, side)
        if (tracks.size > 1) {
            SectionHeader("下面一行")
            ChipChoice(
                listOf<Pair<SubtitleTrack?, String>>(null to "不放") + tracks.filter { it.first != top },
                under,
                { bottom = it },
                side,
            )
        }
        if (under != null) {
            ChoiceItem("兩行怎麼放", listOf(false to "合成一個檔", true to "各存一個檔"), separate, { separate = it })
        }

        data?.let { (cues, composer) -> Preview(cues, composer, layout, names, job.options.to, side) }

        ChoiceItem(
            "怎麼存",
            listOf(true to "取代原本的", false to "另外多存"),
            replace,
            { replace = it },
            body = if (replace) {
                if (layout.files.size == 1) "和影片同名，播放器會自動載入。原本的字幕檔會被換掉。" else "兩個檔放在一起，在播放器裡切換。原本的字幕檔會被換掉。"
            } else {
                "原本的字幕檔不動，另外存成檔名後面有註明內容的檔，在播放器裡手動選。"
            },
        )
        Button(
            onClick = {
                working = true
                notice = null
                scope.launch {
                    val saved = runCatching { VideoSubtitleService.export(context, job.id, layout, replace) }.getOrNull()
                    working = false
                    notice = if (saved.isNullOrEmpty()) {
                        Tone.ERROR to "匯出失敗，請再試一次"
                    } else {
                        Tone.SUCCESS to "已匯出：${saved.joinToString("、") { it.fileName }}"
                    }
                }
            },
            enabled = !working && data?.first?.isNotEmpty() == true,
            modifier = side.fillMaxWidth(),
        ) { Text(if (working) "匯出中…" else "匯出") }
        notice?.let { (tone, text) -> Banner(text, side, tone = tone, onDismiss = { notice = null }) }

        if (job.outputs.isNotEmpty()) {
            SectionHeader("已經存好的", Modifier.padding(top = 8.dp))
            job.outputs.forEachIndexed { i, o ->
                if (i > 0) HorizontalDivider(side, color = MaterialTheme.colorScheme.outlineVariant)
                SavedFile(
                    o,
                    pro,
                    onShare = {
                        val intent = VideoSubtitleService.shareIntent(context, job.id, o.fileName)
                        if (intent == null || runCatching { context.startActivity(intent) }.isFailure) {
                            notice = Tone.ERROR to "無法分享這個檔案"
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
private fun Preview(
    cues: List<SubtitleCue>,
    composer: SubtitleComposer,
    layout: SubtitleLayout,
    names: Map<SubtitleTrack, String>,
    to: Lang,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val used = layout.files.flatten()
    val sample = remember(cues, layout) { cues.firstOrNull { c -> used.all { composer.text(it, c).isNotBlank() } } ?: cues.firstOrNull() } ?: return
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = scheme.surfaceContainerHighest) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            layout.files.forEachIndexed { i, tracks ->
                if (layout.files.size > 1) {
                    Text(
                        "第 ${i + 1} 個檔",
                        Modifier.padding(top = if (i > 0) 8.dp else 0.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                    )
                }
                for (line in composer.lines(tracks, sample)) {
                    val lang = if (line == sample.source.trim()) Lang.fromCode(sample.lang) ?: to.other else to
                    Text(line, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge.forLang(lang), textAlign = TextAlign.Center)
                }
            }
        }
    }
    val missing = remember(cues, layout) { used.map { it to composer.missing(it) }.filter { it.second > 0 } }
    if (missing.isNotEmpty()) {
        HelpText(
            missing.joinToString("、") { (t, n) -> "${names[t]} 有 $n 句沒有譯文" } + "，這幾句" + if (layout.files.all { it.size > 1 }) "只放另一行。" else "用原文。",
            modifier,
        )
    }
}

@Composable
internal fun SavedFile(o: SavedSubtitle, pro: Boolean, onShare: () -> Unit, onSaveAs: () -> Unit, onDelete: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    val side = Modifier.padding(horizontal = PagePadding)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(o.fileName, side, style = MaterialTheme.typography.bodyLarge)
        Text(
            // 詳細的內容說明裡有模型名稱，簡易模式只說是哪一種
            listOfNotNull(
                if (pro) o.label.ifBlank { o.kind.label } else o.kind.label,
                if (o.extra) "另外多存的" else null,
                if (o.exportedPath == null) "只存在 App 裡" else null,
            ).joinToString("・"),
            side,
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )
        // 文字按鈕自己有 12dp 的內距：外面只留 4dp，按鈕的字才會和上面的檔名對齊
        Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onShare) { Text("分享") }
            TextButton(onClick = onSaveAs) { Text("另存到…") }
            if (onDelete != null) TextButton(onClick = onDelete) { Text("刪除") }
        }
    }
}
