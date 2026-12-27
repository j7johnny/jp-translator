package tw.jptranslator.engine.cloud

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.InternalServerException
import com.anthropic.errors.NotFoundException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaImageBlockParam
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Term
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.Purpose
import java.time.Duration
import kotlin.coroutines.coroutineContext

/**
 * Claude（Anthropic）：用官方 Java SDK 串流翻譯文字與照片。
 */
class ClaudeCloud {

    private var client: AnthropicClient? = null
    private var clientKey: String? = null

    private fun client(apiKey: String): AnthropicClient {
        if (apiKey.isBlank()) throw CloudException(CloudException.Kind.NO_KEY, "尚未設定 Claude API 金鑰")
        val existing = client
        if (existing != null && clientKey == apiKey) return existing
        existing?.close()
        return AnthropicOkHttpClient.builder()
            .apiKey(apiKey)
            .maxRetries(2)
            .timeout(Duration.ofSeconds(60))
            .build()
            .also { client = it; clientKey = apiKey }
    }

    /**
     * 拒絕回答時由伺服器自動改用建議的備援模型重跑（只有 Opus 5.5 / Sonnet 5.5 支援）。
     */
    private fun MessageCreateParams.Builder.withFallback(model: String): MessageCreateParams.Builder {
        if (model in FALLBACK_MODELS) {
            addBeta(FALLBACK_BETA)
            fallbacksDefault()
        }
        return this
    }

    /** 串流翻譯一句話。[onText] 收到目前為止的完整譯文。 */
    suspend fun translate(
        apiKey: String,
        model: String,
        text: String,
        from: Lang,
        to: Lang,
        context: List<ContextLine>,
        purpose: Purpose,
        terms: List<Term> = emptyList(),
        onText: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(4000L)
            .system(Prompts.CLOUD_SYSTEM)
            // 翻譯是簡單、講求速度的工作：用最低的思考強度
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            .addUserMessage(Prompts.cloudUser(text, from, to, context, purpose, terms))
            .withFallback(model)
            .build()

        val job = coroutineContext[Job]
        val sb = StringBuilder()
        var stopReason: BetaStopReason? = null
        try {
            client(apiKey).beta().messages().createStreaming(params).use { stream ->
                val it = stream.stream().iterator()
                while (it.hasNext()) {
                    if (job?.isActive == false) break
                    val event = it.next()
                    event.contentBlockDelta().flatMap { d -> d.delta().text() }.ifPresent { d ->
                        sb.append(d.text())
                        onText(sb.toString())
                    }
                    event.messageDelta().flatMap { d -> d.delta().stopReason() }.ifPresent { r -> stopReason = r }
                }
            }
        } catch (e: Exception) {
            throw mapError(e)
        }
        if (stopReason == BetaStopReason.REFUSAL) {
            throw CloudException(CloudException.Kind.REFUSAL, "這段內容無法用雲端翻譯")
        }
        val out = sb.toString().trim()
        if (out.isEmpty()) throw CloudException(CloudException.Kind.OTHER, "沒有收到翻譯結果，請再試一次")
        out
    }

