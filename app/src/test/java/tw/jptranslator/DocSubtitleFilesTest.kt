package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.doc.DocException
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.SubtitleFiles
import java.nio.charset.Charset

/** 讀別人做好的字幕檔（SRT、VTT、ASS）和猜文字檔的編碼。 */
class DocSubtitleFilesTest {

    private fun texts(lines: List<SubtitleFiles.Line>) = lines.map { it.text }
    private fun times(lines: List<SubtitleFiles.Line>) = lines.map { it.startMs to it.endMs }

    // ---------- 認檔案 ----------

    @Test
    fun supports_subtitle_extensions_only() {
        assertTrue(SubtitleFiles.supports("第1話.srt"))
        assertTrue(SubtitleFiles.supports("movie.ja.VTT"))
        assertTrue(SubtitleFiles.supports("/storage/emulated/0/Movies/a.ass"))
        assertTrue(SubtitleFiles.supports("a.ssa"))
        assertFalse(SubtitleFiles.supports("a.txt"))
        assertFalse(SubtitleFiles.supports("srt"))
        assertFalse(SubtitleFiles.supports("a.srt.bak"))
    }

    @Test
    fun doc_format_from_name_or_mime() {
        assertEquals(DocFormat.TXT, DocFormat.of("小說.TXT"))
        assertEquals(DocFormat.EPUB, DocFormat.of("book.epub"))
        assertEquals(DocFormat.DOCX, DocFormat.of("報告.docx"))
        assertEquals(DocFormat.PDF, DocFormat.of("a.b.pdf"))
        assertEquals(DocFormat.PDF, DocFormat.of("download", "application/pdf"))
        assertEquals(DocFormat.EPUB, DocFormat.of("12345", "application/epub+zip"))
        assertEquals(DocFormat.TXT, DocFormat.of("README", "text/plain; charset=utf-8"))
        assertEquals(
            DocFormat.DOCX,
            DocFormat.of("document", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        )
        // 舊版 Word 不支援，就算 MIME 被報成 docx 也一樣
        assertNull(DocFormat.of("old.doc"))
        assertNull(DocFormat.of("old.doc", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
        assertNull(DocFormat.of("old", "application/msword"))
        assertNull(DocFormat.of("photo.jpg", "image/jpeg"))
        assertNull(DocFormat.of("noext"))
        // 字幕檔不是文件
        assertNull(DocFormat.of("movie.srt", "text/plain"))
        assertEquals(listOf("txt", "epub", "docx", "pdf"), DocFormat.entries.map { it.ext })
    }

    // ---------- SRT ----------

    @Test
    fun srt_multi_line_cues_and_tags() {
        val srt = "\uFEFF1\r\n00:00:01,000 --> 00:00:03,500\r\n<i>おはよう</i>\r\n{\\an8}<font color=\"#ffff00\">今日は</font>いい天気\r\n\r\n" +
            "2\r\n00:01:02,345 --> 00:01:04,000\r\n- <b>誰だ？</b>\r\n- 1 < 2 &amp; 3 > 2\r\n\r\n"
        val lines = SubtitleFiles.parse("a.srt", srt)
        assertEquals(listOf("おはよう\n今日はいい天気", "- 誰だ？\n- 1 < 2 & 3 > 2"), texts(lines))
        assertEquals(listOf(1000L to 3500L, 62_345L to 64_000L), times(lines))
    }

    @Test
    fun srt_sorted_by_start_time_and_empty_cues_dropped() {
        val srt = """
            1
            00:00:10,000 --> 00:00:12,000
            second

            2
            00:00:01,000 --> 00:00:02,000
            first

            3
            00:00:20,000 --> 00:00:21,000
            <i></i>

            4
            01:00:00,5 --> 01:00:01,000
            last
        """.trimIndent()
        val lines = SubtitleFiles.parse("a.srt", srt)
        assertEquals(listOf("first", "second", "last"), texts(lines))
        assertEquals(3_600_500L, lines.last().startMs)
    }

    @Test
    fun srt_missing_blank_line_between_cues() {
        // 兩句之間漏了空行：「2」是下一句的序號，不是台詞
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nline one\n2\n00:00:03,000 --> 00:00:04,000\nline two\n"
        assertEquals(listOf("line one", "line two"), texts(SubtitleFiles.parse("a.srt", srt)))
        // 台詞本身就只有一個數字時不能丟
        val number = "1\n00:00:01,000 --> 00:00:02,000\n42\n\n2\n00:00:03,000 --> 00:00:04,000\nok\n"
        assertEquals(listOf("42", "ok"), texts(SubtitleFiles.parse("a.srt", number)))
    }

    @Test
    fun srt_end_before_start_is_fixed() {
        val lines = SubtitleFiles.parse("a.srt", "1\n00:00:05,000 --> 00:00:04,000\nhi\n")
        assertEquals(5000L, lines[0].startMs)
        assertTrue(lines[0].endMs > lines[0].startMs)
    }

    // ---------- VTT ----------

    @Test
    fun vtt_header_notes_styles_and_cue_settings() {
        val vtt = """
            WEBVTT - 第1話
            Kind: captions
            Language: ja

            NOTE
            這一段是註解
            00:00:00.000 --> 00:00:09.000
            所以這也不是字幕

            STYLE
            ::cue { color: yellow }

            intro
            00:01.500 --> 00:03.000 align:start position:10%,line-left
            <v 田中>こんにちは</v>

            00:00:04.000 --> 00:00:06.000 line:0
            <c.yellow>二行目の</c><00:00:05.000>字幕
            <ruby>漢字<rt>かんじ</rt></ruby>を読む&nbsp;&lt;了&gt;
        """.trimIndent()
        val lines = SubtitleFiles.parse("a.vtt", vtt)
        assertEquals(listOf("こんにちは", "二行目の字幕\n漢字を読む <了>"), texts(lines))
        assertEquals(listOf(1500L to 3000L, 4000L to 6000L), times(lines))
    }

    // ---------- ASS／SSA ----------

    @Test
    fun ass_dialogue_override_tags_and_commas() {
        val ass = """
            [Script Info]
            Title: テスト
            ScriptType: v4.00+

            [V4+ Styles]
            Format: Name, Fontname, Fontsize
            Style: Default,Arial,20

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Comment: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,これは註解
            Dialogue: 0,0:00:05.50,0:00:07.00,Default,,0,0,0,,{\an8\fs30}上の行\N{\i1}下の行{\i0}
            Dialogue: 0,0:00:01.00,0:00:03.25,Default,,0,0,0,,はい, そうです, たぶん
            Dialogue: 1,0:00:01.00,0:00:03.25,Default,,0,0,0,,はい, そうです, たぶん
            Dialogue: 0,1:02:03.04,1:02:04.00,Default,,0,0,0,,{\p1}m 0 0 l 100 0 100 100 0 100{\p0}
            Dialogue: 0,0:00:08.00,0:00:09.00,Default,,0,0,0,,{\pos(10,20)}看板{\p1}m 0 0 l 1 1{\p0}の文字\h!
        """.trimIndent()
        val lines = SubtitleFiles.parse("a.ass", ass)
        // 依時間排序；疊兩層的同一句只留一筆；向量繪圖不是台詞
        assertEquals(listOf("はい, そうです, たぶん", "上の行\n下の行", "看板の文字 !"), texts(lines))
        assertEquals(listOf(1000L to 3250L, 5500L to 7000L, 8000L to 9000L), times(lines))
    }

    @Test
    fun ssa_custom_format_order() {
        val ssa = """
            [Events]
            Format: Marked, End, Start, Style, Text
            Dialogue: Marked=0,0:00:04.00,0:00:02.00,Default,a, b
        """.trimIndent()
        val lines = SubtitleFiles.parse("a.ssa", ssa)
        assertEquals(listOf("a, b"), texts(lines))
        assertEquals(listOf(2000L to 4000L), times(lines))
    }

    @Test
    fun content_wins_over_wrong_extension() {
        val ass = "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\b1}やあ"
        assertEquals(listOf("やあ"), texts(SubtitleFiles.parse("wrong.srt", ass)))
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nhello\n"
        assertEquals(listOf("hello"), texts(SubtitleFiles.parse("wrong.vtt", srt)))
    }

    // ---------- 壞掉的 ----------

    @Test
    fun bad_input_throws_readable_error() {
        for (bad in listOf("", "   \n\n", "これは字幕ではありません。\nただの文章です。", "1\n00:00:01 -> nope\ntext\n", "[Events]\nDialogue: broken")) {
            val e = assertThrows(DocException::class.java) { SubtitleFiles.parse("a.srt", bad) }
            assertTrue(e.message!!, e.message!!.contains("字幕"))
        }
        assertThrows(DocException::class.java) { SubtitleFiles.parse("a.ass", "[Script Info]\nTitle: x\n") }
    }

    // ---------- 編碼 ----------

    private val japanese = "1\r\n00:00:01,000 --> 00:00:02,000\r\n吾輩は猫である。名前はまだ無い。\r\n\r\n" +
        "2\r\n00:00:03,000 --> 00:00:04,000\r\nどこで生れたかとんと見当がつかぬ。\r\n"
    private val traditional = "第一章\n這是一個測試用的繁體中文檔案，其中有很多常見的字，用來確認編碼的判斷沒有問題。\n「你好嗎？」他問。\n"
    private val simplified = "第一章\n这是一个测试用的简体中文文件，里面有很多常见的字，用来确认编码的判断没有问题。\n“你好吗？”他问。\n"

    @Test
    fun decode_utf8_with_and_without_bom() {
        assertEquals(japanese, SubtitleFiles.decode(japanese.toByteArray(Charsets.UTF_8)))
        assertEquals(japanese, SubtitleFiles.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + japanese.toByteArray(Charsets.UTF_8)))
        assertEquals("plain ascii\n", SubtitleFiles.decode("plain ascii\n".toByteArray(Charsets.US_ASCII)))
        assertEquals("", SubtitleFiles.decode(ByteArray(0)))
    }

    @Test
    fun decode_utf16_with_and_without_bom() {
        val le = japanese.toByteArray(Charsets.UTF_16LE)
        val be = japanese.toByteArray(Charsets.UTF_16BE)
        assertEquals(japanese, SubtitleFiles.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + le))
        assertEquals(japanese, SubtitleFiles.decode(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + be))
        // 沒有 BOM：靠英數字、換行的高位元組是 0 看出來
        assertEquals(japanese, SubtitleFiles.decode(le))
        assertEquals(japanese, SubtitleFiles.decode(be))
    }

    @Test
    fun decode_shift_jis() {
        val bytes = japanese.toByteArray(Charset.forName("Shift_JIS"))
        assertEquals(japanese, SubtitleFiles.decode(bytes))
        assertEquals(2, SubtitleFiles.parse("a.srt", SubtitleFiles.decode(bytes)).size)
        // 半形片假名也是 Shift_JIS 常見的內容
        val halfWidth = "ﾃｽﾄです。これはテストの字幕ファイルです。\n"
        assertEquals(halfWidth, SubtitleFiles.decode(halfWidth.toByteArray(Charset.forName("windows-31j"))))
    }

    @Test
    fun decode_euc_jp() {
        assertEquals(japanese, SubtitleFiles.decode(japanese.toByteArray(Charset.forName("EUC-JP"))))
    }

    @Test
    fun decode_big5_and_gbk() {
        assertEquals(traditional, SubtitleFiles.decode(traditional.toByteArray(Charset.forName("Big5"))))
        assertEquals(simplified, SubtitleFiles.decode(simplified.toByteArray(Charset.forName("GBK"))))
    }

    @Test
    fun decode_never_throws_on_garbage() {
        val garbage = ByteArray(2000) { (it * 37 + 11).toByte() }
        assertEquals(SubtitleFiles.decode(garbage), SubtitleFiles.decode(garbage))
        // 幾乎都是 UTF-8、尾巴被截斷半個字：還是當 UTF-8 讀
        val cut = (japanese + japanese).toByteArray(Charsets.UTF_8).let { it.copyOf(it.size - 4) + byteArrayOf(0xE3.toByte(), 0x81.toByte()) }
        assertTrue(SubtitleFiles.decode(cut).startsWith(japanese))
    }
}
