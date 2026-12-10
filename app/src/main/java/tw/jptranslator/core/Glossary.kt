package tw.jptranslator.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.text.Normalizer
import java.util.UUID

/** 名詞表裡的一條：日文 [source] 固定翻成中文 [target]；[note] 是備註（給模型參考，例如「主角，男生」）。 */
data class Term(val source: String, val target: String, val note: String = "")

/**
 * 一份名詞表（例如一部漫畫、一款遊戲一份），可以整份開關。[text] 是使用者寫的內容，一行一條（格式見 [Glossaries.parse]）。
 */
@Serializable
data class Glossary(val id: String, val name: String, val enabled: Boolean = true, val text: String = "") {
    val terms: List<Term> get() = Glossaries.parse(text)
}

/** 名詞表的解析與套用（純邏輯）。 */
object Glossaries {

    /** 一句最多帶幾條（太多會讓提示變長、翻得慢）。 */
    const val MAX_TERMS_PER_TEXT = 30

    private val SEPARATORS = listOf("->", "→", "=>", "＝", "=", "\t")

    /**
     * 一行一條：「原文=譯文」，也接受「原文→譯文」「原文 -> 譯文」「原文<Tab>譯文」；
     * 後面的「#」之後是備註。空行、「#」開頭的行略過；原文或譯文是空的也略過。
     */
    fun parse(text: String): List<Term> = text.lineSequence().mapNotNull { raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("＃")) return@mapNotNull null
        val sep = SEPARATORS.mapNotNull { s -> line.indexOf(s).takeIf { it > 0 }?.let { it to s } }.minByOrNull { it.first }
            ?: return@mapNotNull null
        val source = line.substring(0, sep.first).trim()
        var rest = line.substring(sep.first + sep.second.length).trim()
        var note = ""
        val hash = listOf(rest.indexOf('#'), rest.indexOf('＃')).filter { it >= 0 }.minOrNull()
        if (hash != null) {
            note = rest.substring(hash + 1).trim()
            rest = rest.substring(0, hash).trim()
        }
        if (source.isEmpty() || rest.isEmpty()) null else Term(source, rest, note)
    }.toList()

    /** 比對用：全形半形、大小寫一致。 */
    private fun norm(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()

    /**
     * [text] 這一句用得到的詞：日翻中看原文（日文）有沒有出現；中翻日看中文有沒有出現，並反過來（中文 → 日文）。
     * 長的詞排前面（「リムル様」比「リムル」先），最多 [MAX_TERMS_PER_TEXT] 條；同一個原文只取第一條。
     * 英文字母的詞要是完整的字（「Ai」不會比對到「Email」）。
     */
    fun relevant(terms: List<Term>, text: String, from: Lang): List<Term> {
        if (terms.isEmpty() || text.isBlank()) return emptyList()
        val folded = Folded(text)
        val seen = HashSet<String>()
        return terms.asSequence()
            .map { if (from == Lang.JA) it else Term(it.target, it.source, it.note) }
            .filter { it.source.isNotBlank() && folded.contains(norm(it.source)) && seen.add(norm(it.source)) }
            .sortedByDescending { it.source.length }
            .take(MAX_TERMS_PER_TEXT)
            .toList()
    }

    /** 直接把原文裡的詞換成譯文（給不會看名詞表的模型；譯文是中文漢字，翻的時候多半會照抄）。 */
    fun substitute(text: String, terms: List<Term>): String =
        if (terms.isEmpty()) text else replace(text, terms.map { it.source to it.target }, protect = emptyList())

    /**
     * 譯文裡還留著原文的詞（小模型常把人名照抄）：換成譯文。已經是名詞表譯文的地方不動
     * （「勇者パーティ=勇者小隊」「勇者=英雄」時，譯文裡的「勇者小隊」不會變成「英雄小隊」）。
     */
    fun enforce(output: String, terms: List<Term>): String {
        if (terms.isEmpty() || output.isEmpty()) return output
        // 譯文本身就包含原文（例如「東京」→「東京都」）的不換，不然會越換越長
        val pairs = terms.filter { !norm(it.target).contains(norm(it.source)) }.map { it.source to it.target }
        if (pairs.isEmpty()) return output
        return replace(output, pairs, protect = terms.map { it.target })
    }

    /**
     * 從左到右換一次：每個位置先看是不是 [protect] 裡的字（原樣跳過），再試所有的詞（長的先），
     * 換上去的字不會再被換。不分全形半形、大小寫；英文字母的詞要是完整的字。
     */
    private fun replace(text: String, pairs: List<Pair<String, String>>, protect: List<String>): String {
        val f = Folded(text)
        val finds = pairs.map { norm(it.first) to it.second }.filter { it.first.isNotEmpty() }.sortedByDescending { it.first.length }
        val keep = protect.map(::norm).filter { it.isNotEmpty() }.sortedByDescending { it.length }
        val out = StringBuilder()
        var copied = 0
        var i = 0
        while (i < f.text.length) {
            if (!f.startsSegment(i)) {
                i++
                continue
            }
            val kept = keep.firstOrNull { f.matchesAt(i, it) }
            if (kept != null) {
                i += kept.length
                continue
            }
            val hit = finds.firstOrNull { f.matchesAt(i, it.first) }
            if (hit != null) {
                out.append(text, copied, f.originalStart(i)).append(hit.second)
                copied = f.originalEnd(i + hit.first.length - 1)
                i += hit.first.length
                continue
            }
            i++
        }
        return out.append(text, copied, text.length).toString()
    }

    private fun isWordChar(c: Char) = c in 'a'..'z' || c in '0'..'9'

    /**
     * 整理過（全形半形統一、小寫）的字串，記得每個字原本在哪裡，換的時候才換得回原本的字串。
     * 一個字一個字整理（不跨字合併），所以位置對得上。
     */
    private class Folded(original: String) {
        val text: String
        private val start: IntArray
        private val end: IntArray
        private val first: BooleanArray
        private val last: BooleanArray

        init {
            val sb = StringBuilder()
            val s = ArrayList<Int>()
            val e = ArrayList<Int>()
            val fs = ArrayList<Boolean>()
            val ls = ArrayList<Boolean>()
            var i = 0
            while (i < original.length) {
                val cp = original.codePointAt(i)
                val len = Character.charCount(cp)
                val piece = Normalizer.normalize(original.substring(i, i + len), Normalizer.Form.NFKC).lowercase()
                for ((k, ch) in piece.withIndex()) {
                    sb.append(ch)
                    s += i
                    e += i + len
                    fs += k == 0
                    ls += k == piece.length - 1
                }
                i += len
            }
            text = sb.toString()
            start = s.toIntArray()
            end = e.toIntArray()
            first = fs.toBooleanArray()
            last = ls.toBooleanArray()
        }

        fun startsSegment(i: Int) = first[i]
        fun originalStart(i: Int) = start[i]
        fun originalEnd(i: Int) = end[i]

        /** 在 [i] 這裡是不是 [find]（已整理過）：頭尾要剛好是一個字的邊界；英文字母的詞前後不能接著字母、數字。 */
        fun matchesAt(i: Int, find: String): Boolean {
            val j = i + find.length
            if (j > text.length || !text.startsWith(find, i) || !last[j - 1]) return false
            if (isWordChar(find.first()) && i > 0 && isWordChar(text[i - 1])) return false
            if (isWordChar(find.last()) && j < text.length && isWordChar(text[j])) return false
            return true
        }

        fun contains(find: String): Boolean {
            if (find.isEmpty()) return false
            var i = text.indexOf(find)
            while (i >= 0) {
                if (first[i] && matchesAt(i, find)) return true
                i = text.indexOf(find, i + 1)
            }
            return false
        }
    }

    /** 這幾條詞的指紋：快取的譯文要和當時用的詞一致，名詞表改了就重翻。 */
    fun signature(terms: List<Term>): String =
        if (terms.isEmpty()) "" else terms.joinToString("|") { "${it.source}>${it.target}#${it.note}" }.hashCode().toString(16)
}

