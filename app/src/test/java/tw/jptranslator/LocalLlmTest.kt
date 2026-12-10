package tw.jptranslator

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import tw.jptranslator.engine.llm.LlamaNative
import tw.jptranslator.engine.llm.LlmBackend
import tw.jptranslator.engine.llm.LlmBudget
import tw.jptranslator.engine.llm.LlmConfig
import tw.jptranslator.engine.llm.LlmException
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.models.Sampling
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * [LocalLlm] 的排程：同時留幾個模型、背景載入時其他模型照常翻譯、載完自動接手。
 * 用假的原生層（不需要真的模型）：「翻譯」的結果是「模型名稱:提示」。
 */
class LocalLlmTest {

    /** 假的 llama.cpp：每個模型一個代號，記錄載入、卸載的順序；載入可以設定要卡住多久。 */
    private class FakeBackend : LlmBackend {
        val nextHandle = AtomicLong(1)
        val names = ConcurrentHashMap<Long, String>()
        val log: MutableList<String> = Collections.synchronizedList(ArrayList())

        /** 載入這個檔名時，等到 latch 放開才回傳（模擬很慢的載入）。 */
        val gates = ConcurrentHashMap<String, CountDownLatch>()
        val failing: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** 正在跑的那一趟用哪個模型（null = 沒有在跑）。 */
        @Volatile
        var running: String? = null

        override fun init() {}

        override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int): Long {
            val name = File(path).name
            log += "load $name on ${Thread.currentThread().name}"
            gates[name]?.await(10, TimeUnit.SECONDS)
            if (name in failing) return 0
            val h = nextHandle.getAndIncrement()
            names[h] = name
            return h
        }

        override fun free(handle: Long) {
            log += "free ${names.remove(handle)}"
        }

        override fun setThreads(handle: Long, threads: Int, threadsBatch: Int) {}
        override fun modelInfo(handle: Long) = ""
        override fun hasChatTemplate(handle: Long) = false
        override fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray? = null
        override fun systemInfo() = ""
        override fun devices() = ""

