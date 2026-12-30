package tw.jptranslator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import tw.jptranslator.ui.components.FilledTonalButton
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.experiment.BusyLoad
import tw.jptranslator.engine.translate.BenchState
import tw.jptranslator.engine.translate.Benchmark
import tw.jptranslator.engine.translate.PageCompare
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.theme.extended

/**
 * 「診斷與實驗」裡的「測速」：在這支手機上實測幾種組合，找出本機翻譯模型最快的設定。
 * 上面一張是說明和動作，跑出結果後下面多一張「測速結果」。
 */
@Composable
internal fun SpeedTestSection() {
    val g = App.graph
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val videoBusy by VideoSubtitleBus.running.collectAsState()
    val bench by g.benchmark.state.collectAsState()
    val s by g.settings.state.collectAsState()
    val pro = isProMode()

    SettingsGroup("測速", footer = "大約 1～3 分鐘。測的時候手機會變熱，其他翻譯會排在後面等。") {
        GroupIntro(
            (if (pro) "實測本機翻譯模型用哪一組「執行緒 × 同時翻幾句」最快" else "實測這支手機翻譯時用幾個處理器核心、一次翻幾句最快") +
                // 沒有 NPU 執行環境的版本不會做最後那一步
                if (g.llmBackend.npuBundled) "，最後再比較翻整頁時 CPU 和 NPU 哪個快（相機、螢幕翻譯用）。" else "。",
        )
        if (videoBusy) Banner(VideoSubtitleBus.BUSY_MESSAGE, GroupContent, tone = Tone.WARNING)
        RunActions(
            running = bench.running,
            startLabel = if (bench.rows.isEmpty()) "開始測速" else "再測一次",
            onStart = { g.benchmark.start() },
            onCancel = {
                g.benchmark.cancel()
                // 停不是馬上停：正在跑的那一組跑完才會停，說一聲才不會以為沒按到
                messenger.show("正在跑的這一組跑完就會停")
            },
            enabled = !videoBusy,
            onCopy = if (bench.rows.isNotEmpty()) {
                {
                    copyToClipboard(context, "測速結果", bench.report())
                    messenger.show("已複製，可以貼給開發者看")
                }
            } else {
                null
            },
        )
        if (bench.running) {
            val done = bench.rows.size
            val cur = bench.current
            RunProgress(
                if (bench.comparing) {
                    "最後一步：翻整頁，比較 CPU 和 NPU"
                } else {
                    "第 ${(done + 1).coerceAtMost(bench.total)}／${bench.total} 組" +
                        (cur?.let { "：" + (if (pro) "CPU・" else "") + comboWords(it.threads, it.parallel, pro) } ?: "")
                },
                if (bench.total == 0) 0f else done.toFloat() / bench.total,
            )
        }
        bench.error?.let { Banner(it, GroupContent, tone = Tone.ERROR, title = "測速沒有完成") }
    }

    if (bench.rows.isNotEmpty()) {
        SettingsGroup("測速結果") {
            // 用哪個模型測的是名稱：專業模式才寫
            if (pro && bench.model.isNotBlank()) ValueRow("模型", bench.model, Modifier.padding(top = 4.dp))
            SpeedTable(bench)
            bench.page?.let {
                GroupDivider()
                PageCompareView(it)
            }
            if (!bench.running) SpeedSummary(bench, s)
        }
    }
}

/** 區塊裡兩段結果之間的線。 */
@Composable
private fun GroupDivider() {
    HorizontalDivider(Modifier.padding(horizontal = PagePadding, vertical = 4.dp))
}

/** 每一組一列：組合、速度，下面一條相對最快那組的長條。建議的那一組有標記。 */
@Composable
private fun SpeedTable(bench: BenchState) {
    val scheme = MaterialTheme.colorScheme
    val pro = isProMode()
    val best = bench.best
    val top = best?.speed?.takeIf { it > 0 } ?: 1.0
    Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        bench.rows.forEach { row ->
            // 還在跑的時候「最快」會一直變，跑完才標建議
            val isBest = !bench.running && row == best
            val weight = if (isBest) FontWeight.SemiBold else null
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        comboWords(row.threads, row.parallel, pro),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        fontWeight = weight,
                    )
                    if (isBest) StatusChip(StatusKind.DONE, "建議")
                    Text(
                        when {
                            row.perf == null -> "失敗"
                            pro -> "${"%.1f".format(row.speed)} tok/s"
                            // 簡易模式不用「tok/s」：寫成是最快那一組的幾成
                            else -> "${(row.speed / top * 100).toInt().coerceIn(0, 100)}%"
                        },
                        style = MaterialTheme.typography.bodyMedium.tabular,
                        fontWeight = weight,
                        color = if (row.perf == null) scheme.error else scheme.onSurface,
                    )
                }
                LinearProgressIndicator(
                    progress = { (row.speed / top).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = if (isBest) MaterialTheme.extended.success else scheme.primary,
                    trackColor = scheme.surfaceContainerHighest,
                    gapSize = 0.dp,
                    // 這是比較用的長條，不是進度：尾端不要那個小圓點
                    drawStopIndicator = {},
                )
                if (row.perf == null && !row.error.isNullOrBlank()) HelpText(row.error, color = scheme.error)
            }
        }
    }
}

