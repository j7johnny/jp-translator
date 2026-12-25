package tw.jptranslator

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.early.AudioHistory
import tw.jptranslator.engine.early.EarlyEndpoint
import tw.jptranslator.engine.early.EarlyEndpoint.Span
import tw.jptranslator.engine.early.EarlyStats
import tw.jptranslator.engine.early.EarlyTranslator
import tw.jptranslator.engine.llm.EarlyTicket
import tw.jptranslator.engine.llm.LlamaNative
import tw.jptranslator.engine.llm.LlmBackend
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.translate.Translation
import tw.jptranslator.models.Sampling
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** 停頓時先辨識、先翻：猜對直接用，猜錯要丟得乾淨。 */
class EarlyTest {

    // ── 什麼時候開始猜、什麼時候丟 ──

    private val ep = EarlyEndpoint(tolerance = 1600)
    private fun quiet(speaking: Boolean, vararg spans: Span) = ep.onAudio(speaking, false, spans.toList())
    private fun voice(speaking: Boolean = true, vararg spans: Span) = ep.onAudio(speaking, true, spans.toList())

    @Test
    fun pauseThenEndIsReused() {
        voice()
        val g = quiet(true, Span(1000, 20_000)).begun!!
        assertEquals(1000L to 20_000L, g.start to g.end)
        quiet(true)
        // 正式切出來的差一點點沒關係
        assertEquals(g, ep.onSentence(Span(1000, 20_500)))
        assertNull(ep.current)
    }

    @Test
    fun resumedSpeechDropsTheGuessAndNextGuessCoversTheWholeSentence() {
        voice()
        val first = quiet(true, Span(1000, 20_000)).begun!!
        assertEquals(first, voice().dropped)
        assertNull(ep.current)
        // 後半段說完又停頓：這次猜的是整句（從頭開始），不是只有後半段
        val second = quiet(true, Span(26_000, 40_000)).begun!!
        assertEquals(1000L to 40_000L, second.start to second.end)
        assertTrue(second.id > first.id)
        assertEquals(second, ep.onSentence(Span(1000, 40_000)))
    }

    @Test
    fun differentRangeIsNotReused() {
        voice()
        quiet(true, Span(1000, 20_000))
        assertNull(ep.onSentence(Span(1000, 23_000)))
        // 下一句重新開始算
        ep.onAudio(false, false, emptyList())
        voice()
        assertEquals(50_000L, quiet(true, Span(50_000, 60_000)).begun!!.start)
    }

    @Test
    fun noiseOutsideSpeechAndSpeechRightAfterAreNotGuessed() {
        assertNull(quiet(false, Span(0, 3000)).begun)
        // 同一小段聲音裡切好一段、馬上又出聲：不用猜
        val s = voice(true, Span(5000, 9000))
        assertNull(s.begun)
        // 但它的開頭要記得
        assertEquals(5000L, quiet(true, Span(12_000, 20_000)).begun!!.start)
    }

    @Test
    fun historySlicesAcrossChunksAndForgetsOldAudio() {
        val h = AudioHistory()
        for (i in 0 until 5) h.add(FloatArray(100) { (i * 100 + it).toFloat() })
        assertArrayEquals(FloatArray(150) { 180f + it }, h.slice(180, 330), 0f)
        h.keepLast(200)
        assertEquals(300L to 500L, h.begin to h.end)
        assertNull(h.slice(250, 400))
        assertNotNull(h.slice(300, 500))
        assertNull(h.slice(400, 501))
    }

    // ── 提前翻譯 ──

    private val stats = EarlyStats()
    private fun req(text: String, vararg ctx: ContextLine) = EarlyTranslator.Request(text, Lang.JA, ctx.toList())
    private val done = Translation("譯文", "假的", true)