    /**
     * 照片翻譯：一次完成「找出文字位置、辨識、翻譯、補充說明」。
     * [jpegBase64] 必須已縮放到 [width]×[height]（[SignPhoto.targetSize]），回傳的座標才能直接對應。
     */
    suspend fun translateImage(
        apiKey: String,
        model: String,
        jpegBase64: String,
        width: Int,
        height: Int,
        onProgress: (Int) -> Unit,
    ): SignResult = withContext(Dispatchers.IO) {
        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(32000L)
            .outputConfig(
                BetaOutputConfig.builder()
                    .effort(BetaOutputConfig.Effort.LOW)
                    .format(BetaJsonOutputFormat.builder().schema(imageSchema()).build())
                    .build(),
            )
            .addUserMessageOfContentBlockParams(
                listOf(
                    BetaContentBlockParam.ofImage(
                        BetaImageBlockParam.builder()
                            .source(
                                BetaBase64ImageSource.builder()
                                    .mediaType(BetaBase64ImageSource.MediaType.IMAGE_JPEG)
                                    .data(jpegBase64)
                                    .build(),
                            )
                            .build(),
                    ),
                    BetaContentBlockParam.ofText(
                        BetaTextBlockParam.builder().text(SignPhoto.prompt(width, height, normalized = false)).build(),
                    ),
                ),
            )
            .withFallback(model)
            .build()

        val job = coroutineContext[Job]
        val sb = StringBuilder()
        var stopReason: BetaStopReason? = null
        try {
            client(apiKey).beta().messages().createStreaming(params).use { stream ->
                val it = stream.stream().iterator()
                while (it.hasNext()) {
                    if (job?.isActive == false) break
                    val event = it.next()
                    event.contentBlockDelta().flatMap { d -> d.delta().text() }.ifPresent { d ->
                        sb.append(d.text())
                        onProgress(countItems(sb))
                    }
                    event.messageDelta().flatMap { d -> d.delta().stopReason() }.ifPresent { r -> stopReason = r }
                }
            }
        } catch (e: Exception) {
            throw mapError(e)
        }
        when (stopReason) {
            BetaStopReason.REFUSAL -> throw CloudException(CloudException.Kind.REFUSAL, "這張照片無法用雲端翻譯")
            BetaStopReason.MAX_TOKENS -> throw CloudException(CloudException.Kind.OTHER, "照片裡的文字太多，請拍近一點、分區拍攝")
            else -> {}
        }
        SignPhoto.parse(sb.toString(), width, height, normalized = false)
    }

    /** 這把金鑰能用的模型（設定頁的「載入模型清單」）。 */
    suspend fun listModels(apiKey: String): List<String> = withContext(Dispatchers.IO) {
        try {
            client(apiKey).models().list().autoPager().map { it.id() }
        } catch (e: Exception) {
            throw mapError(e)
        }
    }

    private fun mapError(e: Exception): Exception = when (e) {
        is CloudException -> e
        is UnauthorizedException -> CloudException(CloudException.Kind.AUTH, "Claude API 金鑰無效，請到「設定 → 翻譯引擎」重新輸入", 401)
        is PermissionDeniedException -> CloudException(CloudException.Kind.AUTH, "這把 API 金鑰沒有使用此模型的權限", 403)
        is NotFoundException -> CloudException(CloudException.Kind.OTHER, "找不到這個 Claude 模型，請到「設定 → 翻譯引擎」換一個", 404)
        is RateLimitException -> CloudException(CloudException.Kind.RATE, "請求太頻繁，請稍等幾秒再試", 429)
        is BadRequestException -> {
            val msg = e.message.orEmpty()
            if (Regex("credit|balance|billing", RegexOption.IGNORE_CASE).containsMatchIn(msg)) {
                CloudException(CloudException.Kind.AUTH, "API 帳戶額度不足，請到 Claude Console 儲值", 400)
            } else {
                CloudException(CloudException.Kind.OTHER, "請求被拒絕：$msg", 400)
            }
        }
        is InternalServerException -> CloudException(CloudException.Kind.RATE, "Claude 服務暫時忙碌，請再試一次", 500)
        is AnthropicServiceException -> CloudException(CloudException.Kind.OTHER, "雲端翻譯失敗（${e.statusCode()}）", e.statusCode())
        is AnthropicIoException -> CloudException(CloudException.Kind.NETWORK, "網路連線失敗，請確認手機有網路")
        is java.io.IOException -> CloudException(CloudException.Kind.NETWORK, "網路連線失敗，請確認手機有網路")
        else -> CloudException(CloudException.Kind.OTHER, e.message ?: "雲端翻譯失敗")
    }

    companion object {
        private const val FALLBACK_BETA = "server-side-fallback-2026-07-01"
        private val FALLBACK_MODELS = setOf("claude-opus-5-5", "claude-sonnet-5-5")

        /** 串流中已經出現幾個項目（顯示進度用）。 */
        fun countItems(sofar: CharSequence): Int = Regex("\"original\"").findAll(sofar).count()

        private fun imageSchema(): BetaJsonOutputFormat.Schema {
            val builder = BetaJsonOutputFormat.Schema.builder()
            for ((k, v) in SignPhoto.schema) builder.putAdditionalProperty(k, JsonValue.from(v))
            return builder.build()
        }
    }
}
