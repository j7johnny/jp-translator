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
import tw.jptranslator.engine.experiment.HeatEnv
import tw.jptranslator.engine.experiment.HeatIssue
import tw.jptranslator.engine.experiment.HeatPoint
import tw.jptranslator.engine.experiment.HeatTrace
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

    /** 會照「正在做什麼」升降溫的手機：閒著每分鐘降 1 度（最低 [room]），翻譯每分鐘升 [up] 度，CPU 一起跑時加倍。 */
    private inner class Phone(var t: Float, val room: Float = 28f, val up: Float = 2f, val plugged: (Long) -> Boolean = { false }) {
        var boosting = false
        var boosted = 0
        fun pass(ms: Long, working: Boolean) {
            clock.addAndGet(ms)
            t = if (working) t + up * (if (boosting) 2 else 1) * ms / 60_000f else maxOf(room, t - ms / 60_000f)
        }
        val trial = HeatTrial({ PhoneSample(t, 2.0, plugged(clock.get())) }, clock::get, { pass(it, false) })
        fun ready(c: Float?) = runBlocking { trial.ready(c) { _, _ -> } }
        fun coolTo(c: Float) = runBlocking { trial.coolTo(c, HeatTrial.LOADED_STUCK_MS) {} }
        fun warmTo(c: Float) = runBlocking {
            trial.warmTo(c, { on -> if (on && !boosting) boosted++; boosting = on }) { _, _ -> pass(5_000, true) }
        }
    }

    /** 不管載好模型時多熱多冷，開始量的時候都在基準溫度。 */
    @Test
    fun everyRunStartsFromTheSameTemperature() {
        for (loaded in listOf(28f, 34f, 34.9f, 35f, 37.5f, 41f)) {
            val p = Phone(loaded)
            if (loaded > 35f) {
                assertNull(p.coolTo(35f - HeatTrial.UNDER_C))
                assertTrue("$loaded → ${p.t}", p.t <= 34.8f)
            }
            val start = p.warmTo(35f)
            assertTrue("$loaded → $start", start in 35f..35.4f)
            // 差很多才讓 CPU 一起跑，而且一定會關掉
            assertEquals("$loaded", loaded < 34.6f, p.boosted > 0)
            assertFalse(p.boosting)
        }
        // 還沒載入時比較熱：先降溫；比較冷：不用等
        val hot = Phone(40f)
        assertEquals(2.0, hot.ready(35f)!!, 1e-6)
        assertTrue(hot.t <= 35f)
        clock.set(0)
        Phone(30f).ready(35f)
        Phone(40f).ready(null)
        assertTrue(clock.get() <= 30_000)
    }

    /** 自動決定的基準：比載好時高一點點（從下面升上來），而且是頁面上選得到的整數。 */
    @Test
    fun automaticBaselineIsCloseToWhereThePhoneAlreadyIs() {
        assertEquals(38, HeatTrial.autoBase(37.5f)) // 裝殼
        assertEquals(33, HeatTrial.autoBase(31.9f)) // 拆殼
        assertEquals(32, HeatTrial.autoBase(31.7f))
        assertEquals(HeatTrial.BASES.last(), HeatTrial.autoBase(41f)) // 太熱：要先降溫，不能從 42 度開始
    }

    /** 到不了就說清楚，不會將就著開始，也不會一直等。 */
    @Test
    fun refusesToStartWhenTheBaselineCannotBeReached() {
        // 室溫高，最低只到 36.2 度
        val e = runCatching { Phone(40f, room = 36.2f).ready(34f) }.exceptionOrNull()
        assertTrue("$e", e is HeatTrial.CannotReach && "38°C 以上" in e.message!!)
        assertTrue(clock.get() < 15 * 60_000)
        // 模型載著時降不下去：回報最低幾度，讓呼叫端卸載重來
        assertEquals(36.2f, Phone(38f, room = 36.2f).coolTo(35f)!!, 0.01f)
        // 一直在降，但慢到等不完
        clock.set(0)
        val slow = runCatching { runBlocking { trial { PhoneSample(40f - it / 600_000f) }.ready(34f) { _, _ -> } } }.exceptionOrNull()
        assertTrue("$slow", slow is HeatTrial.CannotReach)
        assertTrue(clock.get() <= HeatTrial.COOL_MAX_MS + 5_000)
        val blind = runCatching { runBlocking { trial { PhoneSample(null) }.ready(34f) { _, _ -> } } }.exceptionOrNull()
        assertTrue("$blind", blind is HeatTrial.CannotReach)
        // 怎麼翻都升不上去
        val cold = Phone(30f, up = 0f)
        assertTrue(runCatching { cold.warmTo(35f) }.isFailure)
        assertFalse(cold.boosting)
    }

    @Test
    fun waitsForTheCableToBeUnplugged() {
        Phone(33.6f, plugged = { it < 30_000 }).ready(34f)
        assertTrue(clock.get() >= 30_000)
        clock.set(0)
        val e = runCatching { Phone(33.6f, plugged = { true }).ready(34f) }.exceptionOrNull()
        assertEquals(HeatTrial.PLUGGED, e?.message)
    }

    /** 從頭到尾的紀錄：每一段花多久、溫度曲線、馬上寫進檔案。 */
    @Test
    fun traceKeepsEveryPhaseAndTheCurve() {
        val file = File(File(System.getProperty("java.io.tmpdir"), "heat-${System.nanoTime()}"), "trace.csv")
        clock.set(0)
        val trace = HeatTrace(file, clock::get)
        trace.add(PhoneSample(30f)) // 還沒開始：不記
        trace.begin("m", HeatWay.NPU_BURST)
        var t = 38f
        fun go(p: HeatTrace.Phase, seconds: Int, perSecond: Float, watts: Double) {
            trace.phase(p)
            repeat(seconds / 2) {
                if (p == HeatTrace.Phase.RUN) trace.translated(it)
                trace.add(PhoneSample(t, watts, headroom = 0.5f))
                clock.addAndGet(2_000)
                t += perSecond * 2
            }
        }
        go(HeatTrace.Phase.COOL, 60, -0.05f, 2.0)
        go(HeatTrace.Phase.LOAD, 10, 0.1f, 9.0)
        go(HeatTrace.Phase.BASE, 20, 0.05f, 9.0)
        go(HeatTrace.Phase.RUN, 60, 0.02f, 12.0)
        go(HeatTrace.Phase.AFTER, 30, -0.01f, 3.0)
        assertEquals("降溫 60 秒（38.0 → 35.0°C）、載入 10 秒（35.0 → 36.0°C）、回到基準 20 秒（36.0 → 37.0°C）", trace.preparation())
        val points = trace.points()
        assertEquals(listOf(0, 15, 30, 45, 60, 75), points.map { it.s })
        assertEquals(37f, points[0].c!!, 0.01f)
        assertEquals(12.0, points[1].w!!, 1e-6)
        assertEquals(3.0, points[5].w!!, 1e-6)
        val lines = file.readLines()
        assertEquals(1 + 90, lines.size)
        assertEquals(HeatTrace.HEADER.split(",").size, lines[1].split(",").size)
        assertTrue(lines[1], lines[1].startsWith("0.0,m,npu_burst,cool,38.0,2.00,0.500,0,"))
        assertTrue(HeatReport.curve(points).all(HeatReport::isDetail))
        // 下一種跑法從頭算
        trace.begin("m", HeatWay.CPU)
        assertEquals("", trace.preparation())
        assertEquals(emptyList<HeatPoint>(), trace.points())
        file.parentFile!!.deleteRecursively()
    }

    /** 回報到 GitHub：網址不能太長；放不下時先省曲線，最後才少放幾筆。內容只有測試的數字。 */
    @Test
    fun issueFitsInTheUrl() {
        val phone = HeatIssue.Phone("asus ASUSAI2501C", "SM8750", "16", "2.0.0")
        val points = List(16) { HeatPoint(it * 15, 35.4f + it / 10f, 11.7, it * 20, 0.6f) }
        fun run(model: String, way: HeatWay, case: Boolean) =
            HeatRun(model, way, "12-31 09:55", 240, 180_000, 35.4f, 36.3f, 11.7, 2.0, 0.7, 0.8, baseC = 35, env = HeatEnv(case), points = points)
        val one = HeatIssue.draft(listOf(run("galtransl-v4-4b", HeatWay.NPU_BURST, false)), phone)
        assertTrue(one.body, "|galtransl-v4-4b|NPU_BURST|35|240|0.75|35.4|36.3|11.7|2.0|8.8|" in one.body)
        assertTrue(one.body, "沒有手機殼・沒有風扇" in one.body && "C 35.4 35.5" in one.body)
        assertTrue(one.url.startsWith(HeatIssue.NEW_ISSUE + "?title=") && " " !in one.url && "+" !in one.url)
        val many = listOf(true, false).flatMap { c -> listOf("sakura-14b-v2-npu", "galtransl-v4-4b", "hy-mt3-1.8b").flatMap { m -> HeatWay.entries.map { run(m, it, c) } } }
        val big = HeatIssue.draft(many, phone)
        assertTrue("${big.longest}", big.longest <= HeatIssue.MAX_URL && big.longest > big.url.length)
        assertTrue(big.body.lines().count { it.startsWith("|hy-mt3") } >= 7)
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
        // 基準溫度不同：耗電還能比，升幾度不能比
        val other = HeatReport.compare(listOf(burst, saver.copy(baseC = 37))).last()
        assertTrue(other, "+60%" in other && "每升 1°C" !in other)
        // 溫度、耗電都讀不到也要寫得出來
        val blind = burst.copy(way = HeatWay.CPU, startC = null, peakC = null, watts = null)
        assertEquals(3, HeatReport.lines(blind).size)
        assertTrue(HeatReport.compare(listOf(burst, blind)).last().startsWith("CPU：一開始的速度 +0%"))
    }

    @Test
    fun resultsFromSeveralSessionsAreKeptTogether() {
        val file = File(File(System.getProperty("java.io.tmpdir"), "heat-${System.nanoTime()}"), "runs.json")
        fun run(model: String, way: HeatWay, n: Int, env: HeatEnv = HeatEnv()) = HeatRun(model, way, "t", n, 1000, 35f, 36f, null, null, 1.0, 1.0, env = env)
        assertEquals(emptyList<HeatRun>(), HeatHistory(file).all())
        HeatHistory(file).put(run("a", HeatWay.CPU, 1))
        HeatHistory(file).put(run("a", HeatWay.NPU_BURST, 2))
        HeatHistory(file).put(run("b", HeatWay.CPU, 3))
        HeatHistory(file).put(run("a", HeatWay.CPU, 4)) // 再測一次：換成新的
        assertEquals(listOf(HeatWay.CPU to 4, HeatWay.NPU_BURST to 2), HeatHistory(file).of("a", HeatEnv()).map { it.way to it.sentences })
        assertEquals(1, HeatHistory(file).of("b", HeatEnv()).size)
        // 散熱條件不同的不混在一起比
        val bare = HeatEnv(case = false)
        HeatHistory(file).put(run("a", HeatWay.CPU, 5, bare))
        assertEquals(listOf(5), HeatHistory(file).of("a", bare).map { it.sentences })
        assertEquals(2, HeatHistory(file).of("a", HeatEnv()).size)
        file.writeText("壞掉")
        assertEquals(emptyList<HeatRun>(), HeatHistory(file).all())
        file.parentFile!!.deleteRecursively()
    }

    /** 先測不熱的，全速放最後（只有「一起」更熱）。 */
    @Test
    fun coolestWaysComeFirst() {
        assertEquals(listOf(HeatWay.NPU_SAVER, HeatWay.NPU_BALANCED, HeatWay.NPU_HIGH, HeatWay.NPU_BURST), HeatPlan().ways.sorted())
        assertEquals(HeatWay.BOTH, HeatWay.entries.last())
        // 比較時還是和全速比，不管測的順序
        val a = HeatTrial.summarize("m", HeatWay.NPU_SAVER, "", 35, measured(listOf(25, 25), 35f, 37f, 6.0), null, null)
        val b = HeatTrial.summarize("m", HeatWay.NPU_BURST, "", 35, measured(listOf(20, 20), 35f, 39f, 12.0), null, null)
        assertTrue("和「NPU 全速" in HeatReport.compare(listOf(a, b)).first())
    }

    /** 回報只附還沒回報過的；都回報過了就給全部。舊版存的當作回報過。 */
    @Test
    fun onlyNewRunsAreReported() {
        val file = File(File(System.getProperty("java.io.tmpdir"), "heat-${System.nanoTime()}"), "runs.json")
        val h = HeatHistory(file)
        fun run(way: HeatWay, reported: Boolean) = HeatRun("m", way, "t", 1, 1000, 35f, 36f, null, null, 1.0, 1.0, reported = reported)
        h.put(run(HeatWay.CPU, true))
        assertFalse("舊版的檔案沒有這一項", "reported" in file.readText())
        assertEquals(listOf(HeatWay.CPU), h.toReport().map { it.way })
        h.put(run(HeatWay.NPU_SAVER, false))
        h.put(run(HeatWay.NPU_BURST, false))
        val first = h.toReport()
        assertEquals(listOf(HeatWay.NPU_SAVER, HeatWay.NPU_BURST), first.map { it.way })
        h.markReported(first)
        assertEquals(3, h.toReport().size)
        h.put(run(HeatWay.CPU, false)) // 重測一次：是新的
        assertEquals(listOf(HeatWay.CPU), h.toReport().map { it.way })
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
