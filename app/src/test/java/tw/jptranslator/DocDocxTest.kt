package tw.jptranslator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.doc.DocException
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.DocOutput
import tw.jptranslator.engine.doc.DocReader
import tw.jptranslator.engine.doc.DocWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Word 檔（.docx）：讀出段落、把譯文填回原檔、從文字產生新檔。測試用的檔案是在這裡現做的。 */
class DocDocxTest {

    // 屬性照字母順序寫：電腦上的 XML 解析器會把屬性排序，這樣下面比對字串時才不用管順序
    private val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml" mc:Ignorable="w14">
<w:body>
<w:p w14:paraId="0A1B2C3D"><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:bookmarkStart w:id="0" w:name="top"/><w:r><w:t>第一章</w:t></w:r><w:bookmarkEnd w:id="0"/></w:p>
<w:p><w:pPr><w:jc w:val="both"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve">吾輩は</w:t></w:r><w:r><w:t>猫で</w:t></w:r><w:proofErr w:type="spellStart"/><w:r><w:rPr><w:i/></w:rPr><w:t>ある。</w:t></w:r></w:p>
<w:p><w:r><w:t>一行目</w:t><w:br/><w:t>二行目</w:t><w:tab/><w:t>続き</w:t></w:r></w:p>
<w:p><w:pPr><w:pStyle w:val="Empty"/></w:pPr></w:p>
<w:p><w:r><w:t>———</w:t></w:r></w:p>
<w:tbl><w:tr><w:tc><w:p><w:r><w:t>名前</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>なし</w:t></w:r></w:p><w:p><w:r><w:t>二段落目</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
<w:p><w:r><w:ruby><w:rubyPr/><w:rt><w:r><w:t>わがはい</w:t></w:r></w:rt><w:rubyBase><w:r><w:t>吾輩</w:t></w:r></w:rubyBase></w:ruby></w:r><w:r><w:t>の家</w:t></w:r></w:p>
<w:p><w:r><mc:AlternateContent><mc:Choice Requires="wps"><w:drawing><w:txbxContent><w:p><w:r><w:t>文字方塊</w:t></w:r></w:p></w:txbxContent></w:drawing></mc:Choice><mc:Fallback><w:pict><w:txbxContent><w:p><w:r><w:t>文字方塊</w:t></w:r></w:p></w:txbxContent></w:pict></mc:Fallback></mc:AlternateContent></w:r><w:r><w:t>外面的字</w:t></w:r></w:p>
<w:p><w:pPr><w:sectPr><w:pgSz w:h="16838" w:w="11906"/></w:sectPr></w:pPr><w:r><w:t>最後一段 &amp; &lt;結束&gt;</w:t></w:r></w:p>
<w:sectPr><w:pgSz w:h="11906" w:orient="landscape" w:w="16838"/></w:sectPr>
</w:body>
</w:document>"""

    private val original = listOf(
        "第一章",
        "吾輩は猫である。",
        "一行目\n二行目 続き",
        "名前",
        "なし",
        "二段落目",
        "吾輩の家",
        "外面的字",
        "文字方塊",
        "最後一段 & <結束>",
    )

    /** 第 4 段沒有譯文；第 2 段的譯文有兩行。 */
    private val translations: List<String?> = original.indices.map { i ->
        when (i) {
            4 -> null
            2 -> "甲\n乙"
            else -> "T$i"
        }
    }

    private val styles = "<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"/>".toByteArray()
    private val image = ByteArray(500) { (it * 13).toByte() }

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun docx(document: String = documentXml) = zip(
        listOf(
            "[Content_Types].xml" to "<Types/>".toByteArray(),
            "_rels/.rels" to "<Relationships/>".toByteArray(),
            "word/document.xml" to document.toByteArray(),
            "word/styles.xml" to styles,
            "word/media/image1.png" to image,
        ),
    )

    private fun unzip(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
            }
        }
        return entries
    }

    private fun read(bytes: ByteArray) = DocReader.read(DocFormat.DOCX) { bytes.inputStream() }

    private fun write(source: ByteArray, translated: List<String?>, output: DocOutput, blocks: List<String> = original): ByteArray {
        val out = ByteArrayOutputStream()
        DocWriter.write(DocFormat.DOCX, DocFormat.DOCX, { source.inputStream() }, blocks, translated, output, out)
        return out.toByteArray()
    }

    private fun writeNew(source: DocFormat, blocks: List<String>, translated: List<String?>, output: DocOutput): ByteArray {
        val out = ByteArrayOutputStream()
        DocWriter.write(source, DocFormat.DOCX, { error("產生新檔不需要重讀原檔") }, blocks, translated, output, out)
        return out.toByteArray()
    }

    private fun assertWellFormed(xml: ByteArray) {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.newDocumentBuilder().parse(ByteArrayInputStream(xml))
    }

    private fun count(text: String, part: String) = text.windowed(part.length).count { it == part }

    // ---------- 讀 ----------

    @Test
    fun reads_paragraphs_in_order_including_tables_and_text_boxes() {
        val doc = read(docx())
        assertEquals(original, doc.blocks)
        assertNull(doc.title)
        assertEquals(doc.blocks, read(docx()).blocks)
    }

    @Test
    fun rejects_files_that_are_not_docx() {
        assertThrows(DocException::class.java) { read(ByteArray(300) { it.toByte() }) }
        assertThrows(DocException::class.java) { read(zip(listOf("hello.txt" to "hi".toByteArray()))) }
        assertThrows(DocException::class.java) { read(docx("<w:document xmlns:w=\"x\"><w:body><w:p>")) }
        // 沒有任何文字
        val empty = docx("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body><w:p/></w:body></w:document>")
        val e = assertThrows(DocException::class.java) { read(empty) }
        assertTrue(e.message!!, e.message!!.contains("沒有"))
    }

    @Test
    fun rejects_doctype_and_external_entities() {
        val xxe = """<?xml version="1.0"?>
<!DOCTYPE w:document [<!ENTITY secret SYSTEM "file:///etc/passwd">]>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>秘密：&secret;</w:t></w:r></w:p></w:body></w:document>"""
        assertThrows(DocException::class.java) { read(docx(xxe)) }
    }

    // ---------- 寫回原檔 ----------

    @Test
    fun translated_round_trip_keeps_styles_tables_and_other_parts() {
        val source = docx()
        val result = write(source, translations, DocOutput.TRANSLATED)
        assertEquals(original.indices.map { translations[it] ?: original[it] }, read(result).blocks)

        val before = unzip(source)
        val after = unzip(result)
        assertEquals(before.keys.toList(), after.keys.toList())
        for (name in before.keys - "word/document.xml") assertArrayEquals(name, before.getValue(name), after.getValue(name))

        val xml = after.getValue("word/document.xml").toString(Charsets.UTF_8)
        assertWellFormed(after.getValue("word/document.xml"))
        // 段落樣式、書籤都還在
        assertTrue(xml, xml.contains("<w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:bookmarkStart w:id=\"0\" w:name=\"top\"/><w:r><w:t xml:space=\"preserve\">T0</w:t></w:r>"))
        // 拆成好幾段文字的段落：譯文放進第一段（留著它的粗體），其他清空
        assertTrue(xml, xml.contains("<w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">T1</w:t></w:r><w:r><w:t/></w:r>"))
        assertEquals(1, count(xml, "T1"))
        // 原文的換行、定位點拿掉，換成譯文自己的換行
        assertTrue(xml, xml.contains("<w:p><w:r><w:t xml:space=\"preserve\">甲</w:t><w:br/><w:t xml:space=\"preserve\">乙</w:t><w:t/><w:t/></w:r></w:p>"))
        // 注音跟著原文一起清掉
        assertFalse(xml, xml.contains("わがはい"))
        // 表格還是兩格；沒有譯文的那一段原封不動
        assertEquals(2, count(xml, "<w:tc>"))
        assertTrue(xml, xml.contains("<w:tc><w:p><w:r><w:t>なし</w:t></w:r></w:p>"))
        assertEquals(2, count(xml, "<w:pgSz"))
    }

    @Test
    fun bilingual_round_trip_inserts_a_translated_copy_after_each_paragraph() {
        val result = write(docx(), translations, DocOutput.BILINGUAL)
        assertEquals(
            listOf(
                "第一章", "T0",
                "吾輩は猫である。", "T1",
                "一行目\n二行目 続き", "甲\n乙",
                "名前", "T3",
                "なし",
                "二段落目", "T5",
                "吾輩の家", "T6",
                // 文字方塊在外面那一段的裡面，所以它的譯文排在外面那一段的譯文前面
                "外面的字", "文字方塊", "T8", "T7",
                "最後一段 & <結束>", "T9",
            ),
            read(result).blocks,
        )
        val xml = unzip(result).getValue("word/document.xml").toString(Charsets.UTF_8)
        assertWellFormed(xml.toByteArray())
        // 原文完整留著（連格式、注音）
        assertTrue(xml, xml.contains("<w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">吾輩は</w:t></w:r><w:r><w:t>猫で</w:t></w:r>"))
        assertTrue(xml, xml.contains("わがはい"))
        // 譯文那一段沿用段落樣式，但不能重複的東西（書籤、段落代號、文字方塊）不複製
        assertEquals(2, count(xml, "<w:pStyle w:val=\"Heading1\"/>"))
        // 有段落樣式的譯文段落要明講「不編號」（清單的編號可能是樣式帶來的），而且要排在 pStyle 後面
        assertTrue(xml, xml.contains("<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/><w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"0\"/></w:numPr></w:pPr><w:r><w:t xml:space=\"preserve\">T0</w:t></w:r></w:p>"))
        assertTrue(xml, xml.contains("<w:p><w:pPr><w:jc w:val=\"both\"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t xml:space=\"preserve\">T1</w:t></w:r>"))
        assertEquals(1, count(xml, "<w:bookmarkStart"))
        assertEquals(1, count(xml, "w14:paraId"))
        assertEquals(1, count(xml, "<mc:AlternateContent>"))
        // 分節設定要跟著移到最後面（譯文）那一段，不然版面會從中間斷開
        assertEquals(2, count(xml, "<w:pgSz"))
        assertTrue(xml, xml.indexOf("最後一段") < xml.indexOf("<w:pgSz w:h=\"16838\""))
        assertTrue(xml, xml.contains("<w:p><w:pPr><w:sectPr><w:pgSz w:h=\"16838\" w:w=\"11906\"/></w:sectPr></w:pPr><w:r><w:t xml:space=\"preserve\">T9</w:t></w:r></w:p>"))
        assertTrue(xml, xml.contains("<w:p><w:pPr/><w:r><w:t>最後一段 &amp; &lt;結束&gt;</w:t></w:r></w:p>"))
    }

    @Test
    fun write_fails_when_source_does_not_match_blocks() {
        val shorter = original.dropLast(2)
        val e = assertThrows(DocException::class.java) { write(docx(), shorter.map { "x" }, DocOutput.TRANSLATED, blocks = shorter) }
        assertTrue(e.message!!, e.message!!.contains("對不起來"))
    }

    @Test
    fun docx_can_be_saved_as_plain_text() {
        val out = ByteArrayOutputStream()
        DocWriter.write(DocFormat.DOCX, DocFormat.TXT, { error("不需要重讀原檔") }, original, translations, DocOutput.BILINGUAL, out)
        assertTrue(out.toString("UTF-8").startsWith("第一章\nT0\n\n吾輩は猫である。\nT1\n\n"))
    }

    // ---------- 產生新檔（PDF、純文字的譯文存成 Word） ----------

    @Test
    fun new_docx_is_readable_by_the_reader() {
        val blocks = listOf("Chapter 1", "吾輩は猫である。", "A & B < C > \"D\" 'E'", "兩行的\n段落", "emoji 😀 和控制字元\u0001\u000B結尾")
        val translated = listOf("第一章", "我是貓。", null, "譯文\n也是兩行", "   ")

        val onlyTranslation = writeNew(DocFormat.PDF, blocks, translated, DocOutput.TRANSLATED)
        assertEquals(
            listOf("第一章", "我是貓。", "A & B < C > \"D\" 'E'", "譯文\n也是兩行", "emoji 😀 和控制字元結尾"),
            read(onlyTranslation).blocks,
        )
        val bilingual = writeNew(DocFormat.TXT, blocks, translated, DocOutput.BILINGUAL)
        assertEquals(
            listOf(
                "Chapter 1", "第一章", "吾輩は猫である。", "我是貓。", "A & B < C > \"D\" 'E'",
                "兩行的\n段落", "譯文\n也是兩行", "emoji 😀 和控制字元結尾",
            ),
            read(bilingual).blocks,
        )

        for (bytes in listOf(onlyTranslation, bilingual)) {
            val entries = unzip(bytes)
            // Word 要求的基本零件都在，而且 [Content_Types].xml 在最前面
            assertEquals("[Content_Types].xml", entries.keys.first())
            assertTrue(entries.keys.containsAll(listOf("_rels/.rels", "word/document.xml", "word/styles.xml", "word/_rels/document.xml.rels")))
            entries.values.forEach { assertWellFormed(it) }
            // [Content_Types].xml 裡登記的每個零件都真的存在
            val types = entries.getValue("[Content_Types].xml").toString(Charsets.UTF_8)
            for (part in Regex("PartName=\"/([^\"]+)\"").findAll(types)) assertTrue(part.value, part.groupValues[1] in entries.keys)
        }
        val xml = unzip(bilingual).getValue("word/document.xml").toString(Charsets.UTF_8)
        // 對照時原文用另一種樣式（灰色）
        assertEquals(3, count(xml, "<w:pStyle w:val=\"Original\"/>"))
        assertTrue(unzip(bilingual).getValue("word/styles.xml").toString(Charsets.UTF_8).contains("w:styleId=\"Original\""))
    }

    @Test
    fun new_docx_then_translate_in_place_again() {
        // 自己產生的檔案也要能再走一次「在原檔上填譯文」
        val first = writeNew(DocFormat.TXT, listOf("一", "二"), listOf(null, null), DocOutput.TRANSLATED)
        val second = write(first, listOf("one", "two"), DocOutput.BILINGUAL, blocks = listOf("一", "二"))
        assertEquals(listOf("一", "one", "二", "two"), read(second).blocks)
    }
}
