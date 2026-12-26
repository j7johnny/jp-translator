package tw.jptranslator.engine.video

import tw.jptranslator.core.Lang

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 幾句字幕一起翻：每句前面加編號，翻完照編號拆回來，時間才對得上。
 *
 * 一起翻比一句一句快，被切成兩半的句子也比較通順；但小模型偶爾會漏句、併句，
 * 所以編號要完全對得上才用，對不上就整組退回一句一句翻。
 */
object SubtitleBatch {
    /** 一次最多幾句、幾個字。 */
    const val MAX_LINES = 8
    const val MAX_CHARS = 200

    /** 影片剛開始時湊到這幾句就先翻，快一點看到譯文。 */
    const val FIRST_LINES = 3

    /** 隔這麼久沒有人說話，多半換了場景，不放在同一組。 */
    const val MAX_GAP_MS = 15_000L

    private val NUMBERED = Regex("""^\s*(\d{1,2})\s*[.．、:：)）]\s*(.*\S)\s*$""")
    private val KANA = Regex("[\\p{IsHiragana}\\p{IsKatakana}]")

    /**
     * 下一組要翻的（[cues] 的索引，連續的）。[needs]：這一句還要不要翻。
     * [complete] 是 false 時後面還會有新的句子：還沒湊到 [ready] 句的先不翻，回傳空的。
     */
    fun next(cues: List<SubtitleCue>, complete: Boolean, needs: (SubtitleCue) -> Boolean, ready: Int = MAX_LINES): IntRange {
        var first = 0
        while (first < cues.size) {
            if (!needs(cues[first])) {
                first++
                continue
            }
            var last = first
            var chars = cues[first].source.length
            var closed = cues[first].lang != Lang.JA.code
            while (!closed) {
                val n = cues.getOrNull(last + 1)
                when {
                    n == null -> break
                    last - first + 1 >= MAX_LINES || chars + n.source.length > MAX_CHARS || !needs(n) ||
                        n.lang != cues[first].lang || n.startMs - cues[last].endMs > MAX_GAP_MS -> closed = true
                    else -> {
                        last++
                        chars += n.source.length
                    }
                }
            }
            // 停在清單結尾、又還沒湊夠：等後面的句子
            if (complete || closed || last - first + 1 >= ready) return first..last
            return IntRange.EMPTY
        }
        return IntRange.EMPTY
    }

    fun number(lines: List<String>): String =
        lines.mapIndexed { i, s -> "${i + 1}. ${s.replace('\n', ' ').trim()}" }.joinToString("\n")

    /** 模型的輸出照編號拆成 [sources].size 句；漏句、多句、編號不連續、照抄日文原文都回傳 null。 */
    fun parse(raw: String, sources: List<String>): List<String>? {
        val out = ArrayList<String>(sources.size)
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val m = NUMBERED.matchEntire(line) ?: return null
            if (m.groupValues[1].toInt() != out.size + 1 || out.size == sources.size) return null
            out += m.groupValues[2]
        }
        return checked(out, sources)
    }

    /** 不用編號、一行對一行的模型（GalTransl 的訓練格式就是這樣）用的。 */
    fun plain(lines: List<String>): String = lines.joinToString("\n") { it.replace('\n', ' ').trim() }

    /** [plain] 的輸出拆成 [sources].size 句；行數對不上、照抄日文原文都回傳 null。 */
    fun parsePlain(raw: String, sources: List<String>): List<String>? =
        checked(raw.lines().map { it.trim() }.filter { it.isNotEmpty() }, sources)

    private fun checked(out: List<String>, sources: List<String>): List<String>? {
        if (out.size != sources.size) return null
        if (out.indices.any { KANA.containsMatchIn(out[it]) && out[it].trim() == sources[it].trim() }) return null
        return out
    }

    /** 已經寫到第 [count] 句之後還在寫：可以停了。 */
    fun overrun(partial: String, count: Int): Boolean = partial.contains("\n${count + 1}.")

    /** [plain] 用的：已經多寫了一行。 */
    fun overrunPlain(partial: String, count: Int): Boolean = partial.lineSequence().count { it.isNotBlank() } > count
}
