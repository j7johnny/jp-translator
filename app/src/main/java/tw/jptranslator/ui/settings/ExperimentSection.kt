package tw.jptranslator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.R
import tw.jptranslator.engine.experiment.Experiment
import tw.jptranslator.engine.experiment.Experiments
import tw.jptranslator.engine.experiment.HeatWay
import tw.jptranslator.engine.ocr.NpuOcr
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChipChoice
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.isProMode

/** 結果在頁面上先顯示幾行；完整的點開看。 */
private const val PREVIEW_LINES = 6

/**
 * 「診斷與實驗」裡的「實驗」：還在試的加速做法（可以關掉），和在這支手機上量它們有沒有用的測試。
 * 由上到下三張：實驗功能（開關）、在這支手機上實測（每一項一顆按鈕）、語音辨識的運作時間（有記錄才出現）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExperimentSection() {
    val g = App.graph
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)
    val s by g.settings.state.collectAsState()
    val pro = isProMode()
    val score by g.earlyStats.score.collectAsState()
    val ex by g.experiments.state.collectAsState()
    val bench by g.benchmark.state.collectAsState()
    val videoBusy by VideoSubtitleBus.running.collectAsState()
    val times by g.asr.times.all.collectAsState()
    val asrName = { id: String -> g.models.spec(id)?.shortName ?: id }
    // 點開看完整結果的那一項
    var openResult by rememberSaveable { mutableStateOf<Experiment?>(null) }

    // 溫度比較：用哪個模型、測哪幾種
    val npuOk = g.llmBackend.npuBundled && s.npuEnabled
    val installed by g.models.models.collectAsState()
    val heatModels = remember(installed, s) { g.experiments.heatModels() }
    var heatModel by rememberSaveable { mutableStateOf<String?>(null) }
    val heatChoices = HeatWay.entries.filter { !it.npu || npuOk }
    var heatWays by rememberSaveable { mutableStateOf(heatChoices.filter { it.byDefault || !npuOk }.map { it.name }) }

    // 測的時候螢幕關掉，系統會讓 App 變慢，量到的就不準了
    val view = LocalView.current
    DisposableEffect(ex.running != null) {
        if (ex.running != null) view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    fun copy(text: String) {
        copyToClipboard(context, "實驗結果", text)
        messenger.show("已複製，可以貼給開發者看")
    }
    fun timesReport() = "$appName ${BuildConfig.VERSION_NAME} 語音辨識的運作時間（平常使用）\n${g.asr.times.report(asrName)}"

    SettingsGroup("實驗功能") {
        GroupIntro("還在試的加速做法，每一項都可以關掉。")
        SwitchItem(
            "停頓時先翻（用說的、字幕）",
            s.earlyTranslate,
            { v -> g.settings.update { it.copy(earlyTranslate = v) } },
            body = "停頓一下就先開始辨識和翻譯，真的說完時直接用；接著說就馬上停掉、丟掉，不會顯示也不會念出來。只用本機模型時有效。",
        )
        if (score.sentences > 0 || score.begun > 0) ItemNote("這次開 App 以來：${score.report()}")
        SwitchItem(
            "CPU 翻譯時的效能提示",
            s.perfHint,
            { v -> g.settings.update { it.copy(perfHint = v) } },
            body = "告訴系統正在趕工，不要太早降速。只影響 CPU 上的翻譯。",
        )
        // NPU 加速沒開時不列：文字辨識放 NPU 要先通過「設定 → NPU 加速」的檢測。
        // 而且只有專業模式才有：簡易模式開了 NPU 就是「翻譯用 NPU、辨識留在 CPU」這個檢測驗過的搭配（設計規格 S10、§6）。
        // 簡易模式看不到不代表關掉：之前在專業模式打開過的照樣生效。
        g.ocr.npu?.takeIf { s.npuEnabled && pro }?.let { npu ->
            val st by npu.status.collectAsState()
            // 關掉：把 NPU 上的模型放掉；打開、再試一次：下次辨識時重新準備
            fun reset() {
                npu.retry()
                scope.launch { g.ocr.release() }
            }
            SwitchItem(
                "文字辨識也用 NPU（相機、螢幕）",
                s.ocrNpu,
                { v ->
                    g.settings.update { it.copy(ocrNpu = v) }
                    reset()
                },
                body = "PP-OCRv6 漫畫版放到 NPU 上算，手機實測快約 2.6 倍。NPU 正在翻譯、還沒準備好或出錯時，自動用 CPU。",
            )
            if (s.ocrNpu) {
                if (st.phase == NpuOcr.Phase.FAILED) {
                    Banner(
                        st.text,
                        GroupContent,
                        tone = Tone.WARNING,
                        title = "NPU 文字辨識沒有準備好，先用 CPU",
                        actionLabel = "再試一次",
                        onAction = { reset() },
                    )
                } else {
                    ItemNote("NPU：${st.text}")
                }
            }
        }
        // 只和 NPU 上的翻譯有關：NPU 加速沒開時列出來也沒有作用
        if (g.llmBackend.npuBundled && s.npuEnabled) {
            SwitchItem(
                "等 NPU 時空轉",
                s.npuBusyWait,
                { v -> g.settings.update { it.copy(npuBusyWait = v) } },
                body = "關著時睡著等，NPU 翻譯時少佔約半顆 CPU 核心；開著的話，手機閒著時整頁快約 0.5 秒，手機在忙時幾乎沒差。",
            )
        }
    }

    SettingsGroup("在這支手機上實測", footer = "測的時候其他翻譯會排在後面等；每一項各自獨立，失敗會寫出原因。") {
        GroupIntro("量各種做法在這支手機上有多快、有沒有用。只量速度，不會改任何設定。")
        if (videoBusy) Banner(VideoSubtitleBus.BUSY_MESSAGE, GroupContent, tone = Tone.WARNING)
        for (e in Experiment.entries) {
            // 其他幾項都會把模型放上 NPU：沒有打包 NPU 的版本、NPU 加速沒開（還沒通過檢測）時不列，只剩語音辨識速度、效能提示可以測。
            // 沒做過檢測的手機，任何地方都不該碰到 NPU（設計規格 S10 的驗收）
            val usesNpu = e != Experiment.PERF_HINT && e != Experiment.ASR_SPEED && e != Experiment.HEAT
            if (usesNpu && !(g.llmBackend.npuBundled && s.npuEnabled)) continue
            // 組合以外的大模型、文字辨識放 NPU，都是專業模式才有的東西（規格 §6）
            if ((e == Experiment.BIG_NPU || e == Experiment.OCR_NPU) && !pro) continue
            HorizontalDivider(Modifier.padding(horizontal = PagePadding, vertical = 4.dp))
            val heatSpec = heatModels.firstOrNull { it.id == heatModel } ?: heatModels.firstOrNull()
            val ways = heatChoices.filter { it.name in heatWays }.toSet()
            ExperimentBlock(
                e,
                running = ex.running == e,
                step = ex.step,
                // 一次只跑一項，也不和測速、影片轉字幕搶
                canStart = ex.running == null && !bench.running && !videoBusy && (e != Experiment.HEAT || (heatSpec != null && ways.isNotEmpty())),
                result = ex.results[e],
                onStart = { if (e == Experiment.HEAT && heatSpec != null) g.experiments.startHeat(heatSpec, ways) else g.experiments.start(e) },
                onCancel = { g.experiments.cancel() },
                onOpen = { openResult = e },
                onCopy = { ex.results[e]?.let { copy(it) } },
                options = if (e != Experiment.HEAT) null else ({
                    HeatOptions(
                        models = heatModels.map { it.id to it.shortName },
                        model = heatSpec?.id,
                        onModel = { heatModel = it },
                        choices = heatChoices,
                        ways = ways,
                        onWay = { w -> heatWays = if (w.name in heatWays) heatWays - w.name else heatWays + w.name },
                    )
                }),
            )
        }
    }

    if (times.isNotEmpty()) {
        SettingsGroup(
            "語音辨識的運作時間（平常使用）",
            footer = "對話、即時字幕、影片轉字幕時自動記下來的，只有時間和次數，沒有聲音和文字。",
        ) {
            Text(
                g.asr.times.report(asrName),
                Modifier.fillMaxWidth().then(GroupContent),
                style = MaterialTheme.typography.bodySmall.tabular,
            )
            Row(Modifier.padding(horizontal = PagePadding - 12.dp), verticalAlignment = Alignment.CenterVertically) {
                CopyButton("複製", { copy(timesReport()) })
                TextButton(onClick = {
                    g.asr.times.clear()
                    messenger.show("已清除")
                }) { Text("清除") }
            }
        }
    }

    val current = g.experiments.report()
    if ((current.isNotEmpty() || times.isNotEmpty()) && ex.running == null) {
        OutlinedButton(
            onClick = {
                copy(
                    listOfNotNull(
                        current.ifEmpty { null },
                        "停頓時先翻：${score.report()}".takeIf { score.sentences > 0 || score.begun > 0 },
                        timesReport().takeIf { times.isNotEmpty() },
                    ).joinToString(Experiments.SEPARATOR),
                )
            },
            Modifier.padding(horizontal = PagePadding),
        ) {
            Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("複製這一版的全部結果")
        }
    }

    openResult?.let { e ->
        ex.results[e]?.let { result ->
            ModalBottomSheet(onDismissRequest = { openResult = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                // 還在跑的時候結果只有一半，先不給複製
                ExperimentResultContent(e, result, onCopy = if (ex.running != e) ({ copy(result) }) else null)
            }
        }
    }
}

/** 開關下面補充的一行（目前的狀態、統計）。 */
@Composable
private fun ItemNote(text: String) {
    HelpText(text, Modifier.padding(start = PagePadding, end = PagePadding, bottom = 8.dp))
}

