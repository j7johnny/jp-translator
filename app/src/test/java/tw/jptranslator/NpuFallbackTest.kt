package tw.jptranslator

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.NpuGate
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.llm.LlamaNative
import tw.jptranslator.engine.llm.LlmBudget
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.llm.NpuLlmBackend
import tw.jptranslator.engine.llm.RoutingLlmBackend
import tw.jptranslator.engine.llm.LlmPerf
import tw.jptranslator.engine.translate.BenchRow
import tw.jptranslator.engine.translate.BenchState
import tw.jptranslator.engine.translate.Benchmark
import tw.jptranslator.engine.translate.PageCompare
import tw.jptranslator.models.Sampling
import tw.jptranslator.models.UseCase
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** NPU 不能用、或用到一半壞掉時會退回 CPU；CPU 和 NPU 各留一份；測速的結論套到對的地方。 */
class NpuFallbackTest {

    /** 假的後端：翻譯結果是「名稱:提示」；[loadFails]、[runStatus] 模擬失敗。 */
    private class Fake(private val name: String, firstHandle: Long) : NpuLlmBackend {
        val next = AtomicLong(firstHandle)
        var loadFails = false
        var runStatus = 1
        var tokenMs = 0L

        /** 失敗前先吐出一半。 */
        var halfFirst = false
        override var hung = false

        /** 現在想用的供電模式；工作區開著時是當初開的那個。 */
        var power = "burst"
        private var opened = ""
        override val openPower: String? get() = opened.takeIf { live.isNotEmpty() }

