package tw.jptranslator.engine.video

import tw.jptranslator.core.Lang
import tw.jptranslator.engine.doc.DocException
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.DocOutput
import tw.jptranslator.engine.doc.DocReader
import tw.jptranslator.engine.doc.DocWriter
import tw.jptranslator.engine.doc.SubtitleFiles
import java.io.InputStream

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 字幕檔、文件怎麼變成工作裡的「一句一句」，以及翻完怎麼變回檔案。
 *
 * 讀檔和寫檔本身在 engine/doc；這裡只管和工作之間的對應：
 * 字幕檔一筆就是一句（時間照原檔）；文件一段是一句，太長的段落拆成幾句翻（每句記得自己是第幾段），存檔時再接回去。
 */
object JobImport {
    /** 文件的一句最長幾個字：再長，小模型容易漏翻後半段，也塞不進幾句一起翻的那一組。 */
    const val MAX_PIECE = 150

    private const val SENTENCE_END = "。．｡！？!?"
    private const val CLAUSE_END = "、，､；;…‥"
    private const val CLOSERS = "」』）)】〕］]》〉”’\""

    /**
     * 把檔案讀成一句一句。讀不出來、格式不認得會丟 [DocException]（訊息可以直接給使用者看）。
     * [open] 每次呼叫給一條新的串流。
     */
    fun read(kind: JobKind, fileName: String, from: Lang, open: () -> InputStream): List<RecognizedSegment> = when (kind) {
        JobKind.SUBTITLE -> {
            if (!SubtitleFiles.supports(fileName)) throw DocException("這不是認得的字幕檔（支援 .srt、.vtt、.ass）。")
            val text = SubtitleFiles.decode(open().use { it.readBytes() })
            subtitles(SubtitleFiles.parse(fileName, text), from)
        }
        JobKind.DOCUMENT -> {
            val format = DocFormat.of(fileName) ?: throw DocException("這種檔案還不支援（支援 txt、epub、Word 的 .docx、PDF）。")
            document(DocReader.read(format, open).blocks, from)
        }
        else -> error("這種工作不是從檔案讀文字的")
    }

    /** 字幕檔：一筆一句。有好幾行的接成一行再翻（翻譯模型看到換行會當成兩句）。 */
    fun subtitles(lines: List<SubtitleFiles.Line>, from: Lang): List<RecognizedSegment> =
        lines.mapNotNull { l ->
            val text = l.text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(if (from == Lang.JA || from == Lang.ZH) "" else " ")
            if (text.none { it.isLetterOrDigit() }) null else RecognizedSegment(l.startMs, l.endMs, text, from.code)
        }.ifEmpty { throw DocException("這個字幕檔裡沒有可以翻的字。") }

    /**
     * 文件：一段一句，太長的拆開。沒有時間，[RecognizedSegment.startMs] 放的是順序（一句佔 1 毫秒），
     * 這樣「幾句一起翻」「拿前幾句當上下文」那些看時間的規則照樣能用。
     */
    fun document(blocks: List<String>, from: Lang): List<RecognizedSegment> {
        val out = ArrayList<RecognizedSegment>()
        blocks.forEachIndexed { b, block ->
            for (piece in split(block)) {
                out += RecognizedSegment(out.size.toLong(), out.size + 1L, piece, from.code, block = b)
            }
        }
        if (out.isEmpty()) throw DocException("這個檔案裡沒有可以翻的字。")
        return out
    }

