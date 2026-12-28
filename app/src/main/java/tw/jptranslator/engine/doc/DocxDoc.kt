package tw.jptranslator.engine.doc

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import javax.xml.parsers.DocumentBuilderFactory

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * Word 檔（.docx）：一個 zip，內文在 word/document.xml，一個 <w:p> 是一段。
 * 讀寫都是照文件順序數段落（表格、文字方塊裡的也算），所以譯文可以直接填回原本的段落，樣式、圖片、表格都留著。
 * 頁首、頁尾、註腳在別的 XML 裡，不翻。
 */
internal object DocxDoc {
    private const val DOCUMENT = "word/document.xml"
    private const val NOT_DOCX = "這不是可以讀的 Word 檔（.docx），檔案可能已經損壞。"

    /** 一般的和「Strict」版的命名空間都認。 */
    private val WORD_NS = setOf(
        "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
        "http://purl.oclc.org/ooxml/wordprocessingml/main",
    )
    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"

    private fun Node.isWord(name: String): Boolean =
        nodeType == Node.ELEMENT_NODE && localName == name && namespaceURI in WORD_NS

    private fun Node.isNamed(name: String): Boolean = nodeType == Node.ELEMENT_NODE && localName == name

    private inline fun Node.forEachChild(action: (Node) -> Unit) {
        var child = firstChild
        while (child != null) {
            val next = child.nextSibling // action 可能會把 child 拿掉
            action(child)
            child = next
        }
    }

    // ---------- 讀 ----------

    fun read(open: () -> InputStream): DocText {
        val document = parse(load(open))
        return DocText(paragraphs(document).map { textOf(it) })
    }

    private fun load(open: () -> InputStream): ByteArray =
        DocIo.readZip(open) { it == DOCUMENT }[DOCUMENT] ?: throw DocException(NOT_DOCX)

