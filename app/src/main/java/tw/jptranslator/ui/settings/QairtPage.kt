package tw.jptranslator.ui.settings

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.engine.experiment.Experiment
import tw.jptranslator.engine.experiment.Experiments
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.nav.Page
import tw.jptranslator.ui.nav.Route
import java.io.IOException

/** 「編譯版模型測試」整頁的狀態（不碰 App.graph，可以拿假資料畫出來檢查）。 */
internal data class QairtPageState(
    val installed: List<ModelSpec> = emptyList(),
    /** 正在匯入，做到幾成；null 是沒有。 */
    val importing: Float? = null,
    /** 「NPU 加速」打開了（通過檢測）。 */
    val npuOn: Boolean = true,
    /** 有下載對照用的 GGUF。 */
    val hasGguf: Boolean = true,
    val restart: Boolean = false,
    val running: Boolean = false,
    val step: String = "",
    val busy: String? = null,
    val result: String? = null,
)

internal class QairtPageActions(
    val onImport: () -> Unit = {},
    val onStopImport: () -> Unit = {},
    val onDelete: (ModelSpec) -> Unit = {},
    val onStart: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onOpenNpu: () -> Unit = {},
    val onOpenHeat: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onShare: () -> Unit = {},
)

/** 匯入的工作：離開這一頁也繼續，回來還停得掉。 */
private var importJob: Job? = null

