package tw.jptranslator.engine.doc

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.InputStream
import java.io.Writer

/**
 * PDF 文字抽取（pdfbox-android）開始用之前要做的準備。
 *
 * pdfbox 把字元對照表（glyphlist、日文／中文的 CMap……）放在 App 的 assets 裡，要有 Context 才讀得到。
 * 沒準備好的話，不只日文 PDF，任何 PDF 都讀不了，所以 App 啟動時（Application.onCreate）要呼叫一次 [init]。
 */
object PdfSupport {
    private const val PROBE = "/com/tom_roush/pdfbox/resources/glyphlist/glyphlist.txt"

    fun init(context: Context) {
        PDFBoxResourceLoader.init(context.applicationContext ?: context)
    }

    /**
     * 準備好了沒；還沒的話盡量自己補救。
     * 一定要在碰到 pdfbox 的其他類別「之前」檢查：對照表讀不到時 pdfbox 的類別會初始化失敗，
     * 之後整個 App 重開之前就算補呼叫 [init] 也救不回來。
     */
    internal fun ensureReady() {
        if (PDFBoxResourceLoader.isReady()) return
        // 忘了呼叫 init：試著自己找出 Application（Android 沒有公開的拿法，只能繞路；拿不到就算了）
        try {
            val app = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Context
            if (app != null) {
                init(app)
                return
            }
        } catch (e: Throwable) {
            // 不在 Android 上（單元測試），或是這個版本的系統不給用
        }
        // 電腦上跑測試時，對照表可以直接放在 classpath 裡
        if (PdfSupport::class.java.getResource(PROBE) == null) throw DocException("PDF 功能還沒準備好，請把 App 整個關掉再重新開啟試試看。")
    }
}

/** PDF：直接讀檔案裡內嵌的文字（不是把頁面當成圖片辨識），再把一行一行的字接回段落。 */
internal object PdfDoc {
    /** PDF 讀進記憶體的上限，超過的部分 pdfbox 會暫存到快取資料夾的檔案。 */
    private const val MAIN_MEMORY_BYTES = 48L * 1024 * 1024

    private const val NO_TEXT = "這個 PDF 裡沒有可以讀的文字（可能是掃描的圖片）。"
    private const val PROTECTED = "這個 PDF 有密碼保護，沒辦法讀取。請先用其他 App 解除密碼再試一次。"
    private const val BROKEN = "這個 PDF 讀不出來，檔案可能已經損壞。"

    fun read(open: () -> InputStream): DocText {
        PdfSupport.ensureReady()
        val lines = ArrayList<PdfLine>()
        var title: String? = null
        try {
            open().use { input ->
                PDDocument.load(input, MemoryUsageSetting.setupMixed(MAIN_MEMORY_BYTES)).use { document ->
                    title = try {
                        // 很多軟體會填「untitled」這種沒有意義的標題
                        document.documentInformation?.title?.trim()
                            ?.takeIf { t -> t.length in 1..100 && t.any { it.isLetterOrDigit() } && !t.equals("untitled", ignoreCase = true) }
                    } catch (e: Exception) {
                        null
                    }
                    val collector = Collector(lines)
                    val pages = document.numberOfPages
                    var failed = 0
                    var firstError: Exception? = null
                    for (page in 1..pages) {
                        if (Thread.interrupted()) throw InterruptedException()
                        // 一頁一頁抽：某一頁的字型壞了只跳過那一頁，不會整份都讀不了
                        try {
                            collector.startPage = page
                            collector.endPage = page
                            collector.writeText(document, NullWriter)
                        } catch (e: InvalidPasswordException) {
                            throw e
                        } catch (e: Exception) {
                            failed++
                            if (firstError == null) firstError = e
                            collector.abandonPage()
                        }
                    }
                    if (pages > 0 && failed == pages) throw DocException(BROKEN, firstError)
                }
            }
        } catch (e: InvalidPasswordException) {
            throw DocException(PROTECTED, e)
        } catch (e: LinkageError) {
            // pdfbox 的類別初始化失敗（對照表讀不到）
            throw DocException("PDF 功能沒有準備好，請把 App 整個關掉再重新開啟試試看。", e)
        } catch (e: java.io.IOException) {
            if (e is java.io.InterruptedIOException) throw e
            throw DocException(BROKEN, e)
        }

        val blocks = PdfParagraphs.build(lines)
        if (blocks.isEmpty()) throw DocException(NO_TEXT)
        // 有些 PDF 的字型沒附「字碼 → 文字」的對照表，抽出來全是方塊或亂碼，翻了也沒有意義
        var total = 0
        var bad = 0
        for (block in blocks) {
            for (c in block) {
                total++
                if (c == '\uFFFD' || c in '\uE000'..'\uF8FF' || (c < ' ' && c != '\n')) bad++
            }
            if (total > 20_000) break
        }
        if (bad * 2 > total) throw DocException("這個 PDF 的文字是用特殊方式編碼的，讀出來會是亂碼，沒辦法翻譯。")
        return DocText(blocks, title)
    }

