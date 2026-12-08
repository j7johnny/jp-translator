package tw.jptranslator.core

/** 雲端服務的呼叫方式。 */
enum class ApiStyle {
    /** Anthropic 官方 SDK */
    ANTHROPIC,

    /** 相容 OpenAI 的 Chat Completions API */
    OPENAI_COMPATIBLE,
}

/** 各家服務推薦的模型。 */
data class CloudModelOption(
    val id: String,
    val label: String,
    val note: String,
    /** 能不能看照片（相機的「雲端精翻」需要） */
    val vision: Boolean = true,
    /** 額外送出的參數（JSON 物件字串），例如降低思考強度讓翻譯更快 */
    val extra: String? = null,
)

/**
 * 雲端備援可以選的服務。每家各自存一把 API Key，切換時不會弄丟。
 * 模型清單是推薦值；設定頁也能輸入其他模型名稱，或按「載入模型清單」向服務查詢。
 */
enum class CloudProvider(
    val label: String,
    val shortName: String,
    val description: String,
    val style: ApiStyle,
    val baseUrl: String,
    /** 建立 API Key 的網頁 */
    val keyUrl: String,
    val models: List<CloudModelOption>,
    /** 支援 response_format = json_schema（照片翻譯的結構化輸出） */
    val jsonSchema: Boolean = true,
    /** 限制輸出長度的參數名稱 */
    val maxTokensField: String = "max_tokens",
    /** 照片翻譯允許的最大輸出長度 */
    val imageMaxTokens: Int = 8192,
    /** 金鑰可以留空（自架的服務） */
    val keyOptional: Boolean = false,
    val extraHeaders: Map<String, String> = emptyMap(),
) {
    ANTHROPIC(
        label = "Claude（Anthropic）",
        shortName = "Claude",
        description = "翻譯最自然、照片精翻最準。",
        style = ApiStyle.ANTHROPIC,
        baseUrl = "https://api.anthropic.com",
        keyUrl = "https://platform.claude.com/settings/keys",
        models = listOf(
            CloudModelOption("claude-opus-5-5", "Claude Opus 5.5", "品質最好"),
            CloudModelOption("claude-sonnet-5-5", "Claude Sonnet 5.5", "品質與速度平衡"),
            CloudModelOption("claude-haiku-5-5", "Claude Haiku 5.5", "最快、最便宜"),
        ),
    ),

    // 以下各家的模型與參數依 2026 年 12 月的官方文件；名稱若有變動，可在設定頁按「載入模型清單」選新的。
    // 翻譯講求速度，所以都明確送出最低的思考強度（各模型能接受的最低值不同，送錯會被拒絕）。
    GEMINI(
        label = "Gemini（Google）",
        shortName = "Gemini",
        description = "有免費額度，速度快，照片辨識也很好。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        keyUrl = "https://aistudio.google.com/apikey",
        models = listOf(
            CloudModelOption("gemini-3.8-flash", "Gemini 3.8 Flash", "品質與速度平衡", extra = """{"reasoning_effort":"low"}"""),
            CloudModelOption("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", "最快、最便宜", extra = """{"reasoning_effort":"minimal"}"""),
            CloudModelOption("gemini-4-neon", "Gemini 4 Neon", "品質最好", extra = """{"reasoning_effort":"low"}"""),
        ),
        imageMaxTokens = 16384,
    ),
    OPENAI(
        label = "OpenAI（GPT）",
        shortName = "OpenAI",
        description = "ChatGPT 背後的模型，翻譯穩定。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "https://api.openai.com/v1",
        keyUrl = "https://platform.openai.com/api-keys",
        models = listOf(
            CloudModelOption("gpt-6.1-terra", "GPT-6.1 Terra", "品質與速度平衡", extra = """{"reasoning_effort":"none"}"""),
            CloudModelOption("gpt-6-luna", "GPT-6 Luna", "最快、最便宜", extra = """{"reasoning_effort":"none"}"""),
            CloudModelOption("gpt-6.2-sol", "GPT-6.2 Sol", "品質最好", extra = """{"reasoning_effort":"low"}"""),
        ),
        maxTokensField = "max_completion_tokens",
        imageMaxTokens = 16384,
    ),
    DEEPSEEK(
        label = "DeepSeek",
        shortName = "DeepSeek",
        description = "價格很低，中文能力強。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "https://api.deepseek.com",
        keyUrl = "https://platform.deepseek.com/api_keys",
        models = listOf(
            CloudModelOption("deepseek-flash", "DeepSeek Flash", "快、便宜，支援照片", extra = """{"thinking":{"type":"disabled"}}"""),
            CloudModelOption("deepseek-v4-pro", "DeepSeek V4 Pro", "品質最好", vision = false, extra = """{"thinking":{"type":"disabled"}}"""),
        ),
        // 只支援 json_object
        jsonSchema = false,
    ),
    XAI(
        label = "Grok（xAI）",
        shortName = "Grok",
        description = "xAI 的 Grok 模型。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "https://api.x.ai/v1",
        keyUrl = "https://console.x.ai/",
        models = listOf(
            CloudModelOption("grok-4.3", "Grok 4.3", "快、便宜", extra = """{"reasoning_effort":"none"}"""),
            CloudModelOption("grok-4.7", "Grok 4.7", "品質最好", extra = """{"reasoning_effort":"low"}"""),
        ),
        imageMaxTokens = 16384,
    ),
    MISTRAL(
        label = "Mistral",
        shortName = "Mistral",
        description = "歐洲的 AI 公司，資料留在歐盟。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "https://api.mistral.ai/v1",
        keyUrl = "https://console.mistral.ai/api-keys",
        models = listOf(
            CloudModelOption("mistral-small-2603", "Mistral Small 4", "快、便宜", extra = """{"reasoning_effort":"none"}"""),
            CloudModelOption("mistral-large-4-0", "Mistral Large 4", "品質最好（預覽版）", extra = """{"reasoning_effort":"low"}"""),
            CloudModelOption("ministral-14b-2512", "Ministral 14B", "最便宜"),
        ),
    ),
    QWEN(
        label = "通義千問 Qwen（阿里雲國際版）",
        shortName = "Qwen",
        description = "阿里雲 Model Studio（新加坡區）的 Qwen 模型，中日文都很強。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
        keyUrl = "https://modelstudio.console.alibabacloud.com/",
        models = listOf(
            CloudModelOption("qwen3.8-flash", "Qwen3.8 Flash", "快、便宜，支援照片", extra = """{"enable_thinking":false}"""),
            CloudModelOption("qwen3.7-plus", "Qwen3.7 Plus", "品質較好", vision = false, extra = """{"enable_thinking":false}"""),
        ),
    ),
    GROQ(
        label = "Groq",
        shortName = "Groq",
        description = "推論速度極快，有免費額度；開源模型為主。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "https://api.groq.com/openai/v1",
        keyUrl = "https://console.groq.com/keys",
        models = listOf(
            CloudModelOption("openai/gpt-oss-120b", "GPT-OSS 120B", "品質較好", vision = false, extra = """{"reasoning_effort":"low"}"""),
            CloudModelOption("openai/gpt-oss-20b", "GPT-OSS 20B", "極快", vision = false, extra = """{"reasoning_effort":"low"}"""),
            CloudModelOption("qwen/qwen3.8-27b", "Qwen3.8 27B", "支援照片（預覽版）", extra = """{"reasoning_effort":"none"}"""),
        ),
    ),
    OPENROUTER(
        label = "OpenRouter",
        shortName = "OpenRouter",
        description = "一把金鑰就能用各家模型（Gemini、GPT、Claude…），用量統一計費。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "https://openrouter.ai/api/v1",
        keyUrl = "https://openrouter.ai/settings/keys",
        models = listOf(
            CloudModelOption("google/gemini-3.8-flash", "Gemini 3.8 Flash", "品質與速度平衡", extra = """{"reasoning_effort":"low"}"""),
            CloudModelOption("google/gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", "最快、最便宜", extra = """{"reasoning_effort":"minimal"}"""),
            CloudModelOption("openai/gpt-6-luna", "GPT-6 Luna", "快、便宜", extra = """{"reasoning_effort":"none"}"""),
        ),
        imageMaxTokens = 16384,
        extraHeaders = mapOf("X-Title" to "JP Translator"),
    ),
    CUSTOM(
        label = "自訂（相容 OpenAI 的服務）",
        shortName = "自訂",
        description = "任何相容 OpenAI Chat Completions 的服務或自架伺服器（例如 Ollama、LM Studio、vLLM）。",
        style = ApiStyle.OPENAI_COMPATIBLE,
        baseUrl = "",
        keyUrl = "",
        models = emptyList(),
        jsonSchema = false,
        keyOptional = true,
    ),
    ;

    fun option(id: String): CloudModelOption? = models.firstOrNull { it.id == id }

    companion object {
        fun fromName(name: String?) = entries.firstOrNull { it.name == name } ?: ANTHROPIC
    }
}

/** 雲端語音辨識的常用服務（相容 OpenAI /audio/transcriptions）。 */
data class AsrPreset(
    val label: String,
    val baseUrl: String,
    val model: String,
    val note: String,
    /** 送出 language 欄位（OpenAI gpt-transcribe 改用別的欄位，交給它自動判斷） */
    val sendLanguage: Boolean = true,
)

val ASR_PRESETS = listOf(
    AsrPreset("OpenAI", "https://api.openai.com/v1", "gpt-transcribe", "準確，自動判斷語言", sendLanguage = false),
    AsrPreset("Groq", "https://api.groq.com/openai/v1", "whisper-large-v3-turbo", "很快、便宜，有免費額度"),
    AsrPreset("Mistral", "https://api.mistral.ai/v1", "voxtral-mini-latest", "Voxtral，支援日文、中文"),
)