/**
 * 所有的名詞表，存在 App 自己的資料夾（glossaries.json）。[version] 每改一次就加一，用到譯文的地方看到它變了就重翻。
 */
class GlossaryStore(context: Context) {
    private val file = File(context.filesDir, "glossaries.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Glossary.serializer())

    private val _lists = MutableStateFlow(load())
    val lists: StateFlow<List<Glossary>> = _lists.asStateFlow()

    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    @Volatile
    private var active: List<Term> = merge(_lists.value)

    /** 開著的名詞表裡所有的詞（前面的名詞表優先）。可以從任何執行緒讀。 */
    fun activeTerms(): List<Term> = active

    @Synchronized
    fun update(transform: (List<Glossary>) -> List<Glossary>) {
        val next = transform(_lists.value)
        if (next == _lists.value) return
        _lists.value = next
        active = merge(next)
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(serializer, next))
            tmp.renameTo(file)
        }
        _version.value = _version.value + 1
    }

    fun add(name: String): Glossary {
        val g = Glossary(UUID.randomUUID().toString(), name)
        update { it + g }
        return g
    }

    private fun load(): List<Glossary> =
        runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyList())

    private fun merge(lists: List<Glossary>): List<Term> = lists.filter { it.enabled }.flatMap { it.terms }
}
