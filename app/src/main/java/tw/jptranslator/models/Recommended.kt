package tw.jptranslator.models

import tw.jptranslator.engine.llm.LlmDevice

/** 在哪個硬體上算（顯示用）。 */
enum class Hardware(val label: String) {
    CPU("CPU"),
    NPU("NPU"),
    GPU("GPU"),

    /** 手機或 Google Play 服務提供的引擎（App 不知道它用什麼硬體）。 */
    SERVICE("系統服務"),
}

/**
 * 每一種用法的建議組合（模型＋在哪裡算），也就是「自動」的預設。依 ROG Phone 9 實測（docs/手機推論實測報告.md）：
 *
 * - 對話：Hy-MT3 1.8B 在 NPU（一句 0.37 秒、首字 0.04 秒；CPU 0.54 秒、首字 0.23 秒）。
 *   語音用 SenseVoice NPU 版（10 秒語音 0.06 秒，會自動判斷中日文，「自動對話」也能用）。
 * - 相機、螢幕：一次很多塊字，Hy-MT3 1.8B 在 CPU 同時翻好幾句（NPU 一次只能翻一句）。文字辨識用 PP-OCRv6 漫畫版。
 * - 即時字幕：最快的 PLaMo 0.8B 在 NPU（一句 0.11 秒），語音同樣用 SenseVoice NPU 版。
 * - 影片轉字幕：不趕時間、準確優先：日文語音用 Whisper turbo（日文六段全對），翻譯用 Hy-MT3 1.8B 在 NPU。
 *
 * 一鍵下載全部約 3.9 GB（Hy-MT3 1.8B、PLaMo 0.8B、SenseVoice NPU 版、Whisper turbo、PP-OCRv6 漫畫版）。
 */
object Recommended {

    const val HY_MT3 = "hy-mt3-1.8b"
    const val PLAMO_08 = "plamo-3-translate-0.8b"
    const val WHISPER = "whisper-large-v3-turbo"

    /** [useCase] 的 [slot] 建議用哪個模型（這個用法沒有這一樣時是 null）。 */
    fun model(useCase: UseCase, slot: ModelSlot): String? {
        if (slot !in ModePlan.slots(useCase)) return null
        return when (slot) {
            ModelSlot.LLM -> if (useCase == UseCase.LIVE_SUBTITLE) PLAMO_08 else HY_MT3
            ModelSlot.ASR_JA -> if (useCase == UseCase.VIDEO_SUBTITLE) WHISPER else ModelCatalog.ASR_SENSE_VOICE_NPU
            ModelSlot.ASR_ZH -> ModelCatalog.ASR_SENSE_VOICE_NPU
            ModelSlot.OCR -> ModelCatalog.OCR_MANGA
        }
    }

    /** [useCase] 的翻譯模型建議在哪裡算：一次很多塊字的（相機、螢幕）用 CPU 同時翻；一句一句來的用 NPU。 */
    fun llmDevice(useCase: UseCase): LlmDevice = when (useCase) {
        UseCase.CAMERA, UseCase.SCREEN -> LlmDevice.CPU
        else -> LlmDevice.NPU
    }

    /** 為什麼這樣搭（顯示在用途卡片上）。 */
    fun why(useCase: UseCase): String = when (useCase) {
        UseCase.CONVERSATION -> "一次一句、要快：翻譯和語音都放 NPU。NPU 讀入提示快很多，第一個字約 0.04 秒就出來"
        UseCase.CAMERA -> "一次很多塊字：翻譯用 CPU 同時翻好幾句（NPU 一次只能翻一句）；漫畫版文字辨識直排橫排都準"
        UseCase.SCREEN -> "畫面上很多句：翻譯用 CPU 同時翻好幾句；漫畫版文字辨識讀得到直排對話框和手寫字"
        UseCase.LIVE_SUBTITLE -> "跟著聲音、越快越好：最快的 PLaMo 0.8B 放 NPU（一句約 0.1 秒），語音也放 NPU"
        UseCase.VIDEO_SUBTITLE -> "不趕時間、準確優先：日文語音用最準的 Whisper turbo，翻譯放 NPU"
    }

    /** [useCase] 建議的所有模型 id。 */
    fun ids(useCase: UseCase): List<String> = ModePlan.slots(useCase).mapNotNull { model(useCase, it) }.distinct()

    /** 所有用法建議的模型 id（一鍵下載用）。 */
    fun allIds(): List<String> = UseCase.entries.flatMap(::ids).distinct()
}

/**
 * 模型的補充資料：一句話的特點、手機實測速度、用什麼推論。比較兩個模型（[diff]）時用。
 * 手機實測：翻譯是「一句的中位數（秒）」，語音是「10 秒語音要幾秒」。
 */
