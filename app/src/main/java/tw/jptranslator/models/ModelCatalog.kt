package tw.jptranslator.models

import kotlinx.serialization.Serializable
import tw.jptranslator.core.Lang

enum class ModelKind { ASR, LLM, OCR }

/** 語音辨識模型的架構（決定 sherpa-onnx 的設定方式）。 */
enum class AsrArch {
    SENSE_VOICE, QWEN3_ASR, TRANSDUCER, MOONSHINE, NEMO_CTC, FIRE_RED_CTC, FIRE_RED_AED, WHISPER, COHERE_TRANSCRIBE,
    /** Haas-ja v1.0（FastConformer＋TDT），sherpa-onnx 的 nemo_transducer。 */
    NEMO_TRANSDUCER,
    /** Haas-ja v1.5：sherpa-onnx 還不支援，直接用 ONNX Runtime 跑（OrtAsr）。 */
    HAAS_V15,
    /** Cohere Transcribe 2.0：sherpa-onnx 還不支援，直接用 ONNX Runtime 跑（OrtAsr）。 */
    COHERE_V2,
    /** 手機內建的語音辨識（Android SpeechRecognizer，只在手機上）；不是 sherpa-onnx。 */
    SYSTEM,
    /** Google ML Kit 的裝置上語音辨識（基本模式）；不是 sherpa-onnx。 */
    MLKIT,
    /** SenseVoice 的固定形狀版，用 ONNX Runtime（QNN 版）跑在 NPU／GPU 上；不是 sherpa-onnx。 */
    SENSE_VOICE_ACCEL,
}

/**
 * 翻譯模型的提示格式。[onlyFrom]：這種模型只會從這個語言翻出去（例如只會日翻中），null 是兩個方向都會。
 */
@Serializable
enum class PromptStyle(val label: String, val onlyFrom: Lang? = null) {
    /** 一般聊天模型（Qwen、Gemma…）：用模型內建的 chat template，加系統提示。 */
    CHAT("一般聊天模型"),
    /** 騰訊 HY-MT1.5、Hy-MT3 7B：官方建議的中文指令，套用 GGUF 內建的 chat template。 */
    HY_MT("HY-MT 翻譯模型"),
    /** 騰訊 Hy-MT3 1.8B：同樣的中文指令，但它的 chat template 換了一套特殊 token，要自己組。 */
    HY_MT3("Hy-MT3 1.8B 翻譯模型"),
    /** Google TranslateGemma：官方的翻譯提示格式。 */
    TRANSLATE_GEMMA("TranslateGemma"),
    /** Preferred Networks PLaMo 3 Translate：PFML3 格式。 */
    PLAMO("PLaMo 翻譯模型"),
    /** Bilibili Index-Translate：ChatML、不思考、中文指令。 */
    INDEX_TRANSLATE("Index-Translate"),
    /** SakuraLLM GalTransl：視覺小說、漫畫的日翻中，只會日文→中文。 */
    GALTRANSL("GalTransl（只會日翻中）", onlyFrom = Lang.JA),
    /** SakuraLLM Sakura v2：輕小說的日翻中，只會日文→中文。 */
    SAKURA("Sakura v2（只會日翻中）", onlyFrom = Lang.JA),
}

data class Sampling(
    val temperature: Float = 0.3f,
    val topK: Int = 20,
    val topP: Float = 0.8f,
    val minP: Float = 0.0f,
    val repeatPenalty: Float = 1.05f,
)

/** [sha256]：線上清單的檔案才有，下載完要核對。 */
data class ModelFile(val path: String, val url: String, val size: Long, val sha256: String = "")

data class ModelSpec(
    val id: String,
    val kind: ModelKind,
    val name: String,
    /** 綜合說明：適合什麼、實測的優缺點、授權上要注意的事。 */
    val description: String,
    val files: List<ModelFile>,
    /** 誰發布的（公司或團隊）。自己匯入的模型是空的。 */
    val publisher: String = "",
    /** 原始模型（不是轉檔）發布的年月，例如「2026 年 11 月」。 */
    val released: String = "",
    /**
     * 速度，在開發用的電腦（x86、4 核心）上實測，用來互相比較：
     * 翻譯模型是同一組 16 句旅遊對話「一句要幾秒」，語音模型是「10 秒的語音要辨識幾秒」，
     * 文字辨識是「一張畫面要幾秒」。
     */
    val speed: String = "",
    val languages: Set<Lang> = setOf(Lang.JA, Lang.ZH),
    /** 語音辨識：能不能自己判斷說的是哪種語言。不能的話，一定要先告訴它語言。 */
    val autoDetect: Boolean = true,
    val asrArch: AsrArch? = null,
    val promptStyle: PromptStyle = PromptStyle.CHAT,
    val sampling: Sampling = Sampling(),
    val recommended: Boolean = false,
    /** 語音辨識：說話途中要不要做即時預覽（太慢的模型關掉，免得拖慢整句辨識）。 */
    val livePreview: Boolean = true,
    /** 使用者自己匯入的 GGUF */
    val custom: Boolean = false,
    /** 停用了：不會被用到、也不能再下載；已經下載的在模型頁還看得到，可以刪掉釋放空間。 */
    val retired: Boolean = false,
    /** 線上清單拿掉了：已經下載的照樣能用，沒下載的不列出來、也不會自動挑到。 */
    val delisted: Boolean = false,
    /** 一句話的特點、手機實測的秒數（線上清單寫的；沒寫就查 [ModelFacts]）。 */
    val tagline: String = "",
    val phone: Map<Hardware, Double> = emptyMap(),
    /** 文字辨識：用漫畫版的偵測參數。 */
    val mangaOcr: Boolean = false,
) {
    val totalBytes: Long get() = files.sumOf { it.size }

    /** 內建在 App 裡、不用下載也不能刪的（例如 ML Kit 文字辨識）。 */
    val bundled: Boolean get() = files.isEmpty() && !custom

    /** 位置不夠的地方用的短名稱（去掉後面括號裡的說明）。 */
    val shortName: String get() = shortModelName(name)

    /** 卡片上寫的語言：只會一個方向的翻譯模型寫成「只會日本語 → 中文」。 */
    val languagesLabel: String
        get() {
            val oneWay = promptStyle.onlyFrom.takeIf { kind == ModelKind.LLM }
            return if (oneWay != null) "只會${oneWay.label} → ${oneWay.other.label}" else languages.joinToString("、") { it.label }
        }
}

/** 「Hy-MT3 1.8B（翻譯專用）」→「Hy-MT3 1.8B」 */
fun shortModelName(name: String): String = name.substringBefore('（').trim().ifEmpty { name }

