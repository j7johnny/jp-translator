package tw.jptranslator.engine.early

/**
 * 「提前開始」的判斷：對方停頓一下下（還沒久到算說完）就先猜他說完了，把到目前為止的聲音拿去辨識、翻譯；
 * 真的說完就直接用，他接著說就丟掉。純邏輯，不碰 Android 和語音模型。
 *
 * 用兩個 VAD 聽同一段聲音：正式的那個照原本的停頓長度切句子；提早的那個停頓比較短，只用來猜。
 * 兩個切出來的語音範圍（從開始收音算起第幾個取樣）應該幾乎一樣，差在 [tolerance] 以內才算猜對：
 * 只相信範圍，不相信「中間應該沒發生什麼事」，所以提前的結果和正式的結果用的一定是同一段聲音。
 */
class EarlyEndpoint(private val tolerance: Int) {
    /** 猜的那一句：聲音是 [start, end) 這些取樣。 */
    data class Guess(val id: Long, val start: Long, val end: Long)

    /** 一段聲音的範圍。 */
    data class Span(val start: Long, val end: Long)

    /** 處理一小段聲音的結果：[dropped] 不要了；[begun] 開始這一句（兩個都有時，先丟再開始）。 */
    data class Step(val dropped: Guess? = null, val begun: Guess? = null)

    /** 目前猜的那一句；沒有在猜是 null。 */
    var current: Guess? = null
        private set

    private var nextId = 1L

    /** 正式的這一句從哪裡開始（這一句裡，提早的 VAD 第一段的開頭）；還不知道是 null。 */
    private var start: Long? = null
    private var wasSpeaking = false

    /**
     * 每收到一小段聲音，兩個 VAD 都聽過之後呼叫。[speaking]：正式的 VAD 覺得還在說話（包含句中的停頓）；
     * [earlySpeaking]：提早的 VAD 覺得正在出聲；[earlySpans]：提早的 VAD 剛切好的段落。
     */
    fun onAudio(speaking: Boolean, earlySpeaking: Boolean, earlySpans: List<Span>): Step {
        var dropped: Guess? = null
        var begun: Guess? = null
        if (speaking && !wasSpeaking) start = null
        wasSpeaking = speaking
        if (earlySpeaking) {
            // 又開始說了：猜錯
            dropped = current
            current = null
        }
        for (span in earlySpans) {
            // 正式的 VAD 覺得沒有人在說話：太短的雜音，不管
            if (!speaking) continue
            val from = start ?: span.start.also { start = it }
            // 一小段聲音裡切出好幾段：只有最後一段有用；它後面又出聲了的話也不用猜
            if (current != null) dropped = dropped ?: current
            current = null
            begun = null
            if (!earlySpeaking) {
                begun = Guess(nextId++, from, span.end)
                current = begun
            }
        }
        return Step(dropped, begun)
    }

    /**
     * 正式的 VAD 切好了一句 [span]。猜的就是這一句時回傳它（可以直接用提前的結果），不然回傳 null。
     * 不管對不對，這一句都結束了；沒猜對的那個（[current] 之前的值）呼叫端要丟掉。
     */
    fun onSentence(span: Span): Guess? {
        val g = current
        current = null
        start = null
        if (g == null) return null
        val same = kotlin.math.abs(g.start - span.start) <= tolerance && kotlin.math.abs(g.end - span.end) <= tolerance
        return if (same) g else null
    }
}

/** 最近收到的聲音，用「從開始收音算起第幾個取樣」取一段出來。 */
class AudioHistory {
    private val chunks = ArrayDeque<FloatArray>()

    /** 最前面那一個取樣是第幾個、最後面的下一個是第幾個。 */
    var begin = 0L
        private set
    var end = 0L
        private set

    fun add(chunk: FloatArray) {
        chunks.addLast(chunk)
        end += chunk.size
    }

    /** 只留最後 [samples] 個取樣左右（整塊整塊丟）。 */
    fun keepLast(samples: Int) {
        while (chunks.isNotEmpty() && end - begin - chunks.first().size >= samples) begin += chunks.removeFirst().size
    }

    /** [from, to) 的聲音；有一部分已經丟掉（或還沒收到）時回傳 null。 */
    fun slice(from: Long, to: Long): FloatArray? {
        if (from < begin || to > end || to <= from) return null
        val out = FloatArray((to - from).toInt())
        var at = begin
        for (c in chunks) {
            val a = maxOf(from, at)
            val b = minOf(to, at + c.size)
            if (a < b) System.arraycopy(c, (a - at).toInt(), out, (a - from).toInt(), (b - a).toInt())
            at += c.size
            if (at >= to) break
        }
        return out
    }
}
