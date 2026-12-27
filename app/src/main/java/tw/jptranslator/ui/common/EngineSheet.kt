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
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.models.Hardware
import tw.jptranslator.models.ModelFacts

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
 * 一種用法裡的一樣（翻譯模型、日文語音、中文語音、文字辨識）。
 * 最上面寫這個用法的建議（模型・推論・硬體），還沒下載時可以直接下載；
 * 下面是「自動」和每個已下載、適用的模型：每一個都寫用什麼推論、在哪個硬體上算，以及和建議的差在哪裡。
 * 翻譯模型另外可以選在哪裡算（照建議／NPU／CPU）。
 */
@Composable
internal fun SlotPicker(useCase: UseCase, slot: ModelSlot, onDismiss: () -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    @Suppress("UNUSED_VARIABLE")
    val placements by g.llm.placements.collectAsState()
    val choice = remember(settings, states, useCase, slot) { g.chooser.choose(useCase, slot) }
    val options = remember(models, states, slot) {
        models.filter { !it.retired && it.kind == slot.kind && states[it.id] == InstallState.Installed && (slot.lang == null || slot.lang in it.languages) }
    }
    val rec = remember(models, useCase, slot) { EngineInfo.recommended(useCase, slot) }
    val openModels = {
        onDismiss()
        when (slot.kind) {
            ModelKind.LLM -> nav.openModels()
            ModelKind.ASR -> nav.openSpeechModels()
            ModelKind.OCR -> nav.openOcrModels()
        }
    }
    fun pin(id: String?) = g.settings.update { it.withPinned(useCase, slot, id) }
    val scheme = MaterialTheme.colorScheme

    GroupLabel(slot.label)
    // 建議的組合（還沒下載時可以直接下載）
    if (rec != null) {
        val recState = states[rec.id] ?: InstallState.NotInstalled
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "建議：${rec.shortName}・${EngineInfo.runtimeAndHardware(rec, useCase)}" +
                    when (recState) {
                        is InstallState.Downloading -> "（下載中 ${(recState.fraction * 100).toInt()}%）"
                        InstallState.Installed -> ""
                        else -> "（還沒下載，${ModelManager.formatBytes(rec.totalBytes)}）"
                    },
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (recState == InstallState.NotInstalled && !rec.bundled) TextButton(onClick = { g.models.download(rec) }) { Text("下載") }
        }
    }
    if (options.isEmpty()) {
        NoticeCard("還沒有下載${slot.label}的模型", actionLabel = "去下載", onAction = openModels)
        return
    }
    val auto = choice.spec.takeIf { !choice.pinned }
    OptionRow(
        if (auto != null) "自動：${auto.shortName}" else "自動",
        !choice.pinned,
        { pin(null) },
        body = if (auto != null) {
            EngineInfo.runtimeAndHardware(auto, useCase) + when {
                auto.id == rec?.id -> "（建議）"
                rec != null && states[rec.id] == InstallState.Installed -> "（已下載的裡面更適合這個用法）"
                else -> "（建議的還沒下載，先用這個）"
            }
        } else "用已下載的裡面最適合這個用法的",
    )
    options.forEach { spec ->
        val body = buildString {
            append(EngineInfo.runtimeAndHardware(spec, useCase))
            if (spec.id == rec?.id) append("（建議）")
            EngineInfo.diffFromRecommended(spec, useCase, slot)?.let { append('\n').append(it) }
        }
        OptionRow(optionLabel(spec), choice.pinned && choice.spec?.id == spec.id, { pin(spec.id) }, body = body)
    }
    if (slot.kind == ModelKind.LLM && g.llmBackend.npuBundled) {
        choice.spec?.let { spec -> DevicePicker(useCase, spec) }
    }
}

/** 翻譯模型在哪裡算：照建議／NPU／CPU，各自寫出這個模型在手機上的速度和差別。 */
@Composable
private fun DevicePicker(useCase: UseCase, spec: ModelSpec) {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val pinned = settings.pinnedDevice(useCase)
    // 照建議時實際會用的（沒實測過的模型、語音也用 NPU 時是 CPU）
    val rec = if (g.llmDevice(useCase, spec, settings.withDevice(useCase, null)).wantsNpu) LlmDevice.NPU else LlmDevice.CPU
    val format = ModelFacts.npuUnsupported(spec)
    val whyCpu = when {
        rec != LlmDevice.CPU -> ""
        format != null -> "。這個檔案的壓縮格式（$format）NPU 不支援，只能用 CPU"
        !ModelFacts.npuTested(spec) -> "。這個模型還沒在 NPU 上實測過"
        g.llmBackend.npuHung -> "。NPU 這次沒有回應過，重新開啟 App 後會再試"
        g.llmBackend.npuStale -> "。NPU 的工作區已經關閉，重新開啟 App 後會再用"
        g.avoidNpu(spec) -> "。上次在 NPU 上翻譯時 App 被關閉，這次先用 CPU"
        g.speechOnNpu(useCase, settings) -> "。語音正在用 NPU，兩個一起用會互搶、翻譯慢好幾倍"
        else -> ""
    }
    fun set(d: LlmDevice?) = g.settings.update { it.withDevice(useCase, d) }
    fun speed(hw: Hardware) = ModelFacts.phoneSec(spec, hw)?.let { "一句約 $it 秒（手機實測）、" } ?: ""
    val npuFirst = ModelFacts.firstTokenSec(spec, Hardware.NPU)?.let { "第一個字約 $it 秒" } ?: "第一個字比 CPU 快很多"
    val cpuFirst = ModelFacts.firstTokenSec(spec, Hardware.CPU)?.let { "第一個字約 $it 秒" } ?: "第一個字比 NPU 慢"
    val npu = "${speed(Hardware.NPU)}讀入提示快 6～8 倍、$npuFirst；一次只翻一句"
    val cpu = "${speed(Hardware.CPU)}$cpuFirst；可以同時翻好幾句"
    Spacer(Modifier.size(2.dp))
    Text("${spec.shortName} 在哪裡算", style = MaterialTheme.typography.labelLarge)
    OptionRow(
        "照建議（${if (rec == LlmDevice.CPU) "CPU" else "NPU"}）",
        pinned == null,
        { set(null) },
        body = if (rec == LlmDevice.CPU) cpu + whyCpu else npu + "。NPU 不能用時自動改用 CPU",
    )
    if (format == null) OptionRow("NPU", pinned == LlmDevice.NPU, { set(LlmDevice.NPU) }, body = npu + if (rec == LlmDevice.NPU) "" else "（和建議不同）")
    OptionRow("CPU", pinned == LlmDevice.CPU, { set(LlmDevice.CPU) }, body = cpu + if (rec == LlmDevice.CPU) "" else "（和建議不同）")
    g.llmBackend.npuError.collectAsState().value?.let {
        Text("NPU 最近一次的錯誤：$it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

/** 選項上的名稱：只會一個方向的翻譯模型標出來。 */
internal fun optionLabel(spec: ModelSpec): String {
    val oneWay = spec.promptStyle.onlyFrom.takeIf { spec.kind == ModelKind.LLM }
    return if (oneWay != null) "${spec.shortName}（只${oneWay.short}→${oneWay.other.short}）" else spec.shortName
}
