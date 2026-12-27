package tw.jptranslator.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.models.Hardware
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.PromptStyle
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChipChoice
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.engine.optionLabel
import tw.jptranslator.ui.nav.LocalAppNav

/**
 * 一個模型的詳情：狀態與下載／刪除、基本資料與實測數字、完整說明，以及「用在哪些功能」
 * （打開開關＝那個功能固定用這個模型；關掉＝交給自動）。
 */
@Composable
fun ModelDetailScreen(id: String) {
    val g = App.graph
    val nav = LocalAppNav.current
    val scope = rememberCoroutineScope()
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    val settings by g.settings.state.collectAsState()
    val spec = models.firstOrNull { it.id == id }
    var confirmDelete by remember { mutableStateOf(false) }

    if (spec == null) {
        SubPage("模型", onBack = nav.back) {
            EmptyState(Icons.Outlined.Delete, "這個模型已經不在了")
        }
        return
    }
    val state = states[spec.id] ?: InstallState.NotInstalled
    val installed = state == InstallState.Installed

    SubPage(spec.shortName, onBack = nav.back) {
        Column(Modifier.padding(horizontal = PagePadding + 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(spec.name, style = MaterialTheme.typography.headlineSmall)
            ModelFacts.tagline(spec).takeIf { it.isNotEmpty() }?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    InstallState.Installed -> StatusChip(StatusKind.DONE, if (spec.bundled) "內建，不用下載" else "已下載")
                    is InstallState.Downloading -> StatusChip(StatusKind.BUSY, "下載中 ${(state.fraction * 100).toInt()}%")
                    is InstallState.Failed -> StatusChip(StatusKind.ERROR, "下載失敗")
                    InstallState.NotInstalled -> StatusChip(StatusKind.IDLE, if (spec.bundled) "這支手機不能用" else "尚未下載")
                }
                if (spec.recommended) StatusChip(StatusKind.LIVE, "建議")
            }
            when (state) {
                is InstallState.Downloading -> {
                    LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        HelpText("${ModelManager.formatBytes(state.downloaded)} / ${ModelManager.formatBytes(state.total)}", Modifier.weight(1f))
                        TextButton(onClick = { g.models.cancel(spec.id) }) { Text("取消") }
                    }
                }
                is InstallState.Failed -> Banner(
                    state.message, tone = Tone.ERROR, title = "下載失敗",
                    actionLabel = "再試一次", onAction = { g.models.download(spec) },
                )
                InstallState.NotInstalled -> if (!spec.bundled && !spec.retired) {
                    Button(onClick = { g.models.download(spec) }, Modifier.fillMaxWidth()) {
                        Icon(Icons.Outlined.Download, null)
                        Text("下載（${ModelManager.formatBytes(spec.totalBytes)}）", Modifier.padding(start = 8.dp))
                    }
                }
                InstallState.Installed -> Unit
            }
            if (spec.retired) {
                Banner("這個模型已經停用，不會再被用到。可以刪掉釋放空間。", tone = Tone.WARNING)
            }
        }

        if (installed && !spec.retired) UsageGroup(spec)

        if (spec.custom) {
            SettingsGroup("提示格式", footer = "匯入的模型要告訴 App 它用哪一種提示格式，翻出來的結果才會正常。") {
                ChipChoice(
                    PromptStyle.entries.map { it to it.label },
                    spec.promptStyle,
                    { g.models.setPromptStyle(spec.id, it) },
                    Modifier.padding(horizontal = PagePadding, vertical = 8.dp),
                )
            }
        }

        SettingsGroup("資料") {
            if (spec.publisher.isNotEmpty()) Fact("發布", listOf(spec.publisher, spec.released).filter { it.isNotEmpty() }.joinToString("・"))
            Fact("語言", spec.languagesLabel)
            if (!spec.bundled) Fact("大小", ModelManager.formatBytes(spec.totalBytes))
            phoneSpeed(spec)?.let { Fact("手機實測", it) }
            if (spec.speed.isNotEmpty()) Fact("電腦實測", spec.speed)
            Fact("推論方式", ModelFacts.runtime(spec))
            Fact("運算位置", ModelFacts.hardwareChoices(spec, g.llmBackend.npuBundled))
        }

        if (spec.description.isNotEmpty()) {
            SettingsGroup("說明") {
                Text(
                    spec.description,
                    Modifier.padding(horizontal = PagePadding, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        if (installed && !spec.bundled) {
            OutlinedButton(onClick = { confirmDelete = true }, Modifier.padding(horizontal = PagePadding)) {
                Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error)
                Text("刪除這個模型", Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("刪除 ${spec.shortName}？") },
            text = { Text("會釋放 ${ModelManager.formatBytes(spec.totalBytes)} 空間。之後要用需要重新下載。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        // 先刪檔案再卸載：反過來的話，排隊中的翻譯會在刪除之前又把它載回來。
                        // 已經載入的模型在卸載之前還能照常用（檔案的內容要等沒人用了才真的消失）。
                        val file = if (spec.kind == ModelKind.LLM) g.models.primaryFile(spec) else null
                        g.models.delete(spec)
                        // 指定給它的功能不用改：沒下載的模型會自動跳過，重新下載後又會用它
                        when (spec.kind) {
                            ModelKind.ASR -> g.asr.releaseAll()
                            ModelKind.LLM -> file?.let { g.llm.unload(it) }
                            ModelKind.OCR -> g.ocr.release()
                        }
                    }
                    if (spec.custom) nav.back()
                }) { Text("刪除") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
    // settings 只是為了讓「用在哪些功能」跟著更新
    @Suppress("UNUSED_EXPRESSION") settings
}

@Composable
private fun Fact(label: String, text: String) {
    SettingsItem(label, body = text)
}

/** 「一句約 0.37 秒（NPU）、0.54 秒（CPU）」；沒量過是 null。 */
private fun phoneSpeed(spec: ModelSpec): String? {
    val unit = when (spec.kind) {
        ModelKind.LLM -> "一句"
        ModelKind.ASR -> "10 秒語音"
        ModelKind.OCR -> "一張畫面"
    }
    val parts = listOf(Hardware.NPU, Hardware.GPU, Hardware.CPU, Hardware.SERVICE).mapNotNull { hw ->
        ModelFacts.phoneSec(spec, hw)?.let { "$it 秒（${hw.label}）" }
    }
    return if (parts.isEmpty()) null else "$unit 約 " + parts.joinToString("、")
}

/** 用在哪些功能：每個用得到這類模型的功能一列，開關＝固定用這個模型。 */
@Composable
private fun UsageGroup(spec: ModelSpec) {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val rows = remember(spec) {
        UseCase.entries.flatMap { u ->
            ModePlan.slots(u).filter { it.kind == spec.kind && (it.lang == null || it.lang in spec.languages) }.map { u to it }
        }
    }
    SettingsGroup(
        "用在哪些功能",
        footer = "打開：那個功能固定用 ${optionLabel(spec)}。關掉：交給自動，App 會挑已下載的模型裡最適合的。",
    ) {
        rows.forEach { (u, slot) ->
            val choice = remember(settings, states, u, slot) { g.chooser.choose(u, slot) }
            val pinnedHere = settings.pinned(u, slot) == spec.id
            val title = if (spec.kind == ModelKind.ASR) "${u.label}・${slot.label}" else u.label
            SwitchItem(
                title,
                checked = pinnedHere,
                onCheckedChange = { on -> g.settings.update { it.withPinned(u, slot, if (on) spec.id else null) } },
                body = when {
                    pinnedHere && choice.spec?.id != spec.id -> "已指定，但這個方向它不會翻，實際用 ${choice.spec?.shortName ?: "其他模型"}"
                    pinnedHere -> "已指定"
                    choice.spec?.id == spec.id -> "自動選用中"
                    else -> "目前用 ${choice.spec?.shortName ?: "—"}"
                },
            )
        }
    }
}
