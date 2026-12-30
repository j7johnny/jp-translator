package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.llm.LlamaNative
import tw.jptranslator.engine.llm.WatchedStream
import tw.jptranslator.engine.llm.WatchedStream.Outcome
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** NPU 不回覆時，翻譯執行緒要走得掉（手機上卡過 9 分鐘）。 */
class WatchedStreamTest {

    private fun stream() = WatchedStream(firstMs = 1_000, nextMs = 600, stopMs = 600)

    @Test
    fun normalRunReturnsAllTokens() {
        val s = stream()
        thread { repeat(5) { s.token("$it"); Thread.sleep(20) }; s.end() }
        val got = StringBuilder()
        assertEquals(Outcome.Done(5), s.collect({ got.append(it); true }, { error("不該叫停") }))
        assertEquals("01234", got.toString())
    }

    /** 翻到一半出錯：不能把半截譯文當成翻好了。 */
    @Test
    fun anErrorHalfwayIsAFailure() {
        val s = stream()
        s.token("a"); s.token("b"); s.end(IllegalStateException("decode failed"))
        val out = s.collect({ true }, { error("不該叫停") }) as Outcome.Failed
        assertEquals(2, out.tokens)
        assertEquals(WatchedStream.FAILED, WatchedStream.status(out.error, stopped = false, tokens = out.tokens))
        assertEquals(LlamaNative.ERR_PROMPT_TOO_LONG, WatchedStream.status(IllegalStateException("Context length exceeded"), false, 0))
        assertEquals("已經開始翻了：改用 CPU 重翻", WatchedStream.FAILED, WatchedStream.status(IllegalStateException("Context length exceeded"), false, 5))
        assertEquals("自己叫停之後的錯誤不算", 5, WatchedStream.status(IllegalStateException("aborted"), true, 5))
        assertEquals(3, WatchedStream.status(null, false, 3))
    }

    @Test
    fun neverAnsweringIsGivenUp() {
        val t0 = System.nanoTime()
        val out = stream().collect({ true }, {})
        assertTrue("$out", out is Outcome.Hung && out.tokens == 0)
        assertTrue((System.nanoTime() - t0) / 1_000_000 in 900..3_000)
    }

    @Test
    fun stuckInTheMiddleIsGivenUp() {
        val s = stream()
        s.token("a")
        s.token("b")
        val out = s.collect({ true }, {})
        assertTrue("$out", out is Outcome.Hung && out.tokens == 2)
    }

    @Test
    fun stopIsAskedOnceAndLateTokensAreIgnored() {
        val s = stream()
        val stops = AtomicInteger(0)
        val got = StringBuilder()
        s.token("a"); s.token("b"); s.token("c")
        val out = s.collect({ got.append(it); it != "b" }, { stops.incrementAndGet(); thread { Thread.sleep(50); s.end() } })
        assertEquals(Outcome.Done(2), out)
        assertEquals("ab", got.toString())
        assertEquals(1, stops.get())
    }

    /** 叫停了卻還一直產生：不能因為一直有新的字就等下去。 */
    @Test
    fun ignoringStopIsGivenUp() {
        val s = stream()
        val go = thread(isDaemon = true) { runCatching { while (true) { s.token("x"); Thread.sleep(20) } } }
        val out = s.collect({ false }, {})
        go.interrupt()
        assertTrue("$out", out is Outcome.Hung)
    }

    /** App 在背景被系統凍結過：時鐘一次跳很多，不能算成 NPU 沒有回應。 */
    @Test
    fun clockJumpWhileFrozenIsNotAHang() {
        var jump = 0L
        val s = WatchedStream(firstMs = 5_000, nextMs = 5_000, stopMs = 5_000) { System.nanoTime() / 1_000_000 + jump }
        thread { Thread.sleep(100); jump = 600_000; Thread.sleep(400); s.token("a"); s.end() }
        assertEquals(Outcome.Done(1), s.collect({ true }, {}))
    }

    @Test
    fun failureIsPassedOn() {
        val s = stream()
        s.end(IllegalStateException("壞了"))
        val out = s.collect({ true }, {})
        assertTrue(out is Outcome.Failed && out.error.message == "壞了")
    }
}
