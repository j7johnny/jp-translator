package tw.jptranslator.engine.early

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 提前辨識、翻譯的成績（這次開 App 以來），顯示在「設定 → 實驗」。 */
data class EarlyScore(
    /** 提前開始了幾次、其中幾次真的用到、幾次丟掉（還在等結果的不算在後兩個裡）。 */
    val begun: Int = 0,
    val used: Int = 0,
    val dropped: Int = 0,
    /** 譯文也是提前翻好的句子：有幾句、總共省了多少毫秒。 */
    val translated: Int = 0,
    val savedMs: Long = 0,
    /** 丟掉時翻譯正在跑：叫停了幾次、最久花幾毫秒才停下來。 */
    val stops: Int = 0,
    val slowestStopMs: Long = 0,
) {
    val averageSavedMs: Long get() = if (translated == 0) 0 else savedMs / translated

    fun report(): String = buildString {
        append("提前開始 $begun 次：用到 $used、丟掉 $dropped")
        if (translated > 0) append("；提前翻好 $translated 句，平均每句早 ${"%.2f".format(averageSavedMs / 1000.0)} 秒")
        if (stops > 0) append("；丟掉時叫停翻譯 $stops 次，最慢 $slowestStopMs 毫秒停下來")
    }
}

class EarlyStats {
    private val _score = MutableStateFlow(EarlyScore())
    val score: StateFlow<EarlyScore> = _score.asStateFlow()

    fun begun() = _score.update { it.copy(begun = it.begun + 1) }
    fun used() = _score.update { it.copy(used = it.used + 1) }
    fun dropped() = _score.update { it.copy(dropped = it.dropped + 1) }
    fun translated(savedMs: Long) = _score.update { it.copy(translated = it.translated + 1, savedMs = it.savedMs + savedMs.coerceAtLeast(0)) }
    fun stopped(ms: Long) = _score.update { it.copy(stops = it.stops + 1, slowestStopMs = maxOf(it.slowestStopMs, ms)) }
}
