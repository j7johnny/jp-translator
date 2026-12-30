package tw.jptranslator

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.experiment.HeatHistory
import tw.jptranslator.engine.experiment.HeatPlan
import tw.jptranslator.engine.experiment.HeatPlanFile
import tw.jptranslator.engine.experiment.HeatReport
import tw.jptranslator.engine.experiment.HeatRun
import tw.jptranslator.engine.experiment.HeatTrial
import tw.jptranslator.engine.experiment.HeatTrial.Round
import tw.jptranslator.engine.experiment.HeatWay
import tw.jptranslator.engine.experiment.PhoneSample
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** 「溫度比較」：降溫、量測、提早停、結果的計算。 */
class HeatTrialTest {
    private val clock = AtomicLong(0)

    /** 溫度照時間變的手機。 */
    private fun trial(phone: (Long) -> PhoneSample) =
        HeatTrial({ phone(clock.get()) }, clock::get, { clock.addAndGet(it) })

    @Test
    fun waitsUntilTheBatteryIsCoolEnough() = runBlocking {
        // 每分鐘降 1 度，從 40 度開始
        val c = trial { PhoneSample(40f - it / 60_000f, watts = 2.0) }.cool(37f) { _, _ -> }
        assertTrue(c.reached)
        assertTrue("${c.sample.batteryC}", c.sample.batteryC!! in 36.9f..37f)
        assertEquals(2.0, c.idleWatts!!, 1e-6)
    }

    @Test
    fun givesUpCoolingAfterAWhileAndRefusesWhenPluggedIn() = runBlocking {
        val c = trial { PhoneSample(40f) }.cool(35f) { _, _ -> }
        assertFalse(c.reached)
        assertNull(c.idleWatts)
        assertTrue(clock.get() in HeatTrial.COOL_MAX_MS..HeatTrial.COOL_MAX_MS + 5_000)
        // 讀不到溫度：不能一直等
        clock.set(0)
        assertTrue(trial { PhoneSample(null) }.cool(35f) { _, _ -> }.reached)
        assertTrue(clock.get() < 60_000)
        val e = runCatching { trial { PhoneSample(30f, plugged = true) }.cool(35f) { _, _ -> } }.exceptionOrNull()
        assertEquals(HeatTrial.PLUGGED, e?.message)
        // 開始之後才拔線：等到拔掉就接著測，不用重按
        clock.set(0)
        var asked = 0
        val ok = trial { PhoneSample(30f, 2.0, plugged = it < 30_000) }.cool(35f) { s, _ -> if (s.plugged) asked++ }
        assertTrue(ok.reached && asked >= 29)
    }

    /** 真的時間取樣，假的時間往前走：一組 [ms] 毫秒。 */
    private fun run(phone: (Long) -> PhoneSample, ms: Long = 20_000) = runBlocking {
        trial(phone).measure(HeatTrial.RUN_MS, { _, _ -> }) { _, _ ->
            clock.addAndGet(ms)
            Thread.sleep(HeatTrial.SAMPLE_MS + 200)
            8
        }
    }

    @Test
    fun stopsAtTheTimeLimitOrWhenTooHot() {
        val m = run({ PhoneSample(35f, 8.0) }, ms = 60_000)
        assertEquals(3, m.rounds.size)
        assertFalse(m.tooHot)
        clock.set(0)
        val hot = run({ PhoneSample(if (it >= 60_000) 43f else 41f, 8.0) }, ms = 60_000)
        assertTrue(hot.tooHot)
        assertEquals(1, hot.rounds.size)
        clock.set(0)
        val e = runCatching { run({ PhoneSample(35f, plugged = it >= 60_000) }, ms = 60_000) }.exceptionOrNull()
        assertEquals(HeatTrial.PLUGGED, e?.message)
    }

    private fun measured(seconds: List<Int>, from: Float, to: Float, watts: Double, hot: Boolean = false): HeatTrial.Measured {
        var t = 0L
        return HeatTrial.Measured(
            listOf(PhoneSample(from, watts), PhoneSample(to, watts)),
            seconds.map { t += it * 1000L; Round(t, 8) },
            hot,
        )
    }

