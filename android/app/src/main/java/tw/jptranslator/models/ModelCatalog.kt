package tw.jptranslator.models

import kotlinx.serialization.Serializable
import tw.jptranslator.core.Lang

enum class ModelKind { ASR, LLM }

/** 語音辨識模型的架構（決定 sherpa-onnx 的設定方式）。 */
enum class AsrArch { SENSE_VOICE, QWEN3_ASR, TRANSDUCER, MOONSHINE }

/** 翻譯模型的提示格式。 */
@Serializable
enum class PromptStyle(val label: String) {
    /** 一般聊天模型（Qwen、Gemma…）：用模型內建的 chat template，加系統提示。 */
    CHAT("一般聊天模型"),
    /** 騰訊 HY-MT / Hunyuan-MT 翻譯模型：官方建議的中文指令格式。 */
    HY_MT("HY-MT 翻譯模型"),
    /** Google TranslateGemma：官方的翻譯提示格式。 */
    TRANSLATE_GEMMA("TranslateGemma"),
}

data class Sampling(
    val temperature: Float = 0.3f,
    val topK: Int = 20,
    val topP: Float = 0.8f,
    val minP: Float = 0.0f,
    val repeatPenalty: Float = 1.05f,
)

data class ModelFile(val path: String, val url: String, val size: Long)

data class ModelSpec(
    val id: String,
    val kind: ModelKind,
    val name: String,
    val description: String,
    val files: List<ModelFile>,
    val languages: Set<Lang> = setOf(Lang.JA, Lang.ZH),
    val asrArch: AsrArch? = null,
    val promptStyle: PromptStyle = PromptStyle.CHAT,
    val sampling: Sampling = Sampling(),
    val recommended: Boolean = false,
    /** 使用者自己匯入的 GGUF */
    val custom: Boolean = false,
) {
    val totalBytes: Long get() = files.sumOf { it.size }
}

/** 內建模型清單。檔案大小是 Hugging Face 上的實際大小，用來顯示進度與檢查下載是否完整。 */
object ModelCatalog {

    private fun hf(repo: String, path: String, size: Long) =
        ModelFile(path, "https://huggingface.co/$repo/resolve/main/$path", size)

    // ── 語音辨識（sherpa-onnx）──────────────────────────────────
    val asr: List<ModelSpec> = listOf(
        ModelSpec(
            id = "sensevoice",
            kind = ModelKind.ASR,
            name = "SenseVoice Small",
            description = "中文、日文都能辨識，會自動判斷語言。速度最快，10 秒語音約 0.1 秒辨識完。建議先下載這個。",
            asrArch = AsrArch.SENSE_VOICE,
            recommended = true,
            // 用 2024-07-17 原版：實測 2025-09-09 版是粵語加強版，日文、國語都會被判成粵語而辨識錯誤
            files = listOf(
                hf("csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17", "model.int8.onnx", 239_233_841),
                hf("csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17", "tokens.txt", 315_894),
            ),
        ),
        ModelSpec(
            id = "qwen3-asr-0.6b",
            kind = ModelKind.ASR,
            name = "Qwen3-ASR 0.6B",
            description = "阿里 Qwen3 語音辨識，中日文準確度比 SenseVoice 高，口音、雜音、專有名詞處理較好，但比較慢、比較大。",
            asrArch = AsrArch.QWEN3_ASR,
            files = listOf(
                hf("csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25", "conv_frontend.onnx", 44_148_281),
                hf("csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25", "encoder.int8.onnx", 182_491_662),
                hf("csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25", "decoder.int8.onnx", 755_914_231),
                hf("csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25", "tokenizer/merges.txt", 1_671_853),
                hf("csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25", "tokenizer/tokenizer_config.json", 12_487),
                hf("csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25", "tokenizer/vocab.json", 2_776_833),
            ),
        ),
        ModelSpec(
            id = "reazonspeech-k2-v2",
            kind = ModelKind.ASR,
            name = "ReazonSpeech k2 v2（日文專用）",
            description = "用 3.5 萬小時日本電視節目語音訓練，聽日文影片、廣播特別準。只能辨識日文。",
            languages = setOf(Lang.JA),
            asrArch = AsrArch.TRANSDUCER,
            files = listOf(
                hf("csukuangfj/reazonspeech-k2-v2", "encoder-epoch-99-avg-1.int8.onnx", 154_670_139),
                hf("csukuangfj/reazonspeech-k2-v2", "decoder-epoch-99-avg-1.onnx", 11_767_836),
                hf("csukuangfj/reazonspeech-k2-v2", "joiner-epoch-99-avg-1.int8.onnx", 2_696_970),
                hf("csukuangfj/reazonspeech-k2-v2", "tokens.txt", 45_754),
            ),
        ),
        ModelSpec(
            id = "moonshine-base-ja",
            kind = ModelKind.ASR,
            name = "Moonshine Base（日文專用）",
            description = "很小很快的日文辨識模型，適合長時間開著字幕、想省電的時候。只能辨識日文。",
            languages = setOf(Lang.JA),
            asrArch = AsrArch.MOONSHINE,
            files = listOf(
                hf("csukuangfj2/sherpa-onnx-moonshine-base-ja-quantized-2026-02-27", "encoder_model.ort", 31_326_816),
                hf("csukuangfj2/sherpa-onnx-moonshine-base-ja-quantized-2026-02-27", "decoder_model_merged.ort", 109_424_424),
                hf("csukuangfj2/sherpa-onnx-moonshine-base-ja-quantized-2026-02-27", "tokens.txt", 549_350),
            ),
        ),
    )

