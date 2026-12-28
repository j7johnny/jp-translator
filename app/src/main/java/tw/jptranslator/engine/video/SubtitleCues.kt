package tw.jptranslator.engine.video

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 語音偵測切出來、已經辨識成文字的一段話。時間是影片裡的絕對時間（毫秒）。 */
@Serializable
data class RecognizedSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    /** 這段話的語言（Lang.code：ja / zh） */
    val lang: String = "ja",
    /** 文件才有：這一句屬於原檔的第幾段（太長的段落會拆成幾句翻，存檔時照這個接回去）；其他是 -1 */
    val block: Int = -1,
)

/** 一句字幕。 */
@Serializable
data class SubtitleCue(
    /** 從 1 開始的序號 */
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    /** 原文（辨識結果） */
    val source: String,
    /** 原文的語言（Lang.code：ja / zh） */
    val lang: String = "ja",
    /** 中文譯文；還沒翻或翻譯失敗時是空的 */
    val translation: String = "",
    /** 翻譯失敗（字幕檔裡這一句會用原文頂替） */
    val failed: Boolean = false,
    /** 文件才有：屬於原檔的第幾段（見 [RecognizedSegment.block]）；其他是 -1 */
    val block: Int = -1,
) {
    /** 中文字幕要顯示的文字：沒有譯文時用原文頂替。 */
    val display: String get() = translation.ifBlank { source }
}

/** 整理語音辨識的結果，丟掉雜音、音樂被硬辨識出來的垃圾文字。 */
object AsrTextFilter {
    private val NOISE_WORDS = setOf(
        "音楽", "音樂", "拍手", "笑", "笑い", "笑い声", "歓声", "無音", "沈黙", "雑音", "ノイズ", "効果音",
        "bgm", "music", "applause", "laughter", "laughs", "silence", "noise",
    )
    private val BRACKETED = Regex("""[(（\[［【〔<＜《]([^()（）\[\]［］【】〔〕<>＜＞《》]{1,12})[)）\]］】〕>＞》]""")
    private val MUSIC_NOTES = Regex("[♪♫♬♩🎵🎶🎼]+")

    /** 同一小段文字連續重複 4 次以上（辨識模型卡住時的典型輸出）。數字不算，免得把 10000 縮短。 */
    private val REPEATED = Regex("""([^\d０-９\s]{1,10}?)\1{3,}""")

    /** 一整句話連續重複 3 次以上：Whisper 碰到音樂時會卡住（「○○さんの登場です！○○さんの登場です！…」）。 */
    private val REPEATED_SENTENCE = Regex("""([^\d０-９\s][^\n]{5,39}?)\1{2,}""")

    /** Whisper 對著音樂、雜音自己編出來的字：訓練資料裡影片字幕的製作說明，不會有人真的這樣說。 */
    private val MADE_UP = Regex("""^[※【\[（(]?(この動画の字幕は.{0,20}作成されました|字幕.{0,8}(視聴者|Amara).{0,20}|bgm|music|setting roadside of life)[】\]）)]?$""", RegexOption.IGNORE_CASE)

    /**
     * 影片結尾的客套話：Whisper 也很常自己編，但真的有人會說。
     * 用聲音的長度分辨：說這句話大約要 1～5 秒，太短、太長的都是編的。
     */
    private val CLOSING = Regex(
        """^(最後まで)?(ご|御)(視聴|清聴)(いただき|くださり|頂き)?(まして)?(誠に|本当に)?ありがとうござい(ました|ます)$|""" +
            """^(高評価と|高評価)?チャンネル登録(を)?(よろしく)?(お願い(いた)?します)?$|""" +
            """^((それ)?では)?また(次回の|次の)(動画|映像)でお会いしましょう$""",
    )
    private val PUNCTUATION = Regex("""[\s、。．，！？!?,.…・]+""")
    private val SPACES = Regex("""\s+""")

    /**
     * @param durationMs 這段聲音的長度；用來判斷文字量合不合理（0 = 不檢查）
     * @return 整理後的文字；判定為垃圾時回傳空字串
     */
    fun clean(raw: String, durationMs: Long = 0): String {
        var t = raw.replace(MUSIC_NOTES, " ")
        // （音楽）、[拍手] 這類聲音說明不是台詞
        t = BRACKETED.replace(t) { m -> if (m.groupValues[1].trim().lowercase() in NOISE_WORDS) " " else m.value }
        t = REPEATED.replace(t) { m -> m.groupValues[1].repeat(2) }
        t = REPEATED_SENTENCE.replace(t) { m -> m.groupValues[1] }
        t = SPACES.replace(t, " ").trim()
        val letters = t.count { it.isLetterOrDigit() }
        if (letters == 0) return ""
        val bare = PUNCTUATION.replace(t, "")
        if (MADE_UP.matches(bare) || MADE_UP.matches(t)) return ""
        if (durationMs > 0 && durationMs !in 1000L..5000L && CLOSING.matches(bare)) return ""
        // 一秒鐘講不了 30 個字：短短的聲音卻冒出一大串文字，多半是模型自己編的
        if (durationMs > 0 && letters > 12 + durationMs * 30 / 1000) return ""
        return t
    }
}

