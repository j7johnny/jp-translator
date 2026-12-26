package tw.jptranslator.ui.subtitles

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.UseCase
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.canExport
import tw.jptranslator.engine.video.langName
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.common.BigActionButton
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.LocalAppNav
import tw.jptranslator.ui.common.NoticeCard
import tw.jptranslator.ui.common.OutlinedButton
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.common.Foldout
import tw.jptranslator.ui.common.TipCard
import tw.jptranslator.ui.common.TextButton
import tw.jptranslator.ui.theme.Seal
import tw.jptranslator.ui.theme.forLang
import tw.jptranslator.ui.theme.paper
import tw.jptranslator.ui.theme.plain
import tw.jptranslator.ui.theme.stateColors

/**
 * 「字幕 → 影片轉字幕」：選手機裡的影片，在背景慢慢辨識、翻譯，做成 .srt 字幕檔。
 * 這一頁只負責選影片、看進度、拿結果；真正的工作在 [VideoSubtitleService]。
 */
@Composable
fun ColumnScope.VideoSubtitlePage() {
    val context = LocalContext.current
    val g = App.graph
    val nav = LocalAppNav.current
    val jobs by VideoSubtitleBus.jobs.collectAsState()
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()

    var mode by rememberSaveable { mutableStateOf(SrtMode.ZH_ONLY) }
    // 影片的語言；null 是自動判斷
    var lang by rememberSaveable { mutableStateOf<Lang?>(Lang.JA) }
    var optionsOpen by rememberSaveable { mutableStateOf(false) }
    // 這一批改用 Haas v1.5（只會日文）；平常照「各用途的模型」選的（下載了就會自動用它）
    var fast by rememberSaveable { mutableStateOf(false) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val running by VideoSubtitleBus.running.collectAsState()
    jobs.firstOrNull { it.id == openId }?.let {
        VideoTranscriptPage(it) { openId = null }
        return
    }
    val from = lang ?: Lang.JA
    val quick = remember { g.models.spec(FAST_ASR) }
    val useFast = fast && lang == Lang.JA && quick != null
    val quickState = states[FAST_ASR]
    val hasAsr = remember(states, settings, lang) { g.asr.hasLocalModel(lang, UseCase.VIDEO_SUBTITLE) || settings.cloudAsrEnabled }
    val canTranslate = remember(states, settings, from) { g.translator.localModel(UseCase.VIDEO_SUBTITLE, from) != null || settings.cloudReady }

    fun enqueue(uris: List<android.net.Uri>) {
        for (uri in uris) VideoSubtitleService.enqueue(context, uri, VideoJobOptions(sourceLang = lang, outputMode = mode, asrModelId = if (useFast) FAST_ASR else null))
        if (uris.isNotEmpty()) {
            Toast.makeText(context, "已加入 ${uris.size} 部影片，會在背景處理", Toast.LENGTH_SHORT).show()
        }
    }
    // 進度顯示在通知列；沒給通知權限也照樣處理，只是看不到通知
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // 用「開啟文件」選影片：App 被關掉後還讀得到，工作才能接著做
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        // 先排進去再問通知權限：問的時候畫面被系統重建，選好的影片也不會不見
        enqueue(uris)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("影片轉字幕", style = MaterialTheme.typography.headlineSmall) }
        if (jobs.isEmpty()) {
            item {
                Text(
                    "選手機裡的影片，在背景慢慢辨識、翻譯，做成 .srt 字幕檔。可以一次排很多部；處理時手機的其他 App 照常使用，這個 App 的其他功能會先鎖住，按「暫停」就能用。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (!hasAsr) {
            item {
                NoticeCard(
                    "建議下載 Haas-ja v1.5（657 MB）：戲劇、動畫、歌曲、有配樂時都最準。中文影片用 SenseVoice（228 MB）。",
                    title = "還沒有語音辨識模型",
                    actionLabel = "去下載",
                    onAction = nav.openSpeechModels,
                )
            }
        } else if (!canTranslate) {
            item {
                NoticeCard(
                    if (from == Lang.ZH) "中文翻日文要用兩個方向都會的翻譯模型（例如 Hy-MT3），或設定雲端 AI。" else "先下載一個翻譯模型，或設定雲端 AI。",
                    title = "還不能翻譯",
                    actionLabel = "去下載",
                    onAction = nav.openModels,
                )
            }
        }

        // NPU 不能用時，開始前先說：改用 CPU 會慢很多、也燙很多
        val trouble = if (running || !canTranslate) null else g.videoNpuTrouble(from)
        if (trouble != null) {
            item {
                NoticeCard(
                    "$trouble，影片會改用 CPU 翻譯，比較慢也比較燙。重新開啟 App 再開始會好很多，暫停中的影片不會不見。",
                    title = "建議先重新開啟 App",
                    actionLabel = "重新開啟",
                    onAction = { g.restartApp() },
                )
            }
        }

        if (jobs.isNotEmpty()) {
            item { GroupLabel("工作") }
            items(ordered(jobs), key = { it.id }) { job -> JobCard(job) { openId = job.id } }
        } else {
            item {
                TipCard(
                    "螢幕關掉、切到別的 App 都會繼續，進度在通知列看得到，隨時可以暫停。手機變熱會自動放慢，太熱就先停下來降溫；做好的字幕會存成和影片同名的 .srt。",
                    actionLabel = "",
                    onAction = {},
                    title = "可以放著慢慢跑",
                )
            }
        }
        item { Spacer(Modifier.height(4.dp)) }
    }

    // 下一批影片要用的設定：收在按鈕上面，平常只佔一行
    Foldout(
        "字幕設定",
        optionsOpen,
        { optionsOpen = !optionsOpen },
        Modifier.padding(horizontal = 16.dp),
        summary = modeLabel(mode, from) + "・" + (lang?.let(::langName) ?: "中日文自動判斷") + if (useFast) "・Haas v1.5" else "",
    ) {
        Text("字幕內容", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SegmentedChoice(
            listOf(SrtMode.ZH_ONLY, SrtMode.BILINGUAL, SrtMode.TWO_FILES).map { it to modeLabel(it, from) },
            mode,
            { mode = it },
            Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp),
            fill = true,
        )
        Text(
            "做好之後可以在「匯出字幕」換別的組合。",
            Modifier.padding(bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("影片的語言", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SegmentedChoice(
            listOf(Lang.JA to "日文", Lang.ZH to "中文", null to "自動判斷"),
            lang,
            { lang = it },
            Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp),
            fill = true,
        )
        Text("語音辨識", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val chosen = remember(states, settings, lang) { g.asr.modelFor(lang, UseCase.VIDEO_SUBTITLE) }
        val normal = chosen?.shortName
        // 本來就用 Haas v1.5 時沒有什麼好選的
        val canSwitch = lang == Lang.JA && chosen?.id != FAST_ASR
        if (canSwitch) {
            SegmentedChoice(
                listOf(false to (normal ?: "設定裡的模型"), true to "Haas v1.5（建議）"),
                useFast,
                { fast = it },
                Modifier.fillMaxWidth().padding(top = 6.dp),
                fill = true,
            )
        }
        Text(
            when {
                lang == Lang.ZH -> "翻成日文字幕，語音用 ${normal ?: "設定裡選的模型"}。"
                lang == null -> "日文的部分翻成中文，中文的部分照原樣。用 ${normal ?: "設定裡選的模型"}。日文影片請選「日文」，才能用最準的 Haas v1.5。"
                canSwitch -> "日文影片建議用 Haas v1.5：戲劇、動畫、歌曲、有配樂時錯字都最少，比 Whisper 快很多，手機也比較不燙。"
                else -> "用 $normal：戲劇、動畫、歌曲、有配樂時錯字都最少，也比較不燙。要換別的模型：設定 → 用途。"
            },
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    val downloading = quickState as? InstallState.Downloading
    val needQuick = useFast && quickState !is InstallState.Installed
    BigActionButton(
        text = when {
            needQuick && downloading != null -> "正在下載 Haas v1.5 ${(downloading.fraction * 100).toInt()}%"
            needQuick -> "先下載 Haas-ja v1.5（657 MB）"
            !useFast && !hasAsr -> "先下載語音辨識模型"
            else -> "選擇影片"
        },
        icon = Icons.Outlined.VideoFile,
        running = false,
        enabled = !(needQuick && downloading != null),
        onClick = {
            when {
                needQuick -> quick?.let(g.models::download)
                !useFast && !hasAsr -> nav.openSpeechModels()
                else -> picker.launch(arrayOf("video/*", "audio/*"))
            }
        },
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
    )
}

/** 日文影片建議的語音模型。 */
private const val FAST_ASR = "haas-ja-v1.5"

private fun modeLabel(mode: SrtMode, from: Lang): String = when (mode) {
    SrtMode.ZH_ONLY -> "只有${langName(from.other)}"
    SrtMode.BILINGUAL -> "${from.other.short}${from.short}對照"
    SrtMode.TWO_FILES -> "${from.other.short}、${from.short}各一檔"
    SrtMode.SOURCE_FIRST -> "${from.short}${from.other.short}對照"
    SrtMode.SOURCE_ONLY -> "只有${langName(from)}"
}

/** 顯示順序：正在處理的在最上面，再來是暫停的、排隊的（先排的先做），最後是結束的（新的在上）。 */
internal fun ordered(jobs: List<VideoJob>): List<VideoJob> {
    val running = jobs.filter { it.phase.active && it.phase != VideoJobPhase.QUEUED }
    val queued = jobs.filter { it.phase == VideoJobPhase.QUEUED }
    val paused = jobs.filter { it.phase == VideoJobPhase.PAUSED }
    val rest = jobs.filter { !it.phase.active && it.phase != VideoJobPhase.PAUSED }.asReversed()
    return running + paused + queued + rest
}

internal fun resumeLabel(job: VideoJob): String = if (job.phase == VideoJobPhase.DONE) "重翻失敗的句子" else "繼續"

/** 一部影片的工作：狀態印、進度、最新幾句，以及這個狀態下能做的事。點一下看全部內容。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JobCard(job: VideoJob, onOpen: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val sc = stateColors
    val hasContent = job.recognizedCount > 0
    var retranslate by remember { mutableStateOf(false) }
    if (retranslate) RetranslateSheet(job) { retranslate = false }
    var export by remember { mutableStateOf(false) }
    if (export) ExportSheet(job) { export = false }
    Column(
        Modifier.fillMaxWidth().paper()
            .clickable(enabled = hasContent, onClickLabel = "看全部內容", role = Role.Button, onClick = onOpen)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                job.displayName,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall.plain(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(10.dp))
            when (job.phase) {
                VideoJobPhase.DONE -> Seal("完成", color = sc.ok, tilt = -4f)
                VideoJobPhase.FAILED -> Seal("失敗", color = scheme.error, tilt = -4f)
                VideoJobPhase.CANCELLED -> Seal("已取消", color = scheme.outline)
                VideoJobPhase.QUEUED -> Seal("排隊中", color = scheme.outline)
                VideoJobPhase.PAUSED -> Seal("已暫停", color = scheme.outline)
                else -> Seal(job.phase.label, filled = true)
            }
        }

        if (job.phase == VideoJobPhase.QUEUED) {
            // 排隊中的不用進度條，一行就夠
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(progressText(job), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                TextButton(onClick = { VideoSubtitleService.cancel(job.id) }) { Text("取消") }
            }
            return@Column
        }
        if (job.phase.active) {
            ProgressLine(job.overallProgress)
            Text(progressText(job), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            translatorText(job)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            job.heat?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
        } else if (job.phase == VideoJobPhase.PAUSED) {
            ProgressLine(job.overallProgress)
            Text(
                "已辨識 ${job.recognizedCount} 句、翻好 ${job.translatedCues} 句，按「繼續」從這裡接著做" +
                    (translatorText(job)?.let { "\n$it" } ?: "") + heatSummary(job),
                style = MaterialTheme.typography.bodySmall,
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
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
        job.error?.takeIf { job.phase == VideoJobPhase.FAILED }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.error)
        }
        job.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }

        // 最新的兩句：看得到它真的在動，也能順便確認辨識和翻譯的品質
        if (job.phase.active && job.preview.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(scheme.surfaceContainer).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (line in job.preview.takeLast(2)) {
                    Column {
                        Text(
                            "${clock(line.startMs)}　${line.source}",
                            style = MaterialTheme.typography.bodySmall.forLang(job.options.from),
                            color = scheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (line.translation.isNotBlank()) {
                            Text(line.translation, style = MaterialTheme.typography.bodyMedium.forLang(job.options.to), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                job.phase.active -> {
                    OutlinedButton(onClick = { VideoSubtitleService.pause() }) { Text("暫停") }
                    if (hasContent) OutlinedButton(onClick = onOpen) { Text("看全部內容") }
                    TextButton(onClick = { VideoSubtitleService.cancel(job.id) }) { Text("取消") }
                }
                else -> {
                    if (job.outputs.isNotEmpty()) {
                        OutlinedButton(onClick = { open(context, VideoSubtitleService.openVideoIntent(context, job.id), "找不到可以播放這部影片的 App") }) {
                            Text("看影片")
                        }
                        OutlinedButton(onClick = { open(context, VideoSubtitleService.shareIntent(context, job.id), "沒有可以分享的 App") }) {
                            Text("分享字幕")
                        }
                    }
                    if (job.canExport) OutlinedButton(onClick = { export = true }) { Text("匯出字幕") }
                    if (job.canResume) {
                        OutlinedButton(onClick = { VideoSubtitleService.resume(context, job.id) }) { Text(resumeLabel(job)) }
                    }
                    if (hasContent) OutlinedButton(onClick = onOpen) { Text("看全部內容") }
                    if (job.canRetranslate) OutlinedButton(onClick = { retranslate = true }) { Text("換模型重翻") }
                    TextButton(onClick = { VideoSubtitleService.remove(context, job.id) }) { Text("移除") }
                }
            }
        }
    }
}

/** 進度條：方正的，像一條染到一半的布。 */
@Composable
internal fun ProgressLine(progress: Float) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().height(6.dp).clip(MaterialTheme.shapes.extraSmall).background(scheme.surfaceContainerHighest)) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(6.dp).background(scheme.primary))
    }
}

internal fun progressText(job: VideoJob): String = buildString {
    when (job.phase) {
        VideoJobPhase.QUEUED -> append("等前面的影片處理完")
        VideoJobPhase.RECOGNIZING -> {
            append("辨識語音 ${(job.recognitionProgress * 100).toInt()}%")
            if (job.recognizedCount > 0) append("・已辨識 ${job.recognizedCount} 句")
            if (job.translatedCues > 0) append("・已翻 ${job.translatedCues} 句")
        }
        VideoJobPhase.TRANSLATING -> append("翻譯 ${job.translatedCues}／${job.totalCues} 句")
        else -> append(job.phase.label)
    }
    job.asrModelName?.takeIf { job.phase == VideoJobPhase.RECOGNIZING }?.let { append("・$it") }
    if (job.elapsedMs > 0) append("・已花 ${duration(job.elapsedMs)}")
    job.etaMs?.takeIf { it > 0 }?.let { append("・大約還要 ${duration(it)}") }
}

/** 用什麼翻、有沒有和辨識同時進行；還沒開始翻是 null。 */
internal fun translatorText(job: VideoJob): String? {
    val name = job.translatorName ?: return null
    val how = when {
        job.phase != VideoJobPhase.RECOGNIZING -> ""
        job.translatingTogether == true -> "，和辨識同時進行"
        job.translatingTogether == false -> "。翻譯也要用 CPU，所以等辨識完才翻；翻譯改用 NPU 就能同時進行"
        else -> ""
    }
    return "翻譯：$name$how"
}

/** 溫度的紀錄：「\n最高 41.2°C・降溫休息 3 分 5 秒」；沒有就是空的。 */
private fun heatSummary(job: VideoJob): String {
    val parts = listOfNotNull(
        job.maxBatteryC?.let { "電池最高 ${"%.1f".format(it)}°C" },
        job.restMs.takeIf { it >= 1000 }?.let { "其中降溫休息 ${duration(it)}" },
    )
    return if (parts.isEmpty()) "" else "\n" + parts.joinToString("・")
}

private fun open(context: Context, intent: Intent?, failure: String) {
    val ok = intent != null && runCatching { context.startActivity(intent) }.isSuccess
    if (!ok) Toast.makeText(context, failure, Toast.LENGTH_SHORT).show()
}

/** 65000 → 「1 分 5 秒」 */
private fun duration(ms: Long): String {
    val s = ms / 1000
    return when {
        s >= 3600 -> "${s / 3600} 小時 ${s % 3600 / 60} 分"
        s >= 60 -> "${s / 60} 分 ${s % 60} 秒"
        else -> "$s 秒"
    }
}

/** 字幕的時間：83000 → 「1:23」 */
internal fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
