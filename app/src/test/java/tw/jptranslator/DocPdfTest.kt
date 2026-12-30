package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import tw.jptranslator.engine.doc.DocException
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.DocReader
import tw.jptranslator.engine.doc.PdfGlyph
import tw.jptranslator.engine.doc.PdfLine
import tw.jptranslator.engine.doc.PdfParagraphs
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URL
import java.net.URLClassLoader
import java.nio.file.Files

/**
 * PDF：把一行一行的字接回段落（[PdfParagraphs]，純邏輯），以及用 pdfbox-android 真的讀幾個小 PDF。
 *
 * pdfbox-android 會用到 android.graphics 的幾個類別，字元對照表又放在 AAR 的 assets 裡，
 * 一般的單元測試環境兩樣都沒有。「真的讀 PDF」的測試因此另外開一個類別載入器：
 * 裡面放現場編譯的 android 類別替身和 AAR 的 assets，不影響其他測試（見 [RealPdf]）。
 */
class DocPdfTest {

    // ---------- 行 → 段落 ----------

    /** 沒給長度時用字數估：英數字半個字寬，中日文一個字寬。 */
    private fun line(page: Int, text: String, x: Float, y: Float, size: Float = 10f, length: Float? = null) =
        PdfLine(page, text, x, y, length ?: text.sumOf { if (it.code < 0x2E80) 0.5 else 1.0 }.toFloat() * size, size)

    @Test
    fun latin_lines_are_joined_with_spaces_and_hyphenation_is_undone() {
        val blocks = PdfParagraphs.build(
            listOf(
                line(1, "Chapter 1", 50f, 100f),
                line(1, "The ferry left the harbor a little after dawn, and nobody on", 66f, 128f, length = 284f),
                line(1, "the pier bothered to wave. It was that kind of morning: grey, pa-", 50f, 142f, length = 300f),
                line(1, "tient, and entirely without ceremony.", 50f, 156f),
                line(1, "Mika counted the gulls instead. There were nine of them on", 66f, 170f, length = 284f),
                line(1, "page 1 of her notebook already.", 50f, 184f),
            ),
        )
        assertEquals(
            listOf(
                "Chapter 1",
                "The ferry left the harbor a little after dawn, and nobody on the pier bothered to wave. " +
                    "It was that kind of morning: grey, patient, and entirely without ceremony.",
                "Mika counted the gulls instead. There were nine of them on page 1 of her notebook already.",
            ),
            blocks,
        )
    }

    @Test
    fun japanese_lines_are_joined_without_spaces() {
        val blocks = PdfParagraphs.build(
            listOf(
                line(1, "　吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当が", 40f, 60f, length = 400f),
                line(1, "つかぬ。何でも薄暗いじめじめした所でニャーニャー泣いていた事だ", 40f, 76f, length = 400f),
                line(1, "けは記憶している。", 40f, 92f),
                // 沒有縮排，但上一行沒寫滿而且句子結束了 → 新的一段
                line(1, "吾輩はここで始めて人間というものを見た。それは書生であった。", 40f, 108f, length = 400f),
                // 上一行剛好在句號結束、而且寫滿了：還是同一段
                line(1, "この書生というのは時々我々を捕えて煮て食うという話である。し", 40f, 124f, length = 400f),
                line(1, "かし別段恐しいとも思わなかった。", 40f, 140f),
                line(1, "「これは何だ」", 40f, 156f),
                line(1, "「猫ですよ」と書生は答えた。", 40f, 172f),
            ),
        )
        assertEquals(
            listOf(
                "吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当がつかぬ。何でも薄暗いじめじめした所でニャーニャー泣いていた事だけは記憶している。",
                "吾輩はここで始めて人間というものを見た。それは書生であった。この書生というのは時々我々を捕えて煮て食うという話である。しかし別段恐しいとも思わなかった。",
                "「これは何だ」",
                "「猫ですよ」と書生は答えた。",
            ),
            blocks,
        )
    }

