package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.NpuGate

class NpuGateTest {
    private var now = 0L
    private val gate = NpuGate { now }

    @Test
    fun reportsWhoUsedItAndWhatIsStillRunning() {
        assertEquals("沒有", gate.report())
        repeat(3) {
            assertTrue(gate.enter("翻譯", 0))
            now += 100L * (it + 1)
            gate.leave()
        }
        gate.enter("載入翻譯模型", 0)
        now += 30_000
        assertFalse(gate.enter("文字辨識", 10))
        val lines = gate.report().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].endsWith("翻譯：3 次，最久 300 ms"))
        assertEquals("（還沒結束）載入翻譯模型：已經 30000 ms", lines[1])
    }

    /** 沒有輪到的人多叫一次 leave 不能讓兩邊同時進去。 */
    @Test
    fun extraLeaveDoesNotLetTwoIn() {
        gate.leave()
        assertTrue(gate.enter("甲", 0))
        assertFalse(gate.enter("乙", 0))
        gate.leave()
        gate.leave()
        assertTrue(gate.enter("甲", 0))
        assertFalse(gate.enter("乙", 0))
    }

    @Test
    fun repeatedLogLinesAreFolded() {
        fun l(sec: Int, s: String) = "12-25 21:30:%02d.463 $s".format(sec)
        val out = NpuGate.collapse(listOf(l(1, "開始載入")) + (2..50).map { l(it, "E wait_signal") } + l(51, "放棄"))
        assertEquals(4, out.size)
        assertEquals("　（同樣的又出現 48 次，最後一次 12-25 21:30:50.463）", out[2])
        assertEquals(listOf("a", "b"), NpuGate.collapse(listOf("a", "b")))
    }
}
