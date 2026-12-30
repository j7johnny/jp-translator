package tw.jptranslator

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import tw.jptranslator.core.CloudProvider
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Settings
import tw.jptranslator.core.originOf
import tw.jptranslator.engine.cloud.CloudConfig
import tw.jptranslator.engine.cloud.CloudException
import tw.jptranslator.engine.cloud.OpenAiCompatCloud
import tw.jptranslator.engine.cloud.SignPhoto
import tw.jptranslator.engine.cloud.cloudConfig
import tw.jptranslator.engine.translate.Purpose
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest

/** 相容 OpenAI 的雲端用戶端：用本機的假伺服器檢查請求內容、串流解析與錯誤處理。 */
class CloudTest {

    private val server = MockWebServer()
    private val base get() = server.url("/v1").toString().trimEnd('/')

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.shutdown()

    private fun reply(code: Int, body: String, contentType: String = "application/json") =
        server.enqueue(MockResponse().setResponseCode(code).setHeader("Content-Type", contentType).setBody(body))

    private fun taken(): List<RecordedRequest> = List(server.requestCount) { server.takeRequest() }

    private fun sse(vararg chunks: String, finish: String = "stop"): String = buildString {
        for (c in chunks) {
            append("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":${Json.encodeToString(String.serializer(), c)}}}]}\n\n")
        }
        append("data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"$finish\"}]}\n\n")
        append("data: [DONE]\n\n")
    }

    private fun cfg(provider: CloudProvider = CloudProvider.OPENAI, model: String = provider.models.first().id) =
        CloudConfig(provider, "test-key", model, base)

    @Test
    fun parsesSseLines() {
        val d = OpenAiCompatCloud.parseSseLine("data: {\"choices\":[{\"delta\":{\"content\":\"你好\"},\"finish_reason\":null}]}")!!
        assertEquals("你好", d.delta)
        assertNull(d.finish)
        assertTrue(OpenAiCompatCloud.parseSseLine("data: [DONE]")!!.done)
        assertNull(OpenAiCompatCloud.parseSseLine(": keep-alive"))
        assertNull(OpenAiCompatCloud.parseSseLine(""))
        // content 是陣列的服務
        val arr = OpenAiCompatCloud.parseSseLine("data: {\"choices\":[{\"delta\":{\"content\":[{\"type\":\"text\",\"text\":\"ab\"},{\"type\":\"text\",\"text\":\"c\"}]}}]}")!!
        assertEquals("abc", arr.delta)
        val err = OpenAiCompatCloud.parseSseLine("data: {\"error\":{\"message\":\"overloaded\"}}")!!
        assertEquals("overloaded", err.error)
    }

    @Test
    fun streamsTranslationAndSendsExpectedRequest() = runBlocking<Unit> {
        reply(200, sse("ありがとう", "ございます"), "text/event-stream")
        val partials = mutableListOf<String>()
        val c = cfg(CloudProvider.OPENAI)
        val out = OpenAiCompatCloud().translate(c, "謝謝", Lang.ZH, Lang.JA, emptyList(), Purpose.CONVERSATION) { partials += it }
        assertEquals("ありがとうございます", out)
        assertEquals(listOf("ありがとう", "ありがとうございます"), partials)

        val req = taken().single()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer test-key", req.getHeader("Authorization"))
        val json = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals(c.model, json["model"]!!.jsonPrimitive.content)
        assertEquals("true", json["stream"]!!.jsonPrimitive.content)
        assertTrue("用正確的長度參數", json.containsKey(CloudProvider.OPENAI.maxTokensField))
        val messages = json["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertTrue(messages[1].jsonObject["content"]!!.jsonPrimitive.content.contains("謝謝"))
        // 推薦模型的額外參數（例如降低思考強度）有合併進請求
        c.option?.extra?.let { extra ->
            val keys = (Json.parseToJsonElement(extra) as JsonObject).keys
            assertTrue("extra $keys", json.keys.containsAll(keys))
        }
    }

    @Test
    fun acceptsNonStreamingReply() = runBlocking<Unit> {
        reply(200, "{\"choices\":[{\"message\":{\"content\":\"謝謝\"},\"finish_reason\":\"stop\"}]}")
        val out = OpenAiCompatCloud().translate(cfg(), "ありがとう", Lang.JA, Lang.ZH, emptyList(), Purpose.CONVERSATION) {}
        assertEquals("謝謝", out)
    }

    @Test
    fun mapsHttpErrors() = runBlocking<Unit> {
        suspend fun kindFor(code: Int, body: String): CloudException {
            reply(code, body)
            try {
                OpenAiCompatCloud().translate(cfg(), "a", Lang.JA, Lang.ZH, emptyList(), Purpose.CONVERSATION) {}
                fail("應該要失敗")
            } catch (e: CloudException) {
                return e
            }
            error("unreachable")
        }
        assertEquals(CloudException.Kind.AUTH, kindFor(401, "{\"error\":{\"message\":\"Incorrect API key\"}}").kind)
        // Gemini 金鑰錯誤是 400
        assertEquals(
            CloudException.Kind.AUTH,
            kindFor(400, "[{\"error\":{\"code\":400,\"message\":\"API key not valid. Please pass a valid API key.\"}}]").kind,
        )
        assertEquals(CloudException.Kind.RATE, kindFor(429, "{\"error\":{\"message\":\"Too many requests\"}}").kind)
        val notFound = kindFor(404, "{\"error\":{\"message\":\"model not found\"}}")
        assertTrue(notFound.message!!.contains(cfg().model))
        assertEquals(CloudException.Kind.AUTH, kindFor(402, "{\"error\":{\"message\":\"Insufficient Balance\"}}").kind)
    }

    @Test
    fun photoFallsBackToJsonModeAndScalesBoxes() = runBlocking<Unit> {
        val provider = CloudProvider.entries.first { it.jsonSchema && it != CloudProvider.ANTHROPIC }
        reply(400, "{\"error\":{\"message\":\"response_format json_schema is not supported\"}}")
        val photo = """{"scene":"拉麵店","summary":"","items":[{"original":"ラーメン","reading":"","translation":"拉麵","note":"","box":{"x1":100,"y1":500,"x2":600,"y2":1000}}]}"""
        reply(200, sse(photo.substring(0, 40), photo.substring(40)), "text/event-stream")
        val r = OpenAiCompatCloud().translateImage(cfg(provider), "AAAA", 2000, 1000) {}
        val reqs = taken()
        assertEquals(2, reqs.size)
        val first = Json.parseToJsonElement(reqs[0].body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(reqs[1].body.readUtf8()).jsonObject
        assertEquals("json_schema", first["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("json_object", second["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val content = second["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertTrue(content.toString().contains("data:image/jpeg;base64,AAAA"))
        val item = r.items.single()
        assertEquals("拉麵", item.translation)
        // 0～1000 的相對座標換算成 2000×1000 的像素
        assertEquals(200, item.x1); assertEquals(500, item.y1)
        assertEquals(1200, item.x2); assertEquals(1000, item.y2)
    }

    @Test
    fun refusesPhotoForTextOnlyModel() = runBlocking<Unit> {
        val textOnly = CloudProvider.entries.flatMap { p -> p.models.map { p to it } }.firstOrNull { !it.second.vision }
            ?: return@runBlocking
        try {
            OpenAiCompatCloud().translateImage(cfg(textOnly.first, textOnly.second.id), "AAAA", 100, 100) {}
            fail("應該要拒絕")
        } catch (e: CloudException) {
            assertEquals(CloudException.Kind.UNSUPPORTED, e.kind)
        }
        assertEquals("不應該送出請求", 0, server.requestCount)
    }

    @Test
    fun listsChatModelsOnly() = runBlocking<Unit> {
        reply(
            200,
            """{"object":"list","data":[{"id":"models/gemini-x-flash"},{"id":"text-embedding-3-small"},{"id":"gpt-y"},{"id":"whisper-1"},{"id":"gpt-y"}]}""",
        )
        assertEquals(listOf("gemini-x-flash", "gpt-y"), OpenAiCompatCloud().listModels(cfg()))
        assertEquals("/v1/models", taken().single().path)
    }

    @Test
    fun customProviderWorksWithoutKey() = runBlocking<Unit> {
        reply(200, sse("早安"), "text/event-stream")
        val c = CloudConfig(CloudProvider.CUSTOM, "", "local-model", base)
        assertEquals("早安", OpenAiCompatCloud().translate(c, "おはよう", Lang.JA, Lang.ZH, emptyList(), Purpose.CONVERSATION) {})
        assertNull("沒有金鑰就不送 Authorization", taken().single().getHeader("Authorization"))
    }

    /** 「只用本機」時，就算開著雲端語音辨識也不能把聲音送出去。 */
    @Test
    fun localOnlyNeverUsesCloudSpeech() {
        val s = Settings(cloudAsrEnabled = true)
        for (m in EngineMode.entries) assertEquals("$m", m != EngineMode.LOCAL_ONLY, s.copy(engineMode = m).cloudAsrUsable)
        assertFalse(s.copy(cloudAsrEnabled = false).cloudAsrUsable)
        assertFalse(s.copy(cloudAsrBaseUrl = " ").cloudAsrUsable)
    }

    /** 另外填的語音金鑰只送到當初填的那台伺服器；網址改回來就恢復。 */
    @Test
    fun speechKeyStaysWithItsServer() {
        val a = Settings(cloudAsrBaseUrl = "https://a.example/v1").withAsrKey("ka")
        assertEquals("ka", a.cloudAsrKey)
        assertEquals("只改路徑還是同一家", "ka", a.copy(cloudAsrBaseUrl = " https://A.example:443/v2/ ").cloudAsrKey)
        for (url in listOf("https://b.example/v1", "https://a.example.evil.com/v1", "http://a.example/v1", "https://a.example:8443/v1", "https://", "")) {
            assertEquals(url, "", a.copy(cloudAsrBaseUrl = url).cloudAsrKey)
        }
        val b = a.copy(cloudAsrBaseUrl = "https://b.example/v1")
        assertEquals("ka", b.copy(cloudAsrBaseUrl = a.cloudAsrBaseUrl).cloudAsrKey)
        assertEquals("kb", b.withAsrKey("kb").cloudAsrKey)
        assertEquals("換成有共用金鑰的那一家", "kg", a.copy(cloudAsrBaseUrl = CloudProvider.GROQ.baseUrl, cloudKeys = mapOf(CloudProvider.GROQ to "kg")).cloudAsrKey)
        assertEquals("", a.withAsrKey("").cloudAsrKeyFor)
        // 網址還沒填好時不收，也不會蓋掉原本的
        assertEquals("ka", a.copy(cloudAsrBaseUrl = "").withAsrKey("kx").copy(cloudAsrBaseUrl = a.cloudAsrBaseUrl).cloudAsrKey)
        // 網址剛換掉、畫面上還是舊的那一格時打的字：算舊的那一台的
        assertEquals("", b.withAsrKey("ka2", originOf(a.cloudAsrBaseUrl)).cloudAsrKey)
    }

    @Test
    fun settingsPickDefaultsAndShareKeys() {
        val s = Settings(
            cloudProvider = CloudProvider.OPENAI,
            cloudKeys = mapOf(CloudProvider.OPENAI to "k1", CloudProvider.GROQ to "k2"),
            cloudAsrBaseUrl = "https://api.groq.com/openai/v1/",
        )
        assertEquals(CloudProvider.OPENAI.models.first().id, s.cloudModelId())
        assertTrue(s.cloudReady)
        assertEquals("k2", s.cloudAsrKey)
        assertEquals("自己填的優先", "k3", s.withAsrKey("k3").cloudAsrKey)
        assertFalse(s.copy(cloudProvider = CloudProvider.ANTHROPIC).cloudReady)
        val custom = s.copy(cloudProvider = CloudProvider.CUSTOM, cloudCustomBaseUrl = "http://x/v1", cloudModels = mapOf(CloudProvider.CUSTOM to "m"))
        assertTrue(custom.cloudReady)
        assertEquals("http://x/v1", custom.cloudConfig().baseUrl)
        // 每家推薦清單的第一個模型就是預設值，id 不能重複
        for (p in CloudProvider.entries) {
            assertEquals(p.name, p.models.size, p.models.map { it.id }.toSet().size)
            if (p != CloudProvider.CUSTOM) {
                assertTrue("${p.name} 至少 2 個推薦模型", p.models.size >= 2)
                assertTrue("${p.name} 要有取得金鑰的網址", p.keyUrl.startsWith("https://"))
                assertTrue("${p.name} 網址", p.baseUrl.startsWith("https://"))
            }
            p.models.forEach { m -> m.extra?.let { Json.parseToJsonElement(it) as JsonObject } }
        }
    }

    @Test
    fun schemaIsStrictCompatible() {
        val json = SignPhoto.toJson(SignPhoto.schema).jsonObject
        assertEquals("object", json["type"]!!.jsonPrimitive.content)
        assertEquals("false", json["additionalProperties"]!!.jsonPrimitive.content)
        assertEquals(3, json["required"]!!.jsonArray.size)
    }
}