/** 斷句成字幕的參數。 */
data class CueConfig(
    /** 一句字幕最多幾個字（只算文字與數字，不算標點）；超過就在標點處拆開 */
    val maxChars: Int = 40,
    /** 一句字幕最長顯示多久 */
    val maxCueMs: Long = 7000,
    /** 一句字幕最短顯示多久（太短會來不及看） */
    val minCueMs: Long = 800,
    /** 話說完後字幕多留一下（不會蓋到下一句） */
    val lingerMs: Long = 200,
    /** 字很多的字幕可以超過 [maxCueMs]：每個字至少留這麼久 */
    val readMsPerChar: Long = 130,
)

/**
 * 把辨識出來的一段段話整理成字幕：
 * - 文字太長或時間太長的，在句號、問號、驚嘆號處拆成幾句（還是太長再從逗號拆），時間依字數比例分配；
 * - 每句限制最長、最短顯示時間，而且不會和下一句重疊；
 * - 依時間排序後從 1 開始編號。
 */
object CueBuilder {
    private const val SENTENCE_END = "。．｡！？!?"
    private const val CLAUSE_END = "、，､；;…‥"
    private const val CLOSERS = "」』）)】〕］]》〉”’\""
    private val SPACES = Regex("""\s+""")

    /** [segment] 是第幾段話：同一段話拆出來的幾句，交界時間只是依字數估的。 */
    private class Draft(var start: Long, var end: Long, val text: String, val lang: String, val weight: Int, val segment: Int)

    /**
     * [verbatim]：這些不是辨識出來的，是從字幕檔、文件讀進來的——一段就是一句，時間和文字都不動
     * （不拆句、不調時間；字幕檔本來的時間最準，文件根本沒有時間）。
     */
    fun build(segments: List<RecognizedSegment>, verbatim: Boolean, config: CueConfig = CueConfig()): List<SubtitleCue> =
        if (verbatim) segments.mapIndexed { i, s -> SubtitleCue(i + 1, s.startMs, s.endMs, s.text, s.lang, block = s.block) } else build(segments, config)

    fun build(segments: List<RecognizedSegment>, config: CueConfig = CueConfig()): List<SubtitleCue> {
        val drafts = ArrayList<Draft>()
        for ((segmentIndex, seg) in segments.sortedBy { it.startMs }.withIndex()) {
            val text = SPACES.replace(seg.text, " ").trim()
            if (text.none { it.isLetterOrDigit() }) continue
            val start = max(0L, seg.startMs)
            val duration = max(1L, seg.endMs - start)
            val pieces = splitText(text, duration, config)
            val total = pieces.sumOf { weight(it) }.coerceAtLeast(1)
            var used = 0
            for (piece in pieces) {
                val w = weight(piece)
                val from = start + duration * used / total
                used += w
                val to = start + duration * used / total
                drafts += Draft(from, to, piece, seg.lang, w, segmentIndex)
            }
        }
        if (drafts.isEmpty()) return emptyList()
        fixTimes(drafts, config)
        return drafts.mapIndexed { i, d -> SubtitleCue(i + 1, d.start, d.end, d.text, d.lang) }
    }

    /** 文字的份量：只算文字與數字（標點、空白不佔時間）。 */
    internal fun weight(text: String): Int = text.count { it.isLetterOrDigit() }.coerceAtLeast(1)

    /**
     * 把一段話拆成幾句字幕的文字。整段夠短就不拆。
     * @param durationMs 這段話的長度（用來估計每句會顯示多久）
     */
    internal fun splitText(text: String, durationMs: Long, config: CueConfig): List<String> {
        val total = weight(text)
        fun fits(w: Int) = w <= config.maxChars && durationMs * w / total <= config.maxCueMs
        if (fits(total)) return listOf(text)

        // 1. 先在句尾拆；還是太長的句子再從逗號、空白拆；完全沒有標點又長得離譜的才硬切
        val units = ArrayList<String>()
        for (sentence in cut(text, SENTENCE_END, atSpaces = false)) {
            if (fits(weight(sentence))) {
                units += sentence
                continue
            }
            for (clause in cut(sentence, CLAUSE_END, atSpaces = true)) {
                if (weight(clause) > config.maxChars * 2) units += hardSplit(clause, config.maxChars) else units += clause
            }
        }

        // 2. 太碎也不好讀：相鄰的小段在限制內盡量併回同一句
        val packed = ArrayList<String>()
        var current = ""
        for (unit in units) {
            if (current.isEmpty()) {
                current = unit
            } else if (fits(weight(current) + weight(unit)) || unit.none { it.isLetterOrDigit() }) {
                current += unit
            } else {
                packed += current.trim()
                current = unit
            }
        }
        if (current.isNotBlank()) packed += current.trim()
        return packed.filter { it.isNotEmpty() }
    }

