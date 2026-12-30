package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import tw.jptranslator.ui.components.FilledTonalButton
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.HeatLimits
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.engine.video.PauseReason
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.canExport
import tw.jptranslator.ui.components.DebugLine
import tw.jptranslator.ui.components.FailureCard
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.components.showsDebug
import tw.jptranslator.ui.theme.extended
import tw.jptranslator.ui.theme.forLang

/*
 * 工作清單裡的一張卡片（設計規格 S7）。只拿 [VideoJob] 和幾個開關就能畫，不碰背景服務：
 * 按了什麼由 [JobActions] 交給外面做（VideoSubtitlePage.kt 的 JobCardHost）。
 */

/** 卡片上按得到的動作。截圖測試不用給，全部預設什麼都不做。 */
internal class JobActions(
    /** 看逐句內容 */
    val onOpen: () -> Unit = {},
    val onPause: () -> Unit = {},
    /** 繼續／重試／重翻失敗的句子 */
    val onResume: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onRemove: () -> Unit = {},
    val onExport: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onWatch: () -> Unit = {},
    /** 專業模式：換模型重翻、對照所有版本 */
    val onRetranslate: () -> Unit = {},
    val onCompare: () -> Unit = {},
    /** 過熱放慢時的「去檢測」NPU */
    val onNpuCheck: () -> Unit = {},
)

/** 完成之後「看原本的那個檔」的按鈕：看影片、聽錄音；文件是打開翻好的那一份；字幕檔沒有東西好開。 */
internal fun watchLabel(kind: JobKind): String? = when (kind) {
    JobKind.VIDEO -> "看影片"
    JobKind.RECORDING -> "聽錄音"
    JobKind.DOCUMENT -> "打開"
    JobKind.SUBTITLE -> null
}

/** 工作的狀態晶片（清單的卡片和逐句內容頁共用）。 */
@Composable
internal fun JobStatusChip(job: VideoJob, modifier: Modifier = Modifier) {
    val cooling = job.phase.running && job.heatLevel == HeatLevel.STOP
    val (kind, text) = when (job.phase) {
        VideoJobPhase.QUEUED -> StatusKind.IDLE to "排隊中"
        // 太熱停下來時不轉圈：它真的沒在動
        VideoJobPhase.RECOGNIZING -> if (cooling) StatusKind.IDLE to "降溫中" else StatusKind.BUSY to if (job.kind.imported) "讀取中" else "辨識中"
        VideoJobPhase.TRANSLATING -> if (cooling) StatusKind.IDLE to "降溫中" else StatusKind.BUSY to "翻譯中"
        VideoJobPhase.SAVING -> StatusKind.BUSY to "存檔中"
        VideoJobPhase.PAUSED -> StatusKind.IDLE to "已暫停"
        VideoJobPhase.DONE -> StatusKind.DONE to "完成"
        VideoJobPhase.FAILED -> StatusKind.ERROR to "失敗"
        VideoJobPhase.CANCELLED -> StatusKind.IDLE to "已取消"
    }
    StatusChip(kind, text, modifier)
}