        override fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback): Int {
            val name = names[handle] ?: error("用了已經卸載的模型 $handle")
            running = name
            try {
                // 一格一格要請求，馬上回答（模型名稱:提示）
                while (true) {
                    val prompt = callback.next(0) ?: break
                    Thread.sleep(5)
                    callback.onToken(0, "$name:${prompt.toString(Charsets.UTF_8)}".toByteArray())
                    callback.onDone(0, 1)
                }
            } finally {
                running = null
            }
            return 0
        }
    }

    private lateinit var dir: File
    private lateinit var backend: FakeBackend

    @Before
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "llmtest-${System.nanoTime()}").apply { mkdirs() }
        backend = FakeBackend()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    /** 建一個假的模型檔，大小 [mb] MB（只寫檔案長度，不真的佔空間）。 */
    private fun model(name: String, mb: Int = 100): LlmModel {
        val f = File(dir, name)
        java.io.RandomAccessFile(f, "rw").use { it.setLength(mb * 1024L * 1024L) }
        return LlmModel(f, name)
    }

    /** 假的時鐘（「最近用過」的判斷用）。 */
    @Volatile
    private var now = 1_000_000L

    @Volatile
    private var cfg = LlmConfig()

    private fun llm(maxModels: Int = 2, maxMb: Long = 10_000) =
        LocalLlm(backend, config = { cfg }, budget = { LlmBudget(maxModels, maxMb * 1024 * 1024) }, clock = { now })

    /** 記憶體裡模型的名字（照檔名）。 */
    private fun loadedFiles() = backend.names.values.sorted()

    private suspend fun LocalLlm.say(m: LlmModel, text: String) =
        generate(m, Sampling(), 16) { text }

    private suspend fun waitUntil(what: String, cond: () -> Boolean) {
        withTimeout(5000) { while (!cond()) delay(5) }.also { assertTrue(what, cond()) }
    }

    @Test
    fun keepsSeveralModelsAndEvictsTheLeastRecentlyUsed() = runBlocking {
        val llm = llm(maxModels = 2)
        val a = model("a.gguf")
        val b = model("b.gguf")
        val c = model("c.gguf")
        assertEquals("a.gguf:1", llm.say(a, "1"))
        assertEquals("b.gguf:2", llm.say(b, "2"))
        // a 和 b 都留著：再用 a 不用重新載入
        assertEquals("a.gguf:3", llm.say(a, "3"))
        assertEquals(2, backend.log.count { it.startsWith("load") })
        assertTrue(llm.isReady(a) && llm.isReady(b))
        // 第三個：卸掉最久沒用的 b（a 剛剛才用過）
        assertEquals("c.gguf:4", llm.say(c, "4"))
        assertTrue("free b.gguf" in backend.log)
        assertFalse("free a.gguf" in backend.log)
        assertTrue(llm.isReady(a) && llm.isReady(c) && !llm.isReady(b))
        assertEquals(listOf("c.gguf", "a.gguf"), llm.loaded.value)
    }

    @Test
    fun budgetInBytesLimitsWhatStaysLoaded() = runBlocking {
        // 最多 3 個，但加起來不能超過 1000 MB
        val llm = llm(maxModels = 3, maxMb = 1000)
        val small = model("small.gguf", 300)
        val mid = model("mid.gguf", 500)
        val big = model("big.gguf", 900)
        llm.say(small, "x")
        llm.say(mid, "x")
        assertTrue(llm.isReady(small) && llm.isReady(mid))
        // 900 MB 的放不下其他的：全部卸掉
        llm.say(big, "x")
        assertEquals(listOf("big.gguf"), llm.loaded.value)
        // 比預算還大的也可以載入（只是只留它一個）
        val huge = model("huge.gguf", 1500)
        assertEquals("huge.gguf:y", llm.say(huge, "y"))
        assertEquals(listOf("huge.gguf"), llm.loaded.value)
        assertFalse(llm.canKeepTogether(small, big))
        assertTrue(llm.canKeepTogether(small, mid))
    }

    @Test
    fun backgroundLoadDoesNotBlockTheModelAlreadyLoaded() = runBlocking {
        val llm = llm(maxModels = 2)
        val fast = model("fast.gguf")
        val slow = model("slow.gguf")
        llm.say(fast, "warm")
        val gate = CountDownLatch(1)
        backend.gates["slow.gguf"] = gate
        llm.prefetch(slow)
        waitUntil("開始背景載入") { llm.isLoading(slow) }
        assertTrue(llm.status.value.let { it is LlmStatus.Loading && it.background })
        // 背景載入還卡著：要用 slow 的請求先排在旁邊，用 fast 的照樣馬上翻
        val waiting = async { llm.say(slow, "later") }
        delay(50)
        assertFalse(waiting.isCompleted)
        assertEquals("fast.gguf:now", withTimeout(2000) { llm.say(fast, "now") })
        assertEquals("fast.gguf:again", withTimeout(2000) { llm.say(fast, "again") })
        // 載入是在另一條執行緒上做的
        assertTrue(backend.log.any { it == "load slow.gguf on llm-loader" })
        gate.countDown()
        assertEquals("slow.gguf:later", withTimeout(2000) { waiting.await() })
        assertTrue(llm.isReady(slow) && llm.isReady(fast) && !llm.isLoading(slow))
        assertEquals("只載入一次", 1, backend.log.count { it.startsWith("load slow.gguf") })
    }

    @Test
    fun failedBackgroundLoadFailsTheWaitingRequests() = runBlocking {
        val llm = llm()
        val ok = model("ok.gguf")
        val broken = model("broken.gguf")
        llm.say(ok, "x")
        backend.failing += "broken.gguf"
        val gate = CountDownLatch(1)
        backend.gates["broken.gguf"] = gate
        llm.prefetch(broken)
        waitUntil("開始背景載入") { llm.isLoading(broken) }
        val waiting = async { runCatching { llm.say(broken, "y") } }
        delay(30)
        gate.countDown()
        val result = withTimeout(2000) { waiting.await() }
        assertTrue(result.exceptionOrNull() is LlmException)
        assertTrue(llm.status.value is LlmStatus.Error)
        // 原本的模型不受影響
        assertEquals("ok.gguf:z", llm.say(ok, "z"))
        assertFalse(llm.isLoading(broken))
    }

    @Test
    fun prefetchWithRoomForOnlyOneModelSwapsInsteadOfDoublingUp() = runBlocking {
        val llm = llm(maxModels = 1)
        val a = model("a.gguf")
        val b = model("b.gguf")
        llm.say(a, "x")
        assertFalse(llm.canKeepTogether(a, b))
        // a 剛用過：不為了背景載入把它卸掉
        llm.prefetch(b)
        delay(100)
        assertFalse(llm.isReady(b) || llm.isLoading(b))
        now += LocalLlm.BUSY_MS + 1
        llm.prefetch(b)
        waitUntil("b 載好") { llm.isReady(b) }
        assertFalse("只能留一個：a 先卸掉", llm.isReady(a))
        assertEquals(listOf("b.gguf"), llm.loaded.value)
        // 背景載入時唯一的模型也被卸掉了：狀態是一般的載入，不是「邊載邊翻」
        assertTrue(backend.log.indexOf("free a.gguf") < backend.log.indexOfFirst { it.startsWith("load b.gguf") })
    }

    @Test
    fun prefetchTwiceOrOfALoadedModelDoesNothing() = runBlocking {
        val llm = llm()
        val a = model("a.gguf")
        llm.say(a, "x")
        llm.prefetch(a)
        val b = model("b.gguf")
        llm.prefetch(b)
        llm.prefetch(b)
        waitUntil("b 載好") { llm.isReady(b) }
        delay(50)
        assertEquals(1, backend.log.count { it.startsWith("load a.gguf") })
        assertEquals(1, backend.log.count { it.startsWith("load b.gguf") })
    }

    @Test
    fun ensureLoadedWhileTheSameModelLoadsInBackgroundKeepsOneCopy() = runBlocking {
        val llm = llm()
        val a = model("a.gguf")
        val gate = CountDownLatch(1)
        backend.gates["a.gguf"] = gate
        llm.prefetch(a)
        waitUntil("開始背景載入") { llm.isLoading(a) }
        backend.gates.remove("a.gguf")
        // 「現在就要」：另外載一份（不等背景那份，免得卡住翻譯執行緒）
        llm.ensureLoaded(a)
        gate.countDown()
        waitUntil("背景那份也載完") { !llm.isLoading(a) }
        delay(50)
        // 兩份裡只留一份，另一份馬上放掉，不會漏
        assertEquals(1, backend.names.size)
        assertEquals("a.gguf:x", llm.say(a, "x"))
    }

    @Test
    fun unloadAndTrim() = runBlocking {
        val llm = llm(maxModels = 3)
        val a = model("a.gguf")
        val b = model("b.gguf")
        val c = model("c.gguf")
        llm.say(a, "x")
        llm.say(b, "x")
        llm.say(c, "x")
        llm.unload(b.file)
        assertEquals(listOf("c.gguf", "a.gguf"), llm.loaded.value)
        llm.trimTo(1)
        waitUntil("只留最近用過的") { llm.loaded.value == listOf("c.gguf") }
        llm.unload()
        assertEquals(emptyList<String>(), llm.loaded.value)
        assertEquals(LlmStatus.Idle, llm.status.value)
        assertEquals(0, backend.names.size)
    }

    // ── 第二次審查找到的情況 ─────────────────────────────────────────

    @Test
    fun backgroundLoadFinishingDuringABenchmarkIsNotLost() = runBlocking {
        val llm = llm(maxModels = 3)
        val a = model("a.gguf")
        val b = model("b.gguf")
        llm.say(a, "x")
        val gate = CountDownLatch(1)
        backend.gates["b.gguf"] = gate
        llm.prefetch(b)
        waitUntil("開始背景載入") { llm.isLoading(b) }
        // 測速跑到一半，背景載入完成
        val bench = async {
            llm.benchmark(a, Sampling(), 4, 2, 16, List(20) { i -> { _: (String?, String) -> String? -> "p$i" } })
        }
        delay(20)
        gate.countDown()
        val perf = withTimeout(5000) { bench.await() }
        assertEquals("測速的 20 句都有跑到", 20, perf.requests)
        waitUntil("b 載好（完成的通知沒有被測速吃掉）") { llm.isReady(b) && !llm.isLoading(b) }
        assertEquals("b.gguf:y", llm.say(b, "y"))
        assertEquals(listOf("a.gguf", "b.gguf"), loadedFiles())
    }

    @Test
    fun failedLoadWhileOtherWorkArrivesFailsOnlyThatRequest() = runBlocking {
        val llm = llm(maxModels = 3)
        val c = model("c.gguf")
        val bad = model("bad.gguf")
        backend.failing += "bad.gguf"
        val gate = CountDownLatch(1)
        backend.gates["bad.gguf"] = gate
        val failing = async { runCatching { llm.say(bad, "x") } }
        delay(30) // 翻譯執行緒正在載入 bad
        llm.prefetch(c) // 其他執行緒在這時送來工作
        gate.countDown()
        assertTrue(withTimeout(3000) { failing.await() }.exceptionOrNull() is LlmException)
        waitUntil("c 有被載入（沒有被當成失敗的請求丟掉）") { llm.isReady(c) }
        assertEquals("c.gguf:z", llm.say(c, "z"))
    }

    @Test
    fun budgetHoldsEvenWhenALoadedModelIsNeededDuringABackgroundLoad() = runBlocking {
        // 最多 2 個、加起來 1000 MB：big 900 MB 正在用，背景載入 small 300 MB 放不下 → 不載
        val llm = llm(maxModels = 2, maxMb = 1000)
        val big = model("big.gguf", 900)
        val small = model("small.gguf", 300)
        llm.say(big, "x")
        llm.prefetch(small)
        delay(100)
        assertFalse("big 才剛用過：不為了背景載入把它卸掉", llm.isLoading(small) || llm.isReady(small))
        assertTrue(llm.isReady(big))
        // 一段時間沒人用 big 了：可以卸掉它、背景載入 small
        now += LocalLlm.BUSY_MS + 1
        val gate = CountDownLatch(1)
        backend.gates["small.gguf"] = gate
        llm.prefetch(small)
        waitUntil("開始背景載入") { llm.isLoading(small) }
        assertFalse(llm.isReady(big))
        // 這時又有人要 big（例如影片轉字幕的下一句）：只好載入，但等 small 載好後總量要回到預算內
        val again = async { llm.say(big, "y") }
        assertEquals("big.gguf:y", withTimeout(3000) { again.await() })
        gate.countDown()
        waitUntil("small 載好") { llm.isReady(small) }
        delay(50)
        assertEquals("同時只留得下一個", listOf("small.gguf"), loadedFiles())
    }

    @Test
    fun requestsParkedBeforeASettingsChangeStillComplete() = runBlocking {
        val llm = llm(maxModels = 3)
        val a = model("a.gguf")
        val b = model("b.gguf")
        llm.say(a, "x")
        val gate = CountDownLatch(1)
        backend.gates["b.gguf"] = gate
        llm.prefetch(b)
        waitUntil("開始背景載入") { llm.isLoading(b) }
        val parked = async { llm.say(b, "y") }
        delay(30)
        // 背景載入途中改了 context 長度
        cfg = cfg.copy(nCtx = 2048)
        backend.gates.remove("b.gguf")
        gate.countDown()
        assertEquals("b.gguf:y", withTimeout(3000) { parked.await() })
        delay(50)
        assertEquals("同一個檔案只留一份", 1, backend.names.values.count { it == "b.gguf" })
    }

    @Test
    fun unloadDuringABackgroundLoadDoesNotLeakIt() = runBlocking {
        val llm = llm(maxModels = 3)
        val a = model("a.gguf")
        val b = model("b.gguf")
        llm.say(a, "x")
        val gate = CountDownLatch(1)
        backend.gates["b.gguf"] = gate
        llm.prefetch(b)
        waitUntil("開始背景載入") { llm.isLoading(b) }
        val parked = async { runCatching { llm.say(b, "y") } }
        delay(30)
        llm.unload()
        gate.countDown()
        assertTrue(withTimeout(3000) { parked.await() }.exceptionOrNull() is LlmException)
        delay(50)
        assertEquals("載好的那一份馬上放掉", emptyList<String>(), loadedFiles())
        assertFalse(llm.isLoading(b))
        // 刪掉模型檔時也一樣
        val gate2 = CountDownLatch(1)
        backend.gates["b.gguf"] = gate2
        llm.prefetch(b)
        waitUntil("開始背景載入") { llm.isLoading(b) }
        llm.unload(b.file)
        gate2.countDown()
        delay(100)
        assertEquals(emptyList<String>(), loadedFiles())
        // 記憶體不夠時的 trimTo 也會取消
        val gate3 = CountDownLatch(1)
        backend.gates["b.gguf"] = gate3
        llm.say(a, "x")
        llm.prefetch(b)
        waitUntil("開始背景載入") { llm.isLoading(b) }
        llm.trimTo(1)
        gate3.countDown()
        delay(100)
        assertEquals(listOf("a.gguf"), loadedFiles())
    }

    @Test
    fun prefetchKeepsTheStandInAndRecentlyUsedModels() = runBlocking {
        val llm = llm(maxModels = 2)
        val a = model("a.gguf")
        val b = model("b.gguf")
        val c = model("c.gguf")
        llm.say(a, "x")
        llm.say(b, "x")
        // 兩個都剛用過：背景載入 c 要卸掉其中一個 → 不載
        llm.prefetch(c)
        delay(100)
        assertFalse(llm.isReady(c) || llm.isLoading(c))
        // 一段時間後：照理會卸最久沒用的 a，但 a 是等一下要拿來頂替的 → 卸 b
        now += LocalLlm.BUSY_MS + 1
        llm.prefetch(c, keep = a)
        waitUntil("c 載好") { llm.isReady(c) }
        assertEquals(listOf("a.gguf", "c.gguf"), loadedFiles())
    }

    @Test
    fun noBackgroundLoadOnGpuAndNoRetryStormAfterAFailure() = runBlocking {
        val llm = llm(maxModels = 3)
        val a = model("a.gguf")
        cfg = cfg.copy(gpuLayers = 99)
        assertFalse(llm.backgroundLoadSupported())
        llm.prefetch(a)
        delay(100)
        assertEquals("用 GPU 時不背景載入", 0, backend.log.count { it.startsWith("load") })
        cfg = cfg.copy(gpuLayers = 0)
        val bad = model("bad.gguf")
        backend.failing += "bad.gguf"
        llm.prefetch(bad)
        waitUntil("失敗了") { llm.status.value is LlmStatus.Error }
        repeat(5) { llm.prefetch(bad) }
        delay(100)
        assertEquals("剛失敗過：不要每一句都重試", 1, backend.log.count { it.startsWith("load bad.gguf") })
        assertEquals("bad.gguf", (llm.status.value as LlmStatus.Error).name)
        now += LocalLlm.RETRY_FAILED_MS + 1
        llm.prefetch(bad)
        waitUntil("過一陣子會再試") { backend.log.count { it.startsWith("load bad.gguf") } == 2 }
    }

    @Test
    fun budgetForDevice() {
        val gb = 1L shl 30
        assertEquals(1, LlmBudget.forDevice(8 * gb).maxModels)
        assertEquals(2, LlmBudget.forDevice(12 * gb - 600L * 1024 * 1024).maxModels)
        assertEquals(3, LlmBudget.forDevice(16 * gb - 900L * 1024 * 1024).maxModels)
        assertEquals(3, LlmBudget.forDevice(24 * gb).maxModels)
        // 12 GB 的手機：Hy-MT3 1.8B（1.26 GB）和 GalTransl（2.63 GB）可以同時留著
        assertTrue(LlmBudget.forDevice(12 * gb).maxBytes > (1.26 + 2.63) * gb)
        // 使用者指定
        assertEquals(1, LlmBudget.forDevice(24 * gb, override = 1).maxModels)
        assertEquals(2, LlmBudget.forDevice(8 * gb, override = 2).maxModels)
        try {
            // 不合理的值當作自動
            assertEquals(3, LlmBudget.forDevice(24 * gb, override = 9).maxModels)
        } catch (e: Throwable) {
            fail(e.toString())
        }
    }
}
