package tw.jptranslator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import tw.jptranslator.engine.ocr.paddle.FixedShapeRec
import tw.jptranslator.engine.ocr.paddle.OcrModel
import tw.jptranslator.engine.ocr.paddle.Tensor
import tw.jptranslator.engine.translate.TranslationStore
import java.io.File

/** 實驗用的零件：記住的譯文、固定大小的文字辨識模型。 */
class ExperimentPartsTest {
    private val file = File(File(System.getProperty("java.io.tmpdir"), "store-${System.nanoTime()}"), "t.jsonl")
    private fun e(t: String) = TranslationStore.Entry(t, "引擎")

    @Test
    fun storeSurvivesRestartAndBrokenLastLine() {
        TranslationStore(file).apply { put("a", e("甲\n\"乙\"")); put("b", e("丙")) }
        // 寫到一半 App 被關掉
        file.appendText("[\"c\",\"沒寫")
        val s = TranslationStore(file)
        assertEquals("甲\n\"乙\"", s.get("a")?.text)
        assertNull(s.get("c"))
        s.put("d", e("丁"))
        assertEquals(setOf("丙", "丁"), TranslationStore(file).let { setOf(it.get("b")?.text, it.get("d")?.text) })
        assertEquals(1, s.hits)
    }

    @Test
    fun storeForgetsLeastRecentlyUsedAndClearDeletesTheFile() {
        val s = TranslationStore(file, maxEntries = 10)
        for (i in 1..10) s.put("$i", e("$i"))
        s.get("1")
        s.put("11", e("11"))
        assertEquals(9, s.size())
        assertNotNull(s.get("1"))
        assertNull(s.get("2"))
        assertEquals(9, TranslationStore(file, 10).size())
        s.clear()
        assertFalse(file.exists())
        assertEquals(0, s.size())
    }

    /** 每一行回傳「寬度、這一行第一個值」，看得出來用了哪個大小、內容有沒有放對。 */
    private class Echo(private val width: Int?) : OcrModel {
        var closed = false
        override fun run(input: FloatArray, shape: IntArray) = error("")
        override fun runArgmax(input: FloatArray, shape: IntArray): Tensor {
            if (width != null) assertArrayEquals(intArrayOf(1, 3, 2, width), shape)
            val one = input.size / shape[0]
            return Tensor(intArrayOf(shape[0], 1, 2), FloatArray(shape[0] * 2) { i ->
                if (i % 2 == 0) shape[3].toFloat() else input.copyOfRange(i / 2 * one, (i / 2 + 1) * one).sum()
            })
        }
        override fun close() { closed = true }
    }

    @Test
    fun fixedShapeRecPicksTheNarrowestThatFits() {
        val small = Echo(4)
        val big = Echo(8)
        val cpu = Echo(null)
        val rec = FixedShapeRec(mapOf(8 to big, 4 to small), cpu)
        fun input(w: Int) = FloatArray(2 * 3 * 2 * w) { if (it < 6 * w) 1f else 2f }
        // 兩行、寬 3：放進寬 4 的，補 0 不影響總和（18 和 36）
        assertArrayEquals(floatArrayOf(4f, 18f, 4f, 36f), rec.runArgmax(input(3), intArrayOf(2, 3, 2, 3)).data, 0f)
        assertArrayEquals(floatArrayOf(8f, 30f, 8f, 60f), rec.runArgmax(input(5), intArrayOf(2, 3, 2, 5)).data, 0f)
        assertEquals(0, rec.tooWide)
        assertArrayEquals(floatArrayOf(9f, 54f, 9f, 108f), rec.runArgmax(input(9), intArrayOf(2, 3, 2, 9)).data, 0f)
        assertEquals(2, rec.tooWide)
        rec.close()
        assertEquals(listOf(true, true, false), listOf(small.closed, big.closed, cpu.closed))
    }
}
