package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.doc.DocException
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.DocOutput
import tw.jptranslator.engine.doc.DocReader
import tw.jptranslator.engine.doc.DocWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset

/** 純文字檔：一行一段、青空文庫的標記、存檔。 */
class DocTxtTest {

    private fun read(text: String, charset: Charset = Charsets.UTF_8) =
        DocReader.read(DocFormat.TXT) { text.toByteArray(charset).inputStream() }

    private fun write(blocks: List<String>, translations: List<String?>, output: DocOutput, target: DocFormat = DocFormat.TXT): ByteArray {
        val out = ByteArrayOutputStream()
        DocWriter.write(DocFormat.TXT, target, { error("純文字存檔不需要重讀原檔") }, blocks, translations, output, out)
        return out.toByteArray()
    }

    @Test
    fun one_block_per_line_without_indent_or_blank_lines() {
        val doc = read("吾輩は猫である\r\n夏目漱石\r\n\r\n\r\n　吾輩は猫である。名前はまだ無い。\r\n　どこで生れたかとんと見当がつかぬ。　\r\n\r\n「これは何だ」\r\n   \r\n　　　\r\n")
        assertEquals(
            listOf("吾輩は猫である", "夏目漱石", "吾輩は猫である。名前はまだ無い。", "どこで生れたかとんと見当がつかぬ。", "「これは何だ」"),
            doc.blocks,
        )
        assertEquals("吾輩は猫である", doc.title)
    }

    @Test
    fun title_only_when_first_line_is_short() {
        assertNull(read("これはとても長い一行目で、タイトルではなく本文がいきなり始まっている小説のテキストファイルです。\n二行目。").title)
        assertEquals("第一章　旅立ち", read("\n\n　第一章　旅立ち\n本文").title)
    }

    @Test
    fun aozora_ruby_and_annotations_are_removed() {
        val doc = read(
            """
            吾輩《わがはい》は猫である。名前はまだ無い。
            　どこで｜生れた《うまれた》かとんと見当《けんとう》がつかぬ。
            ［＃ここから２字下げ］
            何でも薄暗いじめじめした所で［＃「じめじめ」に傍点］ニャーニャー泣いていた。
            ［＃ここで字下げ終わり］
            |紅蓮の炎《クリムゾン・フレア》と《《強調》》された言葉。
            霧の｜ロンドン警視庁《スコットランドヤード》
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                "吾輩は猫である。名前はまだ無い。",
                "どこで生れたかとんと見当がつかぬ。",
                "何でも薄暗いじめじめした所でニャーニャー泣いていた。",
                "紅蓮の炎と強調された言葉。",
                "霧のロンドン警視庁",
            ),
            doc.blocks,
        )
    }

    @Test
    fun chinese_book_title_marks_are_kept() {
        // 《》在中文裡是書名號，不是注音
        val doc = read("我昨天讀了《紅樓夢》和《こころ》。\n他說：《三國演義》比較好看。")
        assertEquals(listOf("我昨天讀了《紅樓夢》和《こころ》。", "他說：《三國演義》比較好看。"), doc.blocks)
    }

    @Test
    fun aozora_header_block_is_dropped() {
        val doc = read(
            """
            こころ
            夏目漱石

            -------------------------------------------------------
            【テキスト中に現れる記号について】

            《》：ルビ
            （例）私《わたくし》
            -------------------------------------------------------

            　私《わたくし》はその人を常に先生と呼んでいた。
            """.trimIndent(),
        )
        assertEquals(listOf("こころ", "夏目漱石", "私はその人を常に先生と呼んでいた。"), doc.blocks)
        // 一般文章裡的分隔線不受影響
        val plain = read("前半\n--------------------\n後半\n--------------------\n終わり")
        assertEquals(listOf("前半", "--------------------", "後半", "--------------------", "終わり"), plain.blocks)
    }

    @Test
    fun shift_jis_and_utf16_files_are_decoded() {
        val text = "吾輩は猫である。\r\n名前はまだ無い。どこで生れたかとんと見当がつかぬ。\r\n"
        val expected = listOf("吾輩は猫である。", "名前はまだ無い。どこで生れたかとんと見当がつかぬ。")
        assertEquals(expected, read(text, Charset.forName("Shift_JIS")).blocks)
        assertEquals(expected, read("\uFEFF" + text, Charsets.UTF_16LE).blocks)
        assertEquals(expected, read("\uFEFF" + text, Charsets.UTF_8).blocks)
    }

    @Test
    fun reading_is_deterministic_and_closes_the_stream() {
        var opened = 0
        var closed = 0
        val bytes = "一行目\n二行目\n".toByteArray()
        val open = {
            opened++
            object : InputStream() {
                private val inner = bytes.inputStream()
                override fun read(): Int = inner.read()
                override fun close() {
                    closed++
                }
            }
        }
        val a = DocReader.read(DocFormat.TXT, open)
        val b = DocReader.read(DocFormat.TXT, open)
        assertEquals(a.blocks, b.blocks)
        assertEquals(2, opened)
        assertEquals(2, closed)
    }

    @Test
    fun empty_file_throws_readable_error() {
        for (empty in listOf("", "\n\n　\n", "［＃改ページ］\n")) {
            val e = assertThrows(DocException::class.java) { read(empty) }
            assertTrue(e.message!!, e.message!!.contains("沒有"))
        }
    }

    @Test
    fun write_translated_and_bilingual() {
        val blocks = listOf("第一章", "吾輩は猫である。", "名前はまだ無い。", "「……」")
        val translations = listOf("第一章", "我是貓。", null, "  ")
        assertEquals(
            "第一章\n\n我是貓。\n\n名前はまだ無い。\n\n「……」\n\n",
            write(blocks, translations, DocOutput.TRANSLATED).toString(Charsets.UTF_8),
        )
        // 對照：原文一行、譯文一行；沒有譯文的只留原文
        assertEquals(
            "第一章\n第一章\n\n吾輩は猫である。\n我是貓。\n\n名前はまだ無い。\n\n「……」\n\n",
            write(blocks, translations, DocOutput.BILINGUAL).toString(Charsets.UTF_8),
        )
        // 寫出來的檔再讀回來，段落還是一段一段的
        val again = DocReader.read(DocFormat.TXT) { write(blocks, translations, DocOutput.TRANSLATED).inputStream() }
        assertEquals(listOf("第一章", "我是貓。", "名前はまだ無い。", "「……」"), again.blocks)
    }

    @Test
    fun targets_per_source_format() {
        assertEquals(listOf(DocFormat.TXT, DocFormat.DOCX), DocWriter.targets(DocFormat.TXT))
        assertEquals(listOf(DocFormat.EPUB, DocFormat.TXT), DocWriter.targets(DocFormat.EPUB))
        assertEquals(listOf(DocFormat.DOCX, DocFormat.TXT), DocWriter.targets(DocFormat.DOCX))
        assertEquals(listOf(DocFormat.DOCX, DocFormat.TXT), DocWriter.targets(DocFormat.PDF))
    }

    @Test
    fun write_rejects_unsupported_target_and_mismatched_sizes() {
        assertThrows(DocException::class.java) { write(listOf("a"), listOf("b"), DocOutput.TRANSLATED, DocFormat.EPUB) }
        assertThrows(DocException::class.java) { write(listOf("a"), listOf("b"), DocOutput.TRANSLATED, DocFormat.PDF) }
        assertThrows(DocException::class.java) { write(listOf("a", "b"), listOf("x"), DocOutput.TRANSLATED) }
    }
}
