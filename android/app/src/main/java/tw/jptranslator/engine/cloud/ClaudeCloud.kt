package tw.jptranslator.engine.cloud

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.InternalServerException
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
import tw.jptranslator.core.CloudModel
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.Purpose
import java.time.Duration
import kotlin.coroutines.coroutineContext

class CloudException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { NO_KEY, AUTH, RATE, NETWORK, REFUSAL, OTHER }
}

/** 照片翻譯的結果（與 PWA 版的 IMAGE_SCHEMA 相同）。 */
data class SignItem(
    val original: String,
    val reading: String,
    val translation: String,
    val note: String,
    /** 在送出的圖片上的像素座標 */
    val x1: Int, val y1: Int, val x2: Int, val y2: Int,
)

data class SignResult(val scene: String, val summary: String, val items: List<SignItem>)

/**
 * 雲端備援：用 Claude API 翻譯文字與照片。
 * 只有在設定裡填了 API Key、而且翻譯模式允許用雲端時才會呼叫。
 */
class ClaudeCloud {

    private var client: AnthropicClient? = null
    private var clientKey: String? = null

    private fun client(apiKey: String): AnthropicClient {
        if (apiKey.isBlank()) throw CloudException(CloudException.Kind.NO_KEY, "尚未設定 Claude API Key")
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
     * 拒絕回答時由伺服器自動改用建議的備援模型重跑（Opus 5.5 / Sonnet 5.5 支援；Haiku 5.5 不支援）。
     */
    private fun MessageCreateParams.Builder.withFallback(model: CloudModel): MessageCreateParams.Builder {
        if (model != CloudModel.HAIKU) {
            addBeta(FALLBACK_BETA)
            fallbacksDefault()
        }
        return this
    }

    /** 串流翻譯一句話。[onText] 收到目前為止的完整譯文。 */
    suspend fun translate(
        apiKey: String,
        model: CloudModel,
        text: String,
        from: Lang,
        to: Lang,
        context: List<ContextLine>,
        purpose: Purpose,
        onText: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val params = MessageCreateParams.builder()
            .model(model.id)
            .maxTokens(4000L)
            .system(Prompts.CLOUD_SYSTEM)
            // 翻譯是簡單、講求速度的工作：用最低的思考強度
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            .addUserMessage(Prompts.cloudUser(text, from, to, context, purpose))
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
     * [jpegBase64] 必須已縮放到 [width]×[height]，回傳的座標才能直接對應。
     */
    suspend fun translateImage(
        apiKey: String,
        model: CloudModel,
        jpegBase64: String,
        width: Int,
        height: Int,
        onProgress: (Int) -> Unit,
    ): SignResult = withContext(Dispatchers.IO) {
        val params = MessageCreateParams.builder()
            .model(model.id)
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
                    BetaContentBlockParam.ofText(BetaTextBlockParam.builder().text(imagePrompt(width, height)).build()),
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
                        onProgress(Regex("\"original\"").findAll(sb).count())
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
        parseSignResult(sb.toString(), width, height)
    }

    /** 設定頁的「測試金鑰」。 */
    suspend fun test(apiKey: String, model: CloudModel) {
        translate(apiKey, model, "ありがとう", Lang.JA, Lang.ZH, emptyList(), Purpose.CONVERSATION) {}
    }

    private fun mapError(e: Exception): Exception = when (e) {
        is CloudException -> e
        is UnauthorizedException -> CloudException(CloudException.Kind.AUTH, "API Key 無效，請到「設定」重新輸入")
        is PermissionDeniedException -> CloudException(CloudException.Kind.AUTH, "這把 API Key 沒有使用此模型的權限")
        is RateLimitException -> CloudException(CloudException.Kind.RATE, "請求太頻繁，請稍等幾秒再試")
        is BadRequestException -> {
            val msg = e.message.orEmpty()
            if (Regex("credit|balance|billing", RegexOption.IGNORE_CASE).containsMatchIn(msg)) {
                CloudException(CloudException.Kind.AUTH, "API 帳戶額度不足，請到 Claude Console 儲值")
            } else {
                CloudException(CloudException.Kind.OTHER, "請求被拒絕：$msg")
            }
        }
        is InternalServerException -> CloudException(CloudException.Kind.RATE, "Claude 服務暫時忙碌，請再試一次")
        is AnthropicServiceException -> CloudException(CloudException.Kind.OTHER, "雲端翻譯失敗（${e.statusCode()}）")
        is AnthropicIoException -> CloudException(CloudException.Kind.NETWORK, "網路連線失敗，請確認手機有網路")
        is java.io.IOException -> CloudException(CloudException.Kind.NETWORK, "網路連線失敗，請確認手機有網路")
        else -> CloudException(CloudException.Kind.OTHER, e.message ?: "雲端翻譯失敗")
    }

    companion object {
        private const val FALLBACK_BETA = "server-side-fallback-2026-07-01"

        /** 與 PWA 版相同的照片翻譯指示（src/prompts.ts 的 imagePrompt）。 */
        fun imagePrompt(width: Int, height: Int) = """
            A traveler from Taiwan took this photo in Japan (a menu, sign, ticket machine, product label, notice, timetable…). The image is ${width}×${height} pixels.

            Find every piece of readable text that matters to the traveler and group it into natural units — one menu item with its price, one sign, one button label, one instruction sentence. Translate each unit into Traditional Chinese using Taiwan vocabulary.

            For each unit give:
            - original: the text exactly as written.
            - reading: hiragana reading when the original has kanji a Chinese reader may not know how to say in Japanese (useful for ordering); otherwise "".
            - translation: the Traditional Chinese (Taiwan) translation. If the text is already Chinese or a number only, copy it.
            - note: a short helpful note in Traditional Chinese when useful — what a dish is (main ingredients, flavour), whether a price includes tax, what a button or sign means the traveler should do; otherwise "".
            - box: the unit's bounding box in absolute pixel coordinates of this ${width}×${height} image (x1,y1 = top-left, x2,y2 = bottom-right).

            Also give:
            - scene: one short Traditional Chinese line describing what the photo shows (e.g. 拉麵店的點餐機).
            - summary: one or two Traditional Chinese sentences with the most useful takeaway for the traveler (e.g. 先在點餐機買餐券再入座；左上角的豚骨拉麵最受歡迎), or "".

            List units in natural reading order. Skip decorative or unreadable text. Return at most 60 units. If there is no readable text, return an empty list and say so in summary.
        """.trimIndent()

        private fun obj(required: List<String>, properties: Map<String, Any>) = mapOf(
            "type" to "object",
            "additionalProperties" to false,
            "required" to required,
            "properties" to properties,
        )

        private fun imageSchema(): BetaJsonOutputFormat.Schema {
            val str = mapOf("type" to "string")
            val int = mapOf("type" to "integer")
            val box = obj(listOf("x1", "y1", "x2", "y2"), mapOf("x1" to int, "y1" to int, "x2" to int, "y2" to int))
            val item = obj(
                listOf("original", "reading", "translation", "note", "box"),
                mapOf("original" to str, "reading" to str, "translation" to str, "note" to str, "box" to box),
            )
            val root = obj(
                listOf("scene", "summary", "items"),
                mapOf("scene" to str, "summary" to str, "items" to mapOf("type" to "array", "items" to item)),
            )
            val builder = BetaJsonOutputFormat.Schema.builder()
            for ((k, v) in root) builder.putAdditionalProperty(k, JsonValue.from(v))
            return builder.build()
        }

        /**
         * Claude 會把圖片縮到「長邊與視覺 token 上限」都符合的尺寸。
         * 先自己縮到同樣大小再送出，回傳的像素座標就能直接對應到這張圖。
         * （與 PWA 版 resizedSize 相同：長邊 2576px、最多 4784 個視覺 token）
         */
        fun targetSize(width: Int, height: Int, maxEdge: Int = 2576, maxTokens: Int = 4784): Pair<Int, Int> {
            fun fits(w: Int, h: Int): Boolean {
                val cw = (w + 27) / 28
                val ch = (h + 27) / 28
                return cw * 28 <= maxEdge && ch * 28 <= maxEdge && cw * ch <= maxTokens
            }
            if (fits(width, height)) return width to height
            if (height > width) {
                val (h, w) = targetSize(height, width, maxEdge, maxTokens)
                return w to h
            }
            val aspect = width.toDouble() / height
            var lo = 1
            var hi = width
            while (lo + 1 < hi) {
                val mid = (lo + hi) / 2
                if (fits(mid, maxOf(Math.rint(mid / aspect).toInt(), 1))) lo = mid else hi = mid
            }
            return lo to maxOf(Math.rint(lo / aspect).toInt(), 1)
        }

        fun parseSignResult(text: String, width: Int, height: Int): SignResult {
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start < 0 || end < start) throw CloudException(CloudException.Kind.OTHER, "無法解析辨識結果")
            val root = runCatching {
                kotlinx.serialization.json.Json.parseToJsonElement(text.substring(start, end + 1))
            }.getOrElse { throw CloudException(CloudException.Kind.OTHER, "辨識結果格式有誤，請再試一次") }
            val o = root as? kotlinx.serialization.json.JsonObject
                ?: throw CloudException(CloudException.Kind.OTHER, "辨識結果格式有誤")
            fun kotlinx.serialization.json.JsonObject.str(k: String) =
                (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            fun kotlinx.serialization.json.JsonObject.num(k: String, max: Int): Int =
                ((this[k] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0)
                    .toInt().coerceIn(0, max)
            val items = (o["items"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
                val it = el as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                val b = it["box"] as? kotlinx.serialization.json.JsonObject ?: kotlinx.serialization.json.JsonObject(emptyMap())
                var x1 = b.num("x1", width); var x2 = b.num("x2", width)
                var y1 = b.num("y1", height); var y2 = b.num("y2", height)
                if (x2 < x1) x1 = x2.also { x2 = x1 }
                if (y2 < y1) y1 = y2.also { y2 = y1 }
                SignItem(it.str("original"), it.str("reading"), it.str("translation"), it.str("note"), x1, y1, x2, y2)
                    .takeIf { s -> s.original.isNotBlank() || s.translation.isNotBlank() }
            }
            return SignResult(o.str("scene"), o.str("summary"), items)
        }
    }
}