    private fun parse(bytes: ByteArray): Document {
        // Word 檔的 XML 不會有 DOCTYPE；有的話是想利用外部實體（XXE）或實體展開炸彈，直接不收
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        if ("<!DOCTYPE" in head || "<!ENTITY" in head) throw DocException(NOT_DOCX)
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        // 各家解析器（電腦上的 Xerces、Android 內建的）支援的設定不一樣，不支援的就跳過
        for ((feature, value) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
        )) {
            try {
                factory.setFeature(feature, value)
            } catch (e: Exception) {
                // 這個解析器不認得這個設定
            }
        }
        try {
            factory.isXIncludeAware = false
            factory.isExpandEntityReferences = false
        } catch (e: Exception) {
            // 同上
        } catch (e: UnsupportedOperationException) {
            // 同上
        }
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(ByteArrayInputStream(ByteArray(0))) }
        // 預設會把錯誤印到 stderr；我們自己會處理
        builder.setErrorHandler(object : ErrorHandler {
            override fun warning(e: SAXParseException) = Unit
            override fun error(e: SAXParseException) {
                throw e
            }

            override fun fatalError(e: SAXParseException) {
                throw e
            }
        })
        return try {
            builder.parse(ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            throw DocException(NOT_DOCX, e)
        }
    }

    /**
     * 要翻譯的段落，依文件順序。讀和寫都走這裡，順序才對得起來。
     * 文字方塊在檔案裡常常存兩份（新格式一份、給舊版 Word 看的 mc:Fallback 一份），後面那份跳過，免得同一段出現兩次。
     */
    private fun paragraphs(document: Document): List<Element> {
        val out = ArrayList<Element>()
        fun walk(node: Node) {
            if (node.isNamed("Fallback")) return
            if (node.isWord("p") && textOf(node as Element).any { it.isLetterOrDigit() }) out += node
            node.forEachChild { walk(it) }
        }
        walk(document.documentElement ?: throw DocException(NOT_DOCX))
        return out
    }

    /** 屬於這一段自己的東西（不含段落裡的文字方塊中的段落——那些是另外的段落）。 */
    private fun own(paragraph: Element, action: (Element) -> Unit) {
        fun walk(node: Node) {
            node.forEachChild { child ->
                if (child.nodeType != Node.ELEMENT_NODE || child.isWord("p") || child.isNamed("Fallback")) return@forEachChild
                // 注音的讀音（<w:rt>）不是內文
                if (child.isWord("rt")) return@forEachChild
                action(child as Element)
                walk(child)
            }
        }
        walk(paragraph)
    }

    private fun textOf(paragraph: Element): String {
        val sb = StringBuilder()
        own(paragraph) { el ->
            when {
                el.isWord("t") -> sb.append(el.textContent)
                el.isWord("tab") && el.parentNode.isWord("r") -> sb.append(' ')
                el.isWord("br") -> if (!isPageBreak(el)) sb.append('\n')
                el.isWord("cr") -> sb.append('\n')
                el.isWord("noBreakHyphen") -> sb.append('-')
            }
        }
        return sb.toString().trim()
    }

    private fun isPageBreak(br: Element): Boolean {
        val type = br.attributes?.let { attrs -> (0 until attrs.length).map { attrs.item(it) }.firstOrNull { it.localName == "type" }?.nodeValue }
        return type == "page" || type == "column"
    }

    // ---------- 寫回原檔 ----------

    fun write(open: () -> InputStream, blockCount: Int, translations: List<String?>, output: DocOutput, out: OutputStream) {
        val document = parse(load(open))
        // 先把段落全部找出來再動手：對照時新加的譯文段落不能被算進去
        val all = paragraphs(document)
        if (all.size != blockCount) throw DocException("原本的檔案和翻譯的內容對不起來（檔案可能被換過），請重新翻譯一次。")
        for ((i, paragraph) in all.withIndex()) {
            val translated = translations.translationAt(i) ?: continue
            if (output == DocOutput.TRANSLATED) {
                setText(paragraph, translated)
            } else {
                val copy = paragraph.cloneNode(true) as Element
                tidyCopy(copy)
                setText(copy, translated)
                // 分節符號（一節的版面設定）掛在一節的最後一段上：現在最後一段是譯文那一段了
                paragraph.forEachChild { pPr ->
                    if (pPr.isWord("pPr")) pPr.forEachChild { if (it.isWord("sectPr")) pPr.removeChild(it) }
                }
                paragraph.parentNode.insertBefore(copy, paragraph.nextSibling)
            }
        }
        val bytes = serialize(document)
        // 寫出去之前自己先讀一次：寧可報錯，也不要存出一個 Word 打不開的檔案
        if (all.isNotEmpty() && paragraphs(parse(bytes)).isEmpty()) throw DocException("沒辦法把譯文存回這個 Word 檔，請改存成純文字。")
        DocIo.rewriteZip(open, mapOf(DOCUMENT to bytes), out)
    }

    /**
     * 把這一段的文字換成 [text]：放進第一個有字的 <w:t>，其他的 <w:t> 清空。
     * 這樣段落的樣式和第一段文字的字體格式都還在（一段裡混用的粗體、顏色就顧不到了）。
     */
    private fun setText(paragraph: Element, text: String) {
        val texts = ArrayList<Element>()
        val breaks = ArrayList<Element>()
        fun collect(node: Node, inReading: Boolean) {
            node.forEachChild { child ->
                if (child.nodeType != Node.ELEMENT_NODE || child.isWord("p") || child.isNamed("Fallback")) return@forEachChild
                val reading = inReading || child.isWord("rt")
                val element = child as Element
                val lineBreak = element.isWord("cr") || (element.isWord("br") && !isPageBreak(element))
                val tab = element.isWord("tab") && element.parentNode.isWord("r") && texts.isNotEmpty()
                if (element.isWord("t")) {
                    if (reading) element.textContent = "" else texts += element
                } else if (!reading && (lineBreak || tab)) {
                    breaks += element
                } else {
                    collect(element, reading)
                }
            }
        }
        collect(paragraph, false)
        val target = texts.firstOrNull { it.textContent.isNotBlank() } ?: texts.firstOrNull() ?: return
        for (t in texts) if (t !== target) t.textContent = ""
        // 原文裡的換行、定位點位置已經對不上譯文了
        for (b in breaks) b.parentNode?.removeChild(b)
        val lines = text.split('\n').map { DocIo.xmlSafe(it.trim()) }.filter { it.isNotEmpty() }
        target.textContent = lines.firstOrNull().orEmpty()
        target.setAttributeNS(XML_NS, "xml:space", "preserve")
        // 譯文裡的換行：在同一個 <w:r> 裡接 <w:br/><w:t>…</w:t>
        var last: Node = target
        val document = target.ownerDocument
        for (line in lines.drop(1)) {
            val br = document.createElementNS(target.namespaceURI, qualified(target, "br"))
            val t = document.createElementNS(target.namespaceURI, qualified(target, "t"))
            t.setAttributeNS(XML_NS, "xml:space", "preserve")
            t.textContent = line
            target.parentNode.insertBefore(br, last.nextSibling)
            target.parentNode.insertBefore(t, br.nextSibling)
            last = t
        }
    }

    private fun qualified(like: Element, name: String): String = like.prefix?.takeIf { it.isNotEmpty() }?.let { "$it:$name" } ?: name

    /** <w:pPr> 裡規定要排在 <w:numPr> 前面的東西（Word 對順序很挑，排錯會說檔案損毀）。 */
    private val BEFORE_NUM_PR = setOf("pStyle", "keepNext", "keepLines", "pageBreakBefore", "framePr", "widowControl")

    /** 複製出來放譯文的那一段：不能重複的東西（圖片、書籤、註腳的參照、清單編號、段落的識別碼）拿掉。 */
    private fun tidyCopy(copy: Element) {
        val unwanted = setOf(
            "drawing", "pict", "object", "AlternateContent", "bookmarkStart", "bookmarkEnd",
            "commentRangeStart", "commentRangeEnd", "commentReference", "footnoteReference", "endnoteReference", "numPr",
            "lastRenderedPageBreak",
        )
        fun walk(node: Node) {
            node.forEachChild { child ->
                if (child.nodeType != Node.ELEMENT_NODE) return@forEachChild
                if (child.localName in unwanted) node.removeChild(child) else walk(child)
            }
        }
        walk(copy)
        val attrs = copy.attributes
        for (i in attrs.length - 1 downTo 0) {
            val attr = attrs.item(i)
            if (attr.localName == "paraId" || attr.localName == "textId") copy.removeAttributeNode(attr as org.w3c.dom.Attr)
        }
        // 清單的編號也可能是段落樣式帶來的（拿掉 numPr 也沒用）：明講「這一段不編號」，譯文才不會變成清單的下一項。
        // 樣式的縮排還在，所以譯文會對齊在原文那一項的下面。
        var pPr: Node? = null
        copy.forEachChild { if (pPr == null && it.isWord("pPr")) pPr = it }
        val properties = pPr ?: return
        var styled = false
        var anchor: Node? = null
        properties.forEachChild {
            if (it.isWord("pStyle")) styled = true
            if (anchor == null && it.nodeType == Node.ELEMENT_NODE && it.localName !in BEFORE_NUM_PR) anchor = it
        }
        if (!styled) return
        val document = copy.ownerDocument
        val ns = copy.namespaceURI
        val numPr = document.createElementNS(ns, qualified(copy, "numPr"))
        for (name in listOf("ilvl", "numId")) {
            val child = document.createElementNS(ns, qualified(copy, name))
            child.setAttributeNS(ns, qualified(copy, "val"), "0")
            numPr.appendChild(child)
        }
        properties.insertBefore(numPr, anchor)
    }

    /**
     * 自己把 DOM 寫回 XML：電腦和 Android 上的 Transformer 行為不完全一樣（宣告、命名空間的寫法），
     * Word 對這些又很挑，自己寫的結果到哪裡都一樣。
     */
    private fun serialize(document: Document): ByteArray {
        val sb = StringBuilder(1 shl 16)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        fun write(node: Node) {
            when (node.nodeType) {
                Node.ELEMENT_NODE -> {
                    sb.append('<').append(node.nodeName)
                    val attrs = node.attributes
                    for (i in 0 until attrs.length) {
                        val attr = attrs.item(i)
                        sb.append(' ').append(attr.nodeName).append("=\"").append(DocIo.xmlEscape(attr.nodeValue.orEmpty(), attribute = true)).append('"')
                    }
                    if (node.firstChild == null) {
                        sb.append("/>")
                    } else {
                        sb.append('>')
                        node.forEachChild { write(it) }
                        sb.append("</").append(node.nodeName).append('>')
                    }
                }
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> sb.append(DocIo.xmlEscape(node.nodeValue.orEmpty()))
                Node.COMMENT_NODE -> sb.append("<!--").append(node.nodeValue.orEmpty()).append("-->")
                Node.PROCESSING_INSTRUCTION_NODE -> sb.append("<?").append(node.nodeName).append(' ').append(node.nodeValue.orEmpty()).append("?>")
                else -> node.forEachChild { write(it) }
            }
        }
        document.forEachChild { write(it) }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    // ---------- 產生新檔 ----------

    private const val CONTENT_TYPES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>"""

    private const val ROOT_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""

    private const val DOCUMENT_RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>"""

    /**
     * 整份文件的預設格式：12 點的字、1.5 倍行高、段落之間留一點距離；
     * 中日文用微軟正黑體（沒有這個字型的裝置會自己換成別的中文字型）。
     */
    private const val STYLES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="Microsoft JhengHei" w:cs="Calibri"/><w:sz w:val="24"/><w:szCs w:val="24"/><w:lang w:val="en-US" w:eastAsia="zh-TW"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="160" w:line="360" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/></w:style><w:style w:type="paragraph" w:styleId="Original"><w:name w:val="Original"/><w:basedOn w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:after="40"/></w:pPr><w:rPr><w:color w:val="7F7F7F"/></w:rPr></w:style></w:styles>"""

    /**
     * 從一段段文字產生一個簡單的 Word 檔（PDF、純文字的譯文存成 Word 時用）。
     * 對照：原文一段（灰色、和下面的譯文黏在同一頁）、譯文一段。
     */
    fun writeNew(blocks: List<String>, translations: List<String?>, output: DocOutput, out: OutputStream) {
        val sb = StringBuilder(blocks.sumOf { it.length } * 2 + 1024)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        sb.append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>")
        for ((i, block) in blocks.withIndex()) {
            val translated = translations.translationAt(i)
            if (output == DocOutput.BILINGUAL && translated != null) paragraph(sb, block, "Original")
            paragraph(sb, translated ?: block, null)
        }
        // A4、邊界 2.54 公分
        sb.append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"851\" w:footer=\"992\" w:gutter=\"0\"/></w:sectPr>")
        sb.append("</w:body></w:document>")
        DocIo.writeZip(
            listOf(
                "[Content_Types].xml" to CONTENT_TYPES.toByteArray(Charsets.UTF_8),
                "_rels/.rels" to ROOT_RELS.toByteArray(Charsets.UTF_8),
                "word/document.xml" to sb.toString().toByteArray(Charsets.UTF_8),
                "word/_rels/document.xml.rels" to DOCUMENT_RELS.toByteArray(Charsets.UTF_8),
                "word/styles.xml" to STYLES.toByteArray(Charsets.UTF_8),
            ),
            out,
        )
    }

    private fun paragraph(sb: StringBuilder, text: String, style: String?) {
        sb.append("<w:p>")
        if (style != null) sb.append("<w:pPr><w:pStyle w:val=\"").append(style).append("\"/></w:pPr>")
        sb.append("<w:r>")
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        for ((i, line) in lines.withIndex()) {
            if (i > 0) sb.append("<w:br/>")
            sb.append("<w:t xml:space=\"preserve\">").append(DocIo.xmlEscape(line)).append("</w:t>")
        }
        sb.append("</w:r></w:p>")
    }
}
