package tw.jptranslator

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.ocr.OrtNative
import tw.jptranslator.engine.ocr.paddle.OrtModel
import tw.jptranslator.engine.ocr.paddle.PaddleKeys
import tw.jptranslator.engine.ocr.paddle.PaddleLayout
import tw.jptranslator.engine.ocr.paddle.PaddleOcr
import tw.jptranslator.engine.ocr.paddle.PaddleParams
import tw.jptranslator.engine.ocr.paddle.Pixels
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.InkSampler
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.SoundNotes
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.service.OverlayItem
import tw.jptranslator.service.OverlayRenderer

/**
 * 拿真的手機截圖，用真的文字辨識模型走一遍螢幕翻譯，看譯文的字有多大（選用）：-PocrLab=<資料夾>，裡面放
 * native/libocr-jni.so、screen/det.onnx、rec.onnx、keys.txt、截圖 *.png，和同名的 *.txt（一行一塊：原文、譯文、真正的字級，中間是 Tab；字級可以不寫）。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class ScreenPageLab {
    @Test
    fun translationsOnRealScreens() {
        val lab = System.getProperty("ocrLab")?.let(::File)
        val dir = lab?.let { File(it, "screen") }?.takeIf { it.isDirectory }
        assumeTrue("沒有指定 -PocrLab，略過", dir != null)
        OrtNative.load(File(lab!!, "native/libocr-jni.so").absolutePath)
        val keys = PaddleKeys.load("keys.txt", File(dir!!, "keys.txt").readText())
        OrtModel(File(dir, "det.onnx").path, 4).use { det ->
            OrtModel(File(dir, "rec.onnx").path, 4).use { rec ->
                val ocr = PaddleOcr(det, rec, keys, PaddleParams.MANGA)
                for (f in dir.listFiles().orEmpty().filter { it.extension == "png" }.sorted()) if (f.name.startsWith("comic-")) comic(ocr, f) else page(ocr, f)
            }
        }
    }

    /** 不用辨識，直接看直排排得好不好：vertical/ 裡的 *.png 和同名 *.txt（一行一塊：左、上、右、下、字的大小、譯文，中間是 Tab）。 */
    @Test
    fun verticalLayout() {
        val dir = System.getProperty("ocrLab")?.let { File(it, "vertical") }?.takeIf { it.isDirectory }
        assumeTrue("沒有指定 -PocrLab，略過", dir != null)
        for (f in dir!!.listFiles().orEmpty().filter { it.extension == "png" }.sorted()) {
            val items = File(f.path.removeSuffix(".png") + ".txt").readLines().map { it.split('\t') }.filter { it.size == 6 }.map { t ->
                val n = t.take(5).map(String::toInt)
                OverlayItem(Rect(n[0], n[1], n[2], n[3]), t[5], TextInk(-1, 0xFF111111.toInt(), n[4], vertical = true))
            }
            for (l in OverlayRenderer(DP).lay(items).laid) println("直 %.1f %s".format(l.vertical!!.grid.size, l.vertical!!.cells.indices.groupBy { i -> l.vertical!!.positions[i].first }.values.joinToString("|") { c -> c.joinToString("") { l.vertical!!.cells[it] } }))
            val out = File("build/visual").apply { mkdirs() }
            File(out, "lab-${f.name}").outputStream().use { OverlayRenderer.flatten(BitmapFactory.decodeFile(f.path), items, DP).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** 檔名是 comic- 開頭的：看狀聲詞有沒有認對、小字放在哪裡（對話不翻，照抄原文）。 */
    private fun comic(ocr: PaddleOcr, file: File) {
        val bmp = BitmapFactory.decodeFile(file.path).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        println("== ${file.name}")
        val texts = PaddleLayout.arrange(ocr.recognize(Pixels(bmp.width, bmp.height, px))).map { b ->
            val lines = b.lines.map { Rect(it.box.left.toInt(), it.box.top.toInt(), it.box.right.toInt(), it.box.bottom.toInt()) }
            val box = Rect(lines[0]).apply { lines.forEach { union(it) } }
            val text = OcrEngine.joinLines(b.lines.map { it.text })
            ScreenText(Box(box.left, box.top, box.right, box.bottom), text, InkSampler.sample(bmp, OcrBlock(text, box, lines, true)))
        }
        val out = SoundNotes.apply(bmp, texts, emptyList(), 11 * DP)
        for (t in texts) {
            val r = out.firstOrNull { it.source == t.box }
            println("聲 ${if (r == null) "留原圖" else r.note?.let { "小字 $it ${r.box}" } ?: "照常翻"}　${t.text}　大小 ${t.ink?.size} ${t.box}")
        }
        val items = out.filter { it.note != null }.map { OverlayItem(Rect(it.box.left, it.box.top, it.box.right, it.box.bottom), it.note!!, it.ink, note = true) }
        val dir = File("build/visual").apply { mkdirs() }
        File(dir, "lab-${file.name}").outputStream().use { OverlayRenderer.flatten(bmp, items, DP, 0.8f).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun page(ocr: PaddleOcr, file: File) {
        val bmp = BitmapFactory.decodeFile(file.path).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val wants = File(file.path.removeSuffix(".png") + ".txt").takeIf { it.exists() }?.readLines().orEmpty().map { it.split('\t') }.filter { it.size >= 2 }
        println("== ${file.name}")
        val truth = ArrayList<List<String>>()
        val items = PaddleLayout.arrange(ocr.recognize(Pixels(bmp.width, bmp.height, px))).mapNotNull { b ->
            val lines = b.lines.map { Rect(it.box.left.toInt(), it.box.top.toInt(), it.box.right.toInt(), it.box.bottom.toInt()) }
            val box = Rect(lines[0]).apply { lines.forEach { union(it) } }
            val text = OcrEngine.joinLines(b.lines.map { it.text })
            // 讀錯一兩個字也要對得上：看兩個字兩個字有多少一樣
            val grams = text.filter { it.isLetterOrDigit() }.windowed(2).toSet()
            val want = wants.maxByOrNull { w -> score(w[0], grams) }?.takeIf { score(it[0], grams) > 0.4 }
            if (want == null) return@mapNotNull null.also { println("（沒有譯文）$text") }
            truth += want
            OverlayItem(box, want[1], InkSampler.sample(bmp, OcrBlock(text, box, lines, true)))
        }
        for ((l, w) in OverlayRenderer(DP).lay(items).laid.zip(truth)) {
            val p = l.layout
            val size = p?.paint?.textSize ?: l.vertical!!.grid.size
            val real = w.getOrNull(2)?.toFloat() ?: 0f
            println("字 原文 %.0f 框 %d 量到 %.1f 譯文 %.1f（%.0f%%）%d 行 高 %d/%d 寬 %d %s→%s".format(real, l.ink?.size, l.ink?.em, size, if (real > 0) size * 100 / real else 0f, p?.lineCount ?: 0, p?.height ?: 0, l.box.height(), l.box.width(), w[0].take(10), w[1].take(10)))
        }
        val out = File("build/visual").apply { mkdirs() }
        File(out, "lab-${file.name}").outputStream().use { OverlayRenderer.flatten(bmp, items, DP).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** [want] 的每兩個字裡，有多少在 [grams]；太短的一個字也算。 */
    private fun score(want: String, grams: Set<String>): Double {
        val w = want.filter { it.isLetterOrDigit() }.windowed(2).toSet()
        return if (w.isEmpty() || grams.isEmpty()) 0.0 else 2.0 * w.count { it in grams } / (w.size + grams.size)
    }

    private companion object {
        const val DP = 2.625f
    }
}
