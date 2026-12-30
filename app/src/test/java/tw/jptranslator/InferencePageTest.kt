package tw.jptranslator

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.ocr.paddle.PaddleParams
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.models.AsrArch
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.PromptStyle
import tw.jptranslator.models.Sampling
import java.io.File

/**
 * 模型清單網頁上的「推論方式」（site/inference.json）要和 App 實際的做法一樣。
 * 提示詞、參數從程式碼產生，寫到 app/build/inference.json；不一樣時檢查過再複製過去。
 */
class InferencePageTest {
    private val json = Json { prettyPrint = true }
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "site/models.json").exists() }
    private val page = json.parseToJsonElement(File(root, "site/inference.json").readText()).jsonObject

    private fun prompt(style: PromptStyle, to: Lang, context: List<ContextLine> = emptyList()): JsonObject {
        val from = if (to == Lang.ZH) Lang.JA else Lang.ZH
        var parts: JsonObject? = null
        val raw = Prompts.localPrompt(style, "{原文}", from, to, context, Purpose.CONVERSATION) { system, user ->
            parts = buildJsonObject {
                if (system != null) put("system", system)
                put("user", user)
            }
            ""
        }
        return parts ?: buildJsonObject { put("raw", raw) }
    }

    private fun prompts() = buildJsonObject {
        val context = listOf(ContextLine(Lang.JA, "おはよう", "早安"))
        for (s in PromptStyle.entries) put(s.name, buildJsonObject {
            put("label", s.label)
            put("context", prompt(s, Lang.ZH, context) != prompt(s, Lang.ZH))
            put("glossary", Prompts.takesGlossary(s))
            put("ja-zh", prompt(s, Lang.ZH))
            if (s.onlyFrom == null) put("zh-ja", prompt(s, Lang.JA))
        })
    }

    private fun numbers() = buildJsonObject {
        val s = Settings()
        val d = Sampling()
        put("context", s.llmContext)
        put("threads", s.llmThreads)
        put("parallel", s.llmParallel)
        put("asrThreads", s.asrThreads)
        put("sampling", buildJsonObject {
            for ((k, v) in listOf("temperature" to d.temperature, "topK" to d.topK, "topP" to d.topP, "minP" to d.minP, "repeatPenalty" to d.repeatPenalty)) {
                put(k, v.toString().toDouble())
            }
        })
    }

    private fun ocr() = buildJsonObject {
        for ((k, p) in listOf("default" to PaddleParams.STOCK, "manga" to PaddleParams.MANGA)) put(k, buildJsonObject {
            put("maxSide", p.detMaxSide)
            put("thresh", p.thresh.toString().toDouble())
            put("boxThresh", p.boxThresh.toString().toDouble())
            put("unclip", p.unclip.toString().toDouble())
        })
    }

    @Test
    fun promptsAndNumbersMatchTheApp() {
        val want = JsonObject(page + mapOf<String, JsonElement>("defaults" to numbers(), "prompts" to prompts(), "ocr" to ocr()))
        File(root, "app/build/inference.json").apply { parentFile.mkdirs() }.writeText(json.encodeToString(JsonElement.serializer(), want) + "\n")
        assertEquals("和 App 不一樣了：看過 app/build/inference.json 沒問題，就複製成 site/inference.json", want, page)
    }

    @Test
    fun everySpeechModelSaysHowItRuns() {
        val asr = page.getValue("asr").jsonObject
        for (spec in ModelCatalog.builtIn.filter { it.kind == ModelKind.ASR && it.files.isNotEmpty() && !it.retired }) {
            val how = asr[spec.asrArch!!.name]?.jsonObject
            assertTrue("site/inference.json 沒有 ${spec.asrArch}", how != null)
            assertEquals(spec.id, ModelFacts.runtime(spec), how!!.getValue("engine").jsonPrimitive.content)
        }
        for (k in asr.keys) assertTrue(k, AsrArch.entries.any { it.name == k })
        assertTrue(asr.values.all { it.jsonObject.getValue("how") is JsonPrimitive })
    }
}
