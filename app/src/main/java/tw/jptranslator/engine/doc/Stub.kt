package tw.jptranslator.engine.doc

// 暫時的空殼：讀檔寫檔的實作另外在寫，合進來時這個檔會整個換掉。

class DocException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class DocFormat(val ext: String, val label: String) {
    TXT("txt", "純文字"), EPUB("epub", "EPUB"), DOCX("docx", "Word"), PDF("pdf", "PDF");

    companion object {
        fun of(fileName: String, mime: String? = null): DocFormat? = entries.firstOrNull { fileName.endsWith("." + it.ext, ignoreCase = true) }
    }
}

class DocText(val blocks: List<String>, val title: String? = null)

object DocReader {
    fun read(format: DocFormat, open: () -> java.io.InputStream): DocText = throw DocException("還沒做好")
}

enum class DocOutput { TRANSLATED, BILINGUAL }

object DocWriter {
    fun targets(source: DocFormat): List<DocFormat> = when (source) {
        DocFormat.TXT -> listOf(DocFormat.TXT, DocFormat.DOCX)
        DocFormat.EPUB -> listOf(DocFormat.EPUB, DocFormat.TXT)
        DocFormat.DOCX -> listOf(DocFormat.DOCX, DocFormat.TXT)
        DocFormat.PDF -> listOf(DocFormat.DOCX, DocFormat.TXT)
    }

    fun write(
        source: DocFormat, target: DocFormat, open: () -> java.io.InputStream,
        blocks: List<String>, translations: List<String?>, output: DocOutput, out: java.io.OutputStream,
    ): Unit = throw DocException("還沒做好")
}

object SubtitleFiles {
    class Line(val startMs: Long, val endMs: Long, val text: String)

    fun supports(fileName: String): Boolean = listOf(".srt", ".vtt", ".ass", ".ssa").any { fileName.endsWith(it, ignoreCase = true) }
    fun decode(bytes: ByteArray): String = String(bytes, Charsets.UTF_8)
    fun parse(fileName: String, text: String): List<Line> = throw DocException("還沒做好")
}

object PdfSupport {
    fun init(context: android.content.Context) {}
}