object ModelFacts {

    /** 一句話的特點（和建議的比較時顯示）。 */
    private val taglines = mapOf(
        "hy-mt3-1.8b" to "速度、品質、大小最均衡；會參考前幾句",
        "plamo-3-translate-0.8b" to "最快、最小；長句比較直譯",
        "plamo-3-translate-2b" to "中翻日的日文最自然（禮貌體）",
        "index-translate-2b" to "短句快又通順；不參考前幾句，車站廣播會翻錯",
        "gemma-4-e4b" to "翻得最好（16 句全對、用詞自然），檔案最大",
        "translategemma-4b" to "中翻日很有禮貌；有 2 句翻錯",
        "qwen3.5-4b" to "日翻中流暢；中翻日不穩（過敏、用藥別用它）",
        "galtransl-v4-4b" to "漫畫、遊戲口語最自然；只會日翻中",
        "index-translate-9b" to "高品質，車站廣播最道地；慢、檔案大",
        "hy-mt3-7b" to "高品質、中翻日自然有禮；最慢",
        "sensevoice" to "中日自動判斷、有標點；偶爾聽錯專有名詞",
        ModelCatalog.ASR_SENSE_VOICE_NPU to "和 SenseVoice 結果相同，在 NPU 上快約五倍；第一次要編譯約 2 分鐘",
        "qwen3-asr-0.6b" to "中文最準（含中英夾雜）；日文較弱",
        "whisper-large-v3-turbo" to "日文最準（連短句也不漏）；慢、耗電，沒有即時預覽",
        "cohere-transcribe" to "日文專有名詞準；不會自動判斷語言，檔案最大",
        "reazonspeech-k2-v2" to "日文專有名詞準、最快；沒有標點",
        "moonshine-base-ja" to "日文、最小；偶爾聽錯",
        "parakeet-tdt-ctc-0.6b-ja" to "日文專有名詞準、有標點；準確度接近 Whisper",
        "x-asr-zh-en" to "中英夾雜最漂亮、有標點",
        "fire-red-asr2-ctc" to "國語比 SenseVoice 準；英文會拼錯、沒有標點",
        "fire-red-asr2-aed" to "中文最準（含英文）；慢、沒有標點",
        ModelCatalog.ASR_SYSTEM to "不用下載、邊聽邊辨識的系統引擎；要指定語言",
        ModelCatalog.ASR_MLKIT to "不用下載、有標點；要指定語言",
        ModelCatalog.OCR_BUILT_IN to "不用下載；直排漫畫常讀錯",
        ModelCatalog.OCR_MANGA to "直排、橫排、手寫狀聲詞都準",
        "pp-ocrv6-small" to "直排也能讀；漫畫版更準更快",
    )

    /** ROG Phone 9 上實測的速度（見 docs/手機推論實測報告.md）。 */
    private val phone: Map<String, Map<Hardware, Double>> = mapOf(
        "hy-mt3-1.8b" to mapOf(Hardware.CPU to 0.54, Hardware.NPU to 0.37),
        "plamo-3-translate-0.8b" to mapOf(Hardware.CPU to 0.14, Hardware.NPU to 0.11),
        "plamo-3-translate-2b" to mapOf(Hardware.CPU to 0.47, Hardware.NPU to 0.35),
        "index-translate-2b" to mapOf(Hardware.CPU to 0.55, Hardware.NPU to 0.30),
        "sensevoice" to mapOf(Hardware.CPU to 0.28),
        ModelCatalog.ASR_SENSE_VOICE_NPU to mapOf(Hardware.NPU to 0.06, Hardware.GPU to 0.26, Hardware.CPU to 0.96),
        ModelCatalog.ASR_SYSTEM to mapOf(Hardware.SERVICE to 1.5),
        ModelCatalog.ASR_MLKIT to mapOf(Hardware.SERVICE to 1.6),
    )

    /** 翻譯模型第一個字出來要幾秒（手機實測；CPU 只量了 Hy-MT3 1.8B）。 */
    private val firstToken: Map<String, Map<Hardware, Double>> = mapOf(
        "hy-mt3-1.8b" to mapOf(Hardware.NPU to 0.04, Hardware.CPU to 0.23),
        "plamo-3-translate-0.8b" to mapOf(Hardware.NPU to 0.02),
        "plamo-3-translate-2b" to mapOf(Hardware.NPU to 0.06),
        "index-translate-2b" to mapOf(Hardware.NPU to 0.05),
    )

