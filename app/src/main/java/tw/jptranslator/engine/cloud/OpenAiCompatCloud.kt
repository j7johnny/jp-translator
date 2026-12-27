package tw.jptranslator.engine.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Term
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.Purpose
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Gemini、OpenAI、DeepSeek、Grok、Mistral、Groq、OpenRouter、Qwen 等服務：
 * 都提供相容 OpenAI 的 Chat Completions API（POST {baseUrl}/chat/completions，Bearer 金鑰），
 * 用同一套串流程式呼叫。
 */
class OpenAiCompatCloud(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build(),
) {

    /** 串流翻譯一句話。[onText] 收到目前為止的完整譯文。 */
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
        val body = buildJsonObject {
            put("model", cfg.model)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", Prompts.CLOUD_SYSTEM) }
                addJsonObject { put("role", "user"); put("content", Prompts.cloudUser(text, from, to, context, purpose, terms)) }
            }
            put(cfg.provider.maxTokensField, 4000)
            put("stream", true)
            putExtras(cfg)
        }
        val r = stream(cfg, body, onText)
        if (r.finishReason == "content_filter") {
            throw CloudException(CloudException.Kind.REFUSAL, "這段內容無法用雲端翻譯")
        }
        val out = r.text.trim()
        if (out.isEmpty()) throw CloudException(CloudException.Kind.OTHER, "沒有收到翻譯結果，請再試一次")
        return out
    }

    /**
     * 照片翻譯：要求 0～1000 的相對座標，再換算成 [width]×[height] 的像素座標。
     * 支援 JSON Schema 的服務用結構化輸出；不支援（或回 400）時改成一般 JSON 模式。
     */
    suspend fun translateImage(
        cfg: CloudConfig,
        jpegBase64: String,
        width: Int,
        height: Int,
        onProgress: (Int) -> Unit,
    ): SignResult {
        if (cfg.option?.vision == false) {
            throw CloudException(
                CloudException.Kind.UNSUPPORTED,
                "「${cfg.label}」不能看照片，請到「設定 → 翻譯引擎」換成支援照片的模型",
            )
        }
        fun body(schema: Boolean) = buildJsonObject {
            put("model", cfg.model)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") { put("url", "data:image/jpeg;base64,$jpegBase64") }
                        }
                        addJsonObject {
                            put("type", "text")
                            put("text", SignPhoto.prompt(width, height, normalized = true) + SignPhoto.JSON_SHAPE)
                        }
                    }
                }
            }
            put(cfg.provider.maxTokensField, cfg.provider.imageMaxTokens)
            put("stream", true)
            putJsonObject("response_format") {
                if (schema) {
                    put("type", "json_schema")
                    putJsonObject("json_schema") {
                        put("name", "sign_result")
                        put("strict", true)
                        put("schema", SignPhoto.toJson(SignPhoto.schema))
                    }
                } else {
                    put("type", "json_object")
                }
            }
            putExtras(cfg)
        }
        val progress: (String) -> Unit = { sofar -> onProgress(ClaudeCloud.countItems(sofar)) }
        val r = try {
            stream(cfg, body(schema = cfg.provider.jsonSchema), progress)
        } catch (e: CloudException) {
            if (cfg.provider.jsonSchema && e.status == 400) stream(cfg, body(schema = false), progress) else throw e
        }
        when (r.finishReason) {
            "content_filter" -> throw CloudException(CloudException.Kind.REFUSAL, "這張照片無法用雲端翻譯")
            "length" -> throw CloudException(CloudException.Kind.OTHER, "照片裡的文字太多，請拍近一點、分區拍攝")
        }
        return SignPhoto.parse(Prompts.stripThink(r.text), width, height, normalized = true)
    }

    /** 這把金鑰能用的聊天模型（GET {baseUrl}/models）。 */
    suspend fun listModels(cfg: CloudConfig): List<String> = withContext(Dispatchers.IO) {
        try {
            http.newCall(request(cfg, "models", null)).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw httpError(cfg, resp.code, body)
                parseModelList(body)
            }
        } catch (e: CloudException) {
            throw e
        } catch (e: IOException) {
            throw CloudException(CloudException.Kind.NETWORK, "網路連線失敗，請確認手機有網路")
        }
    }

    private data class StreamResult(val text: String, val finishReason: String?)

    /** 送出請求並讀取 SSE 串流；協程被取消時會中斷連線。 */
    private suspend fun stream(cfg: CloudConfig, body: JsonObject, onText: (String) -> Unit): StreamResult =
        coroutineScope {
            val call = http.newCall(request(cfg, "chat/completions", body))
            val watcher = launch(Dispatchers.Default) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                withContext(Dispatchers.IO) {
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) throw httpError(cfg, resp.code, resp.body?.string().orEmpty())
                        val source = resp.body?.source()
                            ?: throw CloudException(CloudException.Kind.OTHER, "沒有收到回應，請再試一次")
                        if (!resp.header("Content-Type").orEmpty().contains("event-stream")) {
                            // 有些服務會忽略 stream，直接回傳整份結果
                            val (text, finish) = parseCompletion(source.readUtf8())
                            onText(text)
                            return@use StreamResult(text, finish)
                        }
                        val sb = StringBuilder()
                        var finish: String? = null
                        while (true) {
                            val line = source.readUtf8Line() ?: break
                            val ev = parseSseLine(line) ?: continue
                            if (ev.error != null) throw CloudException(CloudException.Kind.OTHER, "雲端服務回報錯誤：${ev.error}")
                            if (ev.done) break
                            if (!ev.delta.isNullOrEmpty()) {
                                sb.append(ev.delta)
                                onText(sb.toString())
                            }
                            if (ev.finish != null) finish = ev.finish
                        }
                        StreamResult(sb.toString(), finish)
                    }
                }
            } catch (e: CloudException) {
                throw e
            } catch (e: IOException) {
                ensureActive() // 是被取消的話就丟 CancellationException
                throw CloudException(CloudException.Kind.NETWORK, "網路連線失敗，請確認手機有網路")
            } finally {
                watcher.cancel()
            }
        }

    private fun request(cfg: CloudConfig, path: String, body: JsonObject?): Request {
        if (cfg.baseUrl.isBlank()) throw CloudException(CloudException.Kind.NO_KEY, "請先到「設定 → 翻譯引擎」填寫 API 網址")
        val url = cfg.baseUrl.trim().trimEnd('/') + "/" + path
        val builder = try {
            Request.Builder().url(url)
        } catch (e: IllegalArgumentException) {
            throw CloudException(CloudException.Kind.OTHER, "API 網址格式不正確：${cfg.baseUrl}")
        }
        if (cfg.apiKey.isNotBlank()) builder.header("Authorization", "Bearer ${cfg.apiKey.trim()}")
        for ((k, v) in cfg.provider.extraHeaders) builder.header(k, v)
        if (body != null) builder.post(body.toString().toRequestBody(JSON)) else builder.get()
        return builder.build()
    }

    /** 模型清單裡為這個模型設定的額外參數（例如降低思考強度）。 */
    private fun JsonObjectBuilder.putExtras(cfg: CloudConfig) {
        val extra = cfg.option?.extra ?: return
        val obj = runCatching { Json.parseToJsonElement(extra) as? JsonObject }.getOrNull() ?: return
        for ((k, v) in obj) put(k, v)
    }

    private fun httpError(cfg: CloudConfig, code: Int, body: String): CloudException {
        val name = cfg.provider.shortName
        val msg = errorMessage(body)
        val lower = msg.lowercase()
        return when {
            code == 401 || ("api key" in lower || "api_key" in lower || "apikey" in lower) &&
                ("invalid" in lower || "not valid" in lower || "incorrect" in lower) ->
                CloudException(CloudException.Kind.AUTH, "$name 的 API 金鑰無效，請到「設定 → 翻譯引擎」重新輸入", code)
            code == 402 || Regex("insufficient|balance|credit|billing|quota", RegexOption.IGNORE_CASE).containsMatchIn(msg) && code != 429 ->
                CloudException(CloudException.Kind.AUTH, "$name 帳戶額度不足，請先儲值或確認方案", code)
            code == 403 -> CloudException(CloudException.Kind.AUTH, "這把 $name API 金鑰沒有使用「${cfg.model}」的權限", code)
            code == 404 -> CloudException(CloudException.Kind.OTHER, "$name 找不到模型「${cfg.model}」，請到「設定 → 翻譯引擎」換一個模型", code)
            code == 429 -> CloudException(CloudException.Kind.RATE, "$name 請求太頻繁或已用完免費額度，請稍等再試", code)
            code >= 500 -> CloudException(CloudException.Kind.RATE, "$name 服務暫時忙碌，請再試一次", code)
            else -> CloudException(
                CloudException.Kind.OTHER,
                "$name 拒絕了請求（HTTP $code）" + if (msg.isNotBlank()) "：${msg.take(200)}" else "",
                code,
            )
        }
    }

    data class SseEvent(
        val delta: String? = null,
        val finish: String? = null,
        val done: Boolean = false,
        val error: String? = null,
    )

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** 模型清單裡不是聊天模型的（嵌入、語音、繪圖…）。 */
        private val NON_CHAT = Regex(
            "embed|tts|whisper|transcri|audio|realtime|dall-e|image|moderation|rerank|speech|veo|imagen|aqa|ocr|guard",
            RegexOption.IGNORE_CASE,
        )

        private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** content 可能是字串，也可能是 [{type:"text", text:"…"}] 陣列。 */
        private fun contentText(el: JsonElement?): String? = when (el) {
            null, is JsonNull -> null
            is JsonPrimitive -> el.string()
            is JsonArray -> el.mapNotNull { part -> (part as? JsonObject)?.get("text").string() }.joinToString("")
            else -> null
        }

        /** 解析一行 SSE（`data: {...}`）。不是資料行就回傳 null。 */
        fun parseSseLine(line: String): SseEvent? {
            val t = line.trim()
            if (!t.startsWith("data:")) return null
            val data = t.removePrefix("data:").trim()
            if (data.isEmpty()) return null
            if (data == "[DONE]") return SseEvent(done = true)
            val obj = runCatching { Json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return null
            obj["error"]?.let { return SseEvent(error = errorMessage(it.toString()).ifBlank { "未知錯誤" }) }
            val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
            val delta = contentText((choice["delta"] as? JsonObject)?.get("content"))
            return SseEvent(delta = delta, finish = choice["finish_reason"].string())
        }

        /** 不是串流時的完整回應。 */
        fun parseCompletion(body: String): Pair<String, String?> {
            val obj = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                ?: throw CloudException(CloudException.Kind.OTHER, "回應格式有誤，請再試一次")
            val choice = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                ?: throw CloudException(CloudException.Kind.OTHER, "沒有收到翻譯結果，請再試一次")
            val text = contentText((choice["message"] as? JsonObject)?.get("content")).orEmpty()
            return text to choice["finish_reason"].string()
        }

        /** 從錯誤回應裡找出說明文字（各家格式略有不同）。 */
        fun errorMessage(body: String): String {
            val el = runCatching { Json.parseToJsonElement(body) }.getOrNull() ?: return body.trim().take(200)
            fun find(e: JsonElement?): String? = when (e) {
                is JsonObject -> e["message"].string() ?: find(e["error"]) ?: e["detail"].string()
                is JsonArray -> e.firstNotNullOfOrNull { find(it) }
                is JsonPrimitive -> e.string()
                else -> null
            }
            return find(el).orEmpty()
        }

        fun parseModelList(body: String): List<String> {
            val obj = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return emptyList()
            return (obj["data"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonObject)?.get("id").string()?.removePrefix("models/") }
                .filterNot { NON_CHAT.containsMatchIn(it) }
                .distinct()
                .sorted()
        }
    }
}