/** 內建模型清單。檔案大小是 Hugging Face 上的實際大小，用來顯示進度與檢查下載是否完整。 */
object ModelCatalog {

    private fun hf(repo: String, path: String, size: Long) =
        ModelFile(path, "https://huggingface.co/$repo/resolve/main/$path", size)

    /*
     * 寫說明的規則（每個模型都一樣，畫面上分成「發布／速度／說明」三欄）：
     *   publisher、released：原始模型是誰、哪一年哪一月發布的（不是轉檔的人和日期）。
     *   speed：「等級・實測數字」。在開發用的電腦（x86、4 核心、4 條執行緒）上，沒有其他程式在跑的時候量的。
     *     語音：同一批錄音（日文 6 段共 58 秒、中文 4 段共 26 秒），換算成 10 秒語音要幾秒。
     *           很快 ≤0.3、快 ≤0.6、中等 ≤2、慢 >2。
     *     翻譯：同一組 16 句旅遊對話（日翻中 10 句、中翻日 6 句），寫「中位數（最短～最長）」。
     *           很快 ≤0.4、快 ≤0.9、中等 ≤1.5、偏慢 ≤2、慢 >2。
     *     文字辨識：同一張手機拍螢幕上漫畫的畫面（1080×1290，二十幾行字），偵測加辨識要幾秒。
     *           很快 ≤0.2、快 ≤0.5、中等 ≤1、慢 >1。只能在 Android 上跑的（ML Kit）沒辦法在電腦上量，
     *           改寫手機上看到的時間，並註明來源。
     *   description：能做什麼、適合什麼 → 實測看到的優缺點 → 要注意的事（授權、大小、限制）。
     *     只寫實際測到的結果；換模型檔或改提示格式之後要重新測、重新寫。
     */

    // ── 語音辨識（sherpa-onnx）──────────────────────────────────
    private const val SENSE_VOICE = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
    private const val QWEN3_ASR = "csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25"
    private const val WHISPER_TURBO = "csukuangfj/sherpa-onnx-whisper-turbo"
    private const val COHERE = "csukuangfj2/sherpa-onnx-cohere-transcribe-14-lang-int8-2026-04-01"
    private const val REAZON = "csukuangfj/reazonspeech-k2-v2"
    private const val MOONSHINE_JA = "csukuangfj2/sherpa-onnx-moonshine-base-ja-quantized-2026-02-27"
    private const val PARAKEET_JA = "csukuangfj/sherpa-onnx-nemo-parakeet-tdt_ctc-0.6b-ja-35000-int8"
    // Haas：固定在測過的版本；模型檔的格式還在變，換版本要重新測
    private const val HAAS_15 = "https://huggingface.co/third-intelligence/Haas-ja-v1.5-ONNX/resolve/c456bae7792f550169e40c6141ce311f112795c7/Haas-ja-v1.5-int8"
    private const val HAAS_10 = "https://huggingface.co/oboroge0/Haas-ja-v1.0-onnx-quantized/resolve/7f5ab0a4b1bf39db78afd6691eeecbc4f9d42e39"
    private const val HAAS_10_DIALOGUE = "https://huggingface.co/mikasa0231/Haas-ja-v1.0-dialogue-onnx-quantized/resolve/7577609f3576dc798059df7b0c44c8439e92c776"
    private const val COHERE_2_NANO = "https://huggingface.co/csukuangfj/sherpa-onnx-cohere-transcribe-2.0-nano-int8/resolve/e8087fbfca7657daa7b26e19b91f4c4ce4f366ac"

    private fun at(base: String, path: String, size: Long) = ModelFile(path, "$base/$path", size)

    private const val X_ASR = "csukuangfj2/sherpa-onnx-x-asr-zipformer-transducer-zh-en-punct-int8-2026-06-03"
    private const val FIRE_RED_CTC = "csukuangfj2/sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25"
    private const val FIRE_RED_AED = "csukuangfj2/sherpa-onnx-fire-red-asr2-zh_en-int8-2026-02-26"

