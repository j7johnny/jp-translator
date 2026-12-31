package tw.jptranslator.engine.translate

import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Term
import tw.jptranslator.models.PromptStyle

/** 翻譯的用途：影響提示裡的補充說明。 */
enum class Purpose { CONVERSATION, SUBTITLE, SIGN, SCREEN }

/**
 * 各種模型的提示詞。
 *
 * 不要假設使用者在旅行：影片、漫畫、遊戲、文章都會翻，把每一句都當成旅客和店員的對話，
 * 口氣會變得太客氣，意思也會往點餐、問路的方向猜。情境只寫這個用途真的有的（見 [Purpose]）。
 */
object Prompts {

    // ── 雲端服務（Claude、Gemini、GPT…）共用的系統提示 ──────────────────
    val CLOUD_SYSTEM = """
        You are a professional translator between Japanese and the Chinese used in Taiwan. The material can be anything: face-to-face conversation, films, series, anime, songs, news, games, comics, web pages, signs or documents. Do not assume a setting the text does not show.

        Each request gives one piece of text and the direction to translate it. Reply with the translation only: no quotes, labels, romanization, notes or alternatives.

        Keep the tone of the original: casual stays casual, rough stays rough, polite stays polite. Translate slang and sensitive or adult lines faithfully, without softening or adding anything.

        Japanese output: natural Japanese a native speaker would use in that situation. Keep proper nouns (places, stations, dishes, brands) in their usual Japanese spelling.

        Chinese output: Traditional Chinese characters with Taiwan vocabulary and phrasing (計程車, 捷運, 便利商店, 網路, 資訊…), never Simplified characters or Mainland-only terms. Keep it natural and conversational. Keep Japanese place and shop names in kanji when a Taiwanese reader would recognise them.

        The text often comes from speech recognition or OCR, so it may have misheard words, homophone mistakes or no punctuation. Translate the most plausible intended meaning. Even if the input is fragmentary or already in the target language, give your best translation; never refuse, never ask a question back.

        Earlier lines may be included for context only. Do not translate them.
    """.trimIndent()

    private fun purposeNote(purpose: Purpose, to: Lang): String = when (purpose) {
        Purpose.CONVERSATION -> "This was just said in a face-to-face conversation between a Taiwanese and a Japanese speaker." +
            (if (to == Lang.JA) " Use polite です/ます form, short and clear, unless the original is clearly casual." else "") + "\n\n"
        Purpose.SUBTITLE -> "This line is a subtitle from a video or broadcast; it may be cut mid-sentence. Translate it as a natural subtitle line.\n\n"
        Purpose.SIGN -> "This text was read from a photo (menu, sign, ticket machine, label). Translate it concisely, like a sign or menu entry.\n\n"
        Purpose.SCREEN -> "This text was read from a phone screen (an app, a game, a web page or a comic). It is one block of on-screen text; translate it naturally and concisely.\n\n"
    }

    fun cloudUser(text: String, from: Lang, to: Lang, context: List<ContextLine>, purpose: Purpose, terms: List<Term> = emptyList()): String {
        val sb = StringBuilder()
        if (context.isNotEmpty()) {
            sb.append("<context>\n")
            for (c in context) sb.append("[${c.from.label}] ${c.source}\n→ ${c.translation}\n")
            sb.append("</context>\n\n")
        }
        if (terms.isNotEmpty()) {
            sb.append("<glossary>\n")
            for (t in terms) sb.append(t.source).append(" → ").append(t.target).append(if (t.note.isNotBlank()) " (${t.note})" else "").append('\n')
            sb.append("</glossary>\nWhen a term from the glossary appears, always use the given translation.\n\n")
        }
        sb.append(purposeNote(purpose, to))
        sb.append("Translate from ${from.english} to ${to.english}:\n<text>\n$text\n</text>")
        return sb.toString()
    }

