package tw.jptranslator.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.engine.experiment.Experiment
import tw.jptranslator.engine.experiment.Experiments
import tw.jptranslator.engine.ocr.NpuOcr
import tw.jptranslator.ui.common.OutlinedButton
import tw.jptranslator.ui.common.TextButton
import tw.jptranslator.ui.theme.InkRule
import tw.jptranslator.ui.theme.plain

/** 設定裡的「實驗」：還在試的加速做法（可以關掉），和在這支手機上量它們有沒有用的測試。 */
@Composable
internal fun ExperimentSection() {
    val g = App.graph
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by g.settings.state.collectAsState()
    val score by g.earlyStats.score.collectAsState()
    val ex by g.experiments.state.collectAsState()
    val bench by g.benchmark.state.collectAsState()
    val videoBusy by VideoSubtitleBus.running.collectAsState()
    val times by g.asr.times.all.collectAsState()
    val asrName = { id: String -> g.models.spec(id)?.shortName ?: id }
    val scheme = MaterialTheme.colorScheme

    @Composable
    fun Note(text: String) = Text(text, style = MaterialTheme.typography.bodySmall.plain(), color = scheme.onSurfaceVariant)

    fun copy(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("實驗結果", text))
        Toast.makeText(context, "已複製，可以貼給開發者看", Toast.LENGTH_SHORT).show()
    }
    fun timesReport() = "旅日翻譯 ${BuildConfig.VERSION_NAME} 語音辨識的運作時間（平常使用）\n${g.asr.times.report(asrName)}"

    Section("實驗：加速") {
        SwitchRow(
            "停頓時先翻（對話、字幕）", s.earlyTranslate,
            "停頓一下就先開始辨識和翻譯，真的說完時直接用；接著說就馬上停掉、丟掉，不會顯示也不會念出來。只用本地模型時有效。",
        ) { v -> g.settings.update { it.copy(earlyTranslate = v) } }
        if (score.sentences > 0 || score.begun > 0) Note("這次開 App 以來：${score.report()}")
        SwitchRow(
            "CPU 翻譯時的效能提示", s.perfHint,
            "告訴系統正在趕工，不要太早降速。只影響 CPU 上的翻譯。",
        ) { v -> g.settings.update { it.copy(perfHint = v) } }
        g.ocr.npu?.let { npu ->
            val st by npu.status.collectAsState()
            SwitchRow(
                "文字辨識用 NPU（相機、螢幕）", s.ocrNpu,
                "PP-OCRv6 漫畫版放到 NPU 上算，手機實測快約 2.6 倍。NPU 正在翻譯、還沒準備好或出錯時，自動用 CPU。",
            ) { v ->
                g.settings.update { it.copy(ocrNpu = v) }
                // 關掉：把 NPU 上的模型放掉；打開：下次辨識時重新準備
                npu.retry()
                scope.launch { g.ocr.release() }
            }
            if (s.ocrNpu) {
                Note("NPU：${st.text}")
                if (st.phase == NpuOcr.Phase.FAILED) TextButton(onClick = { npu.retry(); scope.launch { g.ocr.release() } }) { Text("再試一次") }
            }
        }
        if (g.llmBackend.npuBundled) {
            SwitchRow(
                "等 NPU 時空轉", s.npuBusyWait,
                "關著時睡著等，NPU 翻譯時少佔約半顆 CPU 核心；開著的話，手機閒著時整頁快約 0.5 秒，手機在忙時幾乎沒差。",
            ) { v -> g.settings.update { it.copy(npuBusyWait = v) } }
        }

        var stored by remember { mutableIntStateOf(-1) }
        LaunchedEffect(s.rememberTranslations) {
            if (s.rememberTranslations) stored = withContext(Dispatchers.IO) { runCatching { g.translationStore.size() }.getOrDefault(-1) }
        }
        SwitchRow(
            "記住翻過的句子（相機、螢幕）", s.rememberTranslations,
            "存在這支手機裡，下次看到同樣的字直接用，不用再翻。裡面會有畫面上出現過的文字，可能包含私人內容；關掉就全部刪除。",
        ) { v ->
            g.settings.update { it.copy(rememberTranslations = v) }
            if (!v) scope.launch(Dispatchers.IO) { runCatching { g.translationStore.clear() } }
        }
        if (s.rememberTranslations && stored >= 0) Note("存了 $stored 句，這次開 App 直接用了 ${g.translationStore.hits} 次")
    }

    Spacer(Modifier.height(20.dp))

    Section("實驗：在這支手機上測") {
        if (videoBusy) Text(VideoSubtitleBus.BUSY_MESSAGE, style = MaterialTheme.typography.bodyMedium, color = scheme.error)
        Note("只量速度，不會改任何設定。測的時候其他翻譯會排在後面等；每一項各自獨立，失敗會寫出原因。")
        ex.running?.let { r ->
            Text("${r.title}：${ex.step}", style = MaterialTheme.typography.bodyMedium.plain())
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        for (e in Experiment.entries) {
            // 沒有打包 NPU 的版本只剩語音辨識速度、效能提示可以測
            if (e != Experiment.PERF_HINT && e != Experiment.ASR_SPEED && !g.llmBackend.npuBundled) continue
            InkRule()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(e.title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                if (ex.running == e) {
                    OutlinedButton(onClick = { g.experiments.cancel() }) { Text("停止") }
                } else {
                    OutlinedButton(
                        onClick = { g.experiments.start(e) },
                        enabled = ex.running == null && !bench.running && !videoBusy,
                    ) { Text(if (e in ex.results) "再測一次" else "開始") }
                }
            }
            Note(e.blurb)
            ex.results[e]?.let { result ->
                val version = Experiments.versionOf(result)
                if (version != null && version != BuildConfig.VERSION_NAME) Note("這是舊版 $version 測的結果")
                // 第一行是版本和名稱，畫面上不用
                Text(result.lines().drop(1).joinToString("\n"), style = MaterialTheme.typography.bodySmall.plain())
                if (ex.running != e) TextButton(onClick = { copy(result) }) { Text("複製這一項") }
            }
        }
        if (times.isNotEmpty()) {
            InkRule()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("語音辨識的運作時間（平常使用）", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { copy(timesReport()) }) { Text("複製") }
                TextButton(onClick = { g.asr.times.clear() }) { Text("清除") }
            }
            Note("對話、即時字幕、影片轉字幕時自動記下來的，只有時間和次數，沒有聲音和文字。")
            Text(g.asr.times.report(asrName), style = MaterialTheme.typography.bodySmall.plain())
        }
        val current = g.experiments.report()
        if ((current.isNotEmpty() || times.isNotEmpty()) && ex.running == null) {
            InkRule()
            TextButton(onClick = {
                copy(
                    listOfNotNull(
                        current.ifEmpty { null },
                        "停頓時先翻：${score.report()}".takeIf { score.sentences > 0 || score.begun > 0 },
                        timesReport().takeIf { times.isNotEmpty() },
                    ).joinToString(Experiments.SEPARATOR),
                )
            }) { Text("複製這一版的全部結果") }
        }
    }
}