/**
 * 一部影片的工作卡片。
 *
 * - 排隊中：一行（檔名、第幾部、〔取消〕）。
 * - 其他：狀態晶片、檔名、最想知道的一行（處理中是還要多久）；下面依狀態是暫停的原因、失敗的原因＋〔重試〕、存在哪裡。
 * - 展開（[expanded]；正在處理的那一部預設展開）：步驟條、時間軸，處理中再加溫度和電量的量表、剛翻好的一句；
 *   專業模式最下面多一塊「詳細」。收起來時沒做完的只留一條時間軸。
 *
 * [pro]：專業模式才有「換模型重翻」「對照」和模型名稱。[queuePosition]：排隊中的是第幾部。
 * [npuHint]：過熱放慢時要不要多一句「開啟 NPU 加速可以比較不燙」（還沒檢測過、手機可能支援才給 true）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoJobCard(
    job: VideoJob,
    modifier: Modifier = Modifier,
    pro: Boolean = isProMode(),
    queuePosition: Int? = null,
    npuHint: Boolean = false,
    heatLimits: HeatLimits = HeatLimits.STANDARD,
    expanded: Boolean = job.phase.running,
    onExpand: (Boolean) -> Unit = {},
    actions: JobActions = JobActions(),
) {
    val scheme = MaterialTheme.colorScheme
    val small = MaterialTheme.typography.bodySmall
    val hasContent = job.recognizedCount > 0
    val phase = job.phase

    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerLow) {
        if (phase == VideoJobPhase.QUEUED) {
            // 排隊中的只有一件事能做，一行就夠
            Row(Modifier.padding(start = 16.dp, end = 4.dp).heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(job.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitleLine(job, queuePosition), style = small, color = scheme.onSurfaceVariant)
                }
                TextButton(onClick = actions.onCancel, Modifier.padding(end = 4.dp)) { Text("取消") }
            }
            return@Surface
        }

        Column(
            Modifier
                .clickable(enabled = hasContent, onClickLabel = "看全部內容", role = Role.Button, onClick = actions.onOpen)
                .padding(bottom = 12.dp),
        ) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                JobStatusChip(job)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { onExpand(!expanded) }) {
                    Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (expanded) "收起進度" else "展開進度")
                }
                JobMenu(job, pro, actions)
            }

            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(job.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(subtitleLine(job), style = small, color = if (phase == VideoJobPhase.FAILED) scheme.error else scheme.onSurfaceVariant)
                }

                // 做到哪裡
                if (expanded) {
                    StepBar(steps(job))
                    TimelineBar(timeline(job), job.durationMs, imported = job.kind.imported)
                } else if (phase != VideoJobPhase.DONE) {
                    TimelineBar(timeline(job), job.durationMs, legend = false, imported = job.kind.imported)
                }

                // 為什麼變慢：溫度和電量
                if (phase.running && expanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val slowed = job.heatLevel != null && job.heatLevel != HeatLevel.COOL
                        HeatGauge(
                            job.heatLevel, job.batteryC, charging = job.charging, limits = heatLimits,
                            footer = if (npuHint && slowed) ({ NpuHint(actions.onNpuCheck) }) else null,
                        )
                        BatteryGauge(job.batteryPercent, job.charging)
                    }
                } else if (phase.running) {
                    // 收起來時，變慢的原因也要看得到
                    heatAdvice(job.heatLevel, job.charging)?.let { Text(it, style = small, color = MaterialTheme.extended.warning) }
                }

                when (phase) {
                    VideoJobPhase.PAUSED -> PauseNote(job)
                    VideoJobPhase.FAILED -> FailureCard(job.error ?: "處理到一半停下來了。", retryLabel = resumeLabel(job), onRetry = actions.onResume)
                    VideoJobPhase.CANCELLED -> job.error?.let { Text(it, style = small, color = scheme.onSurfaceVariant) }
                    else -> {}
                }

                // 做好的字幕檔在哪裡（重翻失敗的句子時被取消或又失敗了：原本做好的字幕檔還在，照樣可以拿）
                if (phase == VideoJobPhase.DONE || job.outputs.isNotEmpty()) {
                    val where = job.outputs.filter { !it.extra }.mapNotNull { it.exportedPath }.distinct()
                    val extra = job.outputs.count { it.extra }
                    val lines = listOfNotNull(
                        if (where.isNotEmpty()) "存在：${where.joinToString("、")}" else null,
                        if (extra > 0) "另外多存了 $extra 個檔" else null,
                        if (expanded && !phase.running) heatSummary(job) else null,
                    )
                    if (lines.isNotEmpty()) Text(lines.joinToString("\n"), style = small, color = scheme.onSurfaceVariant)
                }
                job.note?.let { Text(it, style = small, color = scheme.onSurfaceVariant) }

                // 最新的一句：看得到它真的在動，也能順便確認辨識和翻譯的品質
                if (phase.running && expanded) JobPreview(job)

                if (expanded) VideoJobDetail(job)

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        phase.running -> {
                            FilledTonalButton(onClick = actions.onPause) {
                                Icon(Icons.Outlined.Pause, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("暫停")
                            }
                            if (hasContent) TextButton(onClick = actions.onOpen) { Text("看內容") }
                        }
                        phase == VideoJobPhase.DONE -> {
                            if (hasContent) FilledTonalButton(onClick = actions.onOpen) { Text("看內容") }
                            if (job.canExport) OutlinedButton(onClick = actions.onExport) { Text("匯出") }
                            if (pro && job.versions.isNotEmpty()) OutlinedButton(onClick = actions.onCompare) { Text("對照") }
                            if (job.outputs.isNotEmpty()) watchLabel(job.kind)?.let { OutlinedButton(onClick = actions.onWatch) { Text(it) } }
                            if (job.canResume) OutlinedButton(onClick = actions.onResume) { Text(resumeLabel(job)) }
                        }
                        else -> {
                            // 還沒做完的，最要緊的是接著做（失敗的那一顆「重試」在原因旁邊）
                            if (job.canResume && phase != VideoJobPhase.FAILED) Button(onClick = actions.onResume) { Text(resumeLabel(job)) }
                            if (hasContent) OutlinedButton(onClick = actions.onOpen) { Text("看內容") }
                            if (job.canExport) OutlinedButton(onClick = actions.onExport) { Text("匯出") }
                            if (pro && job.versions.isNotEmpty()) OutlinedButton(onClick = actions.onCompare) { Text("對照") }
                            if (job.outputs.isNotEmpty()) watchLabel(job.kind)?.let { OutlinedButton(onClick = actions.onWatch) { Text(it) } }
                        }
                    }
                }
            }
        }
    }
}

/** 已暫停的原因和下一步：使用者自己按的、電量低、還是要重新開啟 App。圖示也跟著原因換。 */
@Composable
private fun PauseNote(job: VideoJob) {
    val scheme = MaterialTheme.colorScheme
    val warn = job.pauseReason == PauseReason.BATTERY || job.pauseReason == PauseReason.RESTART
    val tint = if (warn) MaterialTheme.extended.warning else scheme.onSurfaceVariant
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val icon = when (job.pauseReason) {
            PauseReason.BATTERY -> Icons.Outlined.BatteryAlert
            PauseReason.RESTART -> Icons.Outlined.RestartAlt
            else -> Icons.Outlined.PauseCircle
        }
        Icon(icon, null, Modifier.padding(top = 2.dp).size(18.dp), tint = tint)
        Text(pauseText(job), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
    }
}