    private object NullWriter : Writer() {
        override fun write(cbuf: CharArray, off: Int, len: Int) = Unit
        override fun flush() = Unit
        override fun close() = Unit
    }

    /**
     * 讓 pdfbox 把字排成行，我們只在它「寫出一行」的時候把那一行連同座標收下來；
     * 分段不用它的（它對縮排的判斷常常錯一行），交給 [PdfParagraphs]。
     *
     * 一頁排兩次的原因：pdfbox 有兩種排法，各有會出錯的 PDF。
     * - 照檔案裡的順序：絕大多數軟體產生的 PDF 本來就照閱讀順序寫，分兩欄的頁面也是先左欄再右欄，所以先用這個。
     * - 依位置由上到下、由左到右：順序亂寫的 PDF（簡報、排版軟體輸出的）要靠這個救，但分兩欄的頁面會被它左右混在一起。
     *   所以只有照順序排出來明顯是亂的（一直往回跳）才改用這個。
     * 直排的頁面兩種都處理不了，改用我們自己收的字（[PdfParagraphs.verticalLines]）。
     */
    private class Collector(private val sink: MutableList<PdfLine>) : PDFTextStripper() {
        private val glyphs = ArrayList<PdfGlyph>()
        private val pageLines = ArrayList<PdfLine>()
        private val text = StringBuilder()
        private var x0 = Float.NaN
        private var x1 = 0f
        private var y = 0f
        private var size = 0f

        /** 同一行裡後面的字反而在左邊的次數。 */
        private var backwards = 0

        private fun sizeOf(t: TextPosition): Float {
            val pt = t.fontSizeInPt
            return if (pt > 0.5f && pt < 500f) pt else (t.heightDir * 1.4f).coerceIn(1f, 500f)
        }

        override fun processTextPosition(t: TextPosition) {
            val unicode = t.unicode
            if (!unicode.isNullOrEmpty()) glyphs += PdfGlyph(unicode, t.xDirAdj, t.yDirAdj, sizeOf(t))
            super.processTextPosition(t)
        }

        override fun writePage() {
            try {
                if (PdfParagraphs.looksVertical(glyphs)) {
                    sink += PdfParagraphs.verticalLines(currentPageNo, glyphs)
                    return
                }
                sortByPosition = false
                super.writePage()
                flush()
                if (outOfOrder()) {
                    resetLines()
                    sortByPosition = true
                    super.writePage()
                    flush()
                }
                sink += pageLines
            } finally {
                abandonPage()
            }
        }

        /** 照檔案裡的順序排出來的行是不是亂的：往回跳的次數比「分欄、頁首頁尾」解釋得了的還多。 */
        private fun outOfOrder(): Boolean {
            var jumps = 0
            for (i in 1 until pageLines.size) {
                if (pageLines[i].y < pageLines[i - 1].y - 0.5f * pageLines[i].size) jumps++
            }
            return jumps > 3 || backwards > 1
        }

        private fun resetLines() {
            pageLines.clear()
            text.setLength(0)
            x0 = Float.NaN
            backwards = 0
        }

        /** 這一頁收到一半的東西不要了。 */
        fun abandonPage() {
            glyphs.clear()
            resetLines()
        }

        private fun flush() {
            if (text.isNotBlank() && !x0.isNaN()) pageLines += PdfLine(currentPageNo, text.toString(), x0, y, x1 - x0, size)
            text.setLength(0)
            x0 = Float.NaN
        }

        override fun writeString(string: String, positions: List<TextPosition>) {
            val first = positions.firstOrNull()
            if (first != null && !x0.isNaN()) {
                val left = first.xDirAdj
                if (left < x1 - 2 * size) backwards++
                // 同一行中間空了一大段（兩欄之間的空隙、用定位點對齊的欄位）：拆成兩截，各自有各自的位置
                if (left - x1 > 1.5f * size) flush()
            }
            for (t in positions) {
                val left = t.xDirAdj
                val right = left + t.widthDirAdj
                if (x0.isNaN()) {
                    x0 = left
                    x1 = right
                    y = t.yDirAdj
                    size = sizeOf(t)
                } else {
                    if (left < x0) x0 = left
                    if (right > x1) x1 = right
                    size = maxOf(size, sizeOf(t))
                }
            }
            text.append(string)
        }

        override fun writeString(string: String) = Unit

        override fun writeWordSeparator() {
            // 剛拆成兩截的話，開頭不用空白
            if (text.isNotEmpty()) text.append(' ')
        }

        override fun writeLineSeparator() = flush()
        override fun writeParagraphStart() = flush()
        override fun writeParagraphEnd() = flush()
        override fun writePageStart() = flush()
        override fun writePageEnd() = flush()
        override fun startArticle(isLtr: Boolean) = flush()
        override fun endArticle() = flush()
    }
}