    @Test
    fun blank_line_gaps_separate_paragraphs() {
        val blocks = PdfParagraphs.build(
            listOf(
                line(1, "Alpha beta gamma delta epsilon zeta eta theta iota kappa lam", 50f, 100f, length = 300f),
                line(1, "mu nu xi omicron pi rho sigma tau upsilon phi chi psi omega a", 50f, 112f, length = 300f),
                line(1, "and that is the end of it", 50f, 124f, length = 297f),
                line(1, "Second paragraph starts here and runs to the very edge of it", 50f, 148f, length = 300f),
                line(1, "then stops.", 50f, 160f),
                line(1, "Third.", 50f, 184f),
            ),
        )
        assertEquals(
            listOf(
                "Alpha beta gamma delta epsilon zeta eta theta iota kappa lam mu nu xi omicron pi rho sigma tau upsilon phi chi psi omega a and that is the end of it",
                "Second paragraph starts here and runs to the very edge of it then stops.",
                "Third.",
            ),
            blocks,
        )
    }

    @Test
    fun running_headers_and_page_numbers_are_dropped_and_paragraphs_continue_across_pages() {
        val lines = ArrayList<PdfLine>()
        for (page in 1..4) {
            lines += line(page, "My Book Title", 50f, 30f, size = 8f)
            var y = 80f
            if (page > 1) {
                lines += line(page, "continues from the previous page without any indentation at", 50f, y, length = 300f)
                lines += line(page, "all and then ends here.", 50f, y + 14f)
                y += 28f
            }
            lines += line(page, "Paragraph $page starts with an indent and keeps going right up", 66f, y, length = 284f)
            lines += line(page, "to the bottom edge of the page where it has to be continued", 50f, y + 14f, length = 300f)
            lines += line(page, "- $page -", 190f, 560f, size = 8f)
        }
        val body = "starts with an indent and keeps going right up to the bottom edge of the page where it has to be continued"
        val tail = " continues from the previous page without any indentation at all and then ends here."
        assertEquals(
            listOf("Paragraph 1 $body$tail", "Paragraph 2 $body$tail", "Paragraph 3 $body$tail", "Paragraph 4 $body"),
            PdfParagraphs.build(lines),
        )
    }

    @Test
    fun page_break_after_a_finished_sentence_starts_a_new_block_when_there_are_no_indents() {
        val blocks = PdfParagraphs.build(
            listOf(
                line(1, "The first page ends exactly where its last sentence ends too.", 50f, 100f, length = 300f),
                line(2, "The second page starts a new thought.", 50f, 100f),
            ),
        )
        assertEquals(2, blocks.size)
    }

    @Test
    fun headings_ruby_and_spurious_spaces() {
        val blocks = PdfParagraphs.build(
            listOf(
                line(1, "第一章 旅立ち", 40f, 50f, size = 18f),
                // 注音：小字、只有假名，疊在下一行上面
                line(1, "たびだ", 100f, 74f, size = 5f),
                // 字距寬的 PDF 抽出來字和字之間會有空白
                line(1, "吾 輩 は 旅立った。 そして ABC 123 を見た。", 40f, 80f, length = 380f),
                line(1, "一つの数字だけの行", 40f, 96f),
            ),
        )
        assertEquals(listOf("第一章旅立ち", "吾輩は旅立った。そして ABC 123 を見た。一つの数字だけの行"), blocks)
    }

    @Test
    fun single_page_number_is_dropped_only_when_set_apart() {
        val body = listOf(
            line(1, "Shopping list for the weekend trip to the lake with everyone", 50f, 100f, length = 300f),
            line(1, "who said they would come along.", 50f, 114f),
        )
        // 和內文隔得遠的數字：頁碼
        assertEquals(1, PdfParagraphs.build(body + line(1, "12", 195f, 560f)).size)
        // 緊接在內文下面的數字：內文
        val kept = PdfParagraphs.build(body + line(1, "12", 50f, 128f))
        assertTrue(kept.toString(), kept.last().endsWith("12"))
    }

    /** 兩欄的頁面：左欄 x=40～220，右欄 x=250～430，每欄六行，兩段。 */
    private fun twoColumnPage(): Pair<List<PdfLine>, List<PdfLine>> {
        fun column(x: Float, texts: List<String>) = texts.mapIndexed { i, text ->
            // 每段最後一行短一點，其他都寫滿
            line(1, text, x, 100f + 14f * i, length = if (text.endsWith("end.")) 90f else 180f)
        }
        val left = column(40f, listOf("Left one starts", "and goes on", "to its end.", "Left two starts", "and goes on", "until the column"))
        val right = column(250f, listOf("runs out, then", "continues to its end.", "Right one starts", "and goes on", "and on", "to its end."))
        return left to right
    }