    @Test
    fun rightGuessIsUsedAndPartialsArriveOnlyAfterUse() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val shown = ArrayList<String>()
        val early = EarlyTranslator(this, stats) { r, ticket, partial ->
            assertFalse(ticket.adopted)
            partial("譯")
            gate.await()
            assertTrue(ticket.adopted)
            partial("譯文")
            Translation("${r.text}→譯文", "假的", true)
        }
        early.begin(1, req("a"))
        delay(30)
        assertTrue(shown.isEmpty())
        val w = early.take(1)!!
        val out = async { w.use(System.nanoTime(), 200) { shown += it } }
        delay(30)
        // 接手時先把目前翻到的給畫面，之後繼續更新
        assertEquals(listOf("譯"), shown)
        gate.complete(Unit)
        assertEquals("a→譯文", out.await()!!.text)
        assertEquals(listOf("譯", "譯文"), shown)
        assertEquals(1, stats.score.value.translated)
    }

    @Test
    fun droppedGuessIsCancelledAndNeverComesBack() = runBlocking {
        val started = ArrayList<String>()
        val cancelled = AtomicInteger(0)
        val early = EarlyTranslator(this, stats) { r, _, _ ->
            started += r.text
            try { awaitCancellation() } finally { cancelled.incrementAndGet() }
        }
        early.begin(1, req("a"))
        delay(20)
        early.drop(1)
        delay(20)
        assertEquals(1, cancelled.get())
        // 已經丟掉的事件晚到：不翻
        early.begin(1, req("晚到的"))
        delay(20)
        assertEquals(listOf("a"), started)
        assertNull(early.take(1))
        // 正式的句子對不上猜的那一個：也要停掉
        early.begin(2, req("b"))
        delay(20)
        assertNull(early.take(null))
        delay(20)
        assertEquals(2, cancelled.get())
    }

    @Test
    fun failedGuessGivesNullSoTheNormalWayIsUsed() = runBlocking {
        val early = EarlyTranslator(this, stats) { _, _, _ -> error("壞了") }
        early.begin(1, req("a"))
        assertNull(early.take(1)!!.use(System.nanoTime(), 0) {})
        assertEquals(0, stats.score.value.translated)
    }

    @Test
    fun requestsAreEqualOnlyWithSameContext() {
        val line = ContextLine(Lang.JA, "x", "y")
        assertEquals(req("a", line), req("a", line.copy()))
        assertFalse(req("a", line) == req("a"))
    }

    // ── 翻譯引擎：讓位、停下來、不把翻到一半的當成翻好 ──

    /** 一個字一個字慢慢吐的假引擎：產生 [tokens] 個字，每個 10 毫秒。 */
    private class Slow(val tokens: Int = 50) : LlmBackend {
        val log: MutableList<String> = Collections.synchronizedList(ArrayList())
        override fun init() {}
        override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int) = 1L
        override fun free(handle: Long) {}
        override fun setThreads(handle: Long, threads: Int, threadsBatch: Int) {}
        override fun modelInfo(handle: Long) = ""
        override fun hasChatTemplate(handle: Long) = false
        override fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray? = null
        override fun systemInfo() = ""
        override fun devices() = ""
        override fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback): Int {
            while (true) {
                val p = callback.next(0)?.toString(Charsets.UTF_8) ?: break
                var n = 0
                while (n < tokens) {
                    Thread.sleep(10)
                    n++
                    if (!callback.onToken(0, "$p$n ".toByteArray())) break
                }
                log += "$p:$n"
                callback.onDone(0, n)
            }
            return 0
        }
    }

    private val file = File.createTempFile("early", ".gguf").apply { deleteOnExit() }
    private val model = LlmModel(file, "m")
    private suspend fun LocalLlm.say(p: String, early: EarlyTicket? = null) = generate(model, Sampling(), 99, early = early) { p }

    @Test
    fun realRequestPreemptsAGuessThatIsNotAdopted() = runBlocking {
        val backend = Slow()
        val llm = LocalLlm(backend)
        assertTrue(llm.idle)
        val stopped = CompletableDeferred<Long>()
        val guess = async { runCatching { llm.say("猜", EarlyTicket { stopped.complete(it) }) } }
        delay(100)
        assertFalse(llm.idle)
        val t0 = System.nanoTime()
        val real = llm.say("真")
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(real.trim().endsWith("真50"))
        // 真的要用的幾乎馬上就開始（自己 500 毫秒＋一點點），沒有等猜的那句翻完
        assertTrue("$ms ms", ms < 800)
        // 被擠掉的是失敗，不是「翻到一半的譯文」
        assertTrue(guess.await().isFailure)
        assertTrue(backend.log.first().removePrefix("猜:").toInt() < 25)
        assertTrue(withTimeout(1000) { stopped.await() } < 200)
        assertTrue(llm.idle)
    }

    @Test
    fun adoptedGuessIsFinishedFirst() = runBlocking {
        val backend = Slow(tokens = 20)
        val llm = LocalLlm(backend)
        val ticket = EarlyTicket()
        val guess = async { llm.say("猜", ticket) }
        delay(50)
        ticket.adopt()
        llm.say("真")
        assertTrue(guess.await().trim().endsWith("猜20"))
        assertEquals(listOf("猜:20", "真:20"), backend.log)
    }

    @Test
    fun droppedGuessStillInTheQueueNeverRuns() = runBlocking {
        val backend = Slow(tokens = 20)
        val llm = LocalLlm(backend)
        val real = async { llm.say("真") }
        delay(50)
        val guess: kotlinx.coroutines.Deferred<String> = (this as CoroutineScope).async { llm.say("猜", EarlyTicket()) }
        delay(20)
        guess.cancel()
        real.await()
        llm.say("下一句")
        assertEquals(listOf("真:20", "下一句:20"), backend.log)
    }
}
