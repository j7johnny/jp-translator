package tw.jptranslator.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.engine.experiment.BusyLoad
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.translate.BenchState
import tw.jptranslator.engine.translate.Benchmark
import tw.jptranslator.engine.translate.PageCompare
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.common.Button
import tw.jptranslator.ui.common.OutlinedButton
import tw.jptranslator.ui.common.TextButton
import tw.jptranslator.ui.theme.styleShape
import tw.jptranslator.ui.theme.InkRule
import tw.jptranslator.ui.theme.Seal
import tw.jptranslator.ui.theme.plain

/** 設定裡的「測速」：在這支手機上實測幾種組合，找出本地翻譯模型最快的設定。 */
@Composable
internal fun SpeedTestSection() {
    val g = App.graph
    val context = LocalContext.current
    val videoBusy by VideoSubtitleBus.running.collectAsState()
    val bench by g.benchmark.state.collectAsState()
    val s by g.settings.state.collectAsState()
    val scheme = MaterialTheme.colorScheme

    Section("測速") {
        if (videoBusy) Text(VideoSubtitleBus.BUSY_MESSAGE, style = MaterialTheme.typography.bodyMedium, color = scheme.error)
        Text(
            "在這支手機上實測本地翻譯模型：試幾種「執行緒 × 同時翻幾句」的組合，找出最快的，" +
                "最後再比較翻整頁時 CPU 和 NPU 哪個快（相機、螢幕翻譯用）。大約 1～3 分鐘，測的時候手機會變熱，其他翻譯會排在後面等。",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )

        if (bench.running) {
            val done = bench.rows.size
            val cur = bench.current
            Text(
                if (bench.comparing) "最後一步：翻整頁，比較 CPU 和 NPU"
                else "第 ${(done + 1).coerceAtMost(bench.total)}／${bench.total} 組" +
                    (cur?.let { "：CPU・執行緒 ${it.threads}・同時 ${it.parallel} 句" } ?: ""),
                style = MaterialTheme.typography.bodyMedium.plain(),
            )
            LinearProgressIndicator(
                progress = { if (bench.total == 0) 0f else done.toFloat() / bench.total },
                modifier = Modifier.fillMaxWidth(),
                strokeCap = StrokeCap.Butt,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }

        bench.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.error) }

        if (bench.rows.isNotEmpty()) {
            if (bench.model.isNotBlank()) {
                Text("模型：${bench.model}", style = MaterialTheme.typography.labelMedium.plain(), color = scheme.onSurfaceVariant)
            }
            SpeedTable(bench)
            bench.page?.let { PageCompareView(it) }
            if (!bench.running) SpeedSummary(bench, s)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (bench.running) {
                OutlinedButton(onClick = { g.benchmark.cancel() }) { Text("停止") }
            } else {
                Button(onClick = { g.benchmark.start() }, enabled = !videoBusy) { Text(if (bench.rows.isEmpty()) "開始測速" else "再測一次") }
                if (bench.rows.isNotEmpty()) {
                    TextButton(onClick = { copy(context, bench.report()) }) { Text("複製結果") }
                }
            }
        }
    }
}

@Composable
private fun SpeedTable(bench: BenchState) {
    val scheme = MaterialTheme.colorScheme
    val best = bench.best
    val top = best?.speed?.takeIf { it > 0 } ?: 1.0
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        bench.rows.forEach { row ->
            val isBest = !bench.running && row == best
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "執行緒 ${row.threads}・同時 ${row.parallel} 句",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium.plain(),
                        fontWeight = if (isBest) FontWeight.SemiBold else FontWeight.Normal,
                    )
                    if (isBest) {
                        Seal("建議", style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (row.perf != null) "${"%.1f".format(row.speed)} tok/s" else "失敗",
                        style = MaterialTheme.typography.bodyMedium.plain(),
                        fontWeight = if (isBest) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (row.perf == null) scheme.error else scheme.onSurface,
                    )
                }
                // 一條墨色的橫條，長度是相對最快那組的比例
                Row(
                    Modifier
                        .padding(top = 3.dp)
                        .fillMaxWidth()
                        .clip(styleShape(1.dp))
                        .background(scheme.surfaceContainerHighest),
                ) {
                    Spacer(
                        Modifier
                            .fillMaxWidth((row.speed / top).toFloat().coerceIn(0f, 1f))
                            .background(if (isBest) scheme.tertiary else scheme.primary)
                            .padding(vertical = 2.dp),
                    )
                }
                if (row.perf == null && !row.error.isNullOrBlank()) {
                    Text(row.error, style = MaterialTheme.typography.labelSmall.plain(), color = scheme.error)
                }
            }
        }
    }
}

@Composable
private fun SpeedSummary(bench: BenchState, settings: Settings) {
    val g = App.graph
    val scheme = MaterialTheme.colorScheme
    val best = bench.best ?: return
    InkRule()
    val single = bench.bestSingle
    val gain = if (single != null && single.speed > 0) best.speed / single.speed else 0.0
    Text(
        buildString {
            append("CPU 建議的組合：執行緒 ${best.threads}・同時 ${best.parallel} 句")
            if (best.parallel > 1 && gain >= 1.05) append("，整頁翻完大約是一句一句翻的 ${"%.1f".format(gain)} 倍快")
            append("。")
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    val applied = Benchmark.applied(settings, best, bench.page?.winner) == settings
    if (applied) {
        Text("目前就是用這個組合。", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "目前設定：執行緒 ${settings.llmThreads}・同時 ${settings.llmParallel} 句；" +
                    "相機 ${where(settings, UseCase.CAMERA)}、螢幕 ${where(settings, UseCase.SCREEN)}",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall.plain(),
                color = scheme.onSurfaceVariant,
            )
            Button(onClick = { g.benchmark.applyBest() }) { Text("套用測出來的設定") }
        }
    }
}

private fun where(s: Settings, u: UseCase) = (s.pinnedDevice(u) ?: Recommended.llmDevice(u)).label

/** 翻整頁：CPU（同時翻好幾句）和 NPU（一句一句翻）的比較。 */
@Composable
private fun PageCompareView(p: PageCompare) {
    val scheme = MaterialTheme.colorScheme
    InkRule()
    Text("翻整頁 ${p.sentences} 句（相機、螢幕翻譯）", style = MaterialTheme.typography.labelLarge)
    if (p.error != null) {
        Text("NPU 不能比較：${p.error}。相機、螢幕會自動用 CPU。", style = MaterialTheme.typography.bodySmall, color = scheme.error)
        return
    }
    for ((name, ms, first) in listOf(
        Triple("CPU・同時 ${p.parallel} 句", p.cpuMs, p.cpuFirstMs),
        Triple("NPU・一次 1 句", p.npuMs, p.npuFirstMs),
    )) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.plain())
            Text("整頁 ${Benchmark.sec(ms)}・第一句 ${Benchmark.sec(first)}", style = MaterialTheme.typography.bodyMedium.plain())
        }
    }
    Text(
        "相機、螢幕建議用 ${p.winner?.label}。量的時候放了 ${BusyLoad.THREADS} 條執行緒假裝手機在忙，因為實際用的時候 CPU 還要播影片、跑遊戲；" +
            "所以這裡的 CPU 會比上面慢很多。",
        style = MaterialTheme.typography.bodySmall,
        color = scheme.onSurfaceVariant,
    )
}

private fun copy(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("測速結果", text))
    Toast.makeText(context, "已複製，可以貼給開發者看", Toast.LENGTH_SHORT).show()
}
