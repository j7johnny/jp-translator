package tw.jptranslator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/** EPUB：讀出段落、把譯文寫回原本的書裡。測試用的書是在這裡現做的。 */
class DocEpubTest {

    // ---------- 做一本小書 ----------

    private val container = """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>"""

    private val opf = """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="id">urn:uuid:12345</dc:identifier>
    <dc:title>吾輩は猫である</dc:title>
    <dc:language>ja</dc:language>
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
    <item id="ch2" href="Text/chapter%202.xhtml" media-type="application/xhtml+xml"/>
    <item id="css" href="Styles/main.css" media-type="text/css"/>
    <item id="cat" href="Images/cat.png" media-type="image/png"/>
  </manifest>
  <spine>
    <itemref idref="nav"/>
    <itemref idref="ch1"/>
    <itemref idref="ch2"/>
    <itemref idref="cat"/>
  </spine>
</package>"""

    private val nav = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目次</title></head>
<body><nav epub:type="toc"><ol><li><a href="Text/ch1.xhtml">第一章</a></li></ol></nav></body></html>"""

    private val ch1 = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="ja">
<head><title>第一章</title><link rel="stylesheet" type="text/css" href="../Styles/main.css"/></head>
<body>
<h1 id="ch1" class="title">第一章　<span>猫</span></h1>
<p><ruby>吾輩<rt>わがはい</rt></ruby>は<ruby>猫<rp>(</rp><rt>ねこ</rt><rp>)</rp></ruby>である。</p>
<div class="box">
  <p>名前はまだ無い。</p>
  <div>どこで生れたか&nbsp;とんと見当がつかぬ。</div>
</div>
<p><img src="../Images/cat.png" alt="猫の絵"/></p>
<p class="cap"><img src="../Images/cat.png" alt=""/>図１　猫</p>
<table><tr><th>名前</th><td>なし</td></tr></table>
<ul><li><a href="chapter%202.xhtml#x">次の章へ</a></li></ul>
<blockquote><p>何でも薄暗い<br/>じめじめした所</p></blockquote>
<p><span class="b"><em>強調された段落</em></span></p>
<p>　</p>
<p>＊＊＊</p>
<p>行の
   途中で改行</p>
</body>
</html>"""

    private val ch2 = """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>第二章</title></head>
<body><h2>第二章</h2><p id="x">二つ目の章の本文。<a epub:type="noteref" href="#n1">※1</a></p></body></html>"""

    private val css = "p { text-indent: 1em; }\n".toByteArray()
    private val png = ByteArray(300) { (it * 7).toByte() }

    private val original = listOf(
        "第一章 猫",
        "吾輩は猫である。",
        "名前はまだ無い。",
        "どこで生れたか とんと見当がつかぬ。",
        "図１ 猫",
        "名前",
        "なし",
        "次の章へ",
        "何でも薄暗い\nじめじめした所",
        "強調された段落",
        "行の 途中で改行",
        "第二章",
        "二つ目の章の本文。",
    )

