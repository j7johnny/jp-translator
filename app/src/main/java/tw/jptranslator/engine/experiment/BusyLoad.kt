package tw.jptranslator.engine.experiment

import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * 假裝手機同時在忙（影片、遊戲、語音辨識都在用 CPU）：[threads] 條執行緒一直算，數得出來算了多少。
 * 只跑翻譯時量到的速度和實際使用差很多：手機實測 CPU 翻整頁從 2.4 秒變 7.3 秒，NPU 都是 3.8 秒左右。
 */
class BusyLoad(threads: Int = THREADS) : AutoCloseable {
    private val rounds = AtomicLong(0)

    @Volatile
    private var on = true

    init {
        repeat(threads) {
            thread(name = "fake-load", isDaemon = true) {
                var x = 1.0
                while (on) {
                    repeat(20_000) { x = x * 1.0000001 + 0.0000001 }
                    if (x > 1e300) x = 1.0
                    rounds.incrementAndGet()
                }
            }
        }
    }

    /** 執行 [block]，回傳結果和這段時間裡每秒算了多少。 */
    inline fun <T> during(block: () -> T): Pair<T, Double> {
        val n0 = count()
        val t0 = System.nanoTime()
        val r = block()
        return r to (count() - n0) / ((System.nanoTime() - t0) / 1e9)
    }

    fun count(): Long = rounds.get()

    override fun close() {
        on = false
    }

    companion object {
        const val THREADS = 3
    }
}
