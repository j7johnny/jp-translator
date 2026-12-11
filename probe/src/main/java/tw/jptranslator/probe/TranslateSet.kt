package tw.jptranslator.probe

/**
 * v0.9：翻譯測試用的句子、正式版 App 的翻譯模型與提示格式。
 *
 * 提示格式照搬 app/src/main/java/tw/jptranslator/engine/translate/Prompts.kt（沒有上下文、用途是對話），
 * 這樣手機上測到的速度和譯文就是正式版會得到的結果。正式版譯文之後還會經過 OpenCC 轉台灣用語，這裡不轉。
 *
 * 句子：正式版 README 說的「16 句旅遊對話」（日翻中 10 句：問路、拉麵菜單、轉車、口語、分開結帳、巴士、定休日、
 * 車站廣播、兩句動漫台詞；中翻日 6 句：便利商店、新幹線車票、花生過敏、刷卡、叫計程車、退稅），
 * repo 裡沒有原文，依說明重建（車站廣播、動漫台詞、定休日用 TranslationService.BENCH_TEXTS 的原句）。
 */
object TranslateSet {

    data class Sentence(val from: String, val text: String) {
        val to get() = if (from == "ja") "zh" else "ja"
        val dir get() = if (from == "ja") "日→中" else "中→日"
    }

    val SENTENCES = listOf(
        Sentence("ja", "すみません、駅までどうやって行けばいいですか？"),
        Sentence("ja", "味玉ラーメンにチャーシューを追加でお願いします。"),
        Sentence("ja", "新宿で山手線に乗り換えてください。"),
        Sentence("ja", "マジで？それ、めっちゃウケるんだけど。"),
        Sentence("ja", "お会計は別々でお願いします。"),
        Sentence("ja", "このバスは清水寺まで行きますか？"),
        Sentence("ja", "本日は定休日です。またのご来店をお待ちしております。"),
        Sentence("ja", "まもなく、3番線に電車が参ります。危ないですから、黄色い線の内側までお下がりください。"),
        Sentence("ja", "お前、本気で言ってるのか？"),
        Sentence("ja", "逃げろ！ここは俺に任せて先に行け！"),
        Sentence("zh", "請問這附近有便利商店嗎？"),
        Sentence("zh", "我想買兩張到京都的新幹線車票。"),
        Sentence("zh", "我對花生過敏，請不要加花生。"),
        Sentence("zh", "可以刷卡嗎？"),
        Sentence("zh", "可以幫我叫一台計程車嗎？"),
        Sentence("zh", "這個可以退稅嗎？"),
    )

    /** 字幕模擬用：只用日翻中的句子輪流翻。 */
    val SUBTITLE = SENTENCES.filter { it.from == "ja" }

    enum class Style { HY_MT3, PLAMO, INDEX_TRANSLATE, TRANSLATE_GEMMA, QWEN3_CHAT, GALTRANSL }

    /** 正式版 ModelCatalog 的取樣參數（這裡為了 CPU／NPU 對答案一律用 greedy，見 [Sampling.greedy]）。 */
    data class Sampling(val temp: Float, val topK: Int, val topP: Float, val minP: Float = 0f, val repeat: Float = 1f) {
        companion object { val greedy = Sampling(0f, 1, 1f, 0f, 1f) }
    }

    data class AppModel(val id: String, val name: String, val file: ModelFile, val style: Style, val large: Boolean = false)

    private fun hf(repo: String, path: String, size: Long) =
        ModelFile(path.substringAfterLast('/'), "https://huggingface.co/$repo/resolve/main/$path", size, null)