    val asr: List<ModelSpec> = listOf(
        // ── 中文、日文都能辨識 ──
        ModelSpec(
            id = "sensevoice",
            kind = ModelKind.ASR,
            name = "SenseVoice Small",
            publisher = "中國 阿里巴巴 FunAudioLLM",
            released = "2024 年 7 月",
            speed = "很快・10 秒語音約 0.3 秒",
            description = "中文、日文都能辨識，會自動判斷語言、會加標點，檔案小，適合第一次使用和一般對話。" +
                "實測日文偶爾聽錯（雪崩、ヤンバルクイナ、測ります），中文把「開放時間」聽成「開飯時間」；" +
                "想更準可以改用下面的專用模型。",
            asrArch = AsrArch.SENSE_VOICE,
            recommended = true,
            // 用 2024-07-17 原版：實測 2025-09-09 版是粵語加強版，日文、國語都會被判成粵語而辨識錯誤
            files = listOf(
                hf(SENSE_VOICE, "model.int8.onnx", 239_233_841),
                hf(SENSE_VOICE, "tokens.txt", 315_894),
            ),
        ),
        ModelSpec(
            id = ASR_SENSE_VOICE_NPU,
            kind = ModelKind.ASR,
            name = "SenseVoice Small NPU 版（NPU／GPU 都能跑）",
            publisher = "中國 阿里巴巴 FunAudioLLM",
            released = "2024 年 7 月",
            speed = "很快・10 秒語音約 0.13 秒（ROG Phone 9 實機，NPU）",
            description = "已停用，不會再用到，可以刪除來釋放空間。實測和 NPU 翻譯在同一個 App 裡會互搶：" +
                "一次讓翻譯慢四倍，另一次它自己執行失敗。請用一般版的 SenseVoice，在 CPU 上 10 秒語音約 0.3 秒，結果相同。",
            asrArch = AsrArch.SENSE_VOICE_ACCEL,
            retired = true,
            files = listOf(
                ModelFile(
                    "sensevoice-npu-15s.onnx",
                    "https://github.com/j7johnny/rice-ball-translator/releases/download/npu-models/sensevoice-npu-15s.onnx",
                    937_411_963,
                ),
                hf(SENSE_VOICE, "tokens.txt", 315_894),
            ),
        ),
        ModelSpec(
            id = "qwen3-asr-0.6b",
            kind = ModelKind.ASR,
            name = "Qwen3-ASR 0.6B",
            publisher = "中國 阿里巴巴 Qwen 團隊",
            released = "2026 年 1 月",
            speed = "中等・10 秒語音約 1.5 秒",
            description = "中文、日文都能辨識，會自動判斷語言、會加標點。" +
                "實測中文四段全對（包含中英夾雜），日文則把「気象庁」聽成「局長」、「雪崩」聽成「滑り」；" +
                "比較適合拿來辨識中文。",
            asrArch = AsrArch.QWEN3_ASR,
            files = listOf(
                hf(QWEN3_ASR, "conv_frontend.onnx", 44_148_281),
                hf(QWEN3_ASR, "encoder.int8.onnx", 182_491_662),
                hf(QWEN3_ASR, "decoder.int8.onnx", 755_914_231),
                hf(QWEN3_ASR, "tokenizer/merges.txt", 1_671_853),
                hf(QWEN3_ASR, "tokenizer/tokenizer_config.json", 12_487),
                hf(QWEN3_ASR, "tokenizer/vocab.json", 2_776_833),
            ),
        ),
        ModelSpec(
            id = "whisper-large-v3-turbo",
            kind = ModelKind.ASR,
            name = "Whisper large-v3-turbo（中日都準・較慢）",
            publisher = "美國 OpenAI",
            released = "2024 年 10 月",
            speed = "中等・10 秒語音約 1.8 秒",
            description = "中文、日文都能辨識，會自動判斷語言、會加標點。" +
                "實測日文六段全對，連很短的句子也不漏；中文一般句子正確，中英夾雜較弱。適合重要的對話和影片轉字幕。" +
                "比較耗電，說話時不顯示即時預覽。",
            asrArch = AsrArch.WHISPER,
            livePreview = false,
            files = listOf(
                hf(WHISPER_TURBO, "turbo-encoder.int8.onnx", 674_716_297),
                hf(WHISPER_TURBO, "turbo-decoder.int8.onnx", 361_080_764),
                hf(WHISPER_TURBO, "turbo-tokens.txt", 816_730),
            ),
        ),
        ModelSpec(
            id = "cohere-transcribe",
            kind = ModelKind.ASR,
            name = "Cohere Transcribe（中日都準・檔案大）",
            publisher = "加拿大 Cohere",
            released = "2026 年 3 月",
            speed = "中等・10 秒語音約 1.3 秒",
            description = "中文、日文都能辨識，會加標點（另外還會英文、韓文等共 14 種語言）。" +
                "實測日文的專有名詞都對，比 Whisper 快三成左右，但連續幾句話時漏掉很短的第一句；中文一般句子正確，中英夾雜較弱。" +
                "不會自動判斷語言，所以不能用在「自動判斷語言」的場合；說話時不顯示即時預覽。是這裡檔案最大的語音模型。",
            asrArch = AsrArch.COHERE_TRANSCRIBE,
            autoDetect = false,
            livePreview = false,
            // encoder.int8.onnx.data 是 encoder 的權重，必須和 encoder.int8.onnx 放在同一個資料夾
            files = listOf(
                hf(COHERE, "encoder.int8.onnx", 3_090_822),
                hf(COHERE, "encoder.int8.onnx.data", 2_731_503_072),
                hf(COHERE, "decoder.int8.onnx", 153_250_705),
                hf(COHERE, "tokens.txt", 207_437),
            ),
        ),
        ModelSpec(
            id = "cohere-transcribe-2-nano",
            kind = ModelKind.ASR,
            name = "Cohere Transcribe 2.0 nano（中日都會）",
            publisher = "加拿大 Cohere",
            released = "2026 年 12 月",
            speed = "快・10 秒語音約 0.5 秒",
            description = "中文、日文都能辨識，會加標點。比上面的舊版快一倍多、檔案小三分之二，不用再下載 2.7 GB。" +
                "實測日文影片的準確度和 Haas v1.0 差不多，配樂、噪音下也穩，歌曲比較弱；" +
                "中文「開放時間」聽對，連續快速的中英夾雜會聽錯。不會自動判斷語言，不能用在「自動判斷語言」的場合。",
            asrArch = AsrArch.COHERE_V2,
            autoDetect = false,
            files = listOf(
                at(COHERE_2_NANO, "cohere-encoder.int8.onnx", 754_558_826),
                at(COHERE_2_NANO, "cohere-decoder.int8.onnx", 199_935_724),
                at(COHERE_2_NANO, "tokens.txt", 207_432),
            ),
        ),
        // ── 日文專用 ──
        ModelSpec(
            id = "haas-ja-v1.5",
            kind = ModelKind.ASR,
            name = "Haas-ja v1.5（日文專用・最準）",
            publisher = "日本 Third Intelligence",
            released = "2026 年 12 月",
            speed = "很快・10 秒語音約 0.2 秒",
            description = "只辨識日文，會加標點。對話、即時字幕、影片都建議用它。" +
                "實測動畫、戲劇、歌曲、配樂和噪音下都是這裡錯字最少的，歌曲也贏過 Whisper；ROG Phone 9 上 10 秒語音約 0.5 秒，比 SenseVoice 慢一倍，但即時字幕綽綽有餘。" +
                "只有噪音時很少亂出字；太短的回話偶爾會漏掉。",
            languages = setOf(Lang.JA),
            asrArch = AsrArch.HAAS_V15,
            // encoder_weights.bin 是 encoder 的權重，必須和 encoder.onnx 放在同一個資料夾
            files = listOf(
                at(HAAS_15, "encoder.onnx", 1_046_376),
                at(HAAS_15, "encoder_weights.bin", 655_100_928),
                at(HAAS_15, "decoder_step.onnx", 25_046_229),
                at(HAAS_15, "decoder_joint.onnx", 7_893_705),
                at(HAAS_15, "vocab.json", 23_661),
            ),
        ),
        ModelSpec(
            id = "haas-ja-v1.0-dialogue",
            kind = ModelKind.ASR,
            name = "Haas-ja v1.0 對話版（日文專用・抗雜音）",
            publisher = "日本 DeNA（以 Third Intelligence 的 Haas-ja v1.0 再訓練）",
            released = "2026 年 11 月",
            speed = "中等・10 秒語音約 0.9 秒",
            description = "只辨識日文，專門為面對面說話訓練，適合在吵的地方對話。" +
                "實測 60 段只有噪音的聲音一個字都沒亂出，清楚說的句子也是最準的；" +
                "但它會略過聽起來像背景的聲音，吵的時候「はい」這種短回話約四成沒有輸出。不適合影片和歌曲。",
            languages = setOf(Lang.JA),
            asrArch = AsrArch.NEMO_TRANSDUCER,
            // encoder.data 是 encoder 的權重，必須和 encoder.quantized.onnx 放在同一個資料夾
            files = listOf(
                at(HAAS_10_DIALOGUE, "encoder.quantized.onnx", 42_261_250),
                at(HAAS_10_DIALOGUE, "encoder.data", 410_744_064),
                at(HAAS_10_DIALOGUE, "decoder.onnx", 15_661_602),
                at(HAAS_10_DIALOGUE, "joiner.onnx", 12_158_641),
                at(HAAS_10_DIALOGUE, "tokens.txt", 28_704),
            ),
        ),
        ModelSpec(
            id = "haas-ja-v1.0-lite",
            kind = ModelKind.ASR,
            name = "Haas-ja v1.0 輕量版（日文專用）",
            publisher = "日本 Third Intelligence",
            released = "2026 年 10 月",
            speed = "中等・10 秒語音約 0.9 秒",
            description = "只辨識日文，會加標點，檔案比 v1.5 小三成。" +
                "實測動畫、戲劇、歌曲比 Parakeet 準，但比 v1.5 差一點，在電腦上也慢四倍；" +
                "只有噪音時比較容易亂出「ん」「音楽」這類字。空間夠的話建議用 v1.5。",
            languages = setOf(Lang.JA),
            asrArch = AsrArch.NEMO_TRANSDUCER,
            files = listOf(
                at(HAAS_10, "encoder.quantized.onnx", 42_261_252),
                at(HAAS_10, "encoder.data", 410_744_064),
                at(HAAS_10, "decoder.onnx", 15_661_602),
                at(HAAS_10, "joiner.onnx", 12_158_641),
                at(HAAS_10, "tokens.txt", 28_704),
            ),
        ),
        ModelSpec(
            id = "reazonspeech-k2-v2",
            kind = ModelKind.ASR,
            name = "ReazonSpeech k2 v2（日文專用・最快）",
            publisher = "日本 Reazon Holdings",
            released = "2024 年 7 月",
            speed = "很快・10 秒語音約 0.2 秒",
            description = "只辨識日文。用 3.5 萬小時日本電視節目的語音訓練，適合長時間看日文影片、直播時開著字幕。" +
                "實測專有名詞都對（雪崩、ヤンバルクイナ、測ります），是這裡最快的模型；" +
                "不加標點，連續幾句話時偶爾漏掉很短的第一句。",
            languages = setOf(Lang.JA),
            asrArch = AsrArch.TRANSDUCER,
            files = listOf(
                hf(REAZON, "encoder-epoch-99-avg-1.int8.onnx", 154_670_139),
                hf(REAZON, "decoder-epoch-99-avg-1.onnx", 11_767_836),
                hf(REAZON, "joiner-epoch-99-avg-1.int8.onnx", 2_696_970),
                hf(REAZON, "tokens.txt", 45_754),
            ),
        ),
        ModelSpec(
            id = "moonshine-base-ja",
            kind = ModelKind.ASR,
            name = "Moonshine Base（日文專用・最小）",
            publisher = "美國 Moonshine AI",
            released = "2025 年 10 月",
            speed = "很快・10 秒語音約 0.3 秒",
            description = "只辨識日文。檔案最小、會加標點，適合想省空間的時候。" +
                "實測大致正確，但把「測ります」聽成「わかります」，連續幾句話時偶爾漏掉很短的第一句。" +
                "授權是 Moonshine Community License，只能用在非商業用途。",
            languages = setOf(Lang.JA),
            asrArch = AsrArch.MOONSHINE,
            files = listOf(
                hf(MOONSHINE_JA, "encoder_model.ort", 31_326_816),
                hf(MOONSHINE_JA, "decoder_model_merged.ort", 109_424_424),
                hf(MOONSHINE_JA, "tokens.txt", 549_350),
            ),
        ),
        ModelSpec(
            id = "parakeet-tdt-ctc-0.6b-ja",
            kind = ModelKind.ASR,
            name = "Parakeet 0.6B 日文（日文專用・高準確）",
            publisher = "美國 NVIDIA",
            released = "2024 年 5 月",
            speed = "快・10 秒語音約 0.4 秒",
            description = "只辨識日文。實測專有名詞都對（雪崩、ヤンバルクイナ、測ります），會加問號等標點，" +
                "準確度接近 Whisper 而快四倍，適合要求準確的日文對話和影片轉字幕。" +
                "連續幾句話時偶爾漏掉很短的第一句。",
            languages = setOf(Lang.JA),
            asrArch = AsrArch.NEMO_CTC,
            files = listOf(
                hf(PARAKEET_JA, "model.int8.onnx", 655_542_604),
                hf(PARAKEET_JA, "tokens.txt", 28_557),
            ),
        ),
        // ── 中文專用 ──
        ModelSpec(
            id = "x-asr-zh-en",
            kind = ModelKind.ASR,
            name = "X-ASR 中英（中文專用・快）",
            publisher = "中國 X-ASR 專案（上海交通大學等）",
            released = "2026 年 5 月",
            speed = "很快・10 秒語音約 0.2 秒",
            description = "只辨識中文，可以夾雜英文。實測中英夾雜的句子辨識得最漂亮、會加標點，速度和 SenseVoice 一樣快，" +
                "適合說話常夾英文單字的人。和 SenseVoice 一樣把「開放時間」聽成「開飯時間」。",
            languages = setOf(Lang.ZH),
            asrArch = AsrArch.TRANSDUCER,
            files = listOf(
                hf(X_ASR, "encoder-epoch-99-avg-1.int8.onnx", 161_744_450),
                hf(X_ASR, "decoder-epoch-99-avg-1.onnx", 11_309_084),
                hf(X_ASR, "joiner-epoch-99-avg-1.int8.onnx", 2_581_422),
                hf(X_ASR, "tokens.txt", 58_806),
            ),
        ),
        ModelSpec(
            id = "fire-red-asr2-ctc",
            kind = ModelKind.ASR,
            name = "FireRedASR2 精簡版（中文專用）",
            publisher = "中國 小紅書 FireRedTeam",
            released = "2026 年 2 月",
            speed = "中等・10 秒語音約 1.7 秒",
            description = "只辨識中文。這是只用 CTC 分支的精簡版：實測國語比 SenseVoice 準（「開放時間」聽對），" +
                "但夾雜的英文單字會拼錯，也不加標點。想要更準請用下面的完整版。",
            languages = setOf(Lang.ZH),
            asrArch = AsrArch.FIRE_RED_CTC,
            files = listOf(
                hf(FIRE_RED_CTC, "model.int8.onnx", 775_861_420),
                hf(FIRE_RED_CTC, "tokens.txt", 79_172),
            ),
        ),
        ModelSpec(
            id = "fire-red-asr2-aed",
            kind = ModelKind.ASR,
            name = "FireRedASR2 完整版（中文專用・最準）",
            publisher = "中國 小紅書 FireRedTeam",
            released = "2026 年 2 月",
            speed = "慢・10 秒語音約 3 秒",
            description = "只辨識中文。和精簡版是同一個模型，但多用了注意力解碼器：實測四段中文全對，夾雜的英文也對（英文會以大寫顯示），" +
                "是這裡中文最準的，適合重要的對話。不加標點，速度慢，說話時不顯示即時預覽。",
            languages = setOf(Lang.ZH),
            asrArch = AsrArch.FIRE_RED_AED,
            livePreview = false,
            files = listOf(
                hf(FIRE_RED_AED, "encoder.int8.onnx", 817_286_833),
                hf(FIRE_RED_AED, "decoder.int8.onnx", 417_291_928),
                hf(FIRE_RED_AED, "tokens.txt", 79_172),
            ),
        ),
    )