    private val twoColumnBlocks = listOf(
        "A Wide Title",
        "Left one starts and goes on to its end.",
        "Left two starts and goes on until the column runs out, then continues to its end.",
        "Right one starts and goes on and on to its end.",
    )

    @Test
    fun two_columns_are_read_one_after_the_other() {
        val (left, right) = twoColumnPage()
        val title = line(1, "A Wide Title", 40f, 60f, size = 18f, length = 300f)
        assertEquals(twoColumnBlocks, PdfParagraphs.build(listOf(title) + left + right))
    }

    @Test
    fun two_columns_interleaved_row_by_row_are_untangled() {
        // 依位置排序的結果：同一個高度的左欄、右欄輪流出現
        val (left, right) = twoColumnPage()
        val title = line(1, "A Wide Title", 40f, 60f, size = 18f, length = 300f)
        assertEquals(twoColumnBlocks, PdfParagraphs.build(listOf(title) + left.zip(right).flatMap { listOf(it.first, it.second) }))
    }

    @Test
    fun a_line_cut_in_two_by_a_wide_gap_is_put_back_together() {
        // 不是分欄的頁面：用定位點對齊的一行會被拆成兩截，要接回同一段
        val lines = listOf(
            line(1, "Name:", 40f, 100f, length = 30f),
            line(1, "Natsume Soseki", 140f, 100f, length = 70f),
        )
        assertEquals(listOf("Name: Natsume Soseki"), PdfParagraphs.build(lines))
    }

    @Test
    fun nothing_readable_gives_no_blocks() {
        assertEquals(emptyList<String>(), PdfParagraphs.build(emptyList()))
        assertEquals(emptyList<String>(), PdfParagraphs.build(listOf(line(1, "＊＊＊", 40f, 50f), line(1, "   ", 40f, 70f), line(1, "\u0000\uFFFD", 40f, 90f))))
    }

    // ---------- 直排 ----------

    /** 一欄由上往下的字。 */
    private fun column(text: String, x: Float, top: Float = 60f, size: Float = 12f) =
        text.mapIndexed { i, c -> PdfGlyph(c.toString(), x, top + i * size, size) }

    private fun verticalPage(): List<PdfGlyph> {
        val glyphs = ArrayList<PdfGlyph>()
        // 橫著寫的頁首
        "猫の本".forEachIndexed { i, c -> glyphs += PdfGlyph(c.toString(), 40f + i * 8f, 28f, 8f) }
        // 第一欄，中間夾著「吾輩」的注音
        val first = column("　吾輩は猫である。名前はまだ無い。", 300f)
        glyphs += first.take(3)
        glyphs += column("わがはい", 312f, top = 66f, size = 6f)
        glyphs += first.drop(3)
        // 第二欄：直排裡橫著擺的數字（縦中横）
        glyphs += column("平成", 278f)
        glyphs += PdfGlyph("1", 276f, 84f, 12f)
        glyphs += PdfGlyph("2", 282f, 84f, 12f)
        glyphs += column("年のことだ。", 278f, top = 96f)
        glyphs += column("「そうか」", 256f)
        // 頁碼
        glyphs += PdfGlyph("7", 200f, 571f, 8f)
        return glyphs
    }

    @Test
    fun vertical_page_is_detected_and_columns_are_rebuilt() {
        val glyphs = verticalPage()
        assertTrue(PdfParagraphs.looksVertical(glyphs))
        val lines = PdfParagraphs.verticalLines(3, glyphs)
        assertEquals(listOf("猫の本", "　吾輩は猫である。名前はまだ無い。", "平成12年のことだ。", "「そうか」", "7"), lines.map { it.text })
        assertEquals(listOf(false, true, true, true), lines.take(4).map { it.vertical })
        assertTrue(lines.all { it.page == 3 })
        assertEquals(
            listOf("猫の本", "吾輩は猫である。名前はまだ無い。平成12年のことだ。", "「そうか」"),
            PdfParagraphs.build(lines),
        )
    }

