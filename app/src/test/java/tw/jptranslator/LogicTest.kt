package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.TaiwanTerms
import tw.jptranslator.engine.asr.AsrEngine
import tw.jptranslator.engine.asr.CloudAsr
import tw.jptranslator.engine.audio.Resampler
import tw.jptranslator.engine.cloud.SignPhoto
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.video.VideoSubtitleRunner
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.UseCase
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

    /** 字典是給電腦文件用的：日常用語不能被換成電腦用語，也不能把兩個詞的頭尾湊成一個詞。 */
    @Test
    fun everydayWordsAreNotTurnedIntoComputerTerms() {
        val same = """你喜歡這種類型吧 他是我的結婚對象 有個好消息 我支持你 電車正常運行 請冷藏保存 無添加 其實時間不多了 引導入座
            請勿觸摸 售票窗口在哪裡 請給我菜單 高級餐廳 低級笑話 掛斷電話 請站在線內 座位圖 室內置物櫃 安全角度 觀光標誌 地圖標示
            我的士兵 避免提到 明顯存在 刷新紀錄 你默認了 把門打開 呼出一口氣 眼淚溢出來 血液循環 這個社區很安靜 請填寫文件 貼壁紙
            檢查項目 世界面臨危機 多數組織 歐拉歐拉歐拉 包羅萬象 對比特別強 文字段落 收集成冊 國內存款 貴重裝備 推進制度 直接口頭說
            相信道理 數字節目 在草原上奔馳 發表聲明 消防設備 手續程序 去查看一下 局部麻醉 拋出去 增加載客 漫畫腳本""".split(Regex("\\s+"))
        for (s in same) assertEquals(s, TaiwanTerms.toTaiwan(openCC.s2twp(s)))
        // 該換的照樣換
        val change = mapOf(
            "软件" to "軟體", "视频" to "影片", "面向对象" to "物件導向", "比特币" to "比特幣", "集成电路" to "積體電路",
            "应用程序" to "應用程式", "短信" to "簡訊", "打印机" to "印表機", "屏幕" to "螢幕", "奔驰车" to "賓士車", "艾滋病" to "愛滋病",
        )
        for ((a, b) in change) assertEquals(b, TaiwanTerms.toTaiwan(openCC.s2twp(a)))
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

    /** GalTransl：照模型卡的提示格式（系統提示＋空的術語表），而且只會日翻中。 */
    @Test
    fun galTranslPromptAndOneWay() {
        assertEquals(
            "参考以下术语表（可为空，格式为src->dst #备注）：\n\n" +
                "根据以上术语表的对应关系和备注，结合历史剧情和上下文，将下面的文本从日文翻译成简体中文：\nありがとう",
            Prompts.galTranslUser("ありがとう", emptyList()),
        )
        // 只把日翻中的譯文當成前文
        val ctx = listOf(ContextLine(Lang.JA, "おはよう", "早安"), ContextLine(Lang.ZH, "你好", "こんにちは"))
        assertTrue(Prompts.galTranslUser("ありがとう", ctx).startsWith("历史翻译：早安\n参考以下术语表"))
        // 模型沒有內建 chat template 時自己組 ChatML
        val p = Prompts.localPrompt(PromptStyle.GALTRANSL, "ありがとう", Lang.JA, Lang.ZH, emptyList(), Purpose.CONVERSATION) { _, _ -> null }
        assertTrue(p.startsWith("<|im_start|>system\n你是一个视觉小说翻译模型"))
        assertTrue(p.endsWith("ありがとう<|im_end|>\n<|im_start|>assistant\n"))

        assertEquals(Lang.JA, PromptStyle.GALTRANSL.onlyFrom)
        assertTrue(PromptStyle.entries.filter { it != PromptStyle.GALTRANSL && it != PromptStyle.SAKURA }.all { it.onlyFrom == null })
        assertEquals(PromptStyle.GALTRANSL, ModelCatalog.guessPromptStyle("Galtransl-v4-4B-2601-Q5_K_S.gguf"))
        val gal = ModelCatalog.llm.first { it.id == "galtransl-v4-4b" }
        assertEquals("只會日本語 → 中文", gal.languagesLabel)
        assertEquals("日本語、中文", ModelCatalog.llm.first { it.id == "hy-mt3-1.8b" }.languagesLabel)
        assertEquals("GalTransl v4 4B", gal.shortName)
    }

    /** Sakura v2：沒有 system，前文做成一來一往的對話。 */
    @Test
    fun sakuraPrompt() {
        val ask = "将下面的日文文本翻译成中文："
        val tail = "<|im_end|>\n<|im_start|>assistant\n"
        assertEquals("<|im_start|>user\n${ask}ありがとう$tail", Prompts.sakura("ありがとう", emptyList()))
        val ctx = listOf(ContextLine(Lang.JA, "おはよう", "早安"), ContextLine(Lang.ZH, "你好", "こんにちは"), ContextLine(Lang.JA, "元気？", "你好嗎？"))
        assertEquals(
            "<|im_start|>user\n${ask}おはよう\n元気？<|im_end|>\n<|im_start|>assistant\n早安\n你好嗎？<|im_end|>\n<|im_start|>user\n${ask}ありがとう$tail",
            Prompts.sakura("ありがとう", ctx),
        )
        assertTrue(Prompts.sakura("リムル", emptyList(), listOf(tw.jptranslator.core.Term("リムル", "利姆路", "主角"))).contains("リムル->利姆路 #主角\n将下面的日文文本根据对应关系和备注翻译成中文：リムル"))
        assertEquals(PromptStyle.SAKURA, ModelCatalog.guessPromptStyle("sakura-14b-qwen3-v2.0beta1-iq4xs.gguf"))
        assertEquals(PromptStyle.GALTRANSL, ModelCatalog.guessPromptStyle("Sakura-Galtransl-7B-v3.7-IQ4_XS.gguf"))
        assertEquals(Lang.JA, PromptStyle.SAKURA.onlyFrom)
    }

    /** 每個內建模型的說明都是同樣的三段：誰什麼時候發布、速度（等級・實測數字）、綜合說明。 */
    @Test
    fun everyModelHasUnifiedDescription() {
        for (m in ModelCatalog.builtIn) {
            assertTrue("${m.id} 發布者", m.publisher.isNotBlank())
            assertTrue("${m.id} 發布時間：${m.released}", Regex("^20\\d\\d 年 \\d{1,2} 月$").matches(m.released))
            val grade = m.speed.substringBefore('・')
            val detail = m.speed.substringAfter('・')
            // 等級和數字要對得上（門檻寫在 ModelCatalog 的註解裡）
            val expected = if (m.kind == ModelKind.OCR) {
                // 內建的 ML Kit 只能在 Android 上跑，沒有電腦上的數字：只要求寫明是哪裡看到的時間
                val sec = Regex("^一張畫面約 ([\\d.]+) 秒$").find(detail)?.groupValues?.get(1)?.toDouble()
                assertTrue("${m.id} 速度寫法：${m.speed}", sec != null || (m.bundled && "一張畫面" in detail && "實機" in detail))
                when {
                    sec == null -> grade
                    sec <= 0.2 -> "很快"
                    sec <= 0.5 -> "快"
                    sec <= 1.0 -> "中等"
                    else -> "慢"
                }
            } else if (m.kind == ModelKind.ASR) {
                // 電腦上不能跑的（手機內建、ML Kit、NPU 版）寫實機的時間並註明
                val pattern = "^10 秒語音約 ([\\d.]+) 秒(（.*實機.*）)?$"
                val sec = Regex(pattern).find(detail)?.groupValues?.get(1)?.toDouble()
                assertTrue("${m.id} 速度寫法：${m.speed}", sec != null)
                when {
                    sec!! <= 0.3 -> "很快"
                    sec <= 0.6 -> "快"
                    sec <= 2.0 -> "中等"
                    else -> "慢"
                }
            } else if (m.id == ModelCatalog.SAKURA_14B_NPU) {
                // 專門給 NPU 用的：電腦上沒有 NPU，寫手機上量的
                assertTrue("${m.id} 速度寫法：${m.speed}", Regex("^一句約 [\\d.]+ 秒（ROG Phone 9 實機，用 NPU）$").matches(detail))
                "慢"
            } else {
                val g = Regex("^一句約 ([\\d.]+) 秒（([\\d.]+)～([\\d.]+) 秒）$").find(detail)?.groupValues?.drop(1)?.map { it.toDouble() }
                assertTrue("${m.id} 速度寫法：${m.speed}", g != null && g[1] <= g[0] && g[0] <= g[2])
                when {
                    g!![0] <= 0.4 -> "很快"
                    g[0] <= 0.9 -> "快"
                    g[0] <= 1.5 -> "中等"
                    g[0] <= 2.0 -> "偏慢"
                    else -> "慢"
                }
            }
            assertEquals("${m.id} 速度等級", expected, grade)
            assertTrue("${m.id} 說明", m.description.length >= 40 && "實測" in m.description && m.description.endsWith("。"))
        }
    }

    /**
     * 設定的模型不在時的備用順位：1.2.0 以前就有的模型維持原本的先後，新模型接在後面，
     * 更新 App 或下載新模型之後才不會悄悄換掉正在用的模型。
     */
    @Test
    fun fallbackOrderKeepsOlderModelsFirst() {
        fun order(kind: ModelKind) = ModelCatalog.builtIn.filter { it.kind == kind }.sortedBy { ModelCatalog.fallbackRank(it.id) }.map { it.id }
        // 每個內建模型都有順位，而且不重複
        val ranks = ModelCatalog.builtIn.map { ModelCatalog.fallbackRank(it.id) }
        assertTrue(ranks.none { it == Int.MAX_VALUE } && ranks.toSet().size == ranks.size)
        assertEquals(
            listOf("hy-mt3-1.8b", "plamo-3-translate-2b", "index-translate-2b", "qwen3.5-4b", "translategemma-4b", "hy-mt3-7b"),
            order(ModelKind.LLM).take(6),
        )
        assertEquals(
            listOf(
                "sensevoice", "qwen3-asr-0.6b", "reazonspeech-k2-v2", "moonshine-base-ja", "parakeet-tdt-ctc-0.6b-ja",
                "fire-red-asr2-ctc", "whisper-large-v3-turbo",
            ),
            order(ModelKind.ASR).take(7),
        )
        // 只會一個方向的模型最後才用；自己匯入的模型排在內建的後面
        assertEquals(listOf("galtransl-v4-4b", "galtransl-7b-v3.7", "sakura-14b-v2", ModelCatalog.SAKURA_14B_NPU), order(ModelKind.LLM).takeLast(4))
        assertEquals(Int.MAX_VALUE, ModelCatalog.fallbackRank("custom-1234"))
    }

    @Test
    fun asrModelsThatCannotDetectLanguageAreNotUsedForAuto() {
        val cohere = ModelCatalog.asr.first { it.id == "cohere-transcribe" }
        assertTrue(!cohere.autoDetect && cohere.languages == setOf(Lang.JA, Lang.ZH))
        assertTrue(!VideoSubtitleRunner.supportsLanguage(cohere, null))
        assertTrue(VideoSubtitleRunner.supportsLanguage(cohere, Lang.JA))
        assertTrue(VideoSubtitleRunner.supportsLanguage(ModelCatalog.asr.first { it.id == "sensevoice" }, null))
        // 只會一種語言的模型本來就不能自動判斷
        assertTrue(ModelCatalog.asr.filter { it.languages.size == 1 }.none { VideoSubtitleRunner.supportsLanguage(it, null) })
        // Cohere 的權重檔要和 encoder 放在一起（同一個資料夾、固定的檔名）
        assertTrue(cohere.files.map { it.path }.containsAll(listOf("encoder.int8.onnx", "encoder.int8.onnx.data")))
    }

    @Test
    fun asrTextDropsSpacesBetweenCjkButKeepsEnglishSpacing() {
        assertEquals(
            "这是第一种，第二种叫呃与 always，always 什么意思啊？",
            AsrEngine.tidyCjkSpaces("这是第一种， 第二种叫呃与 always， always 什么意思啊？"),
        )
        assertEquals("日本語ちゃんと聞こえてんのマイクを持って", AsrEngine.tidyCjkSpaces("日本語 ちゃんと 聞こえ てん の マイク を 持 って"))
        assertEquals("昨天是 Monday, today is 礼拜二", AsrEngine.tidyCjkSpaces("昨天是 Monday, today is 礼拜二"))
    }

    @Test
    fun catalogFilesAreConsistent() {
        val ids = ModelCatalog.builtIn.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (m in ModelCatalog.builtIn) {
            if (m.kind == ModelKind.OCR) {
                // 文字辨識：內建的沒有檔案；要下載的固定在 Hugging Face 的某一個版本（模型和字表要同一版）
                assertTrue(m.id, m.bundled || m.files.all { it.size > 0 && Regex("^https://huggingface\\.co/[^/]+/[^/]+/resolve/[0-9a-f]{40}/.+").matches(it.url) })
                continue
            }
            if (m.kind == ModelKind.ASR) assertTrue(m.id, m.asrArch != null)
            // 不用下載的語音辨識（手機內建、ML Kit）沒有檔案
            if (m.bundled && m.kind == ModelKind.ASR) continue
            assertTrue(m.id, m.files.isNotEmpty() && m.files.all { it.size > 0 && it.url.endsWith(it.path) })
        }
        assertEquals(1, ModelCatalog.llm.count { it.recommended })
        // 內建的文字辨識一定在，而且是設定的預設值
        assertEquals(ModelCatalog.OCR_BUILT_IN, ModelCatalog.ocr.single { it.bundled }.id)
        // 沒有指定的時候，相機和螢幕自動用內建的（還沒下載 PP-OCRv6 時）
        assertEquals(
            ModelCatalog.OCR_BUILT_IN,
            ModePlan.choose(UseCase.CAMERA, ModelSlot.OCR, ModelCatalog.builtIn, { it.bundled }).spec?.id,
        )
        for (pp in ModelCatalog.ocr.filter { !it.bundled }) {
            val keys = if (pp.id == ModelCatalog.OCR_MANGA) ModelCatalog.OCR_KEYS_TXT else ModelCatalog.OCR_KEYS
            assertEquals(pp.id, setOf(ModelCatalog.OCR_DET, ModelCatalog.OCR_REC, keys), pp.files.map { it.path }.toSet())
        }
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
        // 「賬」在台灣寫成「帳」（OpenCC 不會換這個字）
        assertEquals("請分開結帳", TaiwanTerms.toTaiwan("請分開結賬"))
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
