package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.TaiwanTerms
import tw.jptranslator.engine.asr.CloudAsr
import tw.jptranslator.engine.audio.Resampler
import tw.jptranslator.engine.cloud.SignPhoto
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.PromptStyle
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class LogicTest {

    private val openCC = OpenCC { name -> File("src/main/assets/opencc/$name").inputStream() }

    @Test
    fun openCcConvertsToTaiwanUsage() {
        assertEquals("軟體", openCC.s2twp("软件"))
        assertEquals("計程車", openCC.s2twp("出租车"))
        assertEquals("資訊", openCC.s2twp("信息"))
        assertEquals("網路", openCC.s2twp("网络"))
        assertEquals("這是一個測試", openCC.s2twp("这是一个测试"))
        assertEquals("請問車站在哪裡？", openCC.s2twp("请问车站在哪里？"))
        // 已經是台灣正體的文字不應該被改壞
        assertEquals("計程車在便利商店前面", openCC.s2twp("計程車在便利商店前面"))
        assertEquals("謝謝，我想要這個。", openCC.s2twp("謝謝，我想要這個。"))
    }

    @Test
    fun cleanStripsThinkingLabelsAndQuotes() {
        assertEquals("你好", Prompts.clean("<think>\n\n</think>\n\n譯文：你好"))
        assertEquals("ありがとうございます", Prompts.clean("「ありがとうございます」"))
        assertEquals("謝謝。", Prompts.clean("謝謝。\n\n（說明：這是比較禮貌的說法）"))
        // 串流中途：<think> 還沒結束
        assertEquals("", Prompts.clean("<think>讓我想想"))
        // 引號在句子中間時不要拿掉
        assertEquals("他說「好」然後走了", Prompts.clean("他說「好」然後走了"))
    }

    @Test
    fun hyMtPromptMatchesOfficialFormat() {
        val p = Prompts.hyMt("ありがとう", Lang.ZH, emptyList())
        assertEquals("将以下文本翻译为繁体中文，注意只需要输出翻译后的结果，不要额外解释：\n\nありがとう", p)
    }

    /** 這幾個格式都在電腦上用 llama.cpp 實測過，改動前請重新測。 */
    @Test
    fun newModelPromptsMatchTestedFormats() {
        assertEquals(
            "<｜hy_begin▁of▁sentence｜><｜hy_User｜>将以下文本翻译为日语，注意只需要输出翻译后的结果，不要额外解释：\n\n謝謝<｜hy_Assistant｜>",
            Prompts.hyMt3("謝謝", Lang.JA, emptyList()),
        )
        assertEquals(
            "<|plamo:tag|>dataset<|plamo:msg|>translation" +
                "<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>zh-hant<|plamo:msg|>謝謝" +
                "<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>ja<|plamo:key|>form<|plamo:val|>polite<|plamo:msg|>",
            Prompts.plamo("謝謝", Lang.ZH, Lang.JA, emptyList()),
        )
        // 使用者的文字不能混進 PFML 標籤
        assertTrue("<|plamo:msg|>x" !in Prompts.plamo("<|plamo:msg|>x", Lang.JA, Lang.ZH, emptyList()).substringAfter("ja<|plamo:msg|>"))
        assertEquals(
            "<|im_start|>user\n请将以下文本翻译为中文，直接输出翻译结果，不要进行任何解释。\n\nありがとう<|im_end|>\n" +
                "<|im_start|>assistant\n<think>\n\n</think>\n\n",
            Prompts.indexTranslate("ありがとう", Lang.ZH),
        )
        assertTrue(Prompts.localStop("<think>\n\n</think>\n\n你好\n\n說明"))
        assertTrue(!Prompts.localStop("<think>\n\n</think>\n\n你好"))
    }

    @Test
    fun guessesPromptStyleFromFileName() {
        assertEquals(PromptStyle.HY_MT3, ModelCatalog.guessPromptStyle("Hy-MT3-1.8B-Q8_0.gguf"))
        assertEquals(PromptStyle.HY_MT, ModelCatalog.guessPromptStyle("Hy-MT3-7B-IQ2.gguf"))
        assertEquals(PromptStyle.HY_MT, ModelCatalog.guessPromptStyle("HY-MT1.5-1.8B-Q4_K_M.gguf"))
        assertEquals(PromptStyle.PLAMO, ModelCatalog.guessPromptStyle("plamo-3-translate-2b-Q4_K_M.gguf"))
        assertEquals(PromptStyle.INDEX_TRANSLATE, ModelCatalog.guessPromptStyle("Index-Translate-2B.Q8_0.gguf"))
        assertEquals(PromptStyle.CHAT, ModelCatalog.guessPromptStyle("Qwen3.5-4B-Q4_K_M.gguf"))
    }

    @Test
    fun catalogFilesAreConsistent() {
        val ids = ModelCatalog.builtIn.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (m in ModelCatalog.builtIn) {
            assertTrue(m.id, m.files.isNotEmpty() && m.files.all { it.size > 0 && it.url.endsWith(it.path) })
            if (m.kind == ModelKind.ASR) assertTrue(m.id, m.asrArch != null)
        }
        assertEquals(1, ModelCatalog.llm.count { it.recommended })
    }

    @Test
    fun decodeKeepsIncompleteUtf8ForLater() {
        val bytes = "日本".toByteArray(Charsets.UTF_8)
        assertEquals("日", LocalLlm.decodeComplete(bytes.copyOf(bytes.size - 1)))
        assertEquals("日", LocalLlm.decodeComplete(bytes.copyOf(bytes.size - 2)))
        assertEquals("日本", LocalLlm.decodeComplete(bytes))
        assertEquals("ab", LocalLlm.decodeComplete("ab".toByteArray()))
        val emoji = "a🍣".toByteArray(Charsets.UTF_8)
        assertEquals("a", LocalLlm.decodeComplete(emoji.copyOf(emoji.size - 1)))
    }

    @Test
    fun resamplerKeepsDurationAndPitch() {
        val r = Resampler(48000, 16000)
        val freq = 440.0
        val out = ArrayList<Float>()
        var t = 0
        repeat(10) {
            val chunk = FloatArray(4800) { i -> sin(2 * PI * freq * (t + i) / 48000).toFloat() * 0.5f }
            t += 4800
            out += r.process(chunk).toList()
        }
        // 1 秒 48 kHz → 約 16000 個樣本
        assertTrue("got ${out.size}", out.size in 15950..16050)
        // 過零次數 ≈ 2 × 440
        var crossings = 0
        for (i in 1 until out.size) if ((out[i - 1] < 0) != (out[i] < 0)) crossings++
        assertTrue("crossings $crossings", crossings in 860..900)
    }

    @Test
    fun wavHeaderIsValid() {
        val wav = CloudAsr.toWav(FloatArray(1600) { 0.1f }, 16000)
        assertEquals(44 + 3200, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals("data", String(wav, 36, 4))
    }

    @Test
    fun imageTargetSizeFitsClaudeLimits() {
        assertEquals(1000 to 800, SignPhoto.targetSize(1000, 800))
        val (w, h) = SignPhoto.targetSize(4000, 3000)
        assertTrue(w <= 2576 && h <= 2576)
        assertTrue(((w + 27) / 28) * ((h + 27) / 28) <= 4784)
        assertTrue("aspect", kotlin.math.abs(w.toDouble() / h - 4.0 / 3) < 0.01)
        val (pw, ph) = SignPhoto.targetSize(1080, 2400)
        assertTrue(ph > pw)
        assertTrue(((pw + 27) / 28) * ((ph + 27) / 28) <= 4784)
    }

    @Test
    fun parsesSignResult() {
        val json = """
            {"scene":"拉麵店","summary":"先買餐券","items":[
              {"original":"豚骨ラーメン","reading":"とんこつらーめん","translation":"豚骨拉麵","note":"","box":{"x1":120,"y1":50,"x2":10,"y2":90}},
              {"original":"","reading":"","translation":"","note":"","box":{"x1":0,"y1":0,"x2":1,"y2":1}}
            ]}
        """.trimIndent()
        val r = SignPhoto.parse(json, 100, 100)
        assertEquals("拉麵店", r.scene)
        assertEquals(1, r.items.size)
        val item = r.items.first()
        assertEquals("豚骨拉麵", item.translation)
        // 座標會限制在圖片範圍內並排好順序
        assertEquals(10, item.x1)
        assertEquals(100, item.x2)
    }

    @Test
    fun ocrJoinsCjkLinesWithoutSpaces() {
        assertEquals("営業時間", OcrEngine.joinLines(listOf("営業", "時間")))
        assertEquals("Hello World", OcrEngine.joinLines(listOf("Hello", "World")))
        assertEquals("出口Exit", OcrEngine.joinLines(listOf("出口", "Exit")))
    }

    @Test
    fun taiwanTermsConvertBothWays() {
        // 中翻日前：台灣用語換成本地模型看得懂的說法
        assertEquals("請問這附近有便利店嗎？", TaiwanTerms.toMainland("請問這附近有便利商店嗎？"))
        assertEquals("搭地鐵再換乘出租車", TaiwanTerms.toMainland("搭捷運再轉乘計程車"))
        // 日翻中後（OpenCC 之後）：大陸用語換回台灣說法
        assertEquals("早安，這附近有便利商店嗎？", TaiwanTerms.toTaiwan("早上好，這附近有便利店嗎？"))
        assertEquals("請在下一站轉乘山手線", TaiwanTerms.toTaiwan(openCC.s2twp("请在下一站换乘山手线")))
        // 不在表裡的字不動，長詞優先（「打包帶走」不會先被拆開）
        assertEquals("外帶兩個", TaiwanTerms.toTaiwan("打包帶走兩個"))
        assertEquals("我對花生過敏", TaiwanTerms.toTaiwan("我對花生過敏"))
        assertEquals("", TaiwanTerms.toTaiwan(""))
    }

    @Test
    fun detectsLanguage() {
        assertEquals(Lang.JA, Lang.detect("ありがとう"))
        assertEquals(Lang.JA, Lang.detect("カード"))
        assertEquals(Lang.ZH, Lang.detect("謝謝你"))
    }
}
