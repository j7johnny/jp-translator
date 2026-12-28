package tw.jptranslator.engine.doc

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * EPUB：一個 zip，裡面一章一個 XHTML。
 * 讀的時候照書脊（spine）的順序把每一章的段落拿出來；寫的時候用同樣的走法找到同一段，直接改在原本的 XHTML 上，
 * 所以排版（CSS）、圖片、目錄都還在。
 */
internal object EpubDoc {
    private const val CONTAINER = "META-INF/container.xml"
    private const val ENCRYPTION = "META-INF/encryption.xml"
    private const val MIMETYPE = "mimetype"
    private const val NOT_EPUB = "這不是可以讀的 EPUB 電子書，檔案可能已經損壞。"

    /** 會被當成「一段」的標籤。 */
    private val BLOCK_TAGS = setOf(
        "p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "dt", "dd", "td", "th", "figcaption", "div",
    )

    /** 對照時不能在後面多複製一個的標籤（表格會多一格、清單會多一個編號），譯文改成接在同一個標籤裡面。 */
    private val APPEND_INSIDE = setOf("li", "dt", "dd", "td", "th", "figcaption")

    /** 注音的讀音（rt）和給不支援注音的閱讀器看的括號（rp）：不是內文。 */
    private val RUBY_READING = setOf("rt", "rp")

    /** 換成譯文時要留下來的東西（圖片等等）。 */
    private val MEDIA = setOf("img", "svg", "image", "picture", "audio", "video", "object", "math")

    /** 內文放在 zip 的文字類項目裡；圖片、字型、樣式不用讀進來。 */
    private val TEXT_EXTENSIONS = setOf("xml", "opf", "xhtml", "html", "htm", "xht", "ncx")
    private val XHTML_TYPES = setOf("application/xhtml+xml", "text/html", "application/x-dtbook+xml")

    private fun local(name: String): String = name.substringAfterLast(':').lowercase()
    private val Element.local: String get() = local(tagName())

    /**
     * 註腳的記號（內文裡那個小小的「1」「※」連結）：不是要翻譯的文字，但換成譯文時要留著，不然註腳就點不到了。
     */
    private fun isNoteRef(el: Element): Boolean = el.local == "a" && (
        el.attr("epub:type").split(' ').contains("noteref") || el.attr("role") == "doc-noteref" ||
            el.className().split(' ').any { it == "footnote-ref" || it == "noteref" }
        )

    /** 一本書裡和內文有關的東西。 */
    private class Book(
        val entries: Map<String, ByteArray>,
        val opfPath: String,
        /** 依閱讀順序的各章（zip 裡的檔名） */
        val chapters: List<String>,
        val title: String?,
    )

    // ---------- 讀 ----------

    fun read(open: () -> InputStream): DocText {
        val book = open(open)
        val blocks = ArrayList<String>()
        for (chapter in book.chapters) {
            val doc = parseXml(book.entries.getValue(chapter))
            for (el in blockElements(doc)) blocks += textOf(el)
        }
        return DocText(blocks, book.title)
    }

    private fun open(open: () -> InputStream): Book {
        val entries = LinkedHashMap(DocIo.readZip(open) { name -> name == MIMETYPE || name.substringAfterLast('.', "").lowercase() in TEXT_EXTENSIONS })
        if (entries.isEmpty()) throw DocException(NOT_EPUB)
        val container = entries[CONTAINER]?.let { parseXml(it) }
        val opfPath = container?.allElements?.firstOrNull { it.local == "rootfile" }?.attr("full-path")?.takeIf { it.isNotBlank() }
            // 少了 container.xml 的殘缺檔：找得到 .opf 就湊合著用
            ?: entries.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
            ?: throw DocException(NOT_EPUB)
        val opfBytes = entries[opfPath] ?: entries.entries.firstOrNull { it.key.equals(opfPath, ignoreCase = true) }?.value
            ?: throw DocException(NOT_EPUB)
        val opf = parseXml(opfBytes)
        val base = opfPath.substringBeforeLast('/', "")

        class Item(val path: String, val type: String, val nav: Boolean)
        val manifest = HashMap<String, Item>()
        for (item in opf.allElements) {
            if (item.local != "item") continue
            val href = item.attr("href").takeIf { it.isNotBlank() } ?: continue
            manifest[item.attr("id")] = Item(
                resolve(base, href), item.attr("media-type").trim().lowercase(),
                // EPUB 3 的目錄頁：書脊裡有它也跳過（閱讀器自己會顯示目錄）
                nav = item.attr("properties").split(' ').any { it == "nav" },
            )
        }
        val wanted = ArrayList<String>()
        for (ref in opf.allElements) {
            if (ref.local != "itemref") continue
            val item = manifest[ref.attr("idref")] ?: continue
            val extension = item.path.substringAfterLast('.', "").lowercase()
            if (item.nav || !(item.type in XHTML_TYPES || (item.type.isEmpty() && extension in TEXT_EXTENSIONS))) continue
            if (item.path !in wanted) wanted += item.path
        }
        // 副檔名很特別、第一趟沒讀到的章節：再讀一趟補上
        val missing = wanted.filter { it !in entries }
        if (missing.isNotEmpty()) entries += DocIo.readZip(open) { it in missing }
        val chapters = wanted.filter { it in entries }
        if (chapters.isEmpty()) throw DocException("這本 EPUB 裡找不到內文。")
        checkNotProtected(entries[ENCRYPTION], chapters)

        val title = opf.allElements.firstOrNull { it.local == "title" && it.tagName().contains(':') }?.text()?.trim()?.takeIf { it.isNotEmpty() }
        return Book(entries, entries.keys.first { it.equals(opfPath, ignoreCase = true) }, chapters, title)
    }

