package tw.jptranslator.engine.early

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 提前辨識、翻譯的成績（這次開 App 以來），顯示在「設定 → 實驗」。 */
data class EarlyScore(
    /** 對話、字幕一共聽到幾句。 */
    val sentences: Int = 0,
    /** 最近一次開始聽時，不能提前的原因。 */
    val blocked: String? = null,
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
        if (sentences == 0 && begun == 0) {
            append("這次開 App 以來，對話和字幕還沒聽到句子")
            if (blocked != null) append("（不能提前：$blocked）")
            return@buildString
        }
        append("聽到 $sentences 句，提前開始 $begun 次：用到 $used、丟掉 $dropped")
        if (translated > 0) append("；提前翻好 $translated 句，平均每句早 ${"%.2f".format(averageSavedMs / 1000.0)} 秒")
        if (blocked != null) append("；最近一次不能提前：$blocked")
        if (stops > 0) append("；丟掉時叫停翻譯 $stops 次，最慢 $slowestStopMs 毫秒停下來")
    }
}

class EarlyStats {
    private val _score = MutableStateFlow(EarlyScore())
    val score: StateFlow<EarlyScore> = _score.asStateFlow()

    /** 開始聽了；[blocked] 是不能提前的原因，可以的話是 null。 */
    fun listening(blocked: String?) = _score.update { it.copy(blocked = blocked) }
    fun sentence() = _score.update { it.copy(sentences = it.sentences + 1) }
    fun begun() = _score.update { it.copy(begun = it.begun + 1) }
    fun used() = _score.update { it.copy(used = it.used + 1) }
    fun dropped() = _score.update { it.copy(dropped = it.dropped + 1) }
    fun translated(savedMs: Long) = _score.update { it.copy(translated = it.translated + 1, savedMs = it.savedMs + savedMs.coerceAtLeast(0)) }
    fun stopped(ms: Long) = _score.update { it.copy(stops = it.stops + 1, slowestStopMs = maxOf(it.slowestStopMs, ms)) }
}