    /** SenseVoice NPU／GPU 版的 id。 */
    const val ASR_SENSE_VOICE_NPU = "sensevoice-npu"

    /** 手機內建的語音辨識的 id。 */
    const val ASR_SYSTEM = "android-asr"

    /** ML Kit 語音辨識的 id。 */
    const val ASR_MLKIT = "mlkit-asr"

    /**
     * 不用下載的語音辨識（靠手機或 Google Play 服務的引擎）。速度是 ROG Phone 9 實機量的（電腦上不能跑）。
     * 都不會自己判斷語言，也太慢不適合說話途中的即時預覽；自動挑模型時排在所有下載的模型後面。
     */
    val asrBuiltIn: List<ModelSpec> = listOf(
        ModelSpec(
            id = ASR_SYSTEM,
            kind = ModelKind.ASR,
            name = "手機內建語音辨識（不用下載）",
            publisher = "美國 Google（Android System Intelligence）",
            released = "2021 年 10 月",
            speed = "中等・10 秒語音約 1.5 秒（ROG Phone 9 實機）",
            description = "用手機系統內建的離線語音辨識（和系統「即時字幕」同一套引擎），把錄到的聲音直接交給它，不經過畫面。" +
                "實測 7.2 秒的日文錄音只錯一個字。第一次用某個語言時，手機會自己下載語言包（約 1 分鐘，需要網路）。" +
                "要開著 Android System Intelligence；不會自己判斷語言，所以不能用在「自動判斷語言」的場合。",
            asrArch = AsrArch.SYSTEM,
            autoDetect = false,
            livePreview = false,
            files = emptyList(),
        ),
        ModelSpec(
            id = ASR_MLKIT,
            kind = ModelKind.ASR,
            name = "Google ML Kit 語音辨識（不用下載）",
            publisher = "美國 Google（ML Kit）",
            released = "2026 年 1 月",
            speed = "中等・10 秒語音約 1.6 秒（ROG Phone 9 實機）",
            description = "Google Play 服務提供的裝置上語音辨識（基本模式），有標點。實測 7.2 秒的日文錄音整段送進去 1.1 秒出結果。" +
                "第一次用某個語言時要下載它的模型（Google Play 服務負責，需要網路）。不會自己判斷語言。",
            asrArch = AsrArch.MLKIT,
            autoDetect = false,
            livePreview = false,
            files = emptyList(),
        ),
    )

