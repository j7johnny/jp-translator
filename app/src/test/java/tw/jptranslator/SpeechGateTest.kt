package tw.jptranslator

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.audio.Fbank
import tw.jptranslator.engine.audio.GateConfig
import tw.jptranslator.engine.audio.SpeechCutter
import tw.jptranslator.engine.audio.SpeechGate
import tw.jptranslator.engine.audio.SpeechModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SpeechGateTest {
    private val config = GateConfig(on = 0.5f, off = 0.3f, padSec = 0.1f)

    /** 機率一格 10 毫秒；回傳秒。 */
    private fun cut(vararg parts: Pair<Double, Float>): List<Pair<Double, Double>> {
        val g = SpeechGate(config, 160)
        val out = ArrayList<SpeechGate.Span>()
        for ((sec, p) in parts) repeat((sec * 100).toInt()) { out += g.push(p) }
        out += g.finish()
        return out.map { it.start / 16000.0 to it.end / 16000.0 }
    }

    @Test
    fun cutsAtPausesWithPadding() {
        assertEquals(listOf(0.9 to 2.1), cut(1.0 to 0f, 1.0 to 0.9f, 1.0 to 0f))
        assertEquals("短短的停頓不切", listOf(0.0 to 2.4), cut(1.0 to 0.9f, 0.3 to 0f, 1.0 to 0.9f, 1.0 to 0f))
        assertEquals("小聲的地方不切", listOf(0.0 to 3.1), cut(1.0 to 0.9f, 1.0 to 0.35f, 1.0 to 0.9f, 1.0 to 0f))
        assertEquals("太短的雜音不要", emptyList<Any>(), cut(1.0 to 0f, 0.1 to 0.9f, 1.0 to 0f))
        assertEquals(emptyList<Any>(), cut(3.0 to 0.4f))
        assertEquals("說到最後一刻", listOf(0.9 to 2.0), cut(1.0 to 0f, 1.0 to 0.9f))
    }

    @Test
    fun paddingNeverOverlaps() {
        val g = SpeechGate(config.copy(padSec = 0.5f), 160)
        val out = ArrayList<SpeechGate.Span>()
        for ((n, p) in listOf(100 to .9f, 50 to 0f, 100 to .9f, 50 to 0f, 100 to .9f, 200 to 0f)) repeat(n) { out += g.push(p) }
        out += g.finish()
        assertEquals(3, out.size)
        for ((a, b) in out.zipWithNext()) assertTrue("$a $b", a.end <= b.start)
    }

    @Test
    fun longSpeechIsSplitAtTheQuietestPlace() {
        val got = cut(7.0 to 0.9f, 0.1 to 0.4f, 9.0 to 0.9f, 1.0 to 0f)
        assertEquals(2, got.size)
        assertEquals(7.0, got[0].second, 0.11)
        assertEquals(got[0].second, got[1].first, 0.0)
        assertEquals("一直說話沒有停頓也不會漏", 60.0, cut(60.0 to 0.9f).sumOf { it.second - it.first }, 0.01)
    }

    /** 音量當成機率的假模型。 */
    private class Loud(override val window: Int) : SpeechModel {
        override val hop = 160
        override fun probabilities(samples: FloatArray) =
            FloatArray((samples.size + hop - 1) / hop) { abs(samples[it * hop]) }

        override fun close() = Unit
    }

    @Test
    fun cutterReturnsTheRightSamplesWhateverTheChunkSize() = runBlocking {
        // 每個取樣的小數部分記著自己的位置，切出來的聲音對不對一看就知道
        val n = 16_000 * 40
        fun value(i: Int) = (if ((i / 16_000) % 4 in 1..2) 0.8f else 0f) + (i % 1000) / 100_000f
        val audio = FloatArray(n, ::value)
        var first: List<Long>? = null
        for ((chunk, window) in listOf(8000 to 16_000 * 30, 777 to 16_000 * 5, n to 16_000 * 7)) {
            val starts = ArrayList<Long>()
            var last = 0L
            SpeechCutter(Loud(window), config).cut(
                flow { var i = 0; while (i < n) { emit(audio.copyOfRange(i, minOf(n, i + chunk))); i += chunk } },
            ) { start, samples, scanned ->
                if (samples == null) {
                    assertTrue(scanned >= last)
                    last = scanned
                } else {
                    assertTrue("之前說處理完的地方不會又冒出來", start >= last)
                    starts += start
                    assertEquals(2.2, samples.size / 16000.0, 0.03)
                    assertArrayEquals(FloatArray(samples.size) { value(start.toInt() + it) }, samples, 0f)
                }
            }
            assertEquals(n.toLong(), last)
            assertEquals(10, starts.size)
            first?.let { assertEquals(it, starts) }
            first = starts
        }
    }

    @Test
    fun brokenModelStillSendsEverythingToRecognition() = runBlocking {
        val broken = object : SpeechModel by Loud(16_000 * 30) {
            override fun probabilities(samples: FloatArray): FloatArray = error("壞了")
        }
        var errors = 0
        var total = 0
        SpeechCutter(tw.jptranslator.engine.audio.ForgivingSpeechModel(broken) { errors++ }, config)
            .cut(flow { emit(FloatArray(16_000 * 70)) }) { _, s, _ -> total += s?.size ?: 0 }
        assertEquals(3, errors)
        assertEquals(16_000 * 70, total)
    }

    /** 對照 kaldi-native-fbank 算出來的值。 */
    @Test
    fun fbankMatchesKaldi() {
        val x = FloatArray(16_000) {
            (0.3 * sin(2 * PI * 440 * it / 16000) + 0.1 * sin(2 * PI * 3000 * it / 16000) * ((it / 1600) % 2) + 0.02).toFloat()
        }
        val f = Fbank.compute(x)
        assertEquals(98 * 80, f.size)
        val bins = intArrayOf(0, 3, 10, 20, 40, 60, 79)
        val want = mapOf(
            0 to floatArrayOf(8.202f, 7.166f, 15.199f, 12.441f, 3.025f, -0.968f, -4.135f),
            12 to floatArrayOf(9.171f, 8.272f, 15.208f, 12.388f, 4.614f, 6.72f, -1.414f),
            50 to floatArrayOf(8.219f, 7.189f, 15.199f, 12.437f, 4.736f, 6.727f, -1.113f),
        )
        for ((t, w) in want) assertArrayEquals("第 $t 格", w, FloatArray(bins.size) { f[t * 80 + bins[it]] }, 0.05f)
    }
}