    @Test
    fun summaryShowsSpeedHeatEnergyAndSlowingDown() {
        // 前半一組 40 秒，後半一組 80 秒；停下來之後餘熱又升了 0.5 度
        val r = HeatTrial.summarize("m", HeatWay.NPU_BURST, "12-30 10:00", measured(listOf(40, 40, 80), 35f, 38f, 10.0, hot = true), 38.5f, 2.0)
        assertEquals(24, r.sentences)
        assertEquals(5.0, r.firstHalf, 1e-6)
        assertEquals(10.0, r.secondHalf, 1e-6)
        assertEquals(3.5f, r.rise!!, 1e-4f)
        assertEquals(24 / 3.5, r.perDegree!!, 1e-3)
        assertEquals(10.0 * 160 / 24, r.joules!!, 1e-6)
        val text = HeatReport.lines(r).joinToString("\n")
        assertTrue(text, "35.0 → 38.5°C（+3.5）" in text && "太熱，提早停下來" in text)
        // 只有一組（一起翻時）：前後一樣，不會除以 0
        val one = HeatTrial.summarize("m", HeatWay.BOTH, "", measured(listOf(180), 35f, 35.2f, 10.0), null, null)
        assertEquals(one.firstHalf, one.secondHalf, 0.0)
        // 只升 0.2 度：誤差比數字大，不算
        assertNull(one.perDegree)
    }

    @Test
    fun comparisonIsAgainstTheCurrentWay() {
        val burst = HeatTrial.summarize("m", HeatWay.NPU_BURST, "", measured(listOf(20, 20, 20), 35f, 39f, 12.0), null, null)
        // 慢 20%，但功率只有一半：同樣的電量多翻 60%
        val saver = HeatTrial.summarize("m", HeatWay.NPU_SAVER, "", measured(listOf(25, 25, 25), 35f, 37f, 6.0), null, null)
        val text = HeatReport.compare(listOf(saver, burst)).joinToString("\n")
        assertTrue(text, "和「NPU 全速" in text)
        assertTrue(text, "NPU 省電：一開始的速度 −20%，同樣的電量（熱量）能翻的句數 +60%，每升 1°C 的句數 +100%" in text)
        assertEquals(emptyList<String>(), HeatReport.compare(listOf(burst)))
        // 溫度、耗電都讀不到也要寫得出來
        val blind = burst.copy(way = HeatWay.CPU, startC = null, peakC = null, watts = null)
        assertEquals(3, HeatReport.lines(blind).size)
        assertTrue(HeatReport.compare(listOf(burst, blind)).last().startsWith("CPU：一開始的速度 +0%"))
    }

    @Test
    fun resultsFromSeveralSessionsAreKeptTogether() {
        val file = File(File(System.getProperty("java.io.tmpdir"), "heat-${System.nanoTime()}"), "runs.json")
        fun run(model: String, way: HeatWay, n: Int) = HeatRun(model, way, "t", n, 1000, 35f, 36f, null, null, 1.0, 1.0)
        assertEquals(emptyList<HeatRun>(), HeatHistory(file).all())
        HeatHistory(file).put(run("a", HeatWay.CPU, 1))
        HeatHistory(file).put(run("a", HeatWay.NPU_BURST, 2))
        HeatHistory(file).put(run("b", HeatWay.CPU, 3))
        HeatHistory(file).put(run("a", HeatWay.CPU, 4)) // 再測一次：換成新的
        assertEquals(listOf(HeatWay.NPU_BURST to 2, HeatWay.CPU to 4), HeatHistory(file).of("a").map { it.way to it.sentences })
        assertEquals(1, HeatHistory(file).of("b").size)
        file.writeText("壞掉")
        assertEquals(emptyList<HeatRun>(), HeatHistory(file).all())
        file.parentFile!!.deleteRecursively()
    }

    /** 為了測試重新開啟 App：馬上打開的接著測，很久以後才打開的不算；選過的留著。 */
    @Test
    fun planSurvivesTheRestartButDoesNotStartMuchLater() {
        val file = File(File(System.getProperty("java.io.tmpdir"), "heat-${System.nanoTime()}"), "plan.json")
        assertFalse(HeatPlanFile(file).read().waiting(1_000))
        HeatPlanFile(file).write(HeatPlan(listOf("a", "b"), listOf(HeatWay.CPU), restartedAt = 1_000))
        val p = HeatPlanFile(file).read()
        assertEquals(listOf("a", "b") to listOf(HeatWay.CPU), p.models to p.ways)
        assertTrue(p.waiting(3_000))
        assertFalse(p.waiting(1_000 + HeatPlan.RESTART_MS + 1))
        assertFalse(p.waiting(500))
        file.parentFile!!.deleteRecursively()
    }

    @Test
    fun readsCurrentAndPowerMode() {
        assertEquals(8.0, HeatTrial.watts(-2_000_000, 4000)!!, 1e-6)
        assertEquals(8.0, HeatTrial.watts(2_000, 4000)!!, 1e-6)
        assertNull(HeatTrial.watts(0, 4000))
        assertNull(HeatTrial.watts(Int.MIN_VALUE, 4000))
        val log = "ggml-hex: HTP0 power mode: burst\nggml-hex: geniex: power mode set to balanced, oppoll 0\nggml-hex: HTP0 power mode: balanced"
        assertEquals("balanced", HeatTrial.powerModeIn(log))
        assertNull(HeatTrial.powerModeIn("沒有"))
    }
}