    // ── 翻譯（llama.cpp GGUF）────────────────────────────────────
    private val hyMtSampling = Sampling(temperature = 0.7f, topK = 20, topP = 0.6f, repeatPenalty = 1.05f)
    private val qwenSampling = Sampling(temperature = 0.4f, topK = 20, topP = 0.8f, repeatPenalty = 1.05f)
    private val gemmaSampling = Sampling(temperature = 0.3f, topK = 64, topP = 0.95f, repeatPenalty = 1.0f)
    /** PLaMo、Index-Translate 官方都用 greedy（temperature 0）。 */
    private val greedySampling = Sampling(temperature = 0f, topK = 1, topP = 1f, repeatPenalty = 1.0f)

    val llm: List<ModelSpec> = listOf(
        // ── 小而快（2B 以下）──
        ModelSpec(
            id = "hy-mt3-1.8b",
            kind = ModelKind.LLM,
            name = "Hy-MT3 1.8B（翻譯專用）",
            publisher = "中國 騰訊混元",
            released = "2026 年 11 月",
            speed = "快・一句約 0.8 秒（0.3～1.6 秒）",
            description = "翻譯專用，中日雙向，會參考前幾句對話。速度、品質、大小最均衡，是日常對話和字幕的首選。" +
                "實測 16 句有 15 句意思正確，只有「這個可以退稅嗎」翻成「税控除」（扣稅），日翻中偶爾用詞偏硬。",
            promptStyle = PromptStyle.HY_MT3,
            sampling = hyMtSampling,
            recommended = true,
            files = listOf(hf("tencent/Hy-MT3-1.8B-GGUF", "Hy-MT3-1.8B-Q4_K_M.gguf", 1_348_432_160)),
        ),
        ModelSpec(
            id = "plamo-3-translate-0.8b",
            kind = ModelKind.LLM,
            name = "PLaMo 3 Translate 0.8B（翻譯專用・最快）",
            publisher = "日本 Preferred Networks",
            released = "2026 年 11 月",
            speed = "很快・一句約 0.3 秒（0.1～0.7 秒）",
            description = "翻譯專用，中日雙向，會參考前幾句對話，中翻日一律用禮貌體。是這裡最快、最小的翻譯模型，適合即時字幕和字很多的漫畫頁。" +
                "實測 16 句意思都對（退稅翻成「免税になりますか」），但長句比較直譯（「定休日」翻成「定期休息日」）。" +
                "授權是 PLaMo Community License，個人使用免費。",
            promptStyle = PromptStyle.PLAMO,
            sampling = greedySampling,
            files = listOf(hf("pfnet/plamo-3-translate-0.8b-GGUF", "plamo-3-translate-0.8b-Q4_K_M.gguf", 573_126_848)),
        ),
        ModelSpec(
            id = "plamo-3-translate-2b",
            kind = ModelKind.LLM,
            name = "PLaMo 3 Translate 2B（翻譯專用）",
            publisher = "日本 Preferred Networks",
            released = "2026 年 11 月",
            speed = "快・一句約 0.6 秒（0.3～1.3 秒）",
            description = "翻譯專用，中日雙向，會參考前幾句對話，中翻日一律用禮貌體，日文寫得自然，適合中文說給日本人聽的場合。" +
                "實測 16 句有 15 句意思正確（「お会計は別々で」→「請分開結帳」），「退稅」翻成「還付」而漏了「稅」，「定休日」翻成「定期休息日」。" +
                "授權是 PLaMo Community License，個人使用免費。",
            promptStyle = PromptStyle.PLAMO,
            sampling = greedySampling,
            files = listOf(hf("pfnet/plamo-3-translate-2b-GGUF", "plamo-3-translate-2b-Q4_0.gguf", 1_698_577_120)),
        ),
        ModelSpec(
            id = "index-translate-2b",
            kind = ModelKind.LLM,
            name = "Index-Translate 2B（翻譯專用）",
            publisher = "中國 Bilibili Index 團隊",
            released = "2026 年 9 月",
            speed = "快・一句約 0.6 秒（0.4～1.2 秒）",
            description = "翻譯專用（以 Qwen3.5 訓練），中日雙向，短句又快又通順，中翻日六句全對。" +
                "實測日翻中有 2 句出錯：車站廣播的「3 番線」翻成「3 號軌道」而語意不通，「チャーシュー」翻成「叉肉」。" +
                "不會參考前幾句對話。",
            promptStyle = PromptStyle.INDEX_TRANSLATE,
            sampling = greedySampling,
            files = listOf(hf("IndexTeam/Index-Translate-2B-GGUF", "Index-Translate-2B.Q4_K_M.gguf", 1_312_164_352)),
        ),
        // 不收 Qwen3.5 2B：實測中翻日會把「請不要加花生」翻成「請加」，過敏這類句子翻反很危險。
        // ── 中型（4B）──
        ModelSpec(
            id = "gemma-4-e4b",
            kind = ModelKind.LLM,
            name = "Gemma 4 E4B（通用・品質高）",
            publisher = "美國 Google DeepMind",
            released = "2026 年 4 月",
            speed = "中等・一句約 1.1 秒（0.5～2.8 秒）",
            description = "通用聊天模型，中日雙向，會參考前幾句對話。實測 16 句全對、用詞自然（味玉 → 溏心蛋、3 番線 → 三號月臺、退稅 → 免税），" +
                "是這次測試裡翻得最好的，速度也比其他 4B 快。缺點是檔案大、載入比較久，記憶體 12 GB 以上的手機才適合。",
            promptStyle = PromptStyle.CHAT,
            sampling = qwenSampling,
            files = listOf(hf("google/gemma-4-E4B-it-qat-q4_0-gguf", "gemma-4-E4B_q4_0-it.gguf", 5_154_941_280)),
        ),
        ModelSpec(
            id = "translategemma-4b",
            kind = ModelKind.LLM,
            name = "TranslateGemma 4B（翻譯專用）",
            publisher = "美國 Google",
            released = "2026 年 1 月",
            speed = "中等・一句約 1.4 秒（0.7～3.3 秒）",
            description = "翻譯專用（以 Gemma 3 訓練），中日雙向，一般句子自然，中翻日非常有禮貌，適合正式場合。" +
                "實測 16 句有 2 句翻錯：車站廣播翻成「第三條軌道」，動漫台詞「ここは俺に任せて先に行け」翻成「先離開，讓我來帶路」。" +
                "不會參考前幾句對話。",
            promptStyle = PromptStyle.TRANSLATE_GEMMA,
            sampling = gemmaSampling,
            files = listOf(hf("mradermacher/translategemma-4b-it-GGUF", "translategemma-4b-it.Q4_K_M.gguf", 2_489_909_760)),
        ),
        ModelSpec(
            id = "qwen3.5-4b",
            kind = ModelKind.LLM,
            name = "Qwen3.5 4B（通用）",
            publisher = "中國 阿里巴巴 Qwen 團隊",
            released = "2026 年 3 月",
            speed = "偏慢・一句約 1.6 秒（0.9～3.9 秒）",
            description = "通用聊天模型，中日雙向，會參考前幾句對話，日翻中流暢。" +
                "實測中翻日不穩：「我對花生過敏，請不要加花生」翻出來的日文語意不通，所以過敏、用藥這類重要的話請改用翻譯專用模型；" +
                "日翻中也把「味玉」翻成「蛋花」。",
            promptStyle = PromptStyle.CHAT,
            sampling = qwenSampling,
            files = listOf(hf("unsloth/Qwen3.5-4B-GGUF", "Qwen3.5-4B-Q4_K_M.gguf", 2_740_937_888)),
        ),
        ModelSpec(
            id = "galtransl-v4-4b",
            kind = ModelKind.LLM,
            name = "GalTransl v4 4B（漫畫、遊戲・只會日翻中）",
            publisher = "SakuraLLM 社群（sakuraumi、xd2333）",
            released = "2026 年 1 月",
            speed = "偏慢・一句約 1.8 秒（0.9～4.3 秒）",
            description = "專門翻視覺小說、漫畫、輕小說的日翻中模型，會參考前幾句來決定人稱和語氣，適合螢幕翻譯看漫畫、玩遊戲。" +
                "實測日翻中 10 句全對，口語台詞最自然（「お前、本気で言ってるのか」→「你這話是認真的嗎」、味玉 → 溏心蛋）。" +
                "只會日文翻中文：選了它之後中翻日會改用雲端，沒有雲端就不能翻。授權是 CC BY-NC-SA 4.0，只能用在非商業用途。",
            promptStyle = PromptStyle.GALTRANSL,
            sampling = Sampling(temperature = 0.3f, topK = 20, topP = 0.8f, repeatPenalty = 1.05f),
            files = listOf(hf("SakuraLLM/GalTransl-v4-4B-2601", "Galtransl-v4-4B-2601-Q5_K_S.gguf", 2_823_707_232)),
        ),
        // ── 大型（7B 以上，要 12 GB 以上記憶體）──
        ModelSpec(
            id = "index-translate-9b",
            kind = ModelKind.LLM,
            name = "Index-Translate 9B（翻譯專用・高品質）",
            publisher = "中國 Bilibili Index 團隊",
            released = "2026 年 9 月",
            speed = "慢・一句約 2.2 秒（1.1～4.6 秒）",
            description = "Index-Translate 的大型版本，中日雙向。實測 16 句只有菜名「味玉」翻成「味增蛋」這一處不對，" +
                "車站廣播翻得最道地（「3 號站臺」「黃色警戒線以內」），中翻日自然。比 Hy-MT3 7B 快一些。適合不趕時間的菜單、說明文字和影片字幕。" +
                "不會參考前幾句對話。檔案大，記憶體 12 GB 以上的手機才適合。",
            promptStyle = PromptStyle.INDEX_TRANSLATE,
            sampling = greedySampling,
            files = listOf(hf("IndexTeam/Index-Translate-9B-GGUF", "Index-Translate-9B.Q4_K_M.gguf", 5_780_090_304)),
        ),
        ModelSpec(
            id = "hy-mt3-7b",
            kind = ModelKind.LLM,
            name = "Hy-MT3 7B（翻譯專用・高品質）",
            publisher = "中國 騰訊混元",
            released = "2026 年 11 月",
            speed = "慢・一句約 3.0 秒（1.6～5.9 秒）",
            description = "Hy-MT3 的大型版本，中日雙向，會參考前幾句對話。實測 16 句的句意都對，中翻日六句自然又有禮貌（退稅 →「税金の還付を受けられますか」）；" +
                "日翻中的菜名不夠精確（チャーシュー → 滷肉），用詞偶爾偏硬。是這裡最慢的，適合不趕時間的菜單、說明文字和影片字幕。" +
                "檔案大，記憶體 12 GB 以上的手機才適合。",
            // 7B 的 chat template 和 1.8B 不同（與 HY-MT1.5 7B 相同），llama.cpp 認得，直接套用
            promptStyle = PromptStyle.HY_MT,
            sampling = hyMtSampling,
            files = listOf(hf("tencent/Hy-MT3-7B-GGUF", "Hy-MT3-7B-Q4_K_M.gguf", 5_145_531_232)),
        ),
        // 下面兩個的速度是用同一批字幕、照 GalTransl 4B 的比例換算的
        ModelSpec(
            id = "galtransl-7b-v3.7",
            kind = ModelKind.LLM,
            name = "GalTransl 7B v3.7（漫畫、字幕・只會日翻中）",
            publisher = "SakuraLLM 社群（sakuraumi、xd2333）",
            released = "2025 年 8 月",
            speed = "慢・一句約 2.3 秒（1.1～5.4 秒）",
            description = "GalTransl 的 7B 版，只會日文翻中文。實測 64 句日常、動作、旅遊、新聞字幕，口語和 4B 差不多自然，偶爾會漏掉半句；" +
                "多句一起翻時句數比 4B 少出錯。只比 4B 好一點點，想比較的人再下載。" +
                "檔案大，記憶體 12 GB 以上的手機才適合，不會自動選用，要在各功能上方的引擎晶片自己指定。授權是 CC BY-NC-SA 4.0，只能用在非商業用途。",
            promptStyle = PromptStyle.GALTRANSL,
            sampling = Sampling(temperature = 0.3f, topK = 20, topP = 0.8f, repeatPenalty = 1.05f),
            files = listOf(hf("SakuraLLM/Sakura-GalTransl-7B-v3.7", "Sakura-Galtransl-7B-v3.7-IQ4_XS.gguf", 4_250_296_192)),
        ),
        ModelSpec(
            id = "sakura-14b-v2",
            kind = ModelKind.LLM,
            name = "Sakura 14B v2.0 beta1（字幕、小說・只會日翻中）",
            publisher = "SakuraLLM 社群（sakuraumi）",
            released = "2026 年 12 月",
            speed = "慢・一句約 4.2 秒（2.1～10.0 秒）",
            description = "SakuraLLM 最新、最大的版本（還是測試版），只會日文翻中文。實測 64 句字幕是 Sakura 家族裡最通順、最少漏意思的，" +
                "但比 GalTransl 4B 好得不多，時間是 2 倍多，手機上應該會很燙（還沒在手機上試過）。" +
                "檔案 8.2 GB，記憶體 16 GB 以上的手機才適合，不會自動選用，要在各功能上方的引擎晶片自己指定。授權是 CC BY-NC-SA 4.0，只能用在非商業用途。",
            promptStyle = PromptStyle.SAKURA,
            sampling = Sampling(temperature = 0.3f, topK = 20, topP = 0.8f, repeatPenalty = 1.05f),
            files = listOf(hf("SakuraLLM/Sakura-14B-Qwen3-v2.0beta1-GGUF", "sakura-14b-qwen3-v2.0beta1-iq4xs.gguf", 8_180_360_480)),
        ),
        // 同一個模型的另一種壓縮：NPU 不會算 IQ4_XS，要用 Q4_K_M
        ModelSpec(
            id = SAKURA_14B_NPU,
            kind = ModelKind.LLM,
            name = "Sakura 14B v2.0 beta1 NPU 版（只會日翻中）",
            publisher = "SakuraLLM 社群（sakuraumi）",
            released = "2026 年 12 月",
            speed = "慢・一句約 2.1 秒（ROG Phone 9 實機，用 NPU）",
            description = "和上面的 Sakura 14B 是同一個模型，換成 NPU 會算的壓縮格式，品質應該一樣。" +
                "模型太大，NPU 的一個工作區放不下，所以分成四區放。24 GB 記憶體的 ROG Phone 9 實測載入 16 秒，記憶體不夠時會自動改用 CPU。" +
                "檔案 9 GB，載入前要有 8.3 GB 以上可用的記憶體，16 GB 的手機很勉強。授權是 CC BY-NC-SA 4.0，只能用在非商業用途。",
            promptStyle = PromptStyle.SAKURA,
            sampling = Sampling(temperature = 0.3f, topK = 20, topP = 0.8f, repeatPenalty = 1.05f),
            files = listOf(hf("SakuraLLM/Sakura-14B-Qwen3-v2.0beta1-GGUF", "sakura-14b-qwen3-v2.0beta1-q4km.gguf", 9_001_751_840)),
        ),
    )