    @Test
    fun horizontal_page_is_not_mistaken_for_vertical() {
        val glyphs = ArrayList<PdfGlyph>()
        for (row in 0 until 5) "これは横書きのページです。".forEachIndexed { i, c -> glyphs += PdfGlyph(c.toString(), 40f + i * 10f, 60f + row * 16f, 10f) }
        assertFalse(PdfParagraphs.looksVertical(glyphs))
        assertFalse(PdfParagraphs.looksVertical(emptyList()))
    }

    // ---------- 沒準備好的時候 ----------

    @Test
    fun without_resources_reading_fails_with_a_readable_error() {
        // 這裡（一般的單元測試）沒有呼叫 PdfSupport.init，也沒有對照表：要好好地報錯，不能當掉
        val pdf = javaClass.getResourceAsStream("/doc/latin.pdf")!!.use { it.readBytes() }
        val e = assertThrows(DocException::class.java) { DocReader.read(DocFormat.PDF) { pdf.inputStream() } }
        assertTrue(e.message!!, e.message!!.contains("PDF"))
    }

    // ---------- 真的讀 PDF ----------

    @Test
    fun real_latin_pdf() {
        assertEquals(
            (1..3).flatMap { page ->
                listOf(
                    "Chapter $page",
                    "The ferry left the harbor a little after dawn, and nobody on the pier bothered to wave. " +
                        "It was that kind of morning: grey, patient, and entirely without ceremony.",
                    "Mika counted the gulls instead. There were nine of them on page $page of her notebook already.",
                )
            },
            RealPdf.read("latin.pdf"),
        )
    }

    @Test
    fun real_japanese_pdf_with_predefined_cmaps() {
        assertEquals(
            listOf(
                "吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当がつかぬ。何でも薄暗いじめじめした所でニャーニャー泣いていた事だけは記憶している。",
                "吾輩はここで始めて人間というものを見た。",
                "しかもあとで聞くとそれは書生という種族であったそうだ。",
            ),
            RealPdf.read("ja_cid.pdf"),
        )
    }

    @Test
    fun real_japanese_vertical_pdf() {
        assertEquals(
            listOf(
                "吾輩は猫である。名前はまだ無い。どこで生れたかとんと見当がつかぬ。何でも薄暗いじめじめした所でニャーニャー泣いていた事だけは記憶している。",
                "吾輩はここで始めて人間というものを見た。しかもあとで聞くとそれは書生という人間中で一番獰悪な種族であったそうだ。",
                "「これは何だ」",
                "と書生が言った。",
                "この書生というのは時々我々を捕えて煮て食うという話である。しかしその当時は何という考もなかったから別段恐しいとも思わなかった。",
                "ただ彼の掌に載せられてスーと持ち上げられた時何だかフワフワした感じがあったばかりである。",
            ),
            RealPdf.read("ja_vertical.pdf"),
        )
    }

    @Test
    fun real_two_column_pdf_in_reading_order_and_in_scrambled_order() {
        val expected = javaClass.getResourceAsStream("/doc/columns.expected.txt")!!.bufferedReader().readLines()
        assertEquals(31, expected.size)
        // 照閱讀順序寫的：左欄讀完才讀右欄，跨欄、跨頁的段落接得起來，頁首和頁碼不見
        assertEquals(expected, RealPdf.read("columns.pdf"))
        // 每一行寫進檔案的順序是亂的：靠位置排回來，結果要一樣
        assertEquals(expected, RealPdf.read("columns_shuffled.pdf"))
    }

    @Test
    fun real_password_protected_and_restricted_pdfs() {
        val e = RealPdf.failure("locked.pdf")
        assertTrue(e, e.contains("密碼"))
        // 不用密碼就能開、只是限制列印和複製的 PDF：照常讀
        assertEquals(9, RealPdf.read("restricted.pdf").size)
    }

    @Test
    fun real_pdf_without_text_and_broken_file() {
        val scanned = RealPdf.failure("no_text.pdf")
        assertTrue(scanned, scanned.contains("沒有可以讀的文字"))
        val broken = RealPdf.failure("make_pdfs.py")
        assertTrue(broken, broken.contains("讀不出來"))
    }