/** 「溫度比較」的選項：哪個翻譯模型、測哪幾種跑法（可以多選）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HeatOptions(
    models: List<Pair<String, String>>,
    model: String?,
    onModel: (String) -> Unit,
    choices: List<HeatWay>,
    ways: Set<HeatWay>,
    onWay: (HeatWay) -> Unit,
) {
    if (models.isEmpty()) {
        HelpText("還沒有下載本機翻譯模型")
        return
    }
    Text("翻譯模型", style = MaterialTheme.typography.labelLarge)
    ChipChoice(models, model ?: models.first().first, onModel)
    Text("要測哪幾種", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (w in choices) FilterChip(selected = w in ways, onClick = { onWay(w) }, label = { Text(w.label) })
    }
}

/** 一項實測：名稱＋開始／停止、說明；跑的時候顯示做到哪，跑過之後顯示結果的開頭幾行。 */
@Composable
private fun ExperimentBlock(
    e: Experiment,
    running: Boolean,
    step: String,
    canStart: Boolean,
    result: String?,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
    /** 開始之前可以選的東西；跑的時候不顯示。 */
    options: (@Composable () -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(e.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (running) {
                OutlinedButton(onClick = onCancel) { Text("停止") }
            } else {
                FilledTonalButton(onClick = onStart, enabled = canStart) { Text(if (result != null) "再測一次" else "開始") }
            }
        }
        HelpText(e.blurb)
        if (!running) options?.invoke()
        if (running) {
            if (step.isNotBlank()) Text(step, style = MaterialTheme.typography.bodyMedium.tabular)
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (result != null) {
            OldVersionNote(result)
            Surface(
                onClick = onOpen,
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
            ) {
                Text(
                    resultBody(result),
                    Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall.tabular,
                    maxLines = PREVIEW_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onOpen) { Text("看完整結果") }
                if (!running) CopyButton("複製這一項", onCopy)
            }
        }
    }
}

/** 結果的第一行是版本和名稱，畫面上不用。 */
private fun resultBody(result: String) = result.lines().drop(1).joinToString("\n")

/** 結果是舊版 App 測的就說一聲（升級後數字可能不一樣）。 */
@Composable
private fun OldVersionNote(result: String) {
    val version = Experiments.versionOf(result)
    if (version != null && version != BuildConfig.VERSION_NAME) {
        HelpText("這是舊版 $version 測的結果")
    }
}

/** 一項實測的完整結果（放在面板裡）。文字可以選取；[onCopy] 是 null 時不顯示「複製」。 */
@Composable
internal fun ExperimentResultContent(e: Experiment, result: String, onCopy: (() -> Unit)?) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PagePadding)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(e.title, style = MaterialTheme.typography.titleLarge)
        OldVersionNote(result)
        SelectionContainer {
            Text(resultBody(result), style = MaterialTheme.typography.bodySmall.tabular)
        }
        if (onCopy != null) CopyButton("複製這一項", onCopy, Modifier.align(Alignment.End))
    }
}
