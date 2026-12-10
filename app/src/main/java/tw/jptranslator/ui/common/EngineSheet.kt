package tw.jptranslator.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase

/**
 * 快速切換面板：點任何一頁左上角的引擎狀態就會出現，只管「這一頁的用法」要用哪些模型。
 * 每一種用法（對話、相機、螢幕、即時字幕、影片轉字幕）各自記住自己的選擇，預設「自動」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EngineSheet(useCase: UseCase, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        EngineSheetContent(useCase, onDismiss)
    }
}

@Composable
internal fun EngineSheetContent(useCase: UseCase, onDismiss: () -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val loaded by g.llm.loaded.collectAsState()

    // 狀態列顯示的是這個用法的模型
    CompositionLocalProvider(LocalUseCase provides useCase) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${useCase.label}用的引擎", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = { onDismiss(); nav.openUses() }) { Text("所有用途") }
            }
            Text(
                "${useCase.blurb}。每一種用法各自記住自己的模型；選「自動」就用已下載的裡面最適合這個用法的。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 換了模型之後，這裡馬上看得到「載入中…」「已就緒」
            EngineStatusBar(interactive = false)

            Spacer(Modifier.size(2.dp))
            GroupLabel("翻譯模式（所有用法共用）")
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

            for (slot in ModePlan.slots(useCase)) {
                Spacer(Modifier.size(2.dp))
                SlotPicker(useCase, slot, onDismiss)
            }

            if (loaded.isNotEmpty()) {
                Text(
                    "記憶體裡的翻譯模型：${loaded.joinToString("、") { tw.jptranslator.models.shortModelName(it) }}" +
                        "（換用法時不用重新載入）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}

/**
 * 一種用法裡的一樣（翻譯模型、日文語音、中文語音、文字辨識）：「自動」加上每個已下載、適用的模型。
 * 自動會挑哪一個直接寫在「自動」上；這個用法最建議的模型還沒下載時，在下面提一下。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SlotPicker(useCase: UseCase, slot: ModelSlot, onDismiss: () -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    val choice = remember(settings, states, useCase, slot) { g.chooser.choose(useCase, slot) }
    val options = remember(models, states, slot) {
        models.filter { it.kind == slot.kind && states[it.id] == InstallState.Installed && (slot.lang == null || slot.lang in it.languages) }
    }
    val openModels = {
        onDismiss()
        when (slot.kind) {
            ModelKind.LLM -> nav.openModels()
            ModelKind.ASR -> nav.openSpeechModels()
            ModelKind.OCR -> nav.openOcrModels()
        }
    }
    fun pin(id: String?) = g.settings.update { it.withPinned(useCase, slot, id) }

    GroupLabel(slot.label)
    if (options.isEmpty()) {
        NoticeCard("還沒有下載${slot.label}的模型", actionLabel = "去下載", onAction = openModels)
        return
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val auto = if (!choice.pinned) choice.spec?.let { "自動・${it.shortName}" } ?: "自動" else "自動"
        Pill(auto, !choice.pinned, { pin(null) })
        options.forEach { spec ->
            Pill(optionLabel(spec), choice.pinned && choice.spec?.id == spec.id, { pin(spec.id) })
        }
    }
    choice.better?.let { better ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "這個用法最建議 ${better.shortName}（${ModelManager.formatBytes(better.totalBytes)}），還沒下載",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = openModels) { Text("去下載") }
        }
    }
}

/** 選項上的名稱：只會一個方向的翻譯模型標出來。 */
internal fun optionLabel(spec: ModelSpec): String {
    val oneWay = spec.promptStyle.onlyFrom.takeIf { spec.kind == ModelKind.LLM }
    return if (oneWay != null) "${spec.shortName}（只${oneWay.short}→${oneWay.other.short}）" else spec.shortName
}
