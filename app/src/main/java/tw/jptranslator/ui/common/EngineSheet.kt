package tw.jptranslator.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tw.jptranslator.ui.theme.paper
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec

/**
 * 快速切換面板：點任何一頁左上角的引擎狀態就會出現。
 * 換翻譯模式、本地翻譯模型、語音辨識模型都在這裡，不用離開目前的畫面。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EngineSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        EngineSheetContent(onDismiss)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EngineSheetContent(onDismiss: () -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    val installed = remember(models, states) { models.filter { states[it.id] == InstallState.Installed } }
    val llms = installed.filter { it.kind == ModelKind.LLM }
    val asrs = installed.filter { it.kind == ModelKind.ASR }
    val ocrs = installed.filter { it.kind == ModelKind.OCR }
    val ocrError by g.ocr.paddleError.collectAsState()
    val currentLlm = remember(settings, states) { g.translator.localModel() }
    val currentJa = remember(settings, states) { g.asr.modelFor(Lang.JA) }
    val currentZh = remember(settings, states) { g.asr.modelFor(Lang.ZH) }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("翻譯引擎", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { onDismiss(); nav.openModels() }) { Text("下載／管理模型") }
        }
        // 換了模型之後，這裡馬上看得到「切換中…」「已就緒」
        EngineStatusBar(interactive = false)

        Spacer(Modifier.size(2.dp))
        GroupLabel("翻譯模式")
        SegmentedChoice(
            EngineMode.entries.map { it to it.label },
            settings.engineMode,
            { mode -> g.settings.update { it.copy(engineMode = mode) } },
            Modifier.fillMaxWidth(),
            fill = true,
        )
        Text(
            settings.engineMode.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (settings.engineMode != EngineMode.LOCAL_ONLY && !settings.cloudReady) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "還沒有設定雲端 AI（服務商與 API Key）",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    // 「本地優先」沒設定雲端也能用，只是提醒；會用到雲端的模式才用紅字
                    color = if (settings.engineMode == EngineMode.LOCAL_FIRST) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
                TextButton(onClick = { onDismiss(); nav.openSettings() }) { Text("去設定") }
            }
        }

        Spacer(Modifier.size(2.dp))
        GroupLabel("本地翻譯模型")
        if (llms.isEmpty()) {
            NoticeCard("還沒有下載翻譯模型", actionLabel = "去下載") { onDismiss(); nav.openModels() }
        } else {
            Column(
                Modifier.paper(color = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                llms.forEach { spec ->
                    ModelRow(spec, selected = spec.id == currentLlm?.id) {
                        g.settings.update { it.copy(llmModelId = spec.id) }
                    }
                }
            }
        }

        Spacer(Modifier.size(2.dp))
        GroupLabel("語音辨識模型")
        if (asrs.isEmpty()) {
            NoticeCard("還沒有下載語音辨識模型", actionLabel = "去下載") { onDismiss(); nav.openSpeechModels() }
        } else {
            AsrRow("日文", asrs.filter { Lang.JA in it.languages }, currentJa?.id) { id ->
                g.settings.update { it.copy(asrJaModelId = id) }
            }
            AsrRow("中文", asrs.filter { Lang.ZH in it.languages }, currentZh?.id) { id ->
                g.settings.update { it.copy(asrZhModelId = id) }
            }
        }

        Spacer(Modifier.size(2.dp))
        GroupLabel("文字辨識引擎（相機、螢幕）")
        // 設定選的引擎還沒下載、或這次出錯時，實際用的是內建的
        val activeOcr = ocrs.firstOrNull { it.id == settings.ocrModelId && ocrError == null }?.id ?: ModelCatalog.OCR_BUILT_IN
        AsrRow("引擎", ocrs, activeOcr) { id ->
            g.ocr.retryPaddle()
            g.settings.update { it.copy(ocrModelId = id) }
        }
        if (ocrs.size < 2) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "直排的漫畫、遊戲文字可以改用 PP-OCRv6（要下載 30 MB）",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { onDismiss(); nav.openOcrModels() }) { Text("去下載") }
            }
        }
    }
}

@Composable
private fun ModelRow(spec: ModelSpec, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) scheme.primaryContainer else scheme.surfaceContainerLow)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (selected) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            null,
            Modifier.size(22.dp),
            tint = if (selected) scheme.primary else scheme.outline,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            spec.shortName,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
        )
        Text(
            ModelManager.formatBytes(spec.totalBytes),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AsrRow(label: String, options: List<ModelSpec>, selectedId: String?, onSelect: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(44.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (options.isEmpty()) {
            Text("沒有支援${label}的模型", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { spec -> Pill(spec.shortName, spec.id == selectedId, { onSelect(spec.id) }) }
            }
        }
    }
}
