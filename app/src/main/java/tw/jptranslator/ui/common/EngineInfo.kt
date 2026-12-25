package tw.jptranslator.ui.common

import tw.jptranslator.App
import tw.jptranslator.engine.asr.AsrAccel
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.ocr.NpuOcr
import tw.jptranslator.models.AsrArch
import tw.jptranslator.models.Hardware
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase

/**
 * 畫面上統一的「用什麼模型、什麼推論、在哪個硬體上算」：例如「Hy-MT3 1.8B・llama.cpp・NPU」。
 * 已經載入的寫實際的（自動模式下 NPU 失敗會改用 CPU，寫「CPU（NPU 不能用）」）。
 */
object EngineInfo {

    /** [spec] 用在 [useCase] 時預定在哪個硬體上算。 */
    fun hardware(spec: ModelSpec, useCase: UseCase): Hardware {
        val g = App.graph
        return when (spec.kind) {
            ModelKind.LLM -> if (g.llmDevice(useCase, spec).wantsNpu) Hardware.NPU else Hardware.CPU
            ModelKind.ASR -> when (spec.asrArch) {
                AsrArch.SENSE_VOICE_ACCEL -> when (g.settings.current.asrAccel) {
                    AsrAccel.AUTO, AsrAccel.NPU -> Hardware.NPU
                    AsrAccel.GPU -> Hardware.GPU
                    AsrAccel.CPU -> Hardware.CPU
                }
                AsrArch.SYSTEM, AsrArch.MLKIT -> Hardware.SERVICE
                else -> Hardware.CPU
            }
            ModelKind.OCR -> when {
                spec.bundled -> Hardware.SERVICE
                g.ocr.npuFor(spec) && g.ocr.npu?.usable == true -> Hardware.NPU
                else -> Hardware.CPU
            }
        }
    }

    /** 硬體的說明：預定的，加上實際的（和預定不同時）。 */
    fun hardwareLabel(spec: ModelSpec, useCase: UseCase): String {
        val g = App.graph
        val planned = hardware(spec, useCase)
        val actual: Hardware? = when (spec.kind) {
            ModelKind.LLM -> g.llm.placementOf(g.translator.llmModel(spec, useCase))?.let { if (it == LlmDevice.NPU) Hardware.NPU else Hardware.CPU }
            ModelKind.ASR -> if (spec.asrArch == AsrArch.SENSE_VOICE_ACCEL) {
                when (g.asr.accelUsed) {
                    AsrAccel.NPU -> Hardware.NPU
                    AsrAccel.GPU -> Hardware.GPU
                    AsrAccel.CPU -> Hardware.CPU
                    else -> null
                }
            } else null
            ModelKind.OCR -> null
        }
        return when {
            spec.kind == ModelKind.OCR && planned == Hardware.NPU ->
                if (g.ocr.npu?.status?.value?.phase == NpuOcr.Phase.READY) planned.label else "NPU（還沒準備好，先用 CPU）"
            planned == Hardware.SERVICE -> if (spec.kind == ModelKind.ASR && spec.asrArch == AsrArch.SYSTEM) "手機內建" else "Google Play 服務"
            actual != null && actual != planned -> "${actual.label}（${planned.label} 不能用）"
            else -> planned.label
        }
    }

    /** 「llama.cpp・NPU」 */
    fun runtimeAndHardware(spec: ModelSpec, useCase: UseCase): String =
        "${ModelFacts.runtime(spec)}・${hardwareLabel(spec, useCase)}"

    /** [useCase] 的 [slot] 建議的模型（已知的話）。 */
    fun recommended(useCase: UseCase, slot: ModelSlot): ModelSpec? = App.graph.models.spec(Recommended.model(useCase, slot))

    /** [spec] 和這個用法建議的模型差在哪裡；就是建議的那個時回傳 null。 */
    fun diffFromRecommended(spec: ModelSpec, useCase: UseCase, slot: ModelSlot): String? {
        val rec = recommended(useCase, slot) ?: return null
        if (rec.id == spec.id) return null
        val d = ModelFacts.diff(spec, hardware(spec, useCase), rec, hardware(rec, useCase))
        val tag = ModelFacts.tagline(spec)
        return listOf("和建議的 ${rec.shortName} 比：" + d.ifEmpty { "差不多" }, if (tag.isNotEmpty()) "特點：$tag" else "")
            .filter { it.isNotEmpty() }.joinToString("\n")
    }
}