    /**
     * 太長的段落在句號拆開（還是太長就在逗號拆，再不行硬切）。拆出來的幾段接起來和原本一模一樣，一個字都不少。
     */
    fun split(text: String, max: Int = MAX_PIECE): List<String> {
        if (text.length <= max) return listOf(text)
        val sentences = cut(text, SENTENCE_END).flatMap { s -> if (s.length <= max) listOf(s) else cut(s, CLAUSE_END) }
            .flatMap { s -> if (s.length <= max) listOf(s) else s.chunked(max) }
        // 短句湊在一起，不超過上限就不拆
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (s in sentences) {
            if (current.isNotEmpty() && current.length + s.length > max) {
                out += current.toString()
                current.clear()
            }
            current.append(s)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    /** 在 [marks] 的後面切開；後面跟著的下引號、括號留在前一句。 */
    private fun cut(text: String, marks: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < text.length) {
            if (text[i] in marks) {
                var end = i + 1
                while (end < text.length && (text[end] in marks || text[end] in CLOSERS)) end++
                out += text.substring(start, end)
                start = end
                i = end
            } else {
                i++
            }
        }
        if (start < text.length) out += text.substring(start)
        return out
    }

    /** 翻完的文件：每一段的原文和譯文（照原檔的順序）。一段裡有幾句沒翻成功，那幾句用原文頂替；整段都沒有譯文是 null。 */
    class Blocks(val sources: List<String>, val translations: List<String?>)

    fun blocks(cues: List<SubtitleCue>): Blocks {
        val sources = ArrayList<String>()
        val translations = ArrayList<String?>()
        var i = 0
        while (i < cues.size) {
            var j = i
            while (j + 1 < cues.size && cues[j + 1].block == cues[i].block && cues[i].block >= 0) j++
            val group = cues.subList(i, j + 1)
            sources += group.joinToString("") { it.source }
            translations += if (group.all { it.translation.isBlank() }) null else group.joinToString("") { it.translation.ifBlank { it.source } }
            i = j + 1
        }
        return Blocks(sources, translations)
    }

    /** 文件要存成哪一種格式：選項指定的（要是這種來源能存的），不然用預設的。 */
    fun target(source: DocFormat, wanted: String?): DocFormat {
        val can = DocWriter.targets(source)
        return can.firstOrNull { it.name == wanted } ?: can.first()
    }

    /** 文件的輸出方式：只有譯文，或原文、譯文對照。 */
    fun output(mode: SrtMode): DocOutput = if (mode == SrtMode.ZH_ONLY) DocOutput.TRANSLATED else DocOutput.BILINGUAL

    /** 翻好的文件叫什麼：「小說.zh-TW.epub」「小說.對照.docx」。和原檔放在一起也不會撞名。 */
    fun docFileName(displayName: String, target: DocFormat, output: DocOutput, to: Lang): String {
        val tag = if (output == DocOutput.BILINGUAL) "對照" else if (to == Lang.JA) "ja" else "zh-TW"
        return SubtitlePaths.withSuffix(SubtitlePaths.baseName(displayName), ".$tag.${target.ext}")
    }

    /**
     * 字幕檔翻好的檔名用的底：去掉副檔名和原本的語言標記（「第1話.ja.srt」→「第1話」），再加上譯文的語言——
     * 存在原檔旁邊才不會蓋掉它，播放器也認得（「第1話.zh-TW.srt」）。
     */
    fun subtitleBase(displayName: String, to: Lang): String {
        val base = SubtitlePaths.baseName(displayName)
        val stem = LANG_TAG.replace(base, "").ifBlank { base }
        return stem + "." + if (to == Lang.JA) "ja" else "zh-TW"
    }

    private val LANG_TAG = Regex("""[._\-](ja|jp|jpn|japanese|日文|日本語|zh|zh-tw|zh-cn|chs|cht|chi|中文|繁體|简体)$""", RegexOption.IGNORE_CASE)

    /** 副檔名對應的檔案類型（存到共用儲存空間、用別的 App 開啟時要給）。 */
    fun mime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "srt" -> SubtitlePaths.MIME_SRT
        "txt" -> "text/plain"
        "epub" -> "application/epub+zip"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }
}

/** 錄音的逐字稿（文字檔）。 */
object TranscriptWriter {
    /**
     * 一句一段：前面是時間，下面是內容。[mode] 決定放什麼：只有譯文、只有原文，或兩個都放（上面那個先）。
     */
    fun render(cues: List<SubtitleCue>, mode: SrtMode): String = buildString {
        for (cue in cues) {
            val lines = when (mode) {
                SrtMode.ZH_ONLY -> listOf(cue.display)
                SrtMode.SOURCE_ONLY -> listOf(cue.source)
                SrtMode.SOURCE_FIRST, SrtMode.TWO_FILES -> listOf(cue.source, cue.translation)
                SrtMode.BILINGUAL -> listOf(cue.translation, cue.source)
            }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().ifEmpty { listOf(cue.source) }
            append('[').append(clock(cue.startMs)).append("]\n")
            lines.forEach { append(it).append('\n') }
            append('\n')
        }
    }

    /** 83000 → 「01:23」；超過一小時「1:01:23」。 */
    fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
    }

    fun file(displayName: String, cues: List<SubtitleCue>, mode: SrtMode): SrtFile {
        val kind = when (mode) {
            SrtMode.ZH_ONLY -> SubtitleKind.ZH
            SrtMode.SOURCE_ONLY -> SubtitleKind.SOURCE
            else -> SubtitleKind.BILINGUAL
        }
        return SrtFile(kind, SubtitlePaths.withSuffix(SubtitlePaths.baseName(displayName), ".逐字稿.txt"), render(cues, mode), "逐字稿・${mode.label}")
    }
}
