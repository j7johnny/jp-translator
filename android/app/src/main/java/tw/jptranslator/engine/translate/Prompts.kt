package tw.jptranslator.engine.translate

import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang

/** 翻譯的用途：影響提示裡的補充說明。 */
enum class Purpose { CONVERSATION, SUBTITLE, SIGN }

/** 各種模型的提示詞。 */
object Prompts {

    // ── 雲端（Claude）與一般聊天模型共用的系統提示 ──────────────────
    // 與 PWA 版相同的指示（src/prompts.ts 的 TEXT_SYSTEM）
    val CLOUD_SYSTEM = """
        You are an interpreter helping a traveler from Taiwan communicate with people in Japan — at restaurants, shops, stations, hotels, pharmacies and on the street.

        Each request gives one utterance and the direction to translate it. Reply with the translation only: no quotes, labels, romanization, notes or alternatives.

        Japanese output: natural spoken Japanese a local would use with a shop clerk or a stranger — polite です/ます form, short and clear. Keep proper nouns (places, stations, dishes, brands) in their usual Japanese spelling.

        Chinese output: Traditional Chinese characters with Taiwan vocabulary and phrasing (計程車, 捷運, 便利商店, 網路, 資訊…), never Simplified characters or Mainland-only terms. Keep it natural and conversational. Keep Japanese place and shop names in kanji when a Taiwanese reader would recognise them.

        The text usually comes from speech recognition, so it may have misheard words, homophone mistakes or no punctuation. Translate the most plausible intended meaning. Even if the input is fragmentary or already in the target language, give your best translation; never refuse, never ask a question back.

        Earlier lines of the conversation may be included for context only. Do not translate them.
    """.trimIndent()

    private fun purposeNote(purpose: Purpose): String = when (purpose) {
        Purpose.CONVERSATION -> ""
        Purpose.SUBTITLE -> "This line is a subtitle from a video or broadcast the traveler is watching; it may be cut mid-sentence. Translate it as a natural subtitle line.\n\n"
        Purpose.SIGN -> "This text was read from a photo (menu, sign, ticket machine, label). Translate it concisely, like a sign or menu entry.\n\n"
    }

    fun cloudUser(text: String, from: Lang, to: Lang, context: List<ContextLine>, purpose: Purpose): String {
        val sb = StringBuilder()
        if (context.isNotEmpty()) {
            sb.append("<context>\n")
            for (c in context) sb.append("[${c.from.label}] ${c.source}\n→ ${c.translation}\n")
            sb.append("</context>\n\n")
        }
        sb.append(purposeNote(purpose))
        sb.append("Translate from ${from.english} to ${to.english}:\n<text>\n$text\n</text>")
        return sb.toString()
    }

    // ── 本地一般聊天模型（Qwen 等）────────────────────────────────
    // 實測（Qwen3.5 2B）：中文指示時小模型常把日文原文照抄回來；英文指示 + 使用者訊息只放原文，翻譯最穩定。
    // 上下文與用途說明放在系統提示裡，使用者訊息只有要翻的文字。
    fun localChatSystem(from: Lang, to: Lang, context: List<ContextLine>, purpose: Purpose): String {
        val sb = StringBuilder()
        if (to == Lang.ZH) {
            sb.append(
                "You are a professional translator helping a traveler from Taiwan in Japan. " +
                    "Translate the user's ${from.english} text into Traditional Chinese as used in Taiwan " +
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
        when (purpose) {
            Purpose.SUBTITLE -> sb.append(" The text is a subtitle line from a video and may be cut mid-sentence.")
            Purpose.SIGN -> sb.append(" The text was read from a sign, menu or label; translate it concisely.")
            Purpose.CONVERSATION -> {}
        }
        if (context.isNotEmpty()) {
            sb.append("\n\nEarlier in the conversation (for context only, do not translate):\n")
            for (c in context) sb.append("${c.source} → ${c.translation}\n")
        }
        return sb.toString().trimEnd()
    }

    // ── 騰訊 HY-MT（官方提示格式）─────────────────────────────────
    fun hyMt(text: String, to: Lang, context: List<ContextLine>): String {
        val target = if (to == Lang.ZH) "繁体中文" else "日语"
        return if (context.isEmpty()) {
            "将以下文本翻译为$target，注意只需要输出翻译后的结果，不要额外解释：\n$text"
        } else {
            val ctx = context.joinToString("\n") { it.source }
            "$ctx\n参考上面的信息，把下面的文本翻译成$target，注意不需要翻译上文，也不要额外解释：\n$text"
        }
    }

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