        /** 載入、翻譯、關閉的當下呼叫。 */
        var whileUsing: () -> Unit = {}
        val live = HashSet<Long>()
        override var lastError: String? = null
        override fun init() {}
        override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int): Long {
            whileUsing()
            if (loadFails || hung) { lastError = "壞了"; return 0 }
            if (live.isEmpty()) opened = power
            return next.getAndIncrement().also { live += it }
        }
        override fun free(handle: Long) { whileUsing(); check(live.remove(handle)) { "$name 沒有 $handle" } }
        override fun setThreads(handle: Long, threads: Int, threadsBatch: Int) {}
        override fun modelInfo(handle: Long) = name
        override fun hasChatTemplate(handle: Long) = false
        override fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray? = null
        override fun systemInfo() = ""
        override fun devices() = ""
        override fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback): Int {
            check(handle in live) { "$name 用了不存在的 $handle" }
            while (true) {
                val p = callback.next(0) ?: break
                whileUsing()
                if (tokenMs > 0) Thread.sleep(tokenMs)
                if (halfFirst) callback.onToken(0, "一半".toByteArray())
                if (runStatus >= 0) callback.onToken(0, "$name:${p.toString(Charsets.UTF_8)}".toByteArray())
                callback.onDone(0, runStatus)
            }
            return 0
        }
    }

    private val cpu = Fake("cpu", 1_000_000)
    private val npu = Fake("npu", 1)
    private val gate = NpuGate()
    private val routing = RoutingLlmBackend(cpu, npu, gate, shared = { false })
    private val llm = LocalLlm(routing, budget = { LlmBudget(3, Long.MAX_VALUE) })
    private val file = File.createTempFile("model", ".gguf").apply { deleteOnExit() }
    private fun model(d: LlmDevice) = LlmModel(file, "m", d)
    private suspend fun say(d: LlmDevice) = llm.generate(model(d), Sampling(), 8) { "x" }

    @Test
    fun cpuAndNpuCopiesOfOneModelStayLoadedTogether() = runBlocking {
        assertEquals("npu:x", say(LlmDevice.AUTO))
        assertEquals("cpu:x", say(LlmDevice.CPU))
        assertTrue(llm.isReady(model(LlmDevice.AUTO)) && llm.isReady(model(LlmDevice.CPU)))
        assertEquals(LlmDevice.NPU, llm.placementOf(model(LlmDevice.AUTO)))
        assertEquals(LlmDevice.CPU, llm.placementOf(model(LlmDevice.CPU)))
        assertFalse(routing.npuFailed(file.path))
    }

    /** 換供電模式：只卸 NPU 上的，下次載入時才是新的模式；一樣的、不能重開的都不動。 */
    @Test
    fun powerModeChangesOnlyWhenTheNpuIsReopened() = runBlocking {
        var ocr = false
        val routing = RoutingLlmBackend(cpu, npu, gate, shared = { ocr })
        val llm = LocalLlm(routing, budget = { LlmBudget(3, Long.MAX_VALUE) })
        suspend fun say(d: LlmDevice) = llm.generate(model(d), Sampling(), 8) { "x" }
        suspend fun fit() = llm.reopenNpu { routing.npuPower != null && routing.npuPower != npu.power && routing.npuCanReopen }
        assertEquals(null, routing.npuPower)
        say(LlmDevice.AUTO)
        say(LlmDevice.CPU)
        assertEquals("burst", routing.npuPower)
        fit()
        assertTrue("一樣的不用重新載入", llm.isReady(model(LlmDevice.AUTO)))
        // 影片開始：換成平衡
        npu.power = "balanced"
        assertEquals("換掉的要說是哪一個，才載得回來", listOf(model(LlmDevice.AUTO)), fit())
        assertFalse(llm.isReady(model(LlmDevice.AUTO)))
        assertTrue("CPU 上的留著", llm.isReady(model(LlmDevice.CPU)))
        assertEquals("npu:x", say(LlmDevice.AUTO))
        assertEquals("balanced", routing.npuPower)
        // 文字辨識也開著：不能收掉重開，照原本的模式繼續
        ocr = true
        npu.power = "burst"
        fit()
        assertTrue(llm.isReady(model(LlmDevice.AUTO)))
        assertEquals("balanced", routing.npuPower)
        assertEquals("npu:x", say(LlmDevice.AUTO))
    }

    /** 正在背景載入時要換模式：等它載完再換，正在等它的翻譯不會失敗。 */
    @Test
    fun changingPowerWaitsForABackgroundLoad() = runBlocking {
        var slow = true
        npu.whileUsing = { if (slow) { slow = false; Thread.sleep(300) } }
        llm.prefetch(model(LlmDevice.AUTO))
        npu.power = "balanced"
        val waiting = async(Dispatchers.Default) { say(LlmDevice.AUTO) }
        llm.reopenNpu { routing.npuPower == "burst" }
        assertEquals("npu:x", waiting.await())
        assertEquals("npu:x", say(LlmDevice.AUTO))
        assertEquals("balanced", routing.npuPower)
    }

    /** 載入翻譯模型時文字辨識也不能碰 NPU（1.9.0-beta3 只有翻譯時會讓開）；用完、失敗後都要讓出來。 */
    @Test
    fun ocrStaysOffTheNpuWhileTheTranslatorUsesIt() = runBlocking {
        var seen = 0
        npu.whileUsing = {
            seen++
            assertFalse("文字辨識不應該輪得到", gate.enter("文字辨識", 0))
        }
        fun free() = gate.enter("文字辨識", 0).also { if (it) gate.leave() }
        assertEquals("npu:x", say(LlmDevice.AUTO))
        assertEquals(2, seen)
        assertTrue(free() && !routing.npuBusy)
        npu.runStatus = -1
        assertTrue(runCatching { say(LlmDevice.AUTO) }.isFailure)
        assertTrue(free() && !routing.npuBusy)
        llm.unload()
        assertTrue(npu.live.isEmpty() && free())
        npu.loadFails = true
        assertTrue(runCatching { say(LlmDevice.NPU) }.isFailure)
        assertTrue(free() && !routing.npuBusy)
        // 用 CPU 不用排隊
        assertTrue(gate.enter("文字辨識", 0))
        assertEquals("cpu:x", say(LlmDevice.CPU))
        gate.leave()
    }

    /** NPU 翻到一半出錯：那半句不能當成結果，之後這個模型改用 CPU。 */
    @Test
    fun halfASentenceFromTheNpuIsNotAResult() = runBlocking {
        npu.halfFirst = true
        npu.runStatus = -1
        assertTrue(runCatching { say(LlmDevice.AUTO) }.isFailure)
        assertTrue(routing.npuFailed(file.path))
        assertEquals("cpu:x", say(LlmDevice.CPU))
    }

    @Test
    fun hungNpuIsNotUsedByAnyModelUntilRestart() = runBlocking {
        assertEquals("npu:x", say(LlmDevice.AUTO))
        npu.hung = true
        npu.runStatus = -1
        assertNotNull(runCatching { say(LlmDevice.AUTO) }.exceptionOrNull())
        // 不只是那個模型：其他模型也不能再用 NPU
        assertTrue(routing.npuHung && routing.npuFailed("/別的模型.gguf"))
        assertEquals("cpu:x", say(LlmDevice.CPU))
    }

    /** 1.9.0-beta9：載入 14B 時 NPU 卡住，又用 CPU 載了一份，記憶體不夠，App 被系統關閉。 */
    @Test
    fun bigModelIsNotLoadedAgainWhileTheHungCopyHoldsTheMemory() = runBlocking {
        val sizes = mapOf(file.path to 9_000_000_000L, "/7b.gguf" to 4_600_000_000L, "/small.gguf" to 1_100_000_000L)
        fun fresh(): Pair<Fake, RoutingLlmBackend> {
            val n = Fake("npu", 1)
            return n to RoutingLlmBackend(cpu, n, NpuGate(), sizeOf = { sizes.getValue(it) })
        }
        fun RoutingLlmBackend.open(path: String, d: LlmDevice) = load(path, 1024, 4, 4, 1, 0, d)

        // 載入時卡住
        val (n1, r1) = fresh()
        val l1 = LocalLlm(r1, budget = { LlmBudget(3, Long.MAX_VALUE) })
        assertNull(r1.refusal(file.path))
        n1.whileUsing = { n1.hung = true }
        for (d in listOf(LlmDevice.AUTO, LlmDevice.CPU, LlmDevice.NPU)) {
            val e = runCatching { l1.generate(model(d), Sampling(), 8) { "x" } }.exceptionOrNull()
            assertTrue("$d：$e", e?.message.orEmpty().contains("重新開啟 App"))
        }
        assertTrue(cpu.live.isEmpty())
        assertNotNull(r1.refusal("/7b.gguf"))
        // 小模型放得下，照樣改用 CPU
        assertNull(r1.refusal("/small.gguf"))
        assertTrue(r1.open("/small.gguf", LlmDevice.AUTO) in cpu.live)

        // 翻到一半卡住：關掉也收不回記憶體
        val (n2, r2) = fresh()
        val h = r2.open(file.path, LlmDevice.AUTO)
        n2.hung = true
        assertNotNull(r2.refusal(file.path))
        r2.free(h)
        assertNotNull(r2.refusal(file.path))

        // 卡住的是小模型：大的還放得下
        val (n3, r3) = fresh()
        n3.whileUsing = { n3.hung = true }
        r3.open("/small.gguf", LlmDevice.AUTO)
        assertNull(r3.refusal(file.path))

        // 只是載入失敗（沒有卡住）：照舊改用 CPU
        val (n4, r4) = fresh()
        n4.loadFails = true
        assertTrue(r4.open(file.path, LlmDevice.AUTO) in cpu.live)
    }

    /** 1.9.2：文字辨識也在 NPU 上時，關掉唯一的翻譯模型再載入別的，NPU 就沒有回應了。工作區不能中斷。 */
    @Test
    fun lastNpuModelStaysOpenUntilTheNextOneIsLoadedWhileOcrIsOnTheNpu() {
        val sizes = mapOf("/a.gguf" to 1_000_000_000L, "/b.gguf" to 1_100_000_000L, "/14b.gguf" to 9_000_000_000L, "/7b.gguf" to 4_600_000_000L)
        var ocr = false
        val r = RoutingLlmBackend(cpu, npu, gate, sizeOf = { sizes.getValue(it) }, shared = { ocr })
        fun open(path: String, d: LlmDevice = LlmDevice.AUTO, ctx: Int = 1024) = r.load(path, ctx, 4, 4, 1, 0, d)

        // 文字辨識沒開：照常關掉
        val a = open("/a.gguf")
        r.free(a)
        assertTrue(npu.live.isEmpty() && !r.npuNeedsRestart)

        ocr = true
        val a2 = open("/a.gguf")
        r.free(a2)
        assertEquals("先留著", setOf(a2), npu.live)
        // 載入下一個的時候，前一個還開著；載好才關
        npu.whileUsing = { assertTrue(npu.live.isNotEmpty()) }
        val b = open("/b.gguf")
        assertEquals(setOf(b), npu.live)
        // 又要用同一個：直接拿回來；內容長度不同的要重新載
        r.free(b)
        assertEquals(b, open("/b.gguf"))
        assertEquals(LlmDevice.NPU, r.placement(b))
        r.free(b)
        val b2 = open("/b.gguf", ctx = 2048)
        assertTrue(b2 != b && npu.live == setOf(b2))
        // 還有別的模型開著：不用留
        val a3 = open("/a.gguf")
        r.free(b2)
        assertEquals(setOf(a3), npu.live)
        // 下一個載入失敗：前一個繼續留著
        r.free(a3)
        npu.loadFails = true
        assertTrue(open("/b.gguf") in cpu.live)
        assertEquals(setOf(a3), npu.live)
        npu.loadFails = false
        // 小的不會因為記憶體吃緊而關
        r.trim()
        assertEquals(setOf(a3), npu.live)

        // 大的留著會佔記憶體：吃緊時真的關掉，之後不再碰 NPU，直接用 CPU
        val big = open("/14b.gguf")
        r.free(big)
        npu.whileUsing = {}
        assertFalse(r.npuNeedsRestart)
        assertTrue(open("/7b.gguf", LlmDevice.CPU) in cpu.live)
        assertTrue(npu.live.isEmpty() && r.npuNeedsRestart && !r.npuHung)
        npu.whileUsing = { throw AssertionError("不能再載入") }
        assertTrue(r.npuFailed("/a.gguf"))
        assertTrue(open("/a.gguf") in cpu.live)
        assertEquals(0L, open("/a.gguf", LlmDevice.NPU))
        assertTrue(r.npuError.value.orEmpty().contains("重新開啟 App"))
    }

    @Test
    fun gateRemembersThatOcrUsedTheNpu() {
        val g = NpuGate()
        g.enter("載入翻譯模型", 0); g.leave()
        assertFalse(g.usedByOcr)
        g.enter("文字辨識：載入 rec-320", 0); g.leave()
        g.enter("載入翻譯模型", 0); g.leave()
        assertTrue(g.usedByOcr)
    }

    @Test
    fun failedNpuLoadFallsBackAndDoesNotKeepTwoCpuCopies() = runBlocking {
        npu.loadFails = true
        assertEquals("cpu:x", say(LlmDevice.AUTO))
        assertTrue(routing.npuFailed(file.path))
        assertNotNull(routing.npuError.value)
        // 之後改要 CPU 的：退到 CPU 的那一份卸掉，記憶體裡只有一份
        assertEquals("cpu:x", say(LlmDevice.CPU))
        assertEquals(1, cpu.live.size)
        // 明確指定 NPU 的不會偷偷改用 CPU
        assertTrue(runCatching { say(LlmDevice.NPU) }.isFailure)
    }

    @Test
    fun failureWhileTranslatingIsRememberedButTooLongIsNot() = runBlocking {
        npu.runStatus = LlamaNative.ERR_PROMPT_TOO_LONG
        assertTrue(runCatching { say(LlmDevice.AUTO) }.isFailure)
        assertFalse(routing.npuFailed(file.path))
        npu.runStatus = -1
        assertTrue(runCatching { say(LlmDevice.AUTO) }.isFailure)
        // 呼叫端一收到失敗就已經記下來了（TranslationService 靠它決定用 CPU 重翻）
        assertTrue(routing.npuFailed(file.path))
    }

    /** 實驗「一起翻」：每一句剛好翻一次，兩邊都有份；NPU 壞掉時是失敗，不會卡住，之後照常。 */
    @Test
    fun cpuAndNpuShareOnePage() = runBlocking {
        cpu.tokenMs = 5
        npu.tokenMs = 5
        val prompts = List(8) { i -> { _: tw.jptranslator.engine.llm.ChatTemplater -> "第 $i 句" } }
        suspend fun together() = llm.benchmarkTogether(model(LlmDevice.CPU), model(LlmDevice.AUTO), Sampling(), 4, 4, 8, prompts)
        val p = together()
        assertEquals(8, p.onCpu + p.onNpu)
        assertTrue("$p", p.onCpu > 0 && p.onNpu > 0)
        // 「溫度比較」：句子還很多，叫停之後把手上的翻完就結束
        val many = List(1000) { prompts[0] }
        val until = System.nanoTime() + 200_000_000
        val q = llm.benchmarkTogether(model(LlmDevice.CPU), model(LlmDevice.AUTO), Sampling(), 4, 1, 8, many) { System.nanoTime() > until }
        assertTrue("$q", q.onCpu > 0 && q.onNpu > 0 && q.onCpu + q.onNpu < 1000)
        npu.runStatus = -1
        assertTrue(runCatching { together() }.isFailure)
        assertEquals("cpu:x", say(LlmDevice.CPU))
        // 記憶體放不下兩份：說清楚，不要偷偷只用一邊
        val small = LocalLlm(RoutingLlmBackend(Fake("cpu", 1_000_000), Fake("npu", 1)), budget = { LlmBudget(1, Long.MAX_VALUE) })
        val e = runCatching { small.benchmarkTogether(model(LlmDevice.CPU), model(LlmDevice.AUTO), Sampling(), 4, 4, 8, prompts) }.exceptionOrNull()
        assertTrue("$e", "記憶體" in e?.message.orEmpty())
    }

    @Test
    fun pageComparisonPicksTheClearlyFasterOne() {
        fun page(cpuMs: Long, npuMs: Long, error: String? = null) = PageCompare(8, 6, 4, cpuMs, 0, npuMs, 0, error)
        // 手機在忙時實測：7.3 對 3.8 秒
        assertEquals(LlmDevice.NPU, page(7300, 3800).winner)
        // 差不多：用 NPU
        assertEquals(LlmDevice.NPU, page(3500, 3800).winner)
        // CPU 明顯快才用 CPU
        assertEquals(LlmDevice.CPU, page(2000, 3500).winner)
        assertNull(page(2000, 1500, "壞了").winner)

        val best = BenchRow(6, 4)
        val toNpu = Benchmark.applied(Settings(llmParallel = 8), best, LlmDevice.NPU)
        assertEquals(4, toNpu.llmParallel)
        // 和建議組合一樣：不留指定
        assertTrue(toNpu.modeDevices.isEmpty())
        val toCpu = Benchmark.applied(toNpu, best, LlmDevice.CPU)
        assertEquals(LlmDevice.CPU, toCpu.pinnedDevice(UseCase.SCREEN))
        assertEquals(LlmDevice.CPU, toCpu.pinnedDevice(UseCase.CAMERA))
        assertNull(toCpu.pinnedDevice(UseCase.CONVERSATION))
        // 再測一次改成 NPU 比較好：回到建議組合
        assertTrue(Benchmark.applied(toCpu, best, LlmDevice.NPU).modeDevices.isEmpty())
        // 沒有比較到 NPU：不動
        assertEquals(toCpu.modeDevices, Benchmark.applied(toCpu, best, null).modeDevices)
    }

    @Test
    fun nearlyEqualSpeedsPreferFewerSentencesAtOnce() {
        // 2026-12-25 手機測速的實際數字：36.5 和 36.9 tok/s 差不到 5%，選同時 4 句的（第一句早出來）
        fun row(parallel: Int, speed: Double) = BenchRow(6, parallel, LlmPerf(145, (speed * 10).toInt(), 0, 10_000, 1, parallel, 8))
        assertEquals(4, BenchState(rows = listOf(row(1, 23.3), row(4, 36.5), row(8, 36.9))).best?.parallel)
        // 明顯比較快才選同時 8 句
        assertEquals(8, BenchState(rows = listOf(row(1, 23.3), row(4, 30.0), row(8, 36.9))).best?.parallel)
        assertNull(BenchState().best)
    }
}