    fun firstTokenSec(spec: ModelSpec, hw: Hardware): Double? = firstToken[spec.id]?.get(hw)

    fun tagline(spec: ModelSpec): String = taglines[spec.id] ?: if (spec.custom) "自己匯入的模型" else ""

    fun phoneSec(spec: ModelSpec, hw: Hardware): Double? = phone[spec.id]?.get(hw)

    /** 用什麼推論（框架）。 */
    fun runtime(spec: ModelSpec): String = when (spec.kind) {
        ModelKind.LLM -> "llama.cpp"
        ModelKind.ASR -> when (spec.asrArch) {
            AsrArch.SENSE_VOICE_ACCEL -> "ONNX Runtime（QNN）"
            AsrArch.SYSTEM -> "Android 語音辨識服務"
            AsrArch.MLKIT -> "Google ML Kit"
            else -> "sherpa-onnx"
        }
        ModelKind.OCR -> if (spec.bundled) "Google ML Kit" else "ONNX Runtime"
    }

    /** 這個模型能在哪些硬體上跑（模型頁上顯示）。 */
    fun hardwareChoices(spec: ModelSpec, npuBundled: Boolean): String = when (spec.kind) {
        ModelKind.LLM -> if (npuBundled) "CPU 或 NPU（每個用法各自選）" else "CPU"
        ModelKind.ASR -> when (spec.asrArch) {
            AsrArch.SENSE_VOICE_ACCEL -> "NPU、GPU 或 CPU（設定裡選）"
            AsrArch.SYSTEM -> "手機內建的語音服務（Android System Intelligence）"
            AsrArch.MLKIT -> "Google Play 服務"
            else -> "CPU"
        }
        ModelKind.OCR -> if (spec.bundled) "Google ML Kit（CPU）" else "CPU"
    }

    /** 電腦上量的速度（[ModelSpec.speed] 裡的數字），沒有就是 null。 */
    fun pcSec(spec: ModelSpec): Double? {
        if ("實機" in spec.speed) return null
        return Regex("約 ([\\d.]+) 秒").find(spec.speed)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    /**
     * [alt] 和建議的 [rec] 差在哪裡（一行）：速度、下載大小、能翻的方向／語言。
     * [altHw]、[recHw]：兩邊各在哪個硬體上算（用來挑手機實測的數字）。
     */
    fun diff(alt: ModelSpec, altHw: Hardware, rec: ModelSpec, recHw: Hardware): String {
        val parts = mutableListOf<String>()
        speedDiff(alt, altHw, rec, recHw)?.let(parts::add)
        val delta = alt.totalBytes - rec.totalBytes
        when {
            alt.bundled && !rec.bundled -> parts += "不用下載"
            kotlin.math.abs(delta) >= 50_000_000 ->
                parts += (if (delta > 0) "多 " else "少 ") + ModelManager.formatBytes(kotlin.math.abs(delta))
        }
        if (alt.kind == ModelKind.LLM) alt.promptStyle.onlyFrom?.let { parts += "只會${it.label}翻${it.other.label}" }
        if (alt.kind == ModelKind.ASR) {
            if (alt.languages.size == 1) parts += "只認${alt.languages.first().label}"
            if (!alt.autoDetect && rec.autoDetect) parts += "不會自動判斷語言"
        }
        return parts.joinToString("・")
    }

    private fun speedDiff(alt: ModelSpec, altHw: Hardware, rec: ModelSpec, recHw: Hardware): String? {
        val a = phoneSec(alt, altHw)
        val r = phoneSec(rec, recHw)
        if (a != null && r != null) return ratio(a, r, "手機實測")
        val ap = pcSec(alt)
        val rp = pcSec(rec)
        // 兩邊都在 CPU 上算才能用電腦的數字比；建議的在 NPU 上時，寫出建議的手機數字給人參考
        if (ap != null && rp != null && altHw == recHw) return ratio(ap, rp, "電腦實測")
        if (ap != null && r != null) return "速度：${unit(alt)}約 $ap 秒（電腦）；建議的約 $r 秒（手機 ${recHw.label}）"
        return null
    }

    private fun unit(spec: ModelSpec) = when (spec.kind) {
        ModelKind.LLM -> "一句"
        ModelKind.ASR -> "10 秒語音"
        ModelKind.OCR -> "一張畫面"
    }

    private fun ratio(a: Double, r: Double, basis: String): String {
        val x = a / r
        return when {
            x >= 1.25 -> "慢約 ${"%.1f".format(x)} 倍（$basis）"
            x <= 0.8 -> "快約 ${"%.1f".format(1 / x)} 倍（$basis）"
            else -> "速度差不多（$basis）"
        }
    }
}