    // ── 文字辨識（相機、螢幕翻譯）────────────────────────────────

    /** 內建的文字辨識（ML Kit）的 id，也是設定的預設值。 */
    const val OCR_BUILT_IN = "mlkit"

    /** Sakura 14B 給 NPU 用的檔案。 */
    const val SAKURA_14B_NPU = "sakura-14b-v2-npu"

    /** PP-OCR 模型資料夾裡的檔名：偵測模型、辨識模型、字表（官方版寫在辨識模型的設定 rec.yml 裡；漫畫版是一行一個字的 keys.txt）。 */
    const val OCR_DET = "det.onnx"
    const val OCR_REC = "rec.onnx"
    const val OCR_KEYS = "rec.yml"
    const val OCR_KEYS_TXT = "keys.txt"

    /** PP-OCRv6 漫畫版（偵測、後處理的參數和官方版不同，見 PaddleParams.MANGA）。 */
    const val OCR_MANGA = "pp-ocrv6-manga"

    /** Hugging Face 上固定在某一個版本的檔案（模型和字表要是同一版，不能跟著 main 變）。 */
    private fun pinned(repo: String, commit: String, remote: String, local: String, size: Long) =
        ModelFile(local, "https://huggingface.co/$repo/resolve/$commit/$remote", size)

