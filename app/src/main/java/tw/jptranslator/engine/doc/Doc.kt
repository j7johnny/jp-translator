package tw.jptranslator.engine.doc

import java.io.InputStream
import java.io.OutputStream

// 文件翻譯的進出口：把檔案讀成一段一段的文字（DocReader），翻完再寫回去（DocWriter）。
// 除了 PDF（PdfDoc.kt、PdfSupport）以外都不依賴 Android，可以直接在電腦上做單元測試。

/** 給使用者看的錯誤（message 是白話的繁體中文，可以直接顯示）。 */
class DocException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class DocFormat(val ext: String, val label: String) {
    TXT("txt", "純文字"), EPUB("epub", "EPUB"), DOCX("docx", "Word"), PDF("pdf", "PDF");

    companion object {
        private const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

        /** 從檔名（副檔名）或 MIME 判斷；認不得回 null。舊的 .doc 不支援（回 null）。 */
        fun of(fileName: String, mime: String? = null): DocFormat? {
            val name = fileName.substringAfterLast('/').trim().lowercase()
            val ext = if ('.' in name) name.substringAfterLast('.') else ""
            when (ext) {
                "txt", "text" -> return TXT
                "epub" -> return EPUB
                "docx" -> return DOCX
                "pdf" -> return PDF
                // 舊版 Word 是另一種二進位格式，讀不了；有些檔案管理員會把它的 MIME 報成 docx，所以先擋掉
                "doc", "dot", "rtf", "odt" -> return null
            }
            // 字幕檔的 MIME 常常是 text/plain，但那不是文件（由 SubtitleFiles 處理）
            if (SubtitleFiles.supports(name)) return null
            return when (mime?.substringBefore(';')?.trim()?.lowercase()) {
                "text/plain" -> TXT
                "application/epub+zip" -> EPUB
                MIME_DOCX -> DOCX
                "application/pdf", "application/x-pdf" -> PDF
                else -> null
            }
        }
    }
}

/** 讀出來的文件：[blocks] 是一段一段的文字（翻譯的單位），順序就是閱讀順序；沒有空白段。 */
class DocText(val blocks: List<String>, val title: String? = null)

object DocReader {
    /**
     * [open] 每次呼叫都給一條新的、從頭開始的串流（讀 zip、重讀時要用）；這裡負責關掉。
     * 讀不出來、裡面沒有文字（例如掃描的 PDF）、有密碼保護 → 丟 [DocException]。
     * 一定要是決定性的：同一個檔每次讀出來的 blocks 完全一樣（[DocWriter] 靠段落的順序對回去）。
     */
    fun read(format: DocFormat, open: () -> InputStream): DocText = guarded("這個檔案讀不出來，可能已經損壞。") {
        val doc = when (format) {
            DocFormat.TXT -> TxtDoc.read(open)
            DocFormat.EPUB -> EpubDoc.read(open)
            DocFormat.DOCX -> DocxDoc.read(open)
            DocFormat.PDF -> PdfDoc.read(open)
        }
        if (doc.blocks.isEmpty()) throw DocException("這個檔案裡沒有可以翻譯的文字。")
        doc
    }
}

enum class DocOutput { TRANSLATED, BILINGUAL }   // 只有譯文／原文和譯文對照（原文一段、譯文一段）

object DocWriter {
    /** 這種來源可以存成哪些格式（第一個是預設）：TXT→[TXT, DOCX]；EPUB→[EPUB, TXT]；DOCX→[DOCX, TXT]；PDF→[DOCX, TXT]。 */
    fun targets(source: DocFormat): List<DocFormat> = when (source) {
        DocFormat.TXT -> listOf(DocFormat.TXT, DocFormat.DOCX)
        DocFormat.EPUB -> listOf(DocFormat.EPUB, DocFormat.TXT)
        DocFormat.DOCX -> listOf(DocFormat.DOCX, DocFormat.TXT)
        // PDF 的版面是固定的，譯文長度一變就塞不回去，所以只能另存成可以重新排版的格式
        DocFormat.PDF -> listOf(DocFormat.DOCX, DocFormat.TXT)
    }

    /**
     * 把譯文寫成 [target] 格式（寫完不會關 [out]，由呼叫的人關）。
     * [blocks]、[translations] 和 [DocReader.read] 給的 blocks 一樣長、順序一樣；
     * translations[i] 是 null 或空白 = 這一段沒有譯文，保留原文。
     * target == source 且是 EPUB／DOCX：在原檔上把每一段換成譯文（或在原文後面加一段譯文），版面、圖片、樣式都留著——
     *   這時會用 [open] 重讀原檔，並用和 [DocReader] 完全一樣的走法找到第 i 段。
     * 其他情況（TXT、或 PDF／TXT 存成 DOCX）：從 blocks 產生一個簡單的新檔，不需要 [open]。
     */
    fun write(
        source: DocFormat, target: DocFormat, open: () -> InputStream,
        blocks: List<String>, translations: List<String?>, output: DocOutput, out: OutputStream,
    ) = guarded("沒辦法把譯文存成檔案。") {
        if (target !in targets(source)) throw DocException("${source.label}檔不能存成${target.label}。")
        if (blocks.size != translations.size) throw DocException("譯文和原文的段落數對不起來，請重新翻譯一次。")
        when {
            target == DocFormat.EPUB -> EpubDoc.write(open, blocks.size, translations, output, out)
            target == DocFormat.DOCX && source == DocFormat.DOCX -> DocxDoc.write(open, blocks.size, translations, output, out)
            target == DocFormat.DOCX -> DocxDoc.writeNew(blocks, translations, output, out)
            else -> TxtDoc.write(blocks, translations, output, out)
        }
        out.flush()
    }
}

/** 這一段實際要用的譯文：沒有譯文（null、空白）回 null。 */
internal fun List<String?>.translationAt(i: Int): String? = getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() }

/**
 * 使用者手機裡的檔案什麼樣子都有：不管裡面壞成怎樣，往外只丟 [DocException]。
 * 記憶體不夠也算在內（檔案太大），其他的 Error 照舊往外丟。
 */
internal inline fun <T> guarded(fallback: String, block: () -> T): T = try {
    block()
} catch (e: DocException) {
    throw e
} catch (e: InterruptedException) {
    throw e // 被取消不是檔案的問題
} catch (e: java.io.InterruptedIOException) {
    throw e
} catch (e: kotlin.coroutines.cancellation.CancellationException) {
    throw e
} catch (e: OutOfMemoryError) {
    throw DocException("這個檔案太大了，手機的記憶體不夠處理。", e)
} catch (e: StackOverflowError) {
    throw DocException(fallback, e)
} catch (e: Exception) {
    throw DocException(fallback, e)
}
