package tw.jptranslator.ui.translate

import kotlinx.serialization.Serializable
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.TextDirection
import tw.jptranslator.engine.translate.TranslationInfo

// 翻譯頁的資料（設計規格 S2）：打字、貼上、用說的、其他 App 送進來的，都是同一種卡片。純資料和純函式，不碰 Android。

/** 用說的那幾句：語音辨識的除錯資訊（專業模式才顯示）。[device]：CPU／NPU…，拿不到是 null。 */
@Serializable
data class SpeechInfo(val model: String, val device: String?, val ms: Long, val audioMs: Long = 0) {
    /** 「SenseVoice・CPU｜辨識 0.06s」。 */
    fun line(): String = (if (device == null) model else "$model・$device") + "｜辨識 " + TranslationInfo.seconds(ms)
}

/**
 * 卡片串裡的一張正式卡片。[from] 是原文的語言（中文的靠右、日文的靠左）。
 * [pending]：還在翻（譯文會一段一段出來）。[error]：翻譯失敗時顯示給使用者的那句話。
 */
@Serializable
data class TranslateCard(
    val id: Long,
    val from: Lang,
    val source: String,
    val translation: String = "",
    val pending: Boolean = true,
    val error: String? = null,
    val info: TranslationInfo? = null,
    val speech: SpeechInfo? = null,
) {
    val to: Lang get() = from.other

    /** 翻好了，可以朗讀、複製、放大。 */
    val ready: Boolean get() = !pending && error == null && translation.isNotEmpty()
}

/**
 * 正在收音。[lang]：說的是哪一種語言，null 是自己判斷（連續對話）。[continuous]：連續對話，不用每句按。
 * [partial]：目前聽到的字（進草稿卡）。[recognizing]：按了「完成」，正在把最後這段送去辨識。
 */
data class Listening(
    val lang: Lang?,
    val continuous: Boolean,
    val speaking: Boolean = false,
    val partial: String = "",
    val level: Float = 0f,
    val recognizing: Boolean = false,
)

/** 一張卡片最多拿幾個字當後面句子的上下文；更長的（貼進來的一大段）不算，免得每一句都帶著它。 */
const val CONTEXT_MAX_CHARS = 200

/** 最多參考前面幾張卡片。 */
const val CONTEXT_CARDS = 4

/**
 * 翻第 [before] 張之前的卡片，給模型當上下文：只算翻好的正式卡片（草稿、還在翻的、失敗的都不算），最近的 [CONTEXT_CARDS] 張。
 */
fun contextOf(cards: List<TranslateCard>, before: Long): List<ContextLine> = cards
    .filter { it.id < before && it.ready && it.source.length <= CONTEXT_MAX_CHARS }
    .takeLast(CONTEXT_CARDS)
    .map { ContextLine(it.from, it.source.replace('\n', ' '), it.translation.replace('\n', ' ')) }

/**
 * 卡片最下面那一行除錯資訊：「Hy-MT3 1.8B・CPU｜翻譯 0.58s｜新翻」，用說的再加「｜SenseVoice・CPU｜辨識 0.06s」。
 * 還沒有資訊（還在翻、失敗）時是 null。
 */
fun debugLine(card: TranslateCard): String? {
    val parts = listOfNotNull(card.info?.line(), card.speech?.line())
    return parts.joinToString("｜").ifEmpty { null }
}

/** 點那一行展開後的完整資訊（好幾行）。[direction]：這張卡片的方向是自動判斷的還是固定的。 */
fun debugDetail(card: TranslateCard, direction: TextDirection? = null): String = buildString {
    card.info?.let { i ->
        append("翻譯：").append(i.line())
        i.fellBack?.let { append("\n　NPU→").append(i.device ?: "CPU").append("：").append(it) }
    }
    card.speech?.let { s ->
        if (isNotEmpty()) append('\n')
        append("語音：").append(s.line())
        if (s.audioMs > 0) append("｜聲音 ").append(TranslationInfo.seconds(s.audioMs))
    }
    if (isNotEmpty()) append('\n')
    append("方向：").append(card.from.label).append(" → ").append(card.to.label)
    if (direction != null) append(if (direction == TextDirection.AUTO) "（自動判斷）" else "（固定）")
    append("\n長度：原文 ").append(card.source.length).append(" 字・譯文 ").append(card.translation.length).append(" 字")
}

/** 好幾行各自翻完之後，合成一張卡片的除錯資訊：模型和位置看最後一行，時間加起來，有任何一行退回 CPU 就寫原因。 */
fun mergeInfo(lines: List<TranslationInfo>): TranslationInfo? {
    val last = lines.lastOrNull() ?: return null
    return last.copy(ms = lines.sumOf { it.ms }, fellBack = lines.firstNotNullOfOrNull { it.fellBack })
}

/** 還沒開口時，收音列上提示要說什麼（用那個語言寫：按的人可能是對方）。 */
fun listenHint(listening: Listening): String = when {
    listening.continuous && listening.lang == null -> "雙方輪流說話，會自己分句、自己判斷語言"
    listening.lang == Lang.JA -> if (listening.continuous) "日本語でどうぞ。話し続けて大丈夫です" else "日本語でどうぞ。話し終わると自動で翻訳します"
    else -> if (listening.continuous) "請說中文，可以一直說下去" else "請說中文，說完會自動翻譯"
}
