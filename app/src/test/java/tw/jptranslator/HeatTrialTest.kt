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

    /** 會照「正在做什麼」升降溫的手機：閒著每分鐘降 1 度（最低 [room]），加溫或翻譯每分鐘升 [up] 度。 */
    private inner class Phone(var t: Float, val room: Float = 28f, val up: Float = 2f, val plugged: (Long) -> Boolean = { false }) {
        var warming = false
        var warmed = 0
        fun pass(ms: Long, working: Boolean) {
            clock.addAndGet(ms)
            t = if (working) t + up * ms / 60_000f else maxOf(room, t - ms / 60_000f)
        }
        val trial = HeatTrial({ PhoneSample(t, 2.0, plugged(clock.get())) }, clock::get, { pass(it, warming) })
        fun ready(c: Float) = runBlocking { trial.ready(c, { warming = it; if (it) warmed++ }) { _, _ -> } }
        fun warmTo(c: Float) = runBlocking { trial.warmTo(c) { _, _ -> pass(10_000, true) } }
    }

    /** 不管一開始多熱多冷，開始量的時候都在基準溫度。 */
    @Test
    fun everyRunStartsFromTheSameTemperature() {
        for (begin in listOf(22f, 28f, 33.5f, 34f, 35f, 40f, 43f)) {
            val p = Phone(begin, room = 20f)
            assertEquals("$begin", 2.0, p.ready(34f)!!, 1e-6)
            assertTrue("$begin → ${p.t}", p.t in 33f..34f)
            assertEquals("$begin", begin < 33f, p.warmed > 0)
            assertFalse("加溫沒有關掉", p.warming)
            val start = p.warmTo(35f)
            assertTrue("$begin → $start", start in 35f..35f + HeatTrial.OVER_C)
        }
    }

    /** 到不了就說清楚，不會將就著開始，也不會一直等。 */
    @Test
    fun refusesToStartWhenTheBaselineCannotBeReached() {
        // 室溫高，最低只到 36.2 度
        val hot = Phone(40f, room = 36.2f)
        val e = runCatching { hot.ready(34f) }.exceptionOrNull()
        assertTrue("$e", e is HeatTrial.CannotReach && "調高到 38°C" in e.message!!)
        assertTrue(clock.get() < 15 * 60_000)
        // 一直在降，但慢到等不完
        clock.set(0)
        val slow = runCatching { runBlocking { trial { PhoneSample(40f - it / 600_000f) }.ready(34f, {}) { _, _ -> } } }.exceptionOrNull()
        assertTrue("$slow", slow is HeatTrial.CannotReach)
        assertTrue(clock.get() <= HeatTrial.COOL_MAX_MS + 5_000)
        val blind = runCatching { runBlocking { trial { PhoneSample(null) }.ready(34f, {}) { _, _ -> } } }.exceptionOrNull()
        assertTrue("$blind", blind is HeatTrial.CannotReach)
        // 怎麼翻都升不上去
        assertTrue(runCatching { Phone(30f, up = 0f).warmTo(35f) }.isFailure)
        val cold = Phone(20f, room = 20f, up = 0f)
        assertTrue(runCatching { cold.ready(34f) }.exceptionOrNull() is HeatTrial.CannotReach)
        assertFalse(cold.warming)
    }

    @Test
    fun waitsForTheCableToBeUnplugged() {
        val p = Phone(33.6f, plugged = { it < 30_000 })
        p.ready(34f)
        assertTrue(clock.get() >= 30_000)
        clock.set(0)
        val e = runCatching { Phone(33.6f, plugged = { true }).ready(34f) }.exceptionOrNull()
        assertEquals(HeatTrial.PLUGGED, e?.message)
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
        val r = HeatTrial.summarize("m", HeatWay.NPU_BURST, "12-30 10:00", 35, measured(listOf(40, 40, 80), 35f, 38f, 10.0, hot = true), 38.5f, 2.0)
        assertEquals(24, r.sentences)
        assertEquals(5.0, r.firstHalf, 1e-6)
        assertEquals(10.0, r.secondHalf, 1e-6)
        assertEquals(3.5f, r.rise!!, 1e-4f)
        assertEquals(24 / 3.5, r.perDegree!!, 1e-3)
        assertEquals(10.0 * 160 / 24, r.joules!!, 1e-6)
        val text = HeatReport.lines(r).joinToString("\n")
        assertTrue(text, "35.0 → 38.5°C（+3.5）" in text && "太熱，提早停下來" in text)
        // 只有一組（一起翻時）：前後一樣，不會除以 0
        val one = HeatTrial.summarize("m", HeatWay.BOTH, "", 35, measured(listOf(180), 35f, 35.2f, 10.0), null, null)
        assertEquals(one.firstHalf, one.secondHalf, 0.0)
        // 只升 0.2 度：誤差比數字大，不算
        assertNull(one.perDegree)
    }

    @Test
    fun comparisonIsAgainstTheCurrentWay() {
        val burst = HeatTrial.summarize("m", HeatWay.NPU_BURST, "", 35, measured(listOf(20, 20, 20), 35f, 39f, 12.0), null, null)
        // 慢 20%，但功率只有一半：同樣的電量多翻 60%
        val saver = HeatTrial.summarize("m", HeatWay.NPU_SAVER, "", 35, measured(listOf(25, 25, 25), 35f, 37f, 6.0), null, null)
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
        fun run(model: String, way: HeatWay, n: Int, base: Int = 35) = HeatRun(model, way, "t", n, 1000, 35f, 36f, null, null, 1.0, 1.0, baseC = base)
        assertEquals(emptyList<HeatRun>(), HeatHistory(file).all())
        HeatHistory(file).put(run("a", HeatWay.CPU, 1))
        HeatHistory(file).put(run("a", HeatWay.NPU_BURST, 2))
        HeatHistory(file).put(run("b", HeatWay.CPU, 3))
        HeatHistory(file).put(run("a", HeatWay.CPU, 4)) // 再測一次：換成新的
        assertEquals(listOf(HeatWay.NPU_BURST to 2, HeatWay.CPU to 4), HeatHistory(file).of("a", 35).map { it.way to it.sentences })
        assertEquals(1, HeatHistory(file).of("b", 35).size)
        // 基準溫度不同的不混在一起比
        HeatHistory(file).put(run("a", HeatWay.CPU, 5, base = 37))
        assertEquals(listOf(5), HeatHistory(file).of("a", 37).map { it.sentences })
        assertEquals(2, HeatHistory(file).of("a", 35).size)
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