    /**
     * 在另一個類別載入器裡跑 [DocReader]：
     * android.graphics.Path 這幾個類別換成現場編譯的空殼（文字抽取只是「經過」它們，不需要它們真的畫圖），
     * pdfbox 的對照表（glyphlist、CMap）從 Gradle 解開的 AAR 的 assets 資料夾讀。
     * 找不到 assets 或沒有 Java 編譯器（不是用 JDK 跑測試）就跳過，原因會寫在測試報告裡。
     */
    private object RealPdf {
        private val STUBS = mapOf(
            "android/graphics/Path.java" to """
                package android.graphics;
                public class Path {
                    public Path() {}
                    public Path(Path p) {}
                    public void moveTo(float x, float y) {}
                    public void lineTo(float x, float y) {}
                    public void close() {}
                    public void reset() {}
                    public void transform(Matrix m) {}
                    public boolean isEmpty() { return true; }
                    public void computeBounds(RectF r, boolean exact) {}
                }""",
            "android/graphics/PointF.java" to """
                package android.graphics;
                public class PointF {
                    public float x, y;
                    public PointF() {}
                    public PointF(float x, float y) { this.x = x; this.y = y; }
                    public final void set(float x, float y) { this.x = x; this.y = y; }
                }""",
            "android/graphics/RectF.java" to """
                package android.graphics;
                public class RectF {
                    public float left, top, right, bottom;
                    public RectF() {}
                    public RectF(float l, float t, float r, float b) { left = l; top = t; right = r; bottom = b; }
                    public void set(float l, float t, float r, float b) { left = l; top = t; right = r; bottom = b; }
                    public final float width() { return right - left; }
                    public final float height() { return bottom - top; }
                    public final boolean isEmpty() { return left >= right || top >= bottom; }
                }""",
            "android/util/Log.java" to """
                package android.util;
                public class Log {
                    public static int v(String t, String m) { return 0; }
                    public static int d(String t, String m) { return 0; }
                    public static int i(String t, String m) { return 0; }
                    public static int w(String t, String m) { return 0; }
                    public static int e(String t, String m) { return 0; }
                    public static int v(String t, String m, Throwable e) { return 0; }
                    public static int d(String t, String m, Throwable e) { return 0; }
                    public static int i(String t, String m, Throwable e) { return 0; }
                    public static int w(String t, String m, Throwable e) { return 0; }
                    public static int w(String t, Throwable e) { return 0; }
                    public static int e(String t, String m, Throwable e) { return 0; }
                }""",
        )

        private fun location(type: Class<*>): URL = type.protectionDomain!!.codeSource!!.location!!

        private const val GLYPH_LIST = "com/tom_roush/pdfbox/resources/glyphlist/glyphlist.txt"

        /**
         * 測試的 classpath 上只有從 AAR 抽出來的 classes（…/transforms/<雜湊>/transformed/pdfbox-android-x.y.z-runtime.jar），
         * assets 在 Gradle 解開 AAR 的另一個資料夾（…/transforms/<另一個雜湊>/transformed/pdfbox-android-x.y.z/assets）。
         * 找不到的話，直接從下載快取裡的 .aar 把 assets 解出來。
         */
        private fun findAssets(jar: File): File? {
            val name = jar.name.removeSuffix(".jar").removeSuffix("-runtime").removeSuffix("-api")
            generateSequence(jar.parentFile) { it.parentFile }.take(3).map { File(it, "assets") }.firstOrNull { File(it, GLYPH_LIST).isFile }?.let { return it }
            val transforms = generateSequence(jar.parentFile) { it.parentFile }.firstOrNull { it.name == "transforms" }
            transforms?.listFiles()?.map { File(it, "transformed/$name/assets") }?.firstOrNull { File(it, GLYPH_LIST).isFile }?.let { return it }
            val caches = generateSequence(jar.parentFile) { it.parentFile }.firstOrNull { it.name == "caches" } ?: return null
            val aar = File(caches, "modules-2/files-2.1/com.tom-roush").walkTopDown().maxDepth(4).firstOrNull { it.name == "$name.aar" } ?: return null
            val target = Files.createTempDirectory("doc-pdf-assets").toFile().apply { deleteOnExit() }
            java.util.zip.ZipFile(aar).use { zip ->
                for (entry in zip.entries()) {
                    if (entry.isDirectory || !entry.name.startsWith("assets/") || ".." in entry.name) continue
                    val file = File(target, entry.name.removePrefix("assets/"))
                    file.parentFile!!.mkdirs()
                    zip.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
                }
            }
            return target.takeIf { File(it, GLYPH_LIST).isFile }
        }

