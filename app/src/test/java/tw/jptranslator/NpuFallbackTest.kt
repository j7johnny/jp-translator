package tw.jptranslator

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
        override var hung = false
        val live = HashSet<Long>()
        override var lastError: String? = null
        override fun init() {}
        override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int): Long {
            if (loadFails || hung) { lastError = "壞了"; return 0 }
            return next.getAndIncrement().also { live += it }
        }
        override fun free(handle: Long) { check(live.remove(handle)) { "$name 沒有 $handle" } }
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
                if (runStatus >= 0) callback.onToken(0, "$name:${p.toString(Charsets.UTF_8)}".toByteArray())
                callback.onDone(0, runStatus)
            }
            return 0
        }
    }

    private val cpu = Fake("cpu", 1_000_000)
    private val npu = Fake("npu", 1)
    private val routing = RoutingLlmBackend(cpu, npu)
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

    @Test
    fun pageComparisonPicksTheClearlyFasterOne() {
        fun page(cpuMs: Long, npuMs: Long, error: String? = null) = PageCompare(8, 6, 4, cpuMs, 0, npuMs, 0, error)
        // 差不多：照建議（相機、螢幕是 CPU）
        assertEquals(LlmDevice.CPU, page(2000, 1900).winner)
        // 手機實測的兩種情況：平常 CPU 快、很熱時 NPU 快
        assertEquals(LlmDevice.CPU, page(2900, 3500).winner)
        assertEquals(LlmDevice.NPU, page(4500, 3600).winner)
        assertNull(page(2000, 1500, "壞了").winner)

        val best = BenchRow(6, 4)
        val toNpu = Benchmark.applied(Settings(llmParallel = 8), best, LlmDevice.NPU)
        assertEquals(4, toNpu.llmParallel)
        assertEquals(LlmDevice.NPU, toNpu.pinnedDevice(UseCase.SCREEN))
        assertEquals(LlmDevice.NPU, toNpu.pinnedDevice(UseCase.CAMERA))
        assertNull(toNpu.pinnedDevice(UseCase.CONVERSATION))
        // 再測一次改成 CPU 比較好：回到建議組合（不留指定）
        assertTrue(Benchmark.applied(toNpu, best, LlmDevice.CPU).modeDevices.isEmpty())
        // 沒有比較到 NPU：不動
        assertEquals(toNpu.modeDevices, Benchmark.applied(toNpu, best, null).modeDevices)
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