    /** 正式版 App 的翻譯模型（同一個檔案）。large＝4B，預設不測。 */
    val MODELS = listOf(
        AppModel("hymt3", "Hy-MT3 1.8B（正式版推薦）", hf("tencent/Hy-MT3-1.8B-GGUF", "Hy-MT3-1.8B-Q4_K_M.gguf", 1_348_432_160), Style.HY_MT3),
        AppModel("plamo08", "PLaMo 3 Translate 0.8B", hf("pfnet/plamo-3-translate-0.8b-GGUF", "plamo-3-translate-0.8b-Q4_K_M.gguf", 573_126_848), Style.PLAMO),
        AppModel("plamo2", "PLaMo 3 Translate 2B", hf("pfnet/plamo-3-translate-2b-GGUF", "plamo-3-translate-2b-Q4_0.gguf", 1_698_577_120), Style.PLAMO),
        AppModel("index2", "Index-Translate 2B", hf("IndexTeam/Index-Translate-2B-GGUF", "Index-Translate-2B.Q4_K_M.gguf", 1_312_164_352), Style.INDEX_TRANSLATE),
        AppModel("tgemma4", "TranslateGemma 4B", hf("mradermacher/translategemma-4b-it-GGUF", "translategemma-4b-it.Q4_K_M.gguf", 2_489_909_760), Style.TRANSLATE_GEMMA, large = true),
        AppModel("galtransl4", "GalTransl v4 4B（只日翻中）", hf("SakuraLLM/GalTransl-v4-4B-2601", "Galtransl-v4-4B-2601-Q5_K_S.gguf", 2_823_707_232), Style.GALTRANSL, large = true),
    )

    // ── 提示（照搬正式版 Prompts.kt）──

    private fun hyMt(text: String, to: String): String {
        val target = if (to == "zh") "繁体中文" else "日语"
        return "将以下文本翻译为$target，注意只需要输出翻译后的结果，不要额外解释：\n\n$text"
    }

    private fun plamoLang(l: String) = if (l == "ja") "ja" else "zh-hant"
    private fun noPfml(s: String) = s.replace("<|plamo:", "<| plamo:")

    private fun englishName(l: String) = if (l == "ja") "Japanese" else "Chinese"

    /** 正式版 Prompts.localChatSystem（用途：對話，沒有上下文）。 */
    fun chatSystem(from: String, to: String): String {
        val sb = StringBuilder()
        if (to == "zh") {
            sb.append(
                "You are a professional translator helping a traveler from Taiwan in Japan. " +
                    "Translate the user's ${englishName(from)} text into Traditional Chinese as used in Taiwan " +
                    "(Taiwan vocabulary such as 計程車, 捷運, 便利商店, 網路; never Simplified characters). ",
            )
        } else {
            sb.append(
                "You are a professional translator helping a traveler from Taiwan in Japan. " +
                    "Translate the user's Chinese text (Traditional Chinese, Taiwan usage) into natural, polite Japanese " +
                    "(です/ます form) that a local would say to a shop clerk or a stranger. ",
            )
        }
        sb.append(
            "Reply with the translation only: no quotes, notes, romanization or alternatives. " +
                "The text may come from speech recognition or OCR and contain errors; translate the most plausible meaning.",
        )
        return sb.toString()
    }

    private const val GALTRANSL_SYSTEM =
        "你是一个视觉小说翻译模型，可以通顺地使用给定的术语表以指定的风格将日文翻译成简体中文，并联系上下文正确使用人称代词，" +
            "注意不要混淆使役态和被动态的主语和宾语，不要擅自添加原文中没有的特殊符号，也不要擅自增加或减少换行。"

    private fun chatMl(system: String, user: String) =
        "<|im_start|>system\n$system<|im_end|>\n<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n"

    /** 完整的提示字串（直接交給 llama.cpp；特殊 token 會被解析）。 */
    fun prompt(style: Style, s: Sentence): String = when (style) {
        Style.HY_MT3 -> "<｜hy_begin▁of▁sentence｜><｜hy_User｜>${hyMt(s.text, s.to)}<｜hy_Assistant｜>"
        Style.PLAMO -> buildString {
            append("<|plamo:tag|>dataset<|plamo:msg|>translation")
            append("<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>").append(plamoLang(s.from))
            append("<|plamo:msg|>").append(noPfml(s.text))
            append("<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>").append(plamoLang(s.to))
            if (s.to == "ja") append("<|plamo:key|>form<|plamo:val|>polite")
            append("<|plamo:msg|>")
        }
        Style.INDEX_TRANSLATE -> {
            val target = if (s.to == "ja") "日语" else "中文"
            "<|im_start|>user\n请将以下文本翻译为$target，直接输出翻译结果，不要进行任何解释。\n\n${s.text}<|im_end|>\n" +
                "<|im_start|>assistant\n<think>\n\n</think>\n\n"
        }
        Style.TRANSLATE_GEMMA -> {
            val (srcName, srcCode) = if (s.from == "ja") "Japanese" to "ja" else "Chinese" to "zh-TW"
            val (dstName, dstCode) = if (s.to == "ja") "Japanese" to "ja" else "Chinese" to "zh-TW"
            "<start_of_turn>user\n" +
                "You are a professional $srcName ($srcCode) to $dstName ($dstCode) translator. " +
                "Your goal is to accurately convey the meaning and nuances of the original $srcName text " +
                "while adhering to $dstName grammar, vocabulary, and cultural sensitivities.\n" +
                "Produce only the $dstName translation, without any additional explanations or commentary. " +
                "Please translate the following $srcName text into $dstName:\n\n\n" +
                s.text.trim() + "<end_of_turn>\n<start_of_turn>model\n"
        }
        // Qwen3（一般聊天模型）：正式版用模型內建的 template 加系統提示、關掉思考；Qwen3 的 template 就是 ChatML
        Style.QWEN3_CHAT -> chatMl(chatSystem(s.from, s.to), s.text) + "<think>\n\n</think>\n\n"
        Style.GALTRANSL -> chatMl(
            GALTRANSL_SYSTEM,
            "参考以下术语表（可为空，格式为src->dst #备注）：\n\n" +
                "根据以上术语表的对应关系和备注，结合历史剧情和上下文，将下面的文本从日文翻译成简体中文：\n" + s.text,
        )
    }