    /** 第 2 段沒有譯文；第 8 段的譯文有兩行。 */
    private val translations: List<String?> = original.indices.map { i ->
        when (i) {
            2 -> null
            8 -> "第一行\n第二行"
            else -> "譯文$i"
        }
    }

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in entries) {
                val entry = ZipEntry(name)
                if (name == "mimetype") {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun book(extra: List<Pair<String, ByteArray>> = emptyList(), chapter1: String = ch1) = zip(
        listOf(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to container.toByteArray(),
            "OEBPS/content.opf" to opf.toByteArray(),
            "OEBPS/nav.xhtml" to nav.toByteArray(),
            "OEBPS/Text/ch1.xhtml" to chapter1.toByteArray(),
            "OEBPS/Text/chapter 2.xhtml" to ch2.toByteArray(),
            "OEBPS/Styles/main.css" to css,
            "OEBPS/Images/cat.png" to png,
        ) + extra,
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

    private fun read(epub: ByteArray) = DocReader.read(DocFormat.EPUB) { epub.inputStream() }

    private fun write(epub: ByteArray, translated: List<String?>, output: DocOutput, blocks: List<String> = original): ByteArray {
        val out = ByteArrayOutputStream()
        DocWriter.write(DocFormat.EPUB, DocFormat.EPUB, { epub.inputStream() }, blocks, translated, output, out)
        return out.toByteArray()
    }

    /** 寫出來的 XHTML 必須還是合法的 XML（不合法的話很多閱讀器整章都不顯示）。 */
    private fun assertWellFormed(xml: ByteArray) {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        factory.newDocumentBuilder().parse(ByteArrayInputStream(xml))
    }

    private fun count(text: String, part: String) = text.windowed(part.length).count { it == part }

    // ---------- 讀 ----------

    @Test
    fun reads_innermost_blocks_in_spine_order_without_ruby_or_nav() {
        val doc = read(book())
        assertEquals(original, doc.blocks)
        assertEquals("吾輩は猫である", doc.title)
        // 再讀一次要一模一樣（寫回去時靠順序對位置）
        assertEquals(doc.blocks, read(book()).blocks)
    }

    @Test
    fun reads_epub_without_container_by_finding_the_opf() {
        val entries = unzip(book()).filterKeys { it != "META-INF/container.xml" }.map { it.key to it.value }
        assertEquals(original, read(zip(entries)).blocks)
    }

    @Test
    fun rejects_files_that_are_not_epub() {
        assertThrows(DocException::class.java) { read(ByteArray(500) { it.toByte() }) }
        assertThrows(DocException::class.java) { read(ByteArray(0)) }
        assertThrows(DocException::class.java) { read(zip(listOf("hello.txt" to "hi".toByteArray()))) }
        // 書脊指到的章節檔案不見了
        val broken = unzip(book()).filterKeys { !it.contains("/Text/") }.map { it.key to it.value }
        assertThrows(DocException::class.java) { read(zip(broken)) }
    }

    @Test
    fun rejects_drm_protected_books_but_allows_obfuscated_fonts() {
        fun encryption(uri: String) = """<?xml version="1.0"?>
<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
  <enc:EncryptedData><enc:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
    <enc:CipherData><enc:CipherReference URI="$uri"/></enc:CipherData></enc:EncryptedData>
</encryption>""".toByteArray()

        val fonts = book(listOf("META-INF/encryption.xml" to encryption("OEBPS/Fonts/mincho.otf")))
        assertEquals(original, read(fonts).blocks)

        val drm = book(listOf("META-INF/encryption.xml" to encryption("OEBPS/Text/chapter%202.xhtml")))
        val e = assertThrows(DocException::class.java) { read(drm) }
        assertTrue(e.message!!, e.message!!.contains("防拷"))
    }

    // ---------- 寫：只有譯文 ----------

    @Test
    fun translated_round_trip_keeps_layout_images_and_links() {
        val source = book()
        val result = write(source, translations, DocOutput.TRANSLATED)
        val expected = original.indices.map { translations[it] ?: original[it] }
        assertEquals(expected, read(result).blocks)

        val before = unzip(source)
        val after = unzip(result)
        assertEquals(before.keys.toList(), after.keys.toList())
        // 沒動到的東西一個位元組都不能變
        for (name in listOf("mimetype", "META-INF/container.xml", "OEBPS/nav.xhtml", "OEBPS/Styles/main.css", "OEBPS/Images/cat.png")) {
            assertArrayEquals(name, before.getValue(name), after.getValue(name))
        }

        val chapter = after.getValue("OEBPS/Text/ch1.xhtml").toString(Charsets.UTF_8)
        assertWellFormed(after.getValue("OEBPS/Text/ch1.xhtml"))
        assertWellFormed(after.getValue("OEBPS/Text/chapter 2.xhtml"))
        assertTrue(chapter, chapter.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
        assertTrue(chapter, chapter.contains("<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.1//EN\""))
        // 注音跟著原文一起換掉了
        assertFalse(chapter, chapter.contains("<rt>") || chapter.contains("わがはい") || chapter.contains("<ruby>"))
        // 標題的 id（目錄連結的目的地）、樣式還在
        assertTrue(chapter, chapter.contains("<h1 id=\"ch1\" class=\"title\">譯文0</h1>"))
        // 圖片還在，而且沒有多出來
        assertEquals(2, count(chapter, "<img "))
        assertTrue(chapter, chapter.contains("<p class=\"cap\"><img src=\"../Images/cat.png\" alt=\"\" />譯文4</p>"))
        // 連結、字體樣式包在最裡面的那一層留著
        assertTrue(chapter, chapter.contains("<li><a href=\"chapter%202.xhtml#x\">譯文7</a></li>"))
        assertTrue(chapter, chapter.contains("<p><span class=\"b\"><em>譯文9</em></span></p>"))
        // 譯文的換行變成 <br/>
        assertTrue(chapter, chapter.contains("<blockquote><p>第一行<br />第二行</p></blockquote>"))
        // 沒有譯文的段落原封不動
        assertTrue(chapter, chapter.contains("<p>名前はまだ無い。</p>"))
        // 註腳的記號不算在要翻譯的文字裡，但換成譯文以後還在
        val chapter2 = after.getValue("OEBPS/Text/chapter 2.xhtml").toString(Charsets.UTF_8)
        assertTrue(chapter2, chapter2.contains("<p id=\"x\">譯文12<a epub:type=\"noteref\" href=\"#n1\">※1</a></p>"))

        // 書的語言改成譯文的語言，OPF 其他地方不動
        val opfAfter = after.getValue("OEBPS/content.opf").toString(Charsets.UTF_8)
        assertEquals(opf.replace("<dc:language>ja</dc:language>", "<dc:language>zh-TW</dc:language>"), opfAfter)
    }

    @Test
    fun mimetype_is_first_and_stored() {
        // 來源的 mimetype 不在第一個、而且被壓縮過（不合規定但很常見）
        val sloppy = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                for ((name, bytes) in unzip(book()).entries.sortedBy { it.key }) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        assertEquals("mimetype", unzip(sloppy).keys.last())

        for (source in listOf(book(), sloppy)) {
            val result = write(source, translations, DocOutput.TRANSLATED)
            ZipInputStream(ByteArrayInputStream(result)).use { zip ->
                val first = zip.nextEntry
                assertEquals("mimetype", first.name)
                assertEquals(ZipEntry.STORED, first.method)
                assertEquals("application/epub+zip", zip.readBytes().toString(Charsets.US_ASCII))
            }
            // 規定的樣子：檔案第 30 個位元組開始是「mimetype」，緊接著（沒有額外欄位）就是內容
            assertEquals("mimetypeapplication/epub+zip", String(result, 30, 28, Charsets.US_ASCII))
            assertEquals(unzip(source).keys, unzip(result).keys)
            assertEquals(original.indices.map { translations[it] ?: original[it] }, read(result).blocks)
        }
    }

    @Test
    fun japanese_translation_sets_japanese_language() {
        val toJapanese = original.map<String, String?> { "これは日本語の訳文です。" }
        val result = write(book(), toJapanese, DocOutput.TRANSLATED)
        val opfAfter = unzip(result).getValue("OEBPS/content.opf").toString(Charsets.UTF_8)
        assertTrue(opfAfter, opfAfter.contains("<dc:language>ja</dc:language>"))
    }

    // ---------- 寫：對照 ----------

    @Test
    fun bilingual_round_trip_adds_translation_after_each_block() {
        val source = book()
        val result = write(source, translations, DocOutput.BILINGUAL)
        assertEquals(
            listOf(
                "第一章 猫", "譯文0",
                "吾輩は猫である。", "譯文1",
                "名前はまだ無い。",
                "どこで生れたか とんと見当がつかぬ。", "譯文3",
                "図１ 猫", "譯文4",
                // 表格的格子、清單的項目不能多複製一個，譯文接在同一格裡
                "名前\n譯文5",
                "なし\n譯文6",
                "次の章へ\n譯文7",
                "何でも薄暗い\nじめじめした所", "第一行\n第二行",
                "強調された段落", "譯文9",
                "行の 途中で改行", "譯文10",
                "第二章", "譯文11",
                "二つ目の章の本文。", "譯文12",
            ),
            read(result).blocks,
        )
        val after = unzip(result)
        val chapter = after.getValue("OEBPS/Text/ch1.xhtml").toString(Charsets.UTF_8)
        val chapter2 = after.getValue("OEBPS/Text/chapter 2.xhtml").toString(Charsets.UTF_8)
        assertWellFormed(after.getValue("OEBPS/Text/ch1.xhtml"))
        assertWellFormed(after.getValue("OEBPS/Text/chapter 2.xhtml"))
        // 原文連注音一起留著
        assertTrue(chapter, chapter.contains("<ruby>吾輩<rt>わがはい</rt></ruby>は"))
        assertTrue(chapter, chapter.contains("<p xml:lang=\"zh-TW\">譯文1</p>"))
        // 譯文那一段沿用原本的樣式，但 id 不能重複、圖片不重複放
        assertTrue(chapter, chapter.contains("<h1 class=\"title\" xml:lang=\"zh-TW\">譯文0</h1>"))
        assertEquals(1, count(chapter, "id=\"ch1\""))
        assertEquals(1, count(chapter2, "id=\"x\""))
        assertEquals(1, count(chapter2, "epub:type=\"noteref\""))
        assertEquals(2, count(chapter, "<img "))
        assertEquals(1, count(chapter, "<th>"))
        assertEquals(1, count(chapter, "<li>"))
        // 對照時書的語言不改（原文還在）
        assertArrayEquals(unzip(source).getValue("OEBPS/content.opf"), after.getValue("OEBPS/content.opf"))
    }

    @Test
    fun untranslated_chapters_are_copied_untouched() {
        val source = book()
        val onlyLast = original.indices.map { if (it == 12) "只有這一段" else null }
        val after = unzip(write(source, onlyLast, DocOutput.TRANSLATED))
        assertArrayEquals(unzip(source).getValue("OEBPS/Text/ch1.xhtml"), after.getValue("OEBPS/Text/ch1.xhtml"))
        assertTrue(after.getValue("OEBPS/Text/chapter 2.xhtml").toString(Charsets.UTF_8).contains("<p id=\"x\">只有這一段<a epub:type="))
    }

    @Test
    fun write_fails_when_source_does_not_match_blocks() {
        val shorter = original.dropLast(1)
        val e = assertThrows(DocException::class.java) {
            write(book(), shorter.map { "x" }, DocOutput.TRANSLATED, blocks = shorter)
        }
        assertTrue(e.message!!, e.message!!.contains("對不起來"))
    }

    @Test
    fun epub_can_be_saved_as_plain_text() {
        val out = ByteArrayOutputStream()
        DocWriter.write(DocFormat.EPUB, DocFormat.TXT, { error("不需要重讀原檔") }, original, translations, DocOutput.TRANSLATED, out)
        assertTrue(out.toString("UTF-8").startsWith("譯文0\n\n譯文1\n\n名前はまだ無い。\n\n"))
    }
}
