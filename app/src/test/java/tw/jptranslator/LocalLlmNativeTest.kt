package tw.jptranslator

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.llm.JniLlmBackend
import tw.jptranslator.engine.llm.LlamaNative
import tw.jptranslator.engine.llm.LlmBudget
import tw.jptranslator.engine.llm.LlmConfig
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.models.ModelCatalog
import java.io.File

/**
 * 用真的 llama.cpp（電腦版編好的 libllama-jni.so）和真的模型測：背景載入第二個模型的同時，第一個模型照常翻譯，
 * 兩條執行緒同時碰原生程式也不會出事。要 -PllmLab=<資料夾> -PllmModels=<模型資料夾> 才會跑。
 */
class LocalLlmNativeTest {
    private val lab = System.getProperty("llmLab")?.let(::File)
    private val modelsDir = System.getProperty("llmModels")?.let(::File)

    @Test
    fun backgroundLoadWhileAnotherModelTranslates() = runBlocking {
        assumeTrue("沒有指定 -PllmLab，略過", lab != null && modelsDir != null)
        val hyFile = File(modelsDir, "Hy-MT3-1.8B-Q4_K_M.gguf")
        val plamoFile = File(modelsDir, "plamo-3-translate-0.8b-Q4_K_M.gguf")
        assumeTrue(hyFile.exists() && plamoFile.exists())
        val hySpec = ModelCatalog.llm.first { it.id == "hy-mt3-1.8b" }
        val plamoSpec = ModelCatalog.llm.first { it.id == "plamo-3-translate-0.8b" }
        val llm = LocalLlm(
            JniLlmBackend { LlamaNative.init(File(lab, "build/bin").path, File(lab, "abort.txt").path, File(lab, "cl-cache").apply { mkdirs() }.path) },
            config = { LlmConfig(nCtx = 4096, threads = 4, parallel = 4) },
            budget = { LlmBudget(3, Long.MAX_VALUE) },
        )
        val hy = LlmModel(hyFile, hySpec.name)
        val plamo = LlmModel(plamoFile, plamoSpec.name)
        suspend fun translate(model: LlmModel, style: tw.jptranslator.models.PromptStyle, text: String) =
            llm.generate(model, hySpec.sampling.copy(temperature = 0f), 96) { template ->
                Prompts.localPrompt(style, text, Lang.JA, Lang.ZH, emptyList(), Purpose.SCREEN) { s, u -> template(s, u) }
            }

        val texts = listOf(
            "いらっしゃいませ。何名様ですか？",
            "この先、工事中のため通行止めです。",
            "お会計は現金のみとなっております。",
            "すみません、この近くにコンビニはありますか？",
            "本日は定休日です。",
            "次は、新宿、新宿。お出口は左側です。",
        )
        val t0 = System.currentTimeMillis()
        println("warm: " + translate(hy, hySpec.promptStyle, "ありがとうございます。") + "（${System.currentTimeMillis() - t0} ms，含載入）")
        assertTrue(llm.isReady(hy))

        // 背景載入 PLaMo 的同時，Hy-MT3 連續翻 6 句：載入期間就要翻得出來
        val t1 = System.currentTimeMillis()
        llm.prefetch(plamo)
        withTimeout(5000) { while (!llm.isLoading(plamo) && !llm.isReady(plamo)) delay(5) }
        val stillLoading = ArrayList<Boolean>()
        val results = texts.map { t ->
            async {
                translate(hy, hySpec.promptStyle, t).also { synchronized(stillLoading) { stillLoading += llm.isLoading(plamo) } }
            }
        }.awaitAll()
        println("Hy-MT3 翻完 6 句：${System.currentTimeMillis() - t1} ms；翻完時 PLaMo 還在載入的有 ${stillLoading.count { it }} 句")
        results.zip(texts).forEach { (r, t) -> println("  $t → $r") }
        assertTrue(results.all { it.isNotBlank() })

        withTimeout(120_000) { while (!llm.isReady(plamo)) delay(20) }
        println("PLaMo 背景載入完成：${System.currentTimeMillis() - t1} ms（從開始背景載入算起）")
        val p = translate(plamo, plamoSpec.promptStyle, texts[0])
        println("  PLaMo：${texts[0]} → $p")
        assertTrue(p.isNotBlank())
        // 兩個都留在記憶體裡，換來換去不用重新載入
        val t2 = System.currentTimeMillis()
        translate(hy, hySpec.promptStyle, texts[1])
        translate(plamo, plamoSpec.promptStyle, texts[1])
        println("兩個模型輪流各翻一句：${System.currentTimeMillis() - t2} ms")
        assertEquals(listOf(plamoSpec.name, hySpec.name), llm.loaded.value)
        llm.unload()
    }
}