    // ── 翻譯（llama.cpp GGUF）────────────────────────────────────
    private val hyMtSampling = Sampling(temperature = 0.7f, topK = 20, topP = 0.6f, repeatPenalty = 1.05f)
    private val qwenSampling = Sampling(temperature = 0.4f, topK = 20, topP = 0.8f, repeatPenalty = 1.05f)
    private val gemmaSampling = Sampling(temperature = 0.3f, topK = 64, topP = 0.95f, repeatPenalty = 1.0f)

    val llm: List<ModelSpec> = listOf(
        ModelSpec(
            id = "hy-mt1.5-1.8b",
            kind = ModelKind.LLM,
            name = "HY-MT1.5 1.8B（翻譯專用）",
            description = "騰訊的翻譯專用模型，中日雙向都準、速度最快（實測一句約 1～2 秒）。日常對話、字幕的首選。",
            promptStyle = PromptStyle.HY_MT,
            sampling = hyMtSampling,
            recommended = true,
            files = listOf(hf("tencent/HY-MT1.5-1.8B-GGUF", "HY-MT1.5-1.8B-Q4_K_M.gguf", 1_133_080_512)),
        ),
        // 不收 Qwen3.5 2B：實測中翻日會把「請不要加花生」翻成「請加」，過敏這類句子翻反很危險。
        ModelSpec(
            id = "qwen3.5-4b",
            kind = ModelKind.LLM,
            name = "Qwen3.5 4B",
            description = "通用模型，會參考前幾句對話來翻；日翻中自然流暢，中翻日偶爾漏譯，重要的話建議改用翻譯專用模型。",
            promptStyle = PromptStyle.CHAT,
            sampling = qwenSampling,
            files = listOf(hf("unsloth/Qwen3.5-4B-GGUF", "Qwen3.5-4B-Q4_K_M.gguf", 2_740_937_888)),
        ),
        ModelSpec(
            id = "translategemma-4b",
            kind = ModelKind.LLM,
            name = "TranslateGemma 4B",
            description = "Google 以 Gemma 3 訓練的翻譯專用模型，用詞最自然、穩定，速度約 1.8B 的一半。",
            promptStyle = PromptStyle.TRANSLATE_GEMMA,
            sampling = gemmaSampling,
            files = listOf(hf("mradermacher/translategemma-4b-it-GGUF", "translategemma-4b-it.Q4_K_M.gguf", 2_489_909_760)),
        ),
        ModelSpec(
            id = "hy-mt1.5-7b",
            kind = ModelKind.LLM,
            name = "HY-MT1.5 7B（翻譯專用・高品質）",
            description = "HY-MT 的大型版本，翻得最精準，但速度約 1.8B 的 3～4 倍慢。適合不趕時間的菜單、說明文字；需要 12 GB 以上記憶體。",
            promptStyle = PromptStyle.HY_MT,
            sampling = hyMtSampling,
            files = listOf(hf("tencent/HY-MT1.5-7B-GGUF", "HY-MT1.5-7B-Q4_K_M.gguf", 4_624_649_312)),
        ),
    )

    val builtIn: List<ModelSpec> = asr + llm

    /** 從檔名猜提示格式（匯入自訂 GGUF 時用）。 */
    fun guessPromptStyle(fileName: String): PromptStyle {
        val n = fileName.lowercase()
        return when {
            "hy-mt" in n || "hunyuan-mt" in n || "hymt" in n -> PromptStyle.HY_MT
            "translategemma" in n -> PromptStyle.TRANSLATE_GEMMA
            else -> PromptStyle.CHAT
        }
    }
}