    // ── 本機一般聊天模型（Qwen 等）────────────────────────────────
    // 實測（Qwen3.5 2B）：中文指示時小模型常把日文原文照抄回來；英文指示 + 使用者訊息只放原文，翻譯最穩定。
    // 上下文與用途說明放在系統提示裡，使用者訊息只有要翻的文字。
    fun localChatSystem(from: Lang, to: Lang, context: List<ContextLine>, purpose: Purpose, terms: List<Term> = emptyList()): String {
        val sb = StringBuilder()
        if (to == Lang.ZH) {
            sb.append(
                "You are a professional translator. " +
                    "Translate the user's ${from.english} text into Traditional Chinese as used in Taiwan " +
                    "(Taiwan vocabulary such as 計程車, 捷運, 便利商店, 網路; never Simplified characters). " +
                    "Keep the tone of the original. ",
            )
        } else {
            sb.append(
                "You are a professional translator. " +
                    "Translate the user's Chinese text (Traditional Chinese, Taiwan usage) into natural Japanese" +
                    if (purpose == Purpose.CONVERSATION) ", in polite です/ます form unless the original is clearly casual. " else ". Keep the tone of the original. ",
            )
        }
        sb.append(
            "Reply with the translation only: no quotes, notes, romanization or alternatives. " +
                "The text may come from speech recognition or OCR and contain errors; translate the most plausible meaning.",
        )
        when (purpose) {
            Purpose.SUBTITLE -> sb.append(" The text is a subtitle line from a video and may be cut mid-sentence.")
            Purpose.SIGN -> sb.append(" The text was read from a sign, menu or label; translate it concisely.")
            Purpose.SCREEN -> sb.append(" The text was read from a phone screen (app, game, web page or comic); translate it naturally and concisely.")
            Purpose.CONVERSATION -> sb.append(" The text was just said in a face-to-face conversation.")
        }
        if (terms.isNotEmpty()) {
            sb.append("\n\nAlways translate these names and terms exactly as given:\n")
            for (t in terms) sb.append(t.source).append(" → ").append(t.target).append(if (t.note.isNotBlank()) " (${t.note})" else "").append('\n')
        }
        if (context.isNotEmpty()) {
            sb.append("\n\nEarlier lines (for context only, do not translate):\n")
            for (c in context) sb.append("${c.source} → ${c.translation}\n")
        }
        return sb.toString().trimEnd()
    }

    // ── 騰訊 HY-MT1.5 / Hy-MT3（官方提示格式；名詞表用官方的「術語干預」格式放在最前面）──────
    fun hyMt(text: String, to: Lang, context: List<ContextLine>, terms: List<Term> = emptyList()): String {
        val target = if (to == Lang.ZH) "繁体中文" else "日语"
        val glossary = if (terms.isEmpty()) "" else
            "参考下面的翻译：\n" + terms.joinToString("\n") { "${it.source} 翻译成 ${it.target}" } + "\n\n"
        return glossary + if (context.isEmpty()) {
            "将以下文本翻译为$target，注意只需要输出翻译后的结果，不要额外解释：\n\n$text"
        } else {
            val ctx = context.joinToString("\n") { it.source }
            "$ctx\n参考上面的信息，把下面的文本翻译成$target，注意不需要翻译上文，也不要额外解释：\n$text"
        }
    }

    /**
     * Hy-MT3 的對話格式。它的 chat template 會被 llama.cpp 誤認成 HunyuanVL（順序相反），
     * 所以直接照官方 template 組出來；add_bos=false，BOS 寫在字串裡。
     */
    fun hyMt3(text: String, to: Lang, context: List<ContextLine>, terms: List<Term> = emptyList()): String =
        "<｜hy_begin▁of▁sentence｜><｜hy_User｜>${hyMt(text, to, context, terms)}<｜hy_Assistant｜>"

    /**
     * 好幾句字幕一起翻（[numbered] 每行前面有編號）。只有 Hy-MT3 實測過這種寫法。
     */
    fun hyMt3Lines(numbered: String, to: Lang, context: List<ContextLine>, terms: List<Term> = emptyList()): String {
        val target = if (to == Lang.ZH) "繁体中文" else "日语"
        val glossary = if (terms.isEmpty()) "" else
            "参考下面的翻译：\n" + terms.joinToString("\n") { "${it.source} 翻译成 ${it.target}" } + "\n\n"
        val ask = if (context.isEmpty()) {
            "将以下字幕逐行翻译为$target，保持行数和编号不变，只输出翻译后的结果：\n\n$numbered"
        } else {
            context.joinToString("\n") { it.source } +
                "\n参考上面的信息，把下面的字幕逐行翻译成$target，保持行数和编号不变，注意不需要翻译上文，也不要额外解释：\n$numbered"
        }
        return "<｜hy_begin▁of▁sentence｜><｜hy_User｜>$glossary$ask<｜hy_Assistant｜>"
    }

    // ── PLaMo 3 Translate（PFML3 格式，照 GGUF 內建 template）──────────
    private fun plamoLang(l: Lang) = if (l == Lang.JA) "ja" else "zh-hant"
    private fun noPfml(s: String) = s.replace("<|plamo:", "<| plamo:")