@Composable
fun QairtScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    val s by g.settings.state.collectAsState()
    val ex by g.experiments.state.collectAsState()
    val bench by g.benchmark.state.collectAsState()
    val video by VideoSubtitleBus.running.collectAsState()
    val store by g.qairt.state.collectAsState()
    val installed by g.models.states.collectAsState()
    var deleting by remember { mutableStateOf<ModelSpec?>(null) }

    // 為了測試剛重新開啟 App：接著開始
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { g.experiments.resumeQairt() } }
    val restart by produceState(false, ex.running) {
        while (true) {
            value = g.experiments.qairtNeedsRestart()
            delay(2_000)
        }
    }

    // 匯入、測試時螢幕關掉的話，系統可能會停掉 App
    val view = LocalView.current
    val awake = store.progress != null || ex.running == Experiment.QAIRT
    DisposableEffect(awake) {
        if (awake) view.keepScreenOn = true
        onDispose { if (awake) view.keepScreenOn = false }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        // App 層級的 scope：匯入幾 GB 要一段時間，離開這一頁不應該中斷
        importJob = g.scope.launch(Dispatchers.IO) {
            val message = try {
                val resolver = context.applicationContext.contentResolver
                val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
                val spec = (resolver.openInputStream(uri) ?: throw IOException("無法讀取檔案"))
                    .use { g.qairt.importZip(it, size) { isActive } }
                "已匯入 ${spec.name}，內容核對無誤"
            } catch (e: Throwable) {
                e.message ?: "匯入失敗"
            }
            withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) { messenger.show(message) }
        }
    }

    val state = QairtPageState(
        store.installed, store.progress,
        npuOn = g.llmBackend.npuBundled && s.npuEnabled,
        hasGguf = remember(installed) { g.models.isInstalled(Experiments.QAIRT_BASE) },
        restart = restart,
        running = ex.running == Experiment.QAIRT, step = ex.step,
        busy = when {
            video -> VideoSubtitleBus.BUSY_MESSAGE
            bench.running -> "正在測速，等它跑完"
            ex.running != null && ex.running != Experiment.QAIRT -> "正在跑另一項實測，等它跑完"
            else -> null
        },
        result = ex.results[Experiment.QAIRT],
    )
    val actions = QairtPageActions(
        // 有些檔案管理員不認得 zip 的類型：全部都給選，內容不對會說明
        onImport = { picker.launch(arrayOf("*/*")) },
        onStopImport = { importJob?.cancel() },
        onDelete = { deleting = it },
        onStart = { g.experiments.startQairt() },
        onCancel = { g.experiments.cancel() },
        onOpenNpu = { nav.openNpu() },
        onOpenHeat = { nav.open(Route(Page.HEAT)) },
        onCopy = {
            state.result?.let {
                copyToClipboard(context, "編譯版模型測試", it)
                messenger.show("已複製，可以貼給開發者看")
            }
        },
        onShare = {
            scope.launch {
                val file = runCatching { DiagnosticsFiles.write(context, DiagnosticsFiles.fileName("qairt-test"), state.result.orEmpty()) }.getOrNull()
                if (file == null || !DiagnosticsFiles.share(context, file, "編譯版模型測試的結果")) messenger.show("分享不了，請改用複製")
            }
        },
    )
    SubPage("編譯版模型測試", onBack = nav.back) { QairtContent(state, actions) }
    deleting?.let { spec ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("刪除 ${spec.name}？") },
            text = { Text("會釋放 ${ModelManager.formatBytes(spec.totalBytes)}。之後要再測，得重新匯入 zip 檔。") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    g.scope.launch(Dispatchers.IO) { g.qairt.delete(spec.id) }
                }) { Text("刪除") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.QairtContent(state: QairtPageState, actions: QairtPageActions = QairtPageActions()) {
    HelpText(
        "測試事先用 Qualcomm QAIRT 編譯給 NPU 的模型，比一般的 GGUF 快不快、省不省電、譯文有沒有變差。只有測試會用到，不會改變平常的翻譯。",
        Modifier.padding(horizontal = PagePadding + 8.dp),
    )
    SettingsGroup("模型", footer = "選電腦上做好的 zip 檔。匯入時會核對每個檔案的內容；完成後可以刪掉原本的 zip。") {
        if (state.installed.isEmpty() && state.importing == null) GroupIntro("還沒有匯入編譯版模型")
        for (m in state.installed) {
            SettingsItem(
                m.name,
                body = "${ModelManager.formatBytes(m.totalBytes)}・${m.description}",
                trailing = { TextButton(onClick = { actions.onDelete(m) }, enabled = !state.running && state.busy == null) { Text("刪除") } },
            )
        }
        if (state.importing != null) {
            RunProgress("正在匯入並核對 ${(state.importing * 100).toInt()}%，請停在這一頁", state.importing)
            RunActions(running = true, startLabel = "", onStart = {}, onCancel = actions.onStopImport)
        } else {
            RunActions(running = false, startLabel = "匯入 zip 檔", onStart = actions.onImport, onCancel = {}, enabled = !state.running && state.busy == null)
        }
    }
    SettingsGroup("比譯文和速度", footer = "測完之後，平常的翻譯會先用 ${LlmDevice.CPU.label}，重新開啟 App 就恢復 NPU。") {
        GroupIntro(Experiment.QAIRT.blurb)
        if (!state.npuOn) {
            Banner("打開並檢測過才能測。", GroupContent, title = "NPU 加速還沒打開", actionLabel = "去打開", onAction = actions.onOpenNpu)
        }
        if (!state.hasGguf) Banner("沒有下載 GalTransl v4 4B，只會測編譯版，沒有東西可以對照。", GroupContent, tone = Tone.WARNING)
        if (state.busy != null) Banner(state.busy, GroupContent, tone = Tone.WARNING)
        if (state.running) RunProgress(state.step, null)
        else if (state.restart && state.installed.isNotEmpty() && state.npuOn) GroupIntro("按開始會先重新開啟 App，回到這一頁後自動接著測。")
        RunActions(
            running = state.running,
            startLabel = if (state.result != null) "再測一次" else "開始",
            onStart = actions.onStart,
            onCancel = actions.onCancel,
            enabled = state.installed.isNotEmpty() && state.importing == null && state.npuOn && state.busy == null,
        )
    }
    SettingsGroup("比溫度和耗電") {
        SettingsItem("溫度比較", body = "把編譯版和 GGUF 一起勾選，用同樣的跑法比每一句的時間、用電和升溫", onClick = actions.onOpenHeat)
    }
    state.result?.let { result ->
        SettingsGroup("結果") {
            Column(Modifier.fillMaxWidth().then(GroupContent)) {
                OldVersionNote(result)
                SelectionContainer { Text(resultBody(result), style = MaterialTheme.typography.bodySmall.tabular) }
            }
            if (!state.running) {
                FlowRow(Modifier.padding(horizontal = PagePadding - 12.dp)) {
                    CopyButton("複製結果", actions.onCopy)
                    TextButton(onClick = actions.onShare) { Text("分享成檔案") }
                }
            }
        }
    }
}