/** 過熱放慢時、還沒檢測過 NPU 的人才看得到的一句（設計規格 S10「引導」）。處理影片時不能檢測，所以先說要暫停。 */
@Composable
private fun NpuHint(onCheck: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "開啟 NPU 加速可以比較不燙。要先做一次檢測（檢測時要先暫停）。",
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        TextButton(onClick = onCheck) { Text("去檢測") }
    }
}

/** 剛翻好的一句（還沒有翻好的就放剛辨識到的）。 */
@Composable
private fun JobPreview(job: VideoJob) {
    val scheme = MaterialTheme.colorScheme
    val line = job.preview.lastOrNull { it.translation.isNotBlank() } ?: job.preview.lastOrNull() ?: return
    val translated = line.translation.isNotBlank()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HorizontalDivider(Modifier.padding(bottom = 6.dp), color = scheme.outlineVariant)
        Text(
            // 文件沒有時間（那個數字只是順序）
            if (job.kind == JobKind.DOCUMENT) "剛翻好的" else (if (translated) "剛翻好的" else "剛辨識到的") + "・${clock(line.startMs)}",
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant,
        )
        Text(
            line.source,
            style = MaterialTheme.typography.bodySmall.forLang(job.options.from),
            color = scheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (translated) {
            Text(line.translation, style = MaterialTheme.typography.bodyLarge.forLang(job.options.to), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * 專業模式的「詳細」（設計規格 S14）：每個步驟的模型和運算位置、速度、因為溫度放慢和暫停了幾次多久、失敗在哪一段哪一步，
 * 下面是這個工作自己的紀錄，可以整段複製。簡易模式（或關掉「在各頁顯示除錯資訊」）什麼都不畫。
 */
@Composable
internal fun VideoJobDetail(job: VideoJob, modifier: Modifier = Modifier) {
    if (!showsDebug()) return
    val clipboard = LocalClipboardManager.current
    val messenger = LocalMessenger.current
    val scheme = MaterialTheme.colorScheme
    var all by rememberSaveable(job.id) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        HorizontalDivider(color = scheme.outlineVariant)
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("詳細", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
            TextButton(onClick = {
                clipboard.setText(AnnotatedString(jobReport(job)))
                messenger.show("已複製這個工作的紀錄")
            }) { Text("複製紀錄") }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            detailLines(job).forEach { DebugLine(it, maxLines = 3) }
            if (job.log.isNotEmpty()) {
                DebugLine("── 紀錄（${job.log.size} 行）──", Modifier.padding(top = 4.dp))
                (if (all) job.log else job.log.takeLast(RECENT_LOG_LINES)).forEach { DebugLine(it, maxLines = 4) }
            }
        }
        if (job.log.size > RECENT_LOG_LINES) {
            TextButton(onClick = { all = !all }) { Text(if (all) "只看最近 $RECENT_LOG_LINES 行" else "看全部 ${job.log.size} 行") }
        }
    }
}

private const val RECENT_LOG_LINES = 5

/** 卡片右上角的選單：比較少用、或是做了不能反悔的動作。 */
@Composable
private fun JobMenu(job: VideoJob, pro: Boolean, actions: JobActions) {
    var open by remember { mutableStateOf(false) }
    val close = { open = false }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, "更多動作") }
        DropdownMenu(expanded = open, onDismissRequest = close) {
            if (job.phase.active) {
                // 已經辨識、翻譯好的會留著，之後可以按「繼續」
                MenuItem("取消這${job.kind.text.unit}${job.kind.text.item}", Icons.Outlined.Close, close, actions.onCancel)
            } else {
                if (job.outputs.isNotEmpty()) MenuItem("分享${job.kind.text.result}", Icons.Outlined.Share, close, actions.onShare)
                if (pro && job.canRetranslate) MenuItem("換模型重翻", Icons.Outlined.Translate, close, actions.onRetranslate)
                if (pro && job.versions.isNotEmpty()) MenuItem("對照譯文", Icons.AutoMirrored.Outlined.CompareArrows, close, actions.onCompare)
                MenuItem("移除", Icons.Outlined.Delete, close, actions.onRemove)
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