        /** 準備不起來的原因；null = 準備好了。 */
        private var unavailable: String? = null

        private val probe by lazy {
            val pdfbox = File(location(com.tom_roush.pdfbox.pdmodel.PDDocument::class.java).toURI())
            val assets = findAssets(pdfbox)
            // 測試是對著 Android 的 API 編譯的，看不到 javax.tools，只能繞路去拿 JDK 的編譯器
            val compiler = try {
                Class.forName("javax.tools.ToolProvider").getMethod("getSystemJavaCompiler").invoke(null)
            } catch (e: Exception) {
                null
            }
            if (assets == null) {
                unavailable = "找不到 pdfbox-android 的 assets（classes.jar 在 $pdfbox）"
                return@lazy null
            }
            if (compiler == null) {
                unavailable = "這個 Java 環境沒有編譯器"
                return@lazy null
            }
            val android = location(android.content.Context::class.java)
            val work = Files.createTempDirectory("doc-pdf-test").toFile().apply { deleteOnExit() }
            val sources = STUBS.map { (name, code) -> File(work, "src/$name").apply { parentFile!!.mkdirs(); writeText(code.trimIndent()) }.path }
            val classes = File(work, "classes").apply { mkdirs() }
            val arguments = arrayOf("-nowarn", "-proc:none", "-d", classes.path, "-cp", File(android.toURI()).path, *sources.toTypedArray())
            val status = Class.forName("javax.tools.Tool")
                .getMethod("run", java.io.InputStream::class.java, java.io.OutputStream::class.java, java.io.OutputStream::class.java, Array<String>::class.java)
                .invoke(compiler, null, null, null, arguments)
            if (status != 0) {
                unavailable = "android 類別的替身編譯失敗"
                return@lazy null
            }
            val urls = listOf(
                classes.toURI().toURL(), // 一定要排在真的（只會丟例外的）android.jar 前面
                location(DocPdfProbe::class.java),
                location(DocReader::class.java),
                location(Unit::class.java),
                location(org.jsoup.Jsoup::class.java),
                pdfbox.toURI().toURL(),
                assets.toURI().toURL(),
                android,
            )
            val platform = ClassLoader::class.java.getMethod("getPlatformClassLoader").invoke(null) as ClassLoader
            val loader = URLClassLoader(urls.toTypedArray(), platform)
            loader.loadClass(DocPdfProbe::class.java.name).getMethod("read", String::class.java)
        }

        private fun run(name: String): Array<*> {
            val method = probe
            assumeTrue("沒辦法在這個環境真的讀 PDF：$unavailable", method != null)
            val file = File.createTempFile("doc-pdf-test", "-$name").apply { deleteOnExit() }
            DocPdfTest::class.java.getResourceAsStream("/doc/$name")!!.use { input -> file.outputStream().use { input.copyTo(it) } }
            return try {
                method!!.invoke(null, file.path) as Array<*>
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            } finally {
                file.delete()
            }
        }

        /** 讀出來的段落。 */
        fun read(name: String): List<String> {
            val result = run(name)
            assertEquals("讀取失敗：${result[1]}", "ok", result[0])
            return result.drop(1).map { it as String }
        }

        /** 預期讀不出來：回傳給使用者看的錯誤訊息。 */
        fun failure(name: String): String {
            val result = run(name)
            assertEquals("應該要讀不出來：${result.toList()}", "error", result[0])
            assertNotNull(result[1])
            return result[1] as String
        }
    }
}

/**
 * 給 [DocPdfTest] 在另一個類別載入器裡呼叫的入口。
 * 兩邊的類別不是同一份，所以只用字串陣列傳結果：["ok", 段落…] 或 ["error", 給使用者看的訊息]。
 */
object DocPdfProbe {
    @JvmStatic
    fun read(path: String): Array<String> = try {
        arrayOf("ok") + DocReader.read(DocFormat.PDF) { File(path).inputStream() }.blocks
    } catch (e: DocException) {
        arrayOf("error", e.message.orEmpty())
    }
}
