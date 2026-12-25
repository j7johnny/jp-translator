package tw.jptranslator.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.App
import tw.jptranslator.engine.selftest.SelfTest
import tw.jptranslator.engine.selftest.SelfTestCase
import tw.jptranslator.engine.selftest.SelfTestRun
import tw.jptranslator.ui.common.Button
import tw.jptranslator.ui.common.Foldout
import tw.jptranslator.ui.common.OutlinedButton
import tw.jptranslator.ui.common.TextButton
import tw.jptranslator.ui.theme.InkRule
import tw.jptranslator.ui.theme.plain
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 設定裡的「自我測試」：用 App 自己畫的幾張固定畫面跑一次目前的文字辨識和翻譯，
 * 看讀對了多少、每個階段花多久、翻出來的樣子，並和上次比較。
 */
@Composable
internal fun SelfTestSection() {
    val g = App.graph
    val context = LocalContext.current
    val st by g.selfTest.state.collectAsState()
    val videoBusy by VideoSubtitleBus.running.collectAsState()
    val scheme = MaterialTheme.colorScheme

    Section("自我測試") {
        if (videoBusy) Text(VideoSubtitleBus.BUSY_MESSAGE, style = MaterialTheme.typography.bodyMedium, color = scheme.error)
        Text(
            "用 App 自己畫的幾張固定畫面（App 畫面、漫畫直排對話框、招牌、影片字幕），跑一次目前的文字辨識和翻譯：" +
                "讀對了多少、每個階段花多久、翻出來的樣子。每次更新後跑一次，就能和上次比較。大約半分鐘到兩分鐘。",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )

        if (st.running) {
            Text(st.step, style = MaterialTheme.typography.bodyMedium.plain())
            LinearProgressIndicator(
                progress = { if (st.total == 0) 0f else st.done.toFloat() / st.total },
                modifier = Modifier.fillMaxWidth(),
                strokeCap = StrokeCap.Butt,
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }
        st.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.error) }

        val run = st.latest
        if (run != null) {
            Summary(run, st.previous)
            for (c in run.cases) CaseView(c, st.images[c.id]?.takeIf { !it.isRecycled }, st.previous?.cases?.firstOrNull { it.id == c.id })
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (st.running) {
                OutlinedButton(onClick = { g.selfTest.cancel() }) { Text("停止") }
            } else {
                Button(onClick = { g.selfTest.start() }, enabled = !videoBusy) { Text(if (run == null) "開始自我測試" else "再測一次") }
                if (run != null) {
                    TextButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("自我測試", SelfTest.report(run, st.previous)))
                        Toast.makeText(context, "已複製", Toast.LENGTH_SHORT).show()
                    }) { Text("複製結果") }
                }
            }
        }

        if (st.history.size > 1) {
            InkRule()
            Text("之前的結果", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
            for (r in st.history.reversed().take(6)) {
                Text(
                    "${time(r.at)}・v${r.version}・正確率 ${SelfTest.pct(r.accuracy)}・辨識 ${r.ocrMs} 毫秒・翻譯 ${seconds(r.translateMs)}",
                    style = MaterialTheme.typography.bodySmall.plain(),
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 這一次的總結，和上次比。 */
@Composable
private fun Summary(run: SelfTestRun, previous: SelfTestRun?) {
    val scheme = MaterialTheme.colorScheme
    Text("${time(run.at)}・v${run.version}", style = MaterialTheme.typography.labelMedium.plain(), color = scheme.onSurfaceVariant)
    Text("文字辨識：${run.ocrEngine}", style = MaterialTheme.typography.labelMedium.plain(), color = scheme.onSurfaceVariant)
    Text("翻譯：${run.translator}", style = MaterialTheme.typography.labelMedium.plain(), color = scheme.onSurfaceVariant)
    Metric("辨識正確率", SelfTest.pct(run.accuracy), previous?.let { compareHigher(run.accuracy, it.accuracy) })
    Metric("辨識時間", "${run.ocrMs} 毫秒", previous?.let { compareFaster(run.ocrMs, it.ocrMs) })
    Metric(
        "翻譯",
        "${run.sentences} 句 ${seconds(run.translateMs)}" + if (run.failures > 0) "（${run.failures} 句失敗）" else "",
        previous?.let { compareFaster(run.translateMs, it.translateMs) },
    )
    Metric("載入、暖機", seconds(run.warmupMs), null)
}

@Composable
private fun Metric(label: String, value: String, compare: String?) {
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(92.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium.plain(), fontWeight = FontWeight.SemiBold)
        if (compare != null) Text(compare, style = MaterialTheme.typography.bodySmall.plain(), color = scheme.onSurfaceVariant)
    }
}

/** 一張測試畫面：摺起來只有數字，打開看翻好的樣子、讀錯的字、每一句譯文。 */
@Composable
private fun CaseView(c: SelfTestCase, image: android.graphics.Bitmap?, previous: SelfTestCase?) {
    var open by rememberSaveable(c.id) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val summary = if (c.error != null) "失敗" else
        "${SelfTest.pct(c.accuracy)}・辨識 ${seconds(c.ocrMs)}・翻譯 ${seconds(c.translateMs)}"
    Foldout(c.title, open, { open = !open }, summary = summary) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (c.error != null) {
                Text(c.error, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                return@Column
            }
            if (previous != null && previous.error == null) {
                Text(
                    "上次：${SelfTest.pct(previous.accuracy)}・辨識 ${previous.ocrMs} 毫秒・${previous.lines.size} 句 ${seconds(previous.translateMs)}",
                    style = MaterialTheme.typography.bodySmall.plain(),
                    color = scheme.onSurfaceVariant,
                )
            }
            if (image != null) {
                Image(image.asImageBitmap(), "${c.title}翻好的樣子", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
            }
            val wrong = c.matches.filter { it.accuracy < 1f }
            if (wrong.isNotEmpty()) {
                Text("讀錯的字", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                for (m in wrong) {
                    Text("${m.expected} → ${m.read.ifEmpty { "（沒讀到）" }}", style = MaterialTheme.typography.bodySmall.plain())
                }
            }
            if (c.lines.isNotEmpty()) {
                Text("譯文", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                for (l in c.lines) {
                    Text(
                        "${l.source} → ${l.error?.let { "（失敗：$it）" } ?: l.target}（${l.ms} 毫秒）",
                        style = MaterialTheme.typography.bodySmall.plain(),
                        color = if (l.error != null) scheme.error else scheme.onSurface,
                    )
                }
            }
        }
    }
}

/** 正確率：比上次高還是低。 */
private fun compareHigher(now: Float, before: Float): String {
    val d = ((now - before) * 100).toInt()
    return when {
        d > 0 -> "比上次 +$d%"
        d < 0 -> "比上次 $d%"
        else -> "和上次一樣"
    }
}

/** 時間：比上次快還是慢（差不到 5% 當作一樣）。 */
private fun compareFaster(now: Long, before: Long): String {
    if (before <= 0 || now <= 0) return ""
    val ratio = now.toDouble() / before
    return when {
        ratio <= 0.95 -> "比上次快 ${((1 - ratio) * 100).toInt()}%"
        ratio >= 1.05 -> "比上次慢 ${((ratio - 1) * 100).toInt()}%"
        else -> "和上次差不多"
    }
}

private fun seconds(ms: Long): String = "%.1f 秒".format(ms / 1000.0)

private fun time(at: Long): String = SimpleDateFormat("M/d HH:mm", Locale.TAIWAN).format(Date(at))