    /**
     * 有防拷保護（DRM）的書，內文是加密過的，讀出來只會是亂碼。
     * encryption.xml 也用來標示「字型有混淆」，那種不影響內文，所以要看被加密的是不是內文。
     */
    private fun checkNotProtected(encryption: ByteArray?, chapters: List<String>) {
        if (encryption == null) return
        val encrypted = parseXml(encryption).allElements.filter { it.local == "cipherreference" }.map { decodePath(it.attr("URI")).trimStart('/') }
        if (encrypted.any { it in chapters }) throw DocException("這本電子書有防拷保護（DRM），沒辦法讀取內容。")
    }

    private fun decodePath(href: String): String {
        val path = href.substringBefore('#').substringBefore('?')
        // URLDecoder 會把 + 換成空白，但路徑裡的 + 就是 +
        return try {
            URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
        } catch (e: Exception) {
            path
        }
    }

    /** OPF 裡的 href 是相對於 OPF 所在資料夾的網址；換成 zip 裡的檔名。 */
    private fun resolve(base: String, href: String): String {
        val parts = ArrayList<String>()
        if (!href.startsWith("/") && base.isNotEmpty()) parts += base.split('/')
        for (part in decodePath(href).split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts += part
            }
        }
        return parts.joinToString("/")
    }

    /** 用 XML 模式解析：標籤的大小寫、自我結束的寫法（<br/>）都照原樣，寫回去才還是合法的 XHTML。 */
    private fun parseXml(bytes: ByteArray): Document =
        Jsoup.parse(ByteArrayInputStream(bytes), null, "", Parser.xmlParser())

    /**
     * 一份 XHTML 裡要翻譯的段落，依文件順序。讀和寫都走這裡，順序才對得起來。
     * 只取「最裡面」的：<div><p>…</p></div> 算 p 不算 div，免得同一段文字算兩次。
     */
    private fun blockElements(doc: Document): List<Element> {
        val root = doc.allElements.firstOrNull { it.local == "body" } ?: doc
        val out = ArrayList<Element>()
        for (el in root.allElements) {
            if (el === root || el.local !in BLOCK_TAGS) continue
            if (el.allElements.any { it !== el && it.local in BLOCK_TAGS }) continue
            if (textOf(el).none { it.isLetterOrDigit() }) continue
            out += el
        }
        return out
    }

    /** 這一段的文字：不含注音的讀音和註腳的記號；<br> 算換行；原始碼裡的換行和連續空白併成一個空白。 */
    private fun textOf(el: Element): String {
        val sb = StringBuilder()
        fun walk(node: Node) {
            when (node) {
                is TextNode -> for (c in node.wholeText) {
                    if (c.isWhitespace() || c == '\u00A0') {
                        if (sb.isNotEmpty() && sb.last() != ' ' && sb.last() != '\n') sb.append(' ')
                    } else {
                        sb.append(c)
                    }
                }
                is Element -> when {
                    node.local in RUBY_READING || isNoteRef(node) -> Unit
                    node.local == "br" -> sb.append('\n')
                    else -> node.childNodes().forEach { walk(it) }
                }
                else -> Unit
            }
        }
        el.childNodes().forEach { walk(it) }
        return sb.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    // ---------- 寫 ----------

    fun write(open: () -> InputStream, blockCount: Int, translations: List<String?>, output: DocOutput, out: OutputStream) {
        val book = open(open)
        val replaced = LinkedHashMap<String, ByteArray>()
        val lang = languageOf(translations)
        var index = 0
        for (chapter in book.chapters) {
            val doc = parseXml(book.entries.getValue(chapter))
            // 先把這一章的段落全部找出來再動手：邊改邊找的話，新加的譯文段落會被當成原文
            val elements = blockElements(doc)
            var changed = false
            for (el in elements) {
                val translated = translations.translationAt(index++) ?: continue
                changed = true
                when {
                    output == DocOutput.TRANSLATED -> setText(el, translated, keepMedia = true)
                    el.local in APPEND_INSIDE -> {
                        val target = innermost(el)
                        appendBreak(target)
                        appendText(target, translated)
                    }
                    else -> {
                        val copy = el.clone()
                        // 同一份文件裡 id 不能重複（目錄、註解的連結都靠它）
                        copy.allElements.forEach { it.removeAttr("id") }
                        setText(copy, translated, keepMedia = false)
                        copy.attr("xml:lang", lang)
                        el.after(copy)
                    }
                }
            }
            if (!changed) continue
            doc.outputSettings().prettyPrint(false)
            doc.charset(Charsets.UTF_8) // 連同 <?xml encoding="…"?> 一起改成 UTF-8
            replaced[chapter] = doc.outerHtml().toByteArray(Charsets.UTF_8)
        }
        if (index != blockCount) throw DocException("原本的檔案和翻譯的內容對不起來（檔案可能被換過），請重新翻譯一次。")
        if (output == DocOutput.TRANSLATED) relabelLanguage(book, lang)?.let { replaced[book.opfPath] = it }
        book.entries[MIMETYPE]?.let { replaced[MIMETYPE] = it }
        DocIo.rewriteZip(open, replaced, out, storedFirst = MIMETYPE)
    }

    /** 整段只包在一層層的 <span>、<a>、<b> 裡面時，譯文放進最裡面那一層，原本的字體樣式、連結才留得住。 */
    private fun innermost(el: Element): Element {
        var current = el
        while (true) {
            val children = current.children()
            if (children.size != 1 || current.textNodes().any { !it.isBlank }) return current
            val child = children[0]
            if (child.local in MEDIA || child.local in RUBY_READING || child.local in setOf("ruby", "rb", "br")) return current
            current = child
        }
    }

    /** 把 [el] 的內容換成 [text]。[keepMedia]：圖片等等留著（原本在文字前面的放前面，其他的放後面）。 */
    private fun setText(el: Element, text: String, keepMedia: Boolean) {
        val target = innermost(el)
        val before = ArrayList<Element>()
        val after = ArrayList<Element>()
        if (keepMedia) {
            var seenText = false
            fun walk(node: Node) {
                when (node) {
                    is TextNode -> if (!node.isBlank) seenText = true
                    is Element -> when {
                        node.local in RUBY_READING -> Unit
                        // 圖片、註腳的記號；還有沒有內容、只是用來當連結目的地的空標籤（<a id="note1"/>、頁碼標記）
                        node.local in MEDIA || isNoteRef(node) || (node.hasAttr("id") && node.childNodeSize() == 0 && node.local != "br") ->
                            (if (seenText) after else before) += node
                        else -> node.childNodes().forEach { walk(it) }
                    }
                    else -> Unit
                }
            }
            target.childNodes().forEach { walk(it) }
        }
        target.empty()
        before.forEach { target.appendChild(it) }
        appendText(target, text)
        after.forEach { target.appendChild(it) }
    }

    /** 譯文裡的換行寫成 <br/>。 */
    private fun appendText(target: Element, text: String) {
        val lines = text.split('\n').map { DocIo.xmlSafe(it.trim()) }.filter { it.isNotEmpty() }
        for ((i, line) in lines.withIndex()) {
            if (i > 0) appendBreak(target)
            target.appendText(line)
        }
    }

    /**
     * 一定要寫成自我結束的 <br />：用 appendElement 加的話，XML 模式下會寫成 <br></br>，
     * 把 XHTML 當 HTML 讀的閱讀器會把它看成兩個換行。
     */
    private fun appendBreak(target: Element) {
        target.append("<br/>")
    }

    /** 譯文是哪一種語言：有相當比例的假名就是日文，不然是繁體中文。 */
    private fun languageOf(translations: List<String?>): String {
        var kana = 0
        var letters = 0
        for (t in translations) {
            if (t == null) continue
            for (c in t) {
                if (!c.isLetter()) continue
                letters++
                if (c in '\u3041'..'\u30FF') kana++
            }
            if (letters > 20_000) break
        }
        return if (letters > 0 && kana * 10 >= letters) "ja" else "zh-TW"
    }

    private val DC_LANGUAGE = Regex("""(<dc:language\b[^>]*>)[^<]*(</dc:language>)""")
    private val XML_ENCODING = Regex("""^<\?xml[^>]*encoding\s*=\s*["']([^"']+)["']""")

    /**
     * 把書的語言改成譯文的語言（閱讀器靠它挑字型、決定斷行）。
     * 只換 <dc:language> 裡面那幾個字，OPF 其他地方一個位元組都不動；不是 UTF-8 的 OPF 就不改了。
     */
    private fun relabelLanguage(book: Book, lang: String): ByteArray? {
        val bytes = book.entries[book.opfPath] ?: return null
        val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
        val encoding = XML_ENCODING.find(head.removePrefix("\u00EF\u00BB\u00BF"))?.groupValues?.get(1)
        if (encoding != null && !encoding.equals("utf-8", ignoreCase = true)) return null
        if (bytes.size >= 2 && (bytes[0] == 0xFF.toByte() || bytes[0] == 0xFE.toByte())) return null
        val text = String(bytes, Charsets.UTF_8)
        val match = DC_LANGUAGE.find(text) ?: return null
        val updated = text.replaceRange(match.range, match.groupValues[1] + lang + match.groupValues[2])
        return if (updated == text) null else updated.toByteArray(Charsets.UTF_8)
    }
}
