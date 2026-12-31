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
import tw.jptranslator.engine.vision.InkSampler
import tw.jptranslator.service.OverlayItem
import tw.jptranslator.service.OverlayRenderer

/**
 * 拿真的手機截圖，用真的文字辨識模型走一遍螢幕翻譯，看譯文的字有多大（選用）：-PocrLab=<資料夾>，裡面放
 * native/libocr-jni.so、screen/det.onnx、rec.onnx、keys.txt、截圖 *.png，和同名的 *.txt（一行一塊：原文裡的一段字、Tab、譯文）。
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
                for (f in dir.listFiles().orEmpty().filter { it.extension == "png" }.sorted()) page(ocr, f)
            }
        }
    }

    private fun page(ocr: PaddleOcr, file: File) {
        val bmp = BitmapFactory.decodeFile(file.path).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val wants = File(file.path.removeSuffix(".png") + ".txt").takeIf { it.exists() }?.readLines().orEmpty().map { it.split('\t') }.filter { it.size == 2 }
        println("== ${file.name}")
        val items = PaddleLayout.arrange(ocr.recognize(Pixels(bmp.width, bmp.height, px))).mapNotNull { b ->
            val lines = b.lines.map { Rect(it.box.left.toInt(), it.box.top.toInt(), it.box.right.toInt(), it.box.bottom.toInt()) }
            val box = Rect(lines[0]).apply { lines.forEach { union(it) } }
            val text = OcrEngine.joinLines(b.lines.map { it.text })
            val translation = wants.firstOrNull { it[0] in text }?.get(1)
            println("$box 行高 ${lines.map { it.height() }} $text${if (translation == null) "（沒有譯文）" else ""}")
            val ink = InkSampler.sample(bmp, OcrBlock(text, box, lines, true))
            println("字級 %.1f 行距 %.1f".format(ink?.em ?: 0f, ink?.pitch ?: 0f))
            translation?.let { OverlayItem(box, it, ink) }
        }
        val renderer = OverlayRenderer(DP)
        for (l in renderer.lay(items).laid) {
            val p = l.layout ?: continue
            println("字 %.1f px，%d 行，行距 %.1f，譯文高 %d／框高 %d：%s".format(p.paint.textSize, p.lineCount, p.height.toFloat() / p.lineCount, p.height, l.box.height(), p.text.take(12)))
        }
        val out = File("build/visual").apply { mkdirs() }
        File(out, "lab-${file.name}").outputStream().use { OverlayRenderer.flatten(bmp, items, DP).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val DP = 2.625f
    }
}
