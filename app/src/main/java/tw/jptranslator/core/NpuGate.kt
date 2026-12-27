package tw.jptranslator.core

import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * NPU 一次只給一邊用。
 *
 * 翻譯（GenieX）和文字辨識（ONNX Runtime QNN）各有自己的執行環境，互相不知道對方，但在 NPU 上是同一個程式：
 * 一邊中斷，另一邊會等不到回覆。所以載入、編譯、執行、關閉都要先進來這裡。
 * 順便記下最近誰做了什麼（[report]），NPU 沒有回應時才知道之前發生過什麼事。
 */
class NpuGate(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Entry(val at: LocalTime, val what: String, var ms: Long, var times: Int = 1)

    private val turn = Semaphore(1, true)
    private val entries = ArrayDeque<Entry>()
    private var current: Pair<String, Long>? = null
    private var lastUsed = Long.MIN_VALUE

    /** 文字辨識（ONNX Runtime QNN）這次開 App 以來用過 NPU：它的模型一直開著，NPU 上不再只有翻譯。 */
    @Volatile
    var usedByOcr = false
        private set

    /** 輪到了回傳 true（用完要 [leave]）；等超過 [waitMs] 回傳 false。0 是有人在用就馬上放棄。 */
    fun enter(what: String, waitMs: Long): Boolean {
        val ok = if (waitMs <= 0) turn.tryAcquire() else turn.tryAcquire(waitMs, TimeUnit.MILLISECONDS)
        if (ok) synchronized(entries) { current = what to clock() }
        if (ok && OCR_NAMES.any(what::startsWith)) usedByOcr = true
        return ok
    }

    fun leave() {
        synchronized(entries) {
            val (what, from) = current ?: return
            current = null
            lastUsed = clock()
            val ms = lastUsed - from
            val last = entries.lastOrNull()
            if (last?.what == what) {
                last.times++
                last.ms = maxOf(last.ms, ms)
            } else {
                add(Entry(LocalTime.now().truncatedTo(ChronoUnit.SECONDS), what, ms))
            }
        }
        turn.release()
    }

    /** 記下一件不用排隊、但之後查問題時要知道的事。 */
    fun note(what: String) = synchronized(entries) { add(Entry(LocalTime.now().truncatedTo(ChronoUnit.SECONDS), what, -1)) }

    private fun add(e: Entry) {
        entries += e
        while (entries.size > MAX) entries.removeFirst()
    }

    /** 等到 NPU 空閒了 [quietMs]（最多等 [maxMs]）：很花時間的準備工作不要插在一句一句的翻譯中間。 */
    fun awaitQuiet(quietMs: Long, maxMs: Long) {
        val until = clock() + maxMs
        while (clock() < until) {
            val quiet = synchronized(entries) { current == null && (lastUsed == Long.MIN_VALUE || clock() - lastUsed >= quietMs) }
            if (quiet) return
            Thread.sleep(50)
        }
    }

    /** 最近的使用紀錄，一行一項；連續做同一件事合成一行。 */
    fun report(): String = synchronized(entries) {
        val done = entries.map { e -> "${e.at} ${e.what}" + if (e.ms < 0) "" else if (e.times == 1) "：${e.ms} ms" else "：${e.times} 次，最久 ${e.ms} ms" }
        val now = current?.let { (what, from) -> "（還沒結束）$what：已經 ${clock() - from} ms" }
        (done + listOfNotNull(now)).joinToString("\n").ifEmpty { "沒有" }
    }

    companion object {
        private const val MAX = 40

        /** 用文字辨識模型的（見 NpuOcr、Experiments）。 */
        private val OCR_NAMES = listOf("文字辨識", "實驗：")

        /** 連續好幾行一樣的 logcat（時間不算）合成一行，免得把前面的事洗掉。 */
        fun collapse(lines: List<String>): List<String> {
            val out = ArrayList<String>()
            var key: String? = null
            var again = 0
            var last = ""
            fun flush() {
                if (again > 0) out += "　（同樣的又出現 $again 次，最後一次 ${last.take(TIME)}）"
                again = 0
            }
            for (l in lines) {
                val k = if (l.length > TIME) l.drop(TIME) else l
                if (k == key) {
                    again++
                    last = l
                } else {
                    flush()
                    out += l
                    key = k
                }
            }
            flush()
            return out
        }

        /** logcat -v time 開頭的「月-日 時:分:秒.毫秒」。 */
        private const val TIME = 18
    }
}
