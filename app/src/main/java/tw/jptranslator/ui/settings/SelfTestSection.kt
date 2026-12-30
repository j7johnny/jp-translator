package tw.jptranslator.ui.settings

import tw.jptranslator.ui.components.display
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.selftest.SelfTest
import tw.jptranslator.engine.selftest.SelfTestCase
import tw.jptranslator.engine.selftest.SelfTestRun
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.theme.forLang
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 「之前的結果」最多列幾次。 */
private const val HISTORY_SHOWN = 6

/**
 * 「診斷與實驗」裡的「自我測試」：用 App 自己畫的幾張固定畫面跑一次目前的文字辨識和翻譯，
 * 看讀對了多少、每個階段花多久、翻出來的樣子，並和上次比較。
 * 上面一張是說明和動作；跑過之後下面多一張「自我測試結果」：總結、每張畫面一列（點開看翻好的樣子）、之前的結果。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SelfTestSection() {
    val g = App.graph
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val st by g.selfTest.state.collectAsState()
    val videoBusy by VideoSubtitleBus.running.collectAsState()
    val run = st.latest
    // 點開的那張測試畫面（記 id：再測一次之後，面板裡的內容會跟著換成新的結果）
    var openCase by rememberSaveable { mutableStateOf<String?>(null) }
    var showHistory by rememberSaveable { mutableStateOf(false) }

    SettingsGroup("自我測試", footer = "大約半分鐘到兩分鐘。每次更新後跑一次，就能和上次比較。") {
        GroupIntro(
            "用 App 自己畫的幾張固定畫面（App 畫面、漫畫直排對話框、招牌、影片字幕），跑一次目前的文字辨識和翻譯：" +
                "讀對了多少、每個階段花多久、翻出來的樣子。",
        )
        if (videoBusy) Banner(VideoSubtitleBus.BUSY_MESSAGE, GroupContent, tone = Tone.WARNING)
        RunActions(
            running = st.running,
            startLabel = if (run == null) "開始自我測試" else "再測一次",
            onStart = { g.selfTest.start() },
            onCancel = { g.selfTest.cancel() },
            enabled = !videoBusy,
            onCopy = run?.let {
                {
                    copyToClipboard(context, "自我測試", SelfTest.report(it, st.previous))
                    messenger.show("已複製，可以貼給開發者看")
                }
            },
        )
        if (st.running) RunProgress(st.step, if (st.total == 0) 0f else st.done.toFloat() / st.total)
        st.error?.let { Banner(it, GroupContent, tone = Tone.ERROR, title = "自我測試沒有完成") }
    }

    if (run != null) {
        SettingsGroup("自我測試結果", footer = "點一張畫面，看翻好的樣子、讀錯的字和每一句譯文。") {
            Summary(run, st.previous)
            HorizontalDivider(Modifier.padding(horizontal = PagePadding, vertical = 4.dp))
            for (c in run.cases) {
                SettingsItem(
                    c.title,
                    body = if (c.error != null) "失敗" else
                        "${SelfTest.pct(c.accuracy)}・辨識 ${seconds(c.ocrMs)}・翻譯 ${seconds(c.translateMs)}",
                    onClick = { openCase = c.id },
                )
            }
            // 只有這一次的話沒有東西可以比，不用列
            if (st.history.size > 1) {
                HorizontalDivider(Modifier.padding(horizontal = PagePadding, vertical = 4.dp))
                SettingsItem(
                    "之前的結果",
                    value = "最近 ${st.history.size.coerceAtMost(HISTORY_SHOWN)} 次",
                    onClick = { showHistory = true },
                )
            }
        }
    }

    run?.cases?.firstOrNull { it.id == openCase }?.let { c ->
        ModalBottomSheet(onDismissRequest = { openCase = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            SelfTestCaseContent(
                c,
                // 圖只留在記憶體裡，可能已經被回收（再測一次時）
                image = st.images[c.id]?.takeIf { !it.isRecycled },
                previous = st.previous?.cases?.firstOrNull { it.id == c.id },
            )
        }
    }
    if (showHistory) {
        ModalBottomSheet(onDismissRequest = { showHistory = false }) {
            SelfTestHistoryContent(st.history.reversed().take(HISTORY_SHOWN))
        }
    }
}

/** 這一次的總結，和上次比。 */
@Composable
private fun Summary(run: SelfTestRun, previous: SelfTestRun?) {
    ValueRow("時間", "${time(run.at)}・v${run.version}", Modifier.padding(top = 4.dp))
    ValueRow("文字辨識", run.ocrEngine)
    ValueRow("翻譯", run.translator)
    HorizontalDivider(Modifier.padding(horizontal = PagePadding, vertical = 4.dp))
    ValueRow("辨識正確率", SelfTest.pct(run.accuracy), note = previous?.let { compareHigher(run.accuracy, it.accuracy) }, strong = true)
    ValueRow("辨識時間", "${run.ocrMs} 毫秒", note = previous?.let { compareFaster(run.ocrMs, it.ocrMs) }, strong = true)
    ValueRow(
        "翻譯時間",
        "${run.sentences} 句 ${seconds(run.translateMs)}" + if (run.failures > 0) "（${run.failures} 句失敗）" else "",
        note = previous?.let { compareFaster(run.translateMs, it.translateMs) },
        strong = true,
        valueColor = if (run.failures > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
    ValueRow("載入、暖機", seconds(run.warmupMs), strong = true)
}

/**
 * 一張測試畫面的細節（放在面板裡）：數字和上次比、翻好的樣子、讀錯的字、每一句譯文。
 * [image] 是翻好的畫面，只在這次開 App 跑過才有。
 */
@Composable
internal fun SelfTestCaseContent(c: SelfTestCase, image: Bitmap?, previous: SelfTestCase?) {
    val scheme = MaterialTheme.colorScheme
    // 沒有可以比的上一次（或上一次這張失敗）就不顯示「上次」
    val before = previous?.takeIf { it.error == null }
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(c.title, Modifier.padding(horizontal = PagePadding), style = MaterialTheme.typography.titleLarge.display(c.title))
        if (c.error != null) {
            Banner(c.error, Modifier.padding(horizontal = PagePadding), tone = Tone.ERROR, title = "這張畫面沒有測完")
            return@Column
        }
        Column {
            ValueRow("辨識正確率", SelfTest.pct(c.accuracy), note = before?.let { "上次 ${SelfTest.pct(it.accuracy)}" }, strong = true)
            ValueRow("辨識時間", "${c.ocrMs} 毫秒", note = before?.let { "上次 ${it.ocrMs} 毫秒" }, strong = true)
            ValueRow(
                "翻譯時間",
                "${c.lines.size} 句 ${seconds(c.translateMs)}",
                note = before?.let { "上次 ${it.lines.size} 句 ${seconds(it.translateMs)}" },
                strong = true,
            )
        }
        if (image != null) {
            Image(
                image.asImageBitmap(),
                "${c.title}翻好的樣子",
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PagePadding)
                    .clip(MaterialTheme.shapes.medium),
                contentScale = ContentScale.FillWidth,
            )
        }
        // 測試畫面固定是日文翻中文（SelfTest 裡就是這樣跑的），字形照這兩種語言顯示
        val wrong = c.matches.filter { it.accuracy < 1f }
        if (wrong.isNotEmpty()) {
            SectionHeader("讀錯的字", Modifier.padding(top = 8.dp))
            for (m in wrong) {
                Text(
                    "${m.expected} → ${m.read.ifEmpty { "（沒讀到）" }}",
                    Modifier.padding(horizontal = PagePadding),
                    style = MaterialTheme.typography.bodyMedium.forLang(Lang.JA),
                )
            }
        }
        if (c.lines.isNotEmpty()) {
            SectionHeader("譯文", Modifier.padding(top = 8.dp))
            for (l in c.lines) {
                Row(Modifier.fillMaxWidth().padding(horizontal = PagePadding)) {
                    Column(Modifier.weight(1f)) {
                        Text(l.source, style = MaterialTheme.typography.bodySmall.forLang(Lang.JA), color = scheme.onSurfaceVariant)
                        Text(
                            l.error?.let { "失敗：$it" } ?: l.target,
                            style = MaterialTheme.typography.bodyMedium.forLang(Lang.ZH),
                            color = if (l.error != null) scheme.error else scheme.onSurface,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text("${l.ms} 毫秒", style = MaterialTheme.typography.labelMedium.tabular, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** 之前幾次的結果（放在面板裡）：一次一列，新的在上面。 */
@Composable
internal fun SelfTestHistoryContent(runs: List<SelfTestRun>) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PagePadding)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("之前的結果", style = MaterialTheme.typography.titleLarge.display("之前的結果"))
        Row {
            Spacer(Modifier.weight(1f))
            HistoryCell("正確率", 56, header = true)
            HistoryCell("辨識", 80, header = true)
            HistoryCell("翻譯", 72, header = true)
        }
        for (r in runs) {
            Row {
                Column(Modifier.weight(1f)) {
                    Text(time(r.at), style = MaterialTheme.typography.bodyMedium.tabular)
                    Text("v${r.version}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HistoryCell(SelfTest.pct(r.accuracy), 56)
                HistoryCell("${r.ocrMs} 毫秒", 80)
                HistoryCell(seconds(r.translateMs), 72)
            }
        }
    }
}

@Composable
private fun HistoryCell(text: String, width: Int, header: Boolean = false) {
    Text(
        text,
        Modifier.width(width.dp),
        style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium.tabular,
        color = if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.End,
    )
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
