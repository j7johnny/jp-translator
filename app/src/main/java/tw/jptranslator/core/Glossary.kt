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
     */
    fun relevant(terms: List<Term>, text: String, from: Lang): List<Term> {
        if (terms.isEmpty() || text.isBlank()) return emptyList()
        val t = norm(text)
        val seen = HashSet<String>()
        return terms.asSequence()
            .map { if (from == Lang.JA) it else Term(it.target, it.source, it.note) }
            .filter { it.source.isNotBlank() && norm(it.source) in t && seen.add(norm(it.source)) }
            .sortedByDescending { it.source.length }
            .take(MAX_TERMS_PER_TEXT)
            .toList()
    }

    /** 直接把原文裡的詞換成譯文（給不會看名詞表的模型；譯文是中文漢字，翻的時候多半會照抄）。 */
    fun substitute(text: String, terms: List<Term>): String {
        var s = text
        for (term in terms.sortedByDescending { it.source.length }) s = replaceAll(s, term.source, term.target)
        return s
    }

    /** 譯文裡還留著原文的詞（小模型常把人名照抄）：換成譯文。 */
    fun enforce(output: String, terms: List<Term>): String {
        var s = output
        for (term in terms.sortedByDescending { it.source.length }) {
            // 譯文本身就包含原文（例如「東京」→「東京都」）時不換，不然會越換越長
            if (norm(term.target).contains(norm(term.source))) continue
            s = replaceAll(s, term.source, term.target)
        }
        return s
    }

    /** 不分全形半形、大小寫地換掉每一個 [find]。 */
    private fun replaceAll(text: String, find: String, with: String): String {
        if (find.isEmpty()) return text
        val target = norm(find)
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            // 長度可能因為正規化而不同：試試從 i 開始、和 find 一樣長（或差一點）的那一段
            var matched = 0
            for (len in (find.length + 2) downTo maxOf(1, find.length - 2)) {
                if (i + len > text.length) continue
                if (norm(text.substring(i, i + len)) == target) {
                    matched = len
                    break
                }
            }
            if (matched > 0) {
                out.append(with)
                i += matched
            } else {
                out.append(text[i])
                i++
            }
        }
        return out.toString()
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