/** 建議的組合，和「套用」。 */
@Composable
private fun SpeedSummary(bench: BenchState, settings: Settings) {
    val g = App.graph
    val messenger = LocalMessenger.current
    val best = bench.best ?: return
    val pro = isProMode()
    val single = bench.bestSingle
    val gain = if (single != null && single.speed > 0) best.speed / single.speed else 0.0
    GroupDivider()
    Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            buildString {
                append(if (pro) "CPU 建議的組合：" else "建議：").append(comboWords(best.threads, best.parallel, pro))
                if (best.parallel > 1 && gain >= 1.05) append("，整頁翻完大約是一句一句翻的 ${"%.1f".format(gain)} 倍快")
                append("。")
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        val applied = Benchmark.applied(settings, best, bench.page?.winner) == settings
        if (applied) {
            HelpText("目前就是用這個組合。")
        } else {
            HelpText(
                "目前設定：" + comboWords(settings.llmThreads, settings.llmParallel, pro) +
                    if (pro) "；相機 ${where(settings, UseCase.CAMERA)}、螢幕 ${where(settings, UseCase.SCREEN)}" else "",
            )
            FilledTonalButton(
                onClick = {
                    g.benchmark.applyBest()
                    messenger.show("已套用，下次翻譯時生效")
                },
                Modifier.align(Alignment.End),
            ) { Text("套用測出來的設定") }
        }
    }
}

private fun where(s: Settings, u: UseCase) = if (!s.npuAllowed(u)) LlmDevice.CPU.label else (s.pinnedDevice(u) ?: Recommended.llmDevice(u)).label

/** 翻整頁：CPU（同時翻好幾句）和 NPU（一句一句翻）的比較。 */
@Composable
private fun PageCompareView(p: PageCompare) {
    val scheme = MaterialTheme.colorScheme
    val pro = isProMode()
    Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("翻整頁 ${p.sentences} 句（相機、螢幕翻譯）", style = MaterialTheme.typography.titleSmall)
        if (p.error != null) {
            HelpText("NPU 不能比較：${p.error}。相機、螢幕會自動用 CPU。", color = scheme.error)
        } else {
            // 兩欄數字各自靠右對齊，比「整頁 x 秒・第一句 y 秒」擠成一串好讀，360dp 寬也放得下
            Row {
                Spacer(Modifier.weight(1f))
                NumberCell("整頁", header = true)
                NumberCell("第一句", header = true)
            }
            for ((name, ms, first) in listOf(
                Triple(if (pro) "CPU・同時 ${p.parallel} 句" else "CPU・一次 ${p.parallel} 句", p.cpuMs, p.cpuFirstMs),
                Triple("NPU・一次 1 句", p.npuMs, p.npuFirstMs),
            )) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.tabular)
                    NumberCell(Benchmark.sec(ms))
                    NumberCell(Benchmark.sec(first))
                }
            }
            HelpText(
                (p.winner?.let { "相機、螢幕建議用 ${it.label}。" } ?: "") +
                    (if (pro) "量的時候放了 ${BusyLoad.THREADS} 條執行緒假裝手機在忙" else "量的時候故意讓手機同時忙別的事") +
                    "，因為實際用的時候 CPU 還要播影片、跑遊戲；" +
                    "所以這裡的 CPU 會比上面慢很多。",
                Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** 表格裡靠右的一格數字（或欄位名稱）。 */
@Composable
private fun NumberCell(text: String, header: Boolean = false) {
    Text(
        text,
        Modifier.width(72.dp),
        style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium.tabular,
        color = if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.End,
    )
}