    /**
     * 在 [marks] 裡的標點「後面」切開（緊跟著的下引號、括號留在前一段）；
     * [atSpaces] 為 true 時空白也是切點。切出來的各段接起來等於原文。
     */
    private fun cut(text: String, marks: String, atSpaces: Boolean): List<String> {
        val out = ArrayList<String>()
        var from = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val isMark = c in marks && !betweenDigits(text, i)
            if (isMark || (atSpaces && c == ' ')) {
                var end = i + 1
                // 連續的標點（！？、……）與後面的下引號算同一個句尾
                while (end < text.length && (text[end] in marks || text[end] in CLOSERS || text[end] == ' ')) end++
                if (end < text.length) {
                    out += text.substring(from, end)
                    from = end
                }
                i = end
            } else {
                i++
            }
        }
        if (from < text.length) out += text.substring(from)
        // 只有標點的碎片併到前一段
        val merged = ArrayList<String>()
        for (piece in out) {
            if (merged.isNotEmpty() && piece.none { it.isLetterOrDigit() }) {
                merged[merged.size - 1] = merged.last() + piece
            } else {
                merged += piece
            }
        }
        return merged
    }

    /** 1,000 或 3.5 裡的標點不是句讀。 */
    private fun betweenDigits(text: String, i: Int): Boolean =
        i > 0 && i + 1 < text.length && text[i - 1].isDigit() && text[i + 1].isDigit()

    /** 沒有任何標點的超長文字：平均切成幾段（每段不超過 [maxChars] 個字）。 */
    private fun hardSplit(text: String, maxChars: Int): List<String> {
        val parts = (weight(text) + maxChars - 1) / maxChars
        val size = (text.length + parts - 1) / parts
        val out = ArrayList<String>()
        var from = 0
        while (from < text.length) {
            var to = min(text.length, from + size)
            // 不要把一個字（代理對）切成兩半
            if (to < text.length && Character.isLowSurrogate(text[to])) to++
            out += text.substring(from, to)
            from = to
        }
        return out
    }

    /** 下一句夠長而且緊接著時，把交界往後移；回傳借到的毫秒數。 */
    private fun borrowFromNext(d: MutableList<Draft>, i: Int, need: Long, config: CueConfig): Long {
        if (d[i].end != d[i + 1].start) return 0
        val take = min(need, d[i + 1].end - d[i + 1].start - config.minCueMs)
        if (take <= 0) return 0
        d[i].end += take
        d[i + 1].start += take
        return take
    }

    private fun fixTimes(d: MutableList<Draft>, config: CueConfig) {
        val n = d.size
        // 1. 不重疊、時間不倒退
        for (i in 0 until n) {
            if (i > 0 && d[i].start < d[i - 1].end) d[i].start = d[i - 1].end
            if (d[i].end < d[i].start) d[i].end = d[i].start
        }
        for (i in 0 until n) {
            val nextStart = if (i + 1 < n) d[i + 1].start else Long.MAX_VALUE
            // 2. 話說完後多留一下
            if (config.lingerMs > 0) d[i].end = max(d[i].end, min(d[i].end + config.lingerMs, nextStart))
            // 3. 太長的截短（字多的例外：要留夠閱讀的時間）
            val allowed = max(config.maxCueMs, d[i].weight * config.readMsPerChar)
            if (d[i].end - d[i].start > allowed) d[i].end = d[i].start + allowed
        }
        // 4. 太短的拉長。依序嘗試：後面的空檔 → 同一段話的下一句（交界本來就是估的）
        //    → 前面的空檔與上一句 → 最後才讓別段話的下一句晚一點出現
        for (i in 0 until n) {
            var need = config.minCueMs - (d[i].end - d[i].start)
            if (need <= 0) continue
            val nextStart = if (i + 1 < n) d[i + 1].start else Long.MAX_VALUE
            val room = min(need, nextStart - d[i].end)
            if (room > 0) {
                d[i].end += room
                need -= room
            }
            if (need > 0 && i + 1 < n && d[i + 1].segment == d[i].segment) need -= borrowFromNext(d, i, need, config)
            if (need > 0) {
                val prevEnd = if (i > 0) d[i - 1].end else 0L
                val gap = min(need, d[i].start - prevEnd)
                if (gap > 0) {
                    d[i].start -= gap
                    need -= gap
                }
                if (need > 0 && i > 0 && d[i].start == d[i - 1].end) {
                    val take = min(need, d[i - 1].end - d[i - 1].start - config.minCueMs)
                    if (take > 0) {
                        d[i - 1].end -= take
                        d[i].start -= take
                        need -= take
                    }
                }
            }
            if (need > 0 && i + 1 < n) borrowFromNext(d, i, need, config)
        }
        // 5. 最後再保證一次：依序排列、互不重疊、每句至少 1 毫秒（SRT 的結束時間必須晚於開始時間）
        for (i in 0 until n) {
            if (i > 0 && d[i].start < d[i - 1].end) d[i].start = d[i - 1].end
            if (d[i].end <= d[i].start) d[i].end = d[i].start + 1
        }
    }
}
