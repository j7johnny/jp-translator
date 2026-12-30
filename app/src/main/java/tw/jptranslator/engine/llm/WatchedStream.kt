package tw.jptranslator.engine.llm

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 收一段「一個字一個字冒出來」的產生結果，太久沒有動靜就放棄。
 *
 * NPU 的執行環境（GenieX）等 NPU 回覆時沒有逾時：NPU 不回覆，它就永遠不回來。
 * 手機上發生過一次：翻譯卡住 9 分鐘、佔滿一顆核心，之後所有翻譯都排在它後面，最後整個 App 被系統關掉。
 * 所以產生放在另一條執行緒上，翻譯執行緒在這裡等；放棄之後那條執行緒就不管它了（沒有辦法從外面停掉）。
 */
class WatchedStream(
    /** 第一個字最久等多久（要先讀完整段提示）；之後兩個字之間最久多久；叫停之後最久多久要真的結束。 */
    private val firstMs: Long = 15_000,
    private val nextMs: Long = 8_000,
    private val stopMs: Long = 8_000,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    sealed interface Outcome {
        val tokens: Int

        data class Done(override val tokens: Int) : Outcome
        data class Failed(override val tokens: Int, val error: Throwable) : Outcome

        /** 沒有回應：[waitedMs] 毫秒沒有動靜。 */
        data class Hung(override val tokens: Int, val waitedMs: Long) : Outcome
    }

    private sealed interface Event {
        class Token(val text: String) : Event
        class End(val error: Throwable?) : Event
    }

    private val events = LinkedBlockingQueue<Event>()

    // 給產生的那一邊呼叫（任何執行緒）
    fun token(text: String) = events.put(Event.Token(text))
    fun end(error: Throwable? = null) = events.put(Event.End(error))

    /**
     * 等到結束、失敗或沒有回應為止。[onToken] 回傳 false 代表不用再產生了，這時呼叫 [stop]（只叫一次），之後的字都不要。
     */
    fun collect(onToken: (String) -> Boolean, stop: () -> Unit): Outcome {
        var tokens = 0
        var stopped = false
        var idle = 0L
        var last = clock()
        while (true) {
            val e = events.poll(SLICE_MS, TimeUnit.MILLISECONDS)
            val now = clock()
            // App 在背景被系統凍結時時鐘照走，解凍後一次跳很多：每一段最多只算 1 秒，才不會冤枉它
            idle += (now - last).coerceIn(0, 1_000)
            last = now
            when (e) {
                is Event.End -> return if (e.error != null) Outcome.Failed(tokens, e.error) else Outcome.Done(tokens)
                is Event.Token -> if (!stopped) {
                    tokens++
                    idle = 0
                    if (!onToken(e.text)) {
                        stopped = true
                        stop()
                        last = clock()
                    }
                }
                null -> {}
            }
            val limit = if (stopped) stopMs else if (tokens == 0) firstMs else nextMs
            if (idle >= limit) return Outcome.Hung(tokens, idle)
        }
    }

    companion object {
        private const val SLICE_MS = 250L

        /** NPU 產生失敗（和 llama.cpp 那邊的一般錯誤同一個值）。 */
        const val FAILED = -1

        /**
         * 這一句怎麼回報：成功是產生了幾個 token，失敗是負的錯誤碼。
         * 翻到一半出錯也是失敗：不能把半截譯文當成翻好了，呼叫端會改用 CPU 把整句重翻。
         * [stopped]：是我們自己叫停的（已經翻完，或使用者取消），之後才來的錯誤不算。
         */
        fun status(error: Throwable?, stopped: Boolean, tokens: Int): Int = when {
            error == null || stopped -> tokens
            // 已經開始翻才說太長：不是原文太長，一樣用 CPU 重翻（那邊的內容長度可以比較長）
            tokens == 0 && tooLong(error) -> LlamaNative.ERR_PROMPT_TOO_LONG
            else -> FAILED
        }

        private fun tooLong(t: Throwable): Boolean {
            val m = (t.message ?: "").lowercase()
            return "context" in m || "n_ctx" in m || "too long" in m || "exceed" in m
        }
    }
}
