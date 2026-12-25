package tw.jptranslator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.ocr.paddle.BestOnly
import java.io.File

/** 讀字模型改成只輸出選中的字：其他部分要原封不動，不是預期的模型就不要動。 */
class BestOnlyTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "best-${System.nanoTime()}").apply { mkdirs() }

    // 測試用的小模型都短於 128 位元組，長度只要一個位元組
    private fun msg(field: Int, body: ByteArray) = byteArrayOf((field shl 3 or 2).toByte(), body.size.toByte()) + body
    private fun str(field: Int, s: String) = msg(field, s.toByteArray())
    private fun num(field: Int, v: Int) = byteArrayOf((field shl 3).toByte(), v.toByte())

    private val weights = str(5, "weights")
    private fun model(outputs: Int = 1, opset: Int = 14): ByteArray {
        val outs = List(outputs) { msg(12, str(1, "scores$it")) }.fold(byteArrayOf(), ByteArray::plus)
        val graph = str(1, "node") + outs + weights
        return num(1, 8) + msg(8, str(1, "") + num(2, opset)) + msg(7, graph) + str(2, "paddle")
    }

    private fun convert(b: ByteArray): ByteArray {
        val from = File(dir, "a.onnx").apply { writeBytes(b) }
        return File(dir, "b.onnx").also { BestOnly.convert(from, it) }.readBytes()
    }

    @Test
    fun replacesOnlyTheOutput() {
        val out = convert(model())
        val text = String(out, Charsets.ISO_8859_1)
        assertTrue("weights" in text && "paddle" in text && "ArgMax" in text && "ReduceMax" in text)
        // 原本的輸出只剩下當兩個新節點的輸入
        assertEquals(3, text.split("scores0").size)
        // 前面、後面的東西沒有動
        val before = num(1, 8) + msg(8, str(1, "") + num(2, 14))
        assertArrayEquals(before, out.copyOf(before.size))
        assertArrayEquals(str(2, "paddle"), out.copyOfRange(out.size - 8, out.size))
        // 圖的長度寫對了：剛好接到後面那一欄
        val at = before.size
        assertEquals(7 shl 3 or 2, out[at].toInt())
        val len = (out[at + 1].toInt() and 127) or (out[at + 2].toInt() shl 7)
        assertEquals(out.size - 8, at + 3 + len)
    }

    @Test
    fun refusesWhatItDoesNotKnow() {
        assertThrows(IllegalArgumentException::class.java) { convert(model(outputs = 2)) }
        assertThrows(IllegalArgumentException::class.java) { convert(model(opset = 18)) }
        assertThrows(Exception::class.java) { convert(model().dropLast(3).toByteArray()) }
        assertFalse(File(dir, "b.onnx").exists())
        assertFalse(File(dir, "b.onnx.tmp").exists())
        dir.deleteRecursively()
    }
}
