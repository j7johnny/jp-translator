package tw.jptranslator.engine.cloud

import tw.jptranslator.core.ApiStyle
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Term
import tw.jptranslator.engine.translate.Purpose

/**
 * 雲端備援的入口：依使用者選的服務，交給 Claude SDK 或相容 OpenAI 的用戶端。
 */
class CloudService(
    private val claude: ClaudeCloud = ClaudeCloud(),
    private val compat: OpenAiCompatCloud = OpenAiCompatCloud(),
) {

    suspend fun translate(
        cfg: CloudConfig,
        text: String,
        from: Lang,
        to: Lang,
        context: List<ContextLine>,
        purpose: Purpose,
        terms: List<Term> = emptyList(),
        onText: (String) -> Unit,
    ): String {
        check(cfg)
        return when (cfg.provider.style) {
            ApiStyle.ANTHROPIC -> claude.translate(cfg.apiKey, cfg.model, text, from, to, context, purpose, terms, onText)
            ApiStyle.OPENAI_COMPATIBLE -> compat.translate(cfg, text, from, to, context, purpose, terms, onText)
        }
    }

    /** 照片翻譯。[jpegBase64] 必須已縮放到 [width]×[height]（[SignPhoto.targetSize]）。 */
    suspend fun translateImage(
        cfg: CloudConfig,
        jpegBase64: String,
        width: Int,
        height: Int,
        onProgress: (Int) -> Unit,
    ): SignResult {
        check(cfg)
        return when (cfg.provider.style) {
            ApiStyle.ANTHROPIC -> claude.translateImage(cfg.apiKey, cfg.model, jpegBase64, width, height, onProgress)
            ApiStyle.OPENAI_COMPATIBLE -> compat.translateImage(cfg, jpegBase64, width, height, onProgress)
        }
    }

    suspend fun listModels(cfg: CloudConfig): List<String> {
        check(cfg, needModel = false)
        return when (cfg.provider.style) {
            ApiStyle.ANTHROPIC -> claude.listModels(cfg.apiKey)
            ApiStyle.OPENAI_COMPATIBLE -> compat.listModels(cfg)
        }
    }

    /** 設定頁的「測試連線」：實際翻一句。 */
    suspend fun test(cfg: CloudConfig): String =
        translate(cfg, "ありがとうございます", Lang.JA, Lang.ZH, emptyList(), Purpose.CONVERSATION) {}

    private fun check(cfg: CloudConfig, needModel: Boolean = true) {
        if (cfg.apiKey.isBlank() && !cfg.provider.keyOptional) {
            throw CloudException(CloudException.Kind.NO_KEY, "請先到「設定 → 翻譯引擎」輸入 ${cfg.provider.shortName} 的 API 金鑰")
        }
        if (cfg.baseUrl.isBlank()) throw CloudException(CloudException.Kind.NO_KEY, "請先到「設定 → 翻譯引擎」填寫 API 網址")
        if (needModel && cfg.model.isBlank()) throw CloudException(CloudException.Kind.NO_KEY, "請先到「設定 → 翻譯引擎」選擇雲端模型")
    }
}