    /** 這個模型能翻這一句嗎（GalTransl 只會日翻中）。 */
    fun supports(style: Style, s: Sentence) = style != Style.GALTRANSL || s.from == "ja"

    // ── 輸出清理（照搬 Prompts.clean）──
    private val THINK = Regex("<think>[\\s\\S]*?(</think>|$)")
    private val LABEL = Regex("^(譯文|翻譯|翻译|译文|Translation|訳|翻訳)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)

    fun clean(raw: String): String {
        var s = raw.replace(THINK, "").trim()
        s = s.replace(LABEL, "")
        val para = s.indexOf("\n\n")
        if (para > 0) s = s.substring(0, para)
        for ((l, r) in listOf('"' to '"', '「' to '」', '“' to '”', '『' to '』')) {
            if (s.length >= 2 && s.first() == l && s.last() == r && s.count { it == l } == 1) s = s.substring(1, s.length - 1).trim()
        }
        return s.trim()
    }

    /** 一句的結果 */
    data class Row(
        val s: Sentence, val ok: Boolean, val text: String, val error: String? = null,
        val totalS: Double = 0.0, val ttftS: Double = 0.0, val promptTokens: Int = 0, val genTokens: Int = 0,
        val genTps: Double = 0.0, val prefillTps: Double = 0.0,
    )

    fun line(i: Int, r: Row): String = if (!r.ok) "%2d. [%s] 失敗：%s｜%s".format(i + 1, r.s.dir, r.error, r.s.text) else
        "%2d. [%s] %.2f 秒（首字 %.2f 秒；提示 %d、生成 %d tokens；生成 %.1f t/s）｜%s → %s".format(
            i + 1, r.s.dir, r.totalS, r.ttftS, r.promptTokens, r.genTokens, r.genTps, r.s.text, r.text.replace("\n", " ").take(200))

    private fun median(v: List<Double>): Double {
        if (v.isEmpty()) return 0.0
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** 和正式版模型說明一樣的寫法：一句「中位數（最短～最長）」。 */
    fun summary(rows: List<Row>): String {
        val ok = rows.filter { it.ok }
        if (ok.isEmpty()) return "全部失敗"
        fun part(label: String, l: List<Row>) = if (l.isEmpty()) "" else
            "$label 一句 %.2f 秒（%.2f～%.2f）".format(median(l.map { it.totalS }), l.minOf { it.totalS }, l.maxOf { it.totalS })
        val all = part("全部", ok)
        val ja = part("日→中", ok.filter { it.s.from == "ja" })
        val zh = part("中→日", ok.filter { it.s.from == "zh" })
        val ttft = median(ok.map { it.ttftS })
        val gen = ok.filter { it.genTokens > 1 }.map { it.genTps }
        val pre = ok.filter { it.prefillTps > 0 }.map { it.prefillTps }
        return listOf(all, ja, zh).filter { it.isNotEmpty() }.joinToString("；") +
            "；首字中位數 %.2f 秒；生成中位數 %.1f t/s；讀入提示中位數 %.0f t/s；成功 %d/%d 句".format(
                ttft, median(gen), median(pre), ok.size, rows.size)
    }
}
