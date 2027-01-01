package tw.jptranslator.ui.models

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.kindLabel
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.engine.DownloadButton
import tw.jptranslator.ui.engine.optionLabel
import tw.jptranslator.ui.engine.pageLabel
import tw.jptranslator.ui.nav.LocalAppNav

/** 「用在：相機、螢幕」；沒有在用是空字串。 */
internal fun usageLabel(uses: List<Pair<UseCase, ModelSlot>>): String =
    if (uses.isEmpty()) "" else "用在：" + uses.map { it.first.pageLabel }.distinct().joinToString("、")

/**
 * 模型庫的一類（翻譯／語音辨識／文字辨識）：已下載的、可以下載的。每一列只寫名稱、一句特點、大小；
 * 點進去是模型詳情（完整說明、實測數字、刪除、指定給哪些功能）。
 */
@Composable
fun ModelLibraryScreen(kind: ModelKind) {
    val g = App.graph
    val nav = LocalAppNav.current
    val messenger = LocalMessenger.current
    val context = LocalContext.current
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    val settings by g.settings.state.collectAsState()
    // 簡易模式沒有模型庫（不用認識模型）：別的頁面還有連到這裡的入口時，改顯示「下載內容」
    if (!settings.proMode) {
        DownloadsScreen()
        return
    }
    LaunchedEffect(Unit) { g.catalog.refreshAsync() }
    val online by g.catalog.state.collectAsState()
    val llmStatus by g.llm.status.collectAsState()
    val ocrError by g.ocr.paddleError.collectAsState()
    val ocrTiming by g.ocr.lastTiming.collectAsState()
    var importProgress by remember { mutableStateOf<Float?>(null) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importProgress = 0f
            // 用 App 層級的 scope：匯入幾 GB 的檔案要一段時間，離開這一頁不應該中斷
            g.scope.launch(Dispatchers.Main) {
                g.leave.holds.begin("匯入模型")
                try {
                    val spec = g.models.importGguf(uri, null) { p -> importProgress = p }
                    // 「自動」不會挑自己匯入的模型：匯入了就是要用，先指定給所有功能
                    g.settings.update { s -> UseCase.entries.fold(s) { acc, u -> acc.withPinned(u, ModelSlot.LLM, spec.id) } }
                    messenger.show("已匯入 ${spec.name}，所有功能都改用它", "查看") { nav.openModel(spec.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    messenger.show(e.message ?: "匯入失敗")
                } finally {
                    g.leave.holds.end("匯入模型")
                    importProgress = null
                }
            }
        }
    }

    // 每個模型現在被哪些功能用到（自動挑到的或指定的）
    val usage = remember(settings, states, models) { models.associate { it.id to g.chooser.usedBy(it) } }
    // 停用的只有已經下載時才列出來，讓人刪掉
    val mine = models.filter { it.kind == kind && ((!it.retired && !it.delisted) || states[it.id] == InstallState.Installed) }
    val installed = mine.filter { states[it.id] == InstallState.Installed }
    val available = mine.filter { states[it.id] != InstallState.Installed && !it.custom }

    SubPage(kindLabel(kind), onBack = nav.back) {
        CatalogGroup(online, rememberCatalogCheck(), rememberOpenCatalogPage())
        if (kind == ModelKind.LLM) {
            (llmStatus as? LlmStatus.Error)?.let {
                Banner(it.message, Modifier.padding(horizontal = PagePadding), tone = Tone.ERROR, title = "翻譯模型載入失敗")
            }
        }
        if (kind == ModelKind.OCR) {
            ocrError?.let { reason ->
                Banner(
                    reason,
                    Modifier.padding(horizontal = PagePadding),
                    tone = Tone.WARNING,
                    title = "PP-OCR 這次不能用，已經改用內建的辨識",
                    actionLabel = "再試一次",
                    onAction = { g.ocr.retryPaddle() },
                )
            }
        }

        if (installed.isNotEmpty()) {
            SettingsGroup("已下載") {
                installed.forEach { spec -> ModelRow(spec, states[spec.id], usageLabel(usage[spec.id].orEmpty())) { nav.openModel(spec.id) } }
            }
        }
        if (available.isNotEmpty()) {
            SettingsGroup("可以下載") {
                available.forEach { spec -> ModelRow(spec, states[spec.id], "") { nav.openModel(spec.id) } }
            }
        }

        if (kind == ModelKind.LLM) {
            SettingsGroup("匯入自己的模型") {
                Column(Modifier.padding(horizontal = PagePadding, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "llama.cpp 支援的 GGUF 檔都可以（建議 Q4_K_M、4B 以下）。先把檔案放到手機裡，再從這裡選。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val p = importProgress
                    if (p != null) {
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        HelpText("複製中 ${(p * 100).toInt()}%")
                    } else {
                        OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Outlined.FileOpen, null)
                            Text("選擇 .gguf 檔案", Modifier.padding(start = 8.dp))
                        }
                    }
                }
            }
        }

        val note = when (kind) {
            ModelKind.LLM -> "模型從 Hugging Face 下載，依各自的授權條款使用（清單在「設定 → 關於」）。"
            ModelKind.ASR -> "模型從 Hugging Face 下載；語音模型多數由 k2-fsa sherpa-onnx 專案轉檔。"
            ModelKind.OCR -> ocrTiming?.let { t ->
                val detail = if (t.detMs > 0 || t.recMs > 0) "（找字 ${sec(t.detMs)}、讀字 ${sec(t.recMs)}，${t.lines} 行）" else ""
                "這支手機最近一次辨識：${t.engine}，${sec(t.totalMs)}$detail"
            } ?: "PP-OCRv6 從 Hugging Face 下載；內建的辨識（ML Kit）不用下載。"
        }
        HelpText(note, Modifier.padding(horizontal = PagePadding + 8.dp))
    }
}

private fun sec(ms: Long): String = "${ms / 1000}.${(ms % 1000) / 100} 秒"

@Composable
private fun ModelRow(spec: ModelSpec, state: InstallState?, usage: String, onClick: () -> Unit) {
    val st = state ?: InstallState.NotInstalled
    val facts = listOfNotNull(
        if (spec.bundled) "內建" else ModelManager.formatBytes(spec.totalBytes),
        usage.takeIf { it.isNotEmpty() },
        "已停用".takeIf { spec.retired },
    ).joinToString("・")
    SettingsItem(
        optionLabel(spec) + if (spec.recommended) "（建議）" else "",
        body = listOf(
            ModelFacts.tagline(spec),
            facts,
            (st as? InstallState.Failed)?.let { "下載失敗：${it.message}" }.orEmpty(),
        ).filter { it.isNotEmpty() }.joinToString("\n"),
        onClick = onClick,
        trailing = when (st) {
            InstallState.Installed -> null
            else -> ({ DownloadButton(spec, st) })
        },
    )
}
