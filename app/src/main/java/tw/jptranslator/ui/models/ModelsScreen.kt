package tw.jptranslator.ui.models

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.AlertDialog
import tw.jptranslator.ui.common.Button
import tw.jptranslator.ui.common.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.common.OutlinedButton
import androidx.compose.material3.Text
import tw.jptranslator.ui.common.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager.Companion.formatBytes
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.PromptStyle
import tw.jptranslator.ui.common.NoticeCard
import tw.jptranslator.ui.common.Pill
import tw.jptranslator.ui.theme.styleShape
import tw.jptranslator.ui.theme.InkRule
import tw.jptranslator.ui.theme.Seal
import tw.jptranslator.ui.theme.paper

/** 模型管理。[kind]：這一頁列出翻譯模型、語音辨識模型還是文字辨識引擎。 */
@Composable
fun ModelsScreen(kind: ModelKind) {
    val context = LocalContext.current
    val g = App.graph
    val scope = rememberCoroutineScope()
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    val settings by g.settings.state.collectAsState()
    val llmStatus by g.llm.status.collectAsState()
    val ocrError by g.ocr.paddleError.collectAsState()
    val ocrTiming by g.ocr.lastTiming.collectAsState()
    var importProgress by remember { mutableStateOf<Float?>(null) }
    var confirmDelete by remember { mutableStateOf<ModelSpec?>(null) }
    val free = remember(states) { g.models.freeBytes() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importProgress = 0f
            val appContext = context.applicationContext
            // 用 App 層級的 scope：匯入幾 GB 的檔案要一段時間，切換分頁不應該中斷
            g.scope.launch(Dispatchers.Main) {
                try {
                    val spec = g.models.importGguf(uri, null) { p -> importProgress = p }
                    g.settings.update { it.copy(llmModelId = spec.id) }
                    Toast.makeText(appContext, "已匯入 ${spec.name}（${spec.promptStyle.label}格式）", Toast.LENGTH_LONG).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Toast.makeText(appContext, e.message ?: "匯入失敗", Toast.LENGTH_LONG).show()
                } finally {
                    importProgress = null
                }
            }
        }
    }

    val currentLlm = remember(settings, states) { g.translator.localModel() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                when (kind) {
                    ModelKind.LLM -> "選一個當本地翻譯引擎，可以下載多個隨時切換。"
                    ModelKind.ASR -> "日文、中文可以分別指定要用哪個模型。"
                    ModelKind.OCR -> "相機和螢幕翻譯用哪一套引擎找出畫面上的字。看漫畫、遊戲這類直排的字建議改用 PP-OCRv6。"
                } +
                    "下載後完全離線可用。手機剩餘空間：${formatBytes(free)}\n" +
                    when (kind) {
                        ModelKind.LLM ->
                            "「速度」是在開發用的電腦（4 核心）上，用同一組 16 句旅遊對話、一句一句翻量出來的，用來互相比較；" +
                                "這支手機上的實際速度可以到「一般設定 → 測速」量。"
                        ModelKind.ASR ->
                            "「速度」是在開發用的電腦（4 核心）上，用同一批錄音量出來的，用來互相比較，不是這支手機上的數字。"
                        ModelKind.OCR ->
                            "PP-OCRv6 的「速度」是在開發用的電腦（4 核心）上量的，不是這支手機上的數字；" +
                                "手機上實際花的時間，用相機或螢幕翻譯辨識一次之後會顯示在這一頁。"
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (kind == ModelKind.LLM) {
            if (llmStatus is LlmStatus.Ready || llmStatus is LlmStatus.Error) {
                item {
                    val text = when (val s = llmStatus) {
                        is LlmStatus.Ready -> "已載入：${s.name}\n${s.info}"
                        is LlmStatus.Error -> "載入失敗：${s.message}"
                        else -> ""
                    }
                    Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
            }
            items(models.filter { it.kind == ModelKind.LLM }, key = { it.id }) { spec ->
                ModelCard(
                    spec = spec,
                    state = states[spec.id] ?: InstallState.NotInstalled,
                    inUse = spec.id == currentLlm?.id,
                    selectedContent = {
                        if (spec.id == currentLlm?.id) {
                            SelectedBadge("使用中")
                        } else {
                            OutlinedButton(onClick = { g.settings.update { it.copy(llmModelId = spec.id) } }) { Text("改用這個") }
                        }
                        if (spec.custom) {
                            Spacer(Modifier.height(8.dp))
                            Text("提示格式", style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                PromptStyle.entries.forEach { style ->
                                    Pill(style.label, spec.promptStyle == style, { g.models.setPromptStyle(spec.id, style) })
                                }
                            }
                        }
                    },
                    onDownload = { g.models.download(spec) },
                    onCancel = { g.models.cancel(spec.id) },
                    onDelete = { confirmDelete = spec },
                )
            }
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .paper(color = MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(16.dp),
                ) {
                    Text("匯入自己的 GGUF 模型", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "可以從 Hugging Face 下載任何 llama.cpp 支援的 GGUF（建議 Q4_K_M，4B 以下），放到手機後從這裡匯入。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    val p = importProgress
                    if (p != null) {
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                        Text("複製中 ${(p * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                    } else {
                        OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("選擇 .gguf 檔案")
                        }
                    }
                }
            }
        } else if (kind == ModelKind.OCR) {
            // 設定選的模型還沒下載（或這次出錯）時，實際用的是內建的
            val activeOcr = models.firstOrNull {
                it.kind == ModelKind.OCR && it.id == settings.ocrModelId && states[it.id] == InstallState.Installed && ocrError == null
            }?.id ?: ModelCatalog.OCR_BUILT_IN
            ocrError?.let { reason ->
                item {
                    NoticeCard(
                        "原因：$reason",
                        title = "PP-OCR 這次不能用，已經改用內建的 ML Kit",
                        actionLabel = "再試一次",
                        onAction = { g.ocr.retryPaddle() },
                    )
                }
            }
            ocrTiming?.let { t ->
                item {
                    val detail = if (t.detMs > 0 || t.recMs > 0) "（找字 ${seconds(t.detMs)}、讀字 ${seconds(t.recMs)}，${t.lines} 行）" else ""
                    Text(
                        "這支手機最近一次辨識：${t.engine}，${seconds(t.totalMs)}$detail",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
            items(models.filter { it.kind == ModelKind.OCR }, key = { it.id }) { spec ->
                ModelCard(
                    spec = spec,
                    state = states[spec.id] ?: InstallState.NotInstalled,
                    inUse = spec.id == activeOcr,
                    selectedContent = {
                        if (spec.id == activeOcr) {
                            SelectedBadge("使用中")
                        } else {
                            OutlinedButton(onClick = {
                                g.ocr.retryPaddle()
                                g.settings.update { it.copy(ocrModelId = spec.id) }
                            }) { Text("改用這個") }
                        }
                    },
                    onDownload = { g.models.download(spec) },
                    onCancel = { g.models.cancel(spec.id) },
                    onDelete = { confirmDelete = spec },
                )
            }
        } else {
            items(models.filter { it.kind == ModelKind.ASR }, key = { it.id }) { spec ->
                ModelCard(
                    spec = spec,
                    state = states[spec.id] ?: InstallState.NotInstalled,
                    inUse = settings.asrJaModelId == spec.id || settings.asrZhModelId == spec.id,
                    selectedContent = {
                        Text("用來辨識：", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (Lang.JA in spec.languages) {
                                Pill("日文", settings.asrJaModelId == spec.id, { g.settings.update { it.copy(asrJaModelId = spec.id) } })
                            }
                            if (Lang.ZH in spec.languages) {
                                Pill("中文", settings.asrZhModelId == spec.id, { g.settings.update { it.copy(asrZhModelId = spec.id) } })
                            }
                        }
                    },
                    onDownload = { g.models.download(spec) },
                    onCancel = { g.models.cancel(spec.id) },
                    onDelete = { confirmDelete = spec },
                )
            }
        }
        item {
            Text(
                (
                    if (kind == ModelKind.OCR) {
                        "PP-OCRv6 從 Hugging Face 下載（PaddlePaddle 官方發布的 ONNX 檔）；ML Kit 內建在 App 裡。"
                    } else {
                        "模型都從 Hugging Face 下載；「發布」寫的是原始模型的發布者，語音模型由 k2-fsa sherpa-onnx 專案轉檔。"
                    }
                    ) + "各模型依其授權條款使用，清單在「一般設定 → 關於」。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }

    confirmDelete?.let { spec ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("刪除 ${spec.name}？") },
            text = { Text("會釋放 ${formatBytes(spec.totalBytes)} 空間，之後要用需要重新下載。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch {
                        // 先刪檔案再卸載：反過來的話，排隊中的翻譯會在刪除之前又把它載回來。
                        // 已經載入的模型在卸載之前還能照常用（檔案的內容要等沒人用了才真的消失）。
                        val wasCurrent = spec.kind == ModelKind.LLM && spec.id == currentLlm?.id
                        g.models.delete(spec)
                        when (spec.kind) {
                            ModelKind.ASR -> g.asr.releaseAll()
                            ModelKind.LLM -> if (wasCurrent) g.llm.unload()
                            ModelKind.OCR -> {
                                // 刪掉的是正在用的：改回內建的，並把它佔的記憶體放掉
                                g.settings.update { if (it.ocrModelId == spec.id) it.copy(ocrModelId = ModelCatalog.OCR_BUILT_IN) else it }
                                g.ocr.release()
                            }
                        }
                    }
                }) { Text("刪除") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
        )
    }
}

/** 1234 → 「1.2 秒」 */
private fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000) / 100} 秒"

@Composable
private fun SelectedBadge(text: String) {
    Seal(text, Modifier.padding(vertical = 4.dp), filled = true, color = MaterialTheme.colorScheme.primary, onColor = MaterialTheme.colorScheme.onPrimary)
}

@Composable
private fun ModelCard(
    spec: ModelSpec,
    state: InstallState,
    inUse: Boolean,
    selectedContent: @Composable () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = styleShape(6.dp)
    val using = inUse && state == InstallState.Installed
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (using) scheme.surfaceContainerLowest else scheme.surfaceContainerLow)
            .border(BorderStroke(if (using) 2.dp else 1.dp, if (using) scheme.primary else scheme.outlineVariant), shape)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(spec.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            // 推薦的蓋一個朱印
            if (spec.recommended) Seal("推薦", tilt = -5f, style = MaterialTheme.typography.labelMedium)
        }
        Text(
            (if (spec.bundled) "內建，不用下載" else formatBytes(spec.totalBytes)) + "・" + spec.languagesLabel,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.outline,
        )
        // 每個模型的說明都是同樣的三段：誰什麼時候發布的、速度、綜合說明
        if (spec.publisher.isNotEmpty() || spec.speed.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            InkRule()
            Spacer(Modifier.height(8.dp))
            if (spec.publisher.isNotEmpty()) {
                Fact("發布", listOf(spec.publisher, spec.released).filter { it.isNotEmpty() }.joinToString("・"))
            }
            if (spec.speed.isNotEmpty()) Fact("速度", spec.speed)
            Fact("說明", spec.description)
        } else {
            Spacer(Modifier.height(4.dp))
            Text(spec.description, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(10.dp))
        when (state) {
            InstallState.NotInstalled -> FilledTonalButton(onClick = onDownload) {
                Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("下載")
            }
            is InstallState.Downloading -> Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "${formatBytes(state.downloaded)} / ${formatBytes(state.total)}（${(state.fraction * 100).toInt()}%）",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, "取消下載") }
            }
            is InstallState.Failed -> Column {
                Text(state.message, color = scheme.error, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(4.dp))
                Button(onClick = onDownload) { Text("重試（會從中斷處繼續）") }
            }
            InstallState.Installed -> Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) { selectedContent() }
                // 內建的沒有檔案可以刪
                if (!spec.bundled) IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, "刪除", tint = scheme.onSurfaceVariant) }
            }
        }
    }
}

/** 模型說明裡的一列：左邊是固定寬度的小標（發布、速度、說明），右邊是內容。 */
@Composable
private fun Fact(label: String, text: String) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.padding(vertical = 2.dp)) {
        Text(
            label,
            Modifier.width(40.dp).padding(top = 1.dp),
            style = MaterialTheme.typography.labelMedium,
            color = scheme.outline,
        )
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
    }
}
