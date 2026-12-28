package tw.jptranslator.engine.doc

import java.io.InputStream
import java.io.OutputStream

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 純文字檔（主要是日文的網路小說、青空文庫）。 */
internal object TxtDoc {
    /** 第一行夠短才當成標題。 */
    private const val MAX_TITLE_CHARS = 40

    fun read(open: () -> InputStream): DocText {
        val bytes = open().use { DocIo.readLimited(it) }
        return parse(SubtitleFiles.decode(bytes))
    }

    /**
     * 一行就是一段：日文小說習慣一段寫成一行，段落之間有時多空一行。
     * （每行固定寬度硬換行的文字檔會被切得比較碎，但句子的順序不會亂。）
     */
    fun parse(text: String): DocText {
        val blocks = ArrayList<String>()
        val japanese = looksJapanese(text)
        for (raw in stripAozoraHeader(text.removePrefix("\uFEFF").split("\r\n", "\n", "\r"))) {
            // 開頭的全形空白是段落的縮排，不是內容
            val line = stripMarkup(raw, japanese).trim { it.isWhitespace() || it == '\u3000' || it == '\uFEFF' }
            if (line.isNotEmpty()) blocks += line
        }
        val title = blocks.firstOrNull()?.takeIf { it.length <= MAX_TITLE_CHARS }
        return DocText(blocks, title)
    }

    private val DASHES = Regex("""-{10,}""")

    /**
     * 青空文庫的檔案開頭有一塊夾在兩行「-------」中間的記號說明
     * （【テキスト中に現れる記号について】…），那不是內文。
     */
    private fun stripAozoraHeader(lines: List<String>): List<String> {
        val first = lines.indexOfFirst { DASHES.matches(it.trim()) }
        if (first < 0 || first > 20) return lines
        val second = (first + 1..minOf(lines.size - 1, first + 40)).firstOrNull { DASHES.matches(lines[it].trim()) } ?: return lines
        if (lines.subList(first, second).none { "記号について" in it }) return lines
        return lines.subList(0, first) + lines.subList(second + 1, lines.size)
    }

    /** 青空文庫的注記：`［＃ここから２字下げ］`、`［＃「××」に傍点］`。 */
    private val ANNOTATION = Regex("""［＃[^］\n]*］""")

    /** 有 `｜` 標出範圍的注音：`｜東京《とうきょう》`（網路小說也用半形的 `|`）。 */
    private val RUBY_MARKED = Regex("""[｜|]([^｜|《》\n]{1,40})《[^《》\n]{1,40}》""")

    /** カクヨム的強調記號：`《《強調》》`。 */
    private val EMPHASIS = Regex("""《《([^《》\n]+)》》""")

    /**
     * 是不是日文的文章：《》以外的地方有假名。
     * 中文的文章裡《》是書名號（《紅樓夢》、《こころ》），不能當成注音刪掉。
     */
    private fun looksJapanese(text: String): Boolean {
        var kana = 0
        var inBrackets = false
        for (i in 0 until minOf(text.length, 50_000)) {
            val c = text[i]
            if (c == '《') inBrackets = true else if (c == '》' || c == '\n') inBrackets = false
            if (!inBrackets && c in '\u3041'..'\u30FA' && ++kana >= 5) return true
        }
        return false
    }

    /**
     * 沒有 `｜` 的注音：`漢字《かんじ》`。只在日文的文章裡，括號裡全是假名、而且緊接在文字後面時才當成注音。
     */
    private val RUBY_PLAIN = Regex("""(?<=[\p{L}\p{N}々〆ヶ])《[\u3041-\u3096\u309D\u309E\u30A1-\u30FA\u30FC-\u30FE・\s]{1,40}》""")

    private fun stripMarkup(line: String, japanese: Boolean): String {
        if ('《' !in line && '［' !in line) return line
        var t = EMPHASIS.replace(line) { it.groupValues[1] }
        t = RUBY_MARKED.replace(t) { it.groupValues[1] }
        if (japanese) t = RUBY_PLAIN.replace(t, "")
        return ANNOTATION.replace(t, "")
    }

    /**
     * UTF-8（不加 BOM），段落之間空一行。
     * 對照：原文一行、譯文一行、再空一行；沒有譯文的段落只留原文。
     */
    fun write(blocks: List<String>, translations: List<String?>, output: DocOutput, out: OutputStream) {
        val writer = out.bufferedWriter(Charsets.UTF_8)
        for ((i, block) in blocks.withIndex()) {
            val translated = translations.translationAt(i)
            if (output == DocOutput.BILINGUAL && translated != null) writer.append(block).append('\n')
            writer.append(translated ?: block).append("\n\n")
        }
        writer.flush()
    }
}