    val ocr: List<ModelSpec> = listOf(
        ModelSpec(
            id = OCR_BUILT_IN,
            kind = ModelKind.OCR,
            name = "Google ML Kit（內建）",
            publisher = "美國 Google",
            released = "2022 年 8 月",
            speed = "快・手機上一張畫面不到 0.5 秒（從實機錄影估計，沒辦法在電腦上量）",
            description = "內建在 App 裡，不用下載，適合招牌、菜單、網頁這類橫排的字。" +
                "實測在 ROG Phone 9 上對著螢幕拍漫畫：按下去不到半秒就辨識完，但直排的對話框常把相鄰的幾欄橫著讀" +
                "（「各々が／学生として／自覚を持ち」讀成「をとが」「持し」），翻出來是亂的；同一句的兩欄有時也沒合在一起。",
            files = emptyList(),
        ),
        ModelSpec(
            id = OCR_MANGA,
            mangaOcr = true,
            kind = ModelKind.OCR,
            name = "PP-OCRv6 漫畫版（最推薦）",
            publisher = "Kellenok（以百度 PP-OCRv6 為基礎，用漫畫資料集 Manga109-s 再訓練）",
            released = "2026 年 11 月",
            speed = "快・一張畫面約 0.4 秒",
            description = "專門為漫畫、動畫畫面調過的 PP-OCRv6：直排的對話框一欄一欄讀，連手寫的狀聲詞也讀得到，橫排的招牌菜單也一樣好。" +
                "實測 6 頁公開的漫畫測試頁，字元正確率 94～96%（官方版 84～92%），例如「すごいのハッケン!!」「働き者の母親を持つと」官方版會讀錯；" +
                "合成的菜單照片、車站告示、App 畫面都是 100%；實機錄影的那頁漫畫每一欄都對。" +
                "找字的模型比官方版小很多，整張比官方版快三成左右。授權是 Apache-2.0。",
            recommended = true,
            files = listOf(
                pinned("Kellenok/PP-OCRv6_manga", "d65838996a00ef6b1c73ca3a700d7a8c5fbbef8a", "det/manga_det.onnx", OCR_DET, 1_816_958),
                pinned("Kellenok/PP-OCRv6_manga", "d65838996a00ef6b1c73ca3a700d7a8c5fbbef8a", "rec/manga_rec.onnx", OCR_REC, 21_334_702),
                pinned("Kellenok/PP-OCRv6_manga", "d65838996a00ef6b1c73ca3a700d7a8c5fbbef8a", "ppocrv6_dict.txt", OCR_KEYS_TXT, 76_327),
            ),
        ),
        ModelSpec(
            id = "pp-ocrv6-small",
            kind = ModelKind.OCR,
            name = "PP-OCRv6 small（官方版）",
            publisher = "中國 百度 PaddlePaddle",
            released = "2026 年 6 月",
            speed = "中等・一張畫面約 0.6 秒",
            description = "先把每一行（直排是每一欄）框出來再一行一行讀，適合漫畫、遊戲、小說這類直排的字，橫排也能讀。" +
                "實測用同一段實機錄影的畫面：ML Kit 讀錯的那幾個對話框每一欄都讀對，連續幾張畫面的結果也一致" +
                "（即時模式比較不會跳來跳去）；偵測時把畫面縮小一半仍然讀得到。比 ML Kit 慢，手機上的速度和耗電還沒有實測；" +
                "後來找到的漫畫版在同樣的測試裡更準、更快，一般用漫畫版就好；這個留給想比較的人。" +
                "載入或執行失敗時會自動改回 ML Kit。授權是 Apache-2.0。",
            files = listOf(
                pinned("PaddlePaddle/PP-OCRv6_small_det_onnx", "28fe5895c24fd108c19eb3e8479f4ab385fbfc62", "inference.onnx", OCR_DET, 9_880_512),
                pinned("PaddlePaddle/PP-OCRv6_small_rec_onnx", "b8f84f0b80c529de40b4fbb3544b84fa7233a513", "inference.onnx", OCR_REC, 21_159_378),
                pinned("PaddlePaddle/PP-OCRv6_small_rec_onnx", "b8f84f0b80c529de40b4fbb3544b84fa7233a513", "inference.yml", OCR_KEYS, 150_579),
            ),
        ),
    )