    fun plamo(text: String, from: Lang, to: Lang, context: List<ContextLine>): String {
        val sb = StringBuilder("<|plamo:tag|>dataset<|plamo:msg|>translation")
        if (context.isNotEmpty()) {
            sb.append("<|plamo:tag|>context<|plamo:msg|>")
            sb.append(noPfml(context.joinToString("\n") { it.source }))
        }
        sb.append("<|plamo:tag|>input<|plamo:key|>lang<|plamo:val|>").append(plamoLang(from))
        sb.append("<|plamo:msg|>").append(noPfml(text))
        sb.append("<|plamo:tag|>output<|plamo:key|>lang<|plamo:val|>").append(plamoLang(to))
        // 日文一律用です/ます的禮貌體
        if (to == Lang.JA) sb.append("<|plamo:key|>form<|plamo:val|>polite")
        sb.append("<|plamo:msg|>")
        return sb.toString()
    }

    // ── Bilibili Index-Translate（ChatML，關閉思考）─────────────────────
    fun indexTranslate(text: String, to: Lang): String {
        val target = if (to == Lang.JA) "日语" else "中文"
        return "<|im_start|>user\n请将以下文本翻译为$target，直接输出翻译结果，不要进行任何解释。\n\n$text<|im_end|>\n" +
            "<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    // ── SakuraLLM GalTransl（官方提示格式；只會日文→簡體中文，之後由 OpenCC 轉成台灣用語）────
    const val GALTRANSL_SYSTEM =
        "你是一个视觉小说翻译模型，可以通顺地使用给定的术语表以指定的风格将日文翻译成简体中文，并联系上下文正确使用人称代词，" +
            "注意不要混淆使役态和被动态的主语和宾语，不要擅自添加原文中没有的特殊符号，也不要擅自增加或减少换行。"

    /** 名詞表放進它的「术语表」；前幾句的譯文放在「历史翻译」讓它接著上下文翻。 */
    fun galTranslUser(text: String, context: List<ContextLine>, terms: List<Term> = emptyList()): String {
        val sb = StringBuilder()
        val history = context.filter { it.from == Lang.JA }.joinToString("\n") { it.translation }
        if (history.isNotEmpty()) sb.append("历史翻译：").append(history).append('\n')
        sb.append("参考以下术语表（可为空，格式为src->dst #备注）：\n")
        for (t in terms) sb.append(t.source).append("->").append(t.target).append(if (t.note.isNotBlank()) " #${t.note}" else "").append('\n')
        sb.append('\n')
        sb.append("根据以上术语表的对应关系和备注，结合历史剧情和上下文，将下面的文本从日文翻译成简体中文：\n").append(text)
        return sb.toString()
    }

    /**
     * SakuraLLM Sakura v2（ChatML、沒有 system）：前幾句要做成「使用者給日文、模型回中文」的對話，
     * 模型才知道是上文；名詞表用它自己的「术语表」格式。
     */
    fun sakura(text: String, context: List<ContextLine>, terms: List<Term> = emptyList()): String {
        val ask = "将下面的日文文本翻译成中文："
        val sb = StringBuilder()
        val history = context.filter { it.from == Lang.JA && it.translation.isNotBlank() }
        if (history.isNotEmpty()) {
            sb.append("<|im_start|>user\n").append(ask).append(history.joinToString("\n") { it.source }).append("<|im_end|>\n")
            sb.append("<|im_start|>assistant\n").append(history.joinToString("\n") { it.translation }).append("<|im_end|>\n")
        }
        sb.append("<|im_start|>user\n")
        if (terms.isEmpty()) {
            sb.append(ask)
        } else {
            sb.append("根据以下术语表（可以为空）：\n")
            for (t in terms) sb.append(t.source).append("->").append(t.target).append(if (t.note.isNotBlank()) " #${t.note}" else "").append('\n')
            sb.append("将下面的日文文本根据对应关系和备注翻译成中文：")
        }
        return sb.append(text).append("<|im_end|>\n<|im_start|>assistant\n").toString()
    }

    /**
     * 依模型的提示格式組出完整提示。[template] 用模型內建的 chat template 套用（system, user），
     * 套不上時回傳 null。inline 讓 [template] 可以呼叫 suspend 函式。
     */
    inline fun localPrompt(
        style: PromptStyle,
        text: String,
        from: Lang,
        to: Lang,
        context: List<ContextLine>,
        purpose: Purpose,
        terms: List<Term> = emptyList(),
        template: (system: String?, user: String) -> String?,
    ): String = when (style) {
        PromptStyle.HY_MT -> hyMt(text, to, context, terms).let { template(null, it) ?: it }
        PromptStyle.HY_MT3 -> hyMt3(text, to, context, terms)
        PromptStyle.TRANSLATE_GEMMA -> translateGemma(text, from, to)
        PromptStyle.PLAMO -> plamo(text, from, to, context)
        PromptStyle.INDEX_TRANSLATE -> indexTranslate(text, to)
        PromptStyle.GALTRANSL -> galTranslUser(text, context, terms).let { template(GALTRANSL_SYSTEM, it) ?: chatMl(GALTRANSL_SYSTEM, it) }
        PromptStyle.SAKURA -> sakura(text, context, terms)
        PromptStyle.CHAT -> {
            val system = localChatSystem(from, to, context, purpose, terms)
            template(system, text) ?: chatMl(system, text)
        }
    }

    /**
     * 這種提示格式能不能直接帶名詞表。不能的（TranslateGemma、PLaMo、Index-Translate）改成先把原文裡的詞換成譯文再翻。
     */
    fun takesGlossary(style: PromptStyle): Boolean = when (style) {
        PromptStyle.HY_MT, PromptStyle.HY_MT3, PromptStyle.GALTRANSL, PromptStyle.SAKURA, PromptStyle.CHAT -> true
        PromptStyle.TRANSLATE_GEMMA, PromptStyle.PLAMO, PromptStyle.INDEX_TRANSLATE -> false
    }

    /** 什麼時候算翻完：空一行之後多半是說明或下一段，提早停下來。 */
    fun localStop(partial: String): Boolean = stripThink(partial).trimStart().contains("\n\n")

    // ── Google TranslateGemma（照它的 chat template 組出來）───────────
    fun translateGemma(text: String, from: Lang, to: Lang): String {
        val (srcName, srcCode) = if (from == Lang.JA) "Japanese" to "ja" else "Chinese" to "zh-TW"
        val (dstName, dstCode) = if (to == Lang.JA) "Japanese" to "ja" else "Chinese" to "zh-TW"
        return "<start_of_turn>user\n" +
            "You are a professional $srcName ($srcCode) to $dstName ($dstCode) translator. " +
            "Your goal is to accurately convey the meaning and nuances of the original $srcName text " +
            "while adhering to $dstName grammar, vocabulary, and cultural sensitivities.\n" +
            "Produce only the $dstName translation, without any additional explanations or commentary. " +
            "Please translate the following $srcName text into $dstName:\n\n\n" +
            text.trim() +
            "<end_of_turn>\n<start_of_turn>model\n"
    }

    /** 模型沒有內建 chat template 時用的 ChatML 格式。 */
    fun chatMl(system: String, user: String): String =
        "<|im_start|>system\n$system<|im_end|>\n<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n"

    // ── 輸出清理 ─────────────────────────────────────────────────
    private val THINK = Regex("<think>[\\s\\S]*?(</think>|$)")
    private val LABEL = Regex("^(譯文|翻譯|翻译|译文|Translation|訳|翻訳)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)

    /** 拿掉思考區塊（<think>…</think>，或還沒結束的 <think>…）。 */
    fun stripThink(raw: String): String = raw.replace(THINK, "")

    /**
     * 我們給模型的指令裡特有的句子（一般文章幾乎不會出現的寫法）。原文沒有意義時（文字辨識把線條讀成一個假名），
     * 模型會把指令吐出來，開頭還會自己改幾個字，所以比對的是中間的片段。
     */
    private val INSTRUCTIONS = listOf(
        "术语表的对应关系", "结合历史剧情和上下文", "从日文翻译成简体中文", "参考以下术语表", "根据以下术语表", "我来翻译这段文本", "视觉小说翻译模型",
        "日文文本翻译成中文", "日文文本根据对应关系", "只需要输出翻译后的结果", "保持行数和编号不变",
        // 轉成正體之後的樣子（記住的譯文是轉過的）
        "術語表的對應關係", "結合歷史劇情和上下文", "從日文翻譯成簡體中文", "參考以下術語表", "日文文本翻譯成中文",
        "Reply with the translation only", "for context only, do not translate", "Produce only the",
    )

    /** 模型輸出的是我們的指令，不是 [source] 的譯文。只中一句、原文又不短的，可能真的在講這件事，不算。 */
    fun leaksInstruction(raw: String, source: String): Boolean {
        val found = INSTRUCTIONS.filter { raw.contains(it, ignoreCase = true) }
        return found.size >= 2 || found.any { source.length < it.length * 2 }
    }

    /** 拿掉模型偶爾多輸出的思考內容、標籤與成對引號。 */
    fun clean(raw: String): String {
        var s = stripThink(raw).trim()
        s = s.replace(LABEL, "")
        // 只取第一段（小模型有時會在譯文後面加說明）
        val para = s.indexOf("\n\n")
        if (para > 0) s = s.substring(0, para)
        val pairs = listOf('"' to '"', '「' to '」', '“' to '”', '『' to '』')
        for ((l, r) in pairs) {
            if (s.length >= 2 && s.first() == l && s.last() == r && s.count { it == l } == 1) {
                s = s.substring(1, s.length - 1).trim()
            }
        }
        return s.trim()
    }
}