    val builtIn: List<ModelSpec> = asr + asrBuiltIn + llm + ocr

    /**
     * 設定裡選的模型不在（沒選過、或已經刪掉）時改用哪一個：照這個順序找第一個已下載的。
     * 和畫面上的排列順序分開，新加的模型一律接在後面——
     * 這樣更新 App、或下載新模型來試的時候，不會因為清單重排而悄悄換掉原本在用的模型。
     * 只會一個方向的模型排在最後。
     */
    private val fallbackOrder = listOf(
        // 翻譯：1.2.0 以前的順序
        "hy-mt3-1.8b", "plamo-3-translate-2b", "index-translate-2b", "qwen3.5-4b", "translategemma-4b", "hy-mt3-7b",
        // 1.3.0 新增
        "plamo-3-translate-0.8b", "gemma-4-e4b", "index-translate-9b", "galtransl-v4-4b",
        // 1.9.0 新增
        "galtransl-7b-v3.7", "sakura-14b-v2", SAKURA_14B_NPU,
        // 語音：1.2.0 以前的順序
        "sensevoice", "qwen3-asr-0.6b", "reazonspeech-k2-v2", "moonshine-base-ja", "parakeet-tdt-ctc-0.6b-ja",
        "fire-red-asr2-ctc", "whisper-large-v3-turbo",
        // 1.3.0 新增
        "x-asr-zh-en", "fire-red-asr2-aed", "cohere-transcribe",
        // 1.8.0 新增
        ASR_SENSE_VOICE_NPU,
        // 1.9.0 新增
        "haas-ja-v1.5", "haas-ja-v1.0-lite", "haas-ja-v1.0-dialogue", "cohere-transcribe-2-nano",
        // 1.8.0 新增：不用下載的（排在所有下載的後面）
        ASR_SYSTEM, ASR_MLKIT,
        // 文字辨識：內建的永遠在，排第一
        OCR_BUILT_IN, "pp-ocrv6-small", OCR_MANGA,
    )

    /** 備用順位，數字小的先用；不在清單裡的（自己匯入的模型）排最後。 */
    fun fallbackRank(id: String): Int = fallbackOrder.indexOf(id).let { if (it < 0) Int.MAX_VALUE else it }

    /** 從檔名猜提示格式（匯入自訂 GGUF 時用）。 */
    fun guessPromptStyle(fileName: String): PromptStyle {
        val n = fileName.lowercase()
        return when {
            ("hy-mt3" in n || "hymt3" in n) && "1.8b" in n -> PromptStyle.HY_MT3
            "hy-mt" in n || "hunyuan-mt" in n || "hymt" in n -> PromptStyle.HY_MT
            "translategemma" in n -> PromptStyle.TRANSLATE_GEMMA
            "plamo" in n && "translate" in n -> PromptStyle.PLAMO
            "index-translate" in n -> PromptStyle.INDEX_TRANSLATE
            "galtransl" in n -> PromptStyle.GALTRANSL
            "sakura" in n -> PromptStyle.SAKURA
            else -> PromptStyle.CHAT
        }
    }
}
