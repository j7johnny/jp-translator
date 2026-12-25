package tw.jptranslator.engine.audio

import kotlinx.coroutines.flow.Flow
import kotlin.math.max
import kotlin.math.min

/**
 * 語音偵測模型：一格一格「有人說話」的機率。
 * 背景有音樂、噪音時，Silero 會把整句話當成沒有人說話，那一句就不會送去辨識；這裡的模型是為這種聲音訓練的。
 */
interface SpeechModel : AutoCloseable {
    /** 一格幾個取樣。 */
    val hop: Int

    /** 一次最多給幾個取樣。 */
    val window: Int

    /** [samples]（16 kHz，最多 [window] 個）每一格有人說話的機率，共 ceil(取樣數 ÷ [hop]) 格。 */
    fun probabilities(samples: FloatArray): FloatArray
}

/** 算到一半出錯時，那一塊當成都有人說話（照樣送去辨識，最多多花時間），不要讓整部影片前功盡棄。 */
class ForgivingSpeechModel(private val model: SpeechModel, private val onError: (Exception) -> Unit) : SpeechModel by model {
    override fun probabilities(samples: FloatArray): FloatArray = try {
        model.probabilities(samples)
    } catch (e: Exception) {
        onError(e)
        FloatArray((samples.size + hop - 1) / hop) { 1f }
    }
}

/** 切句的參數（格數都由秒數換算）。 */
data class GateConfig(
    /** 機率到這裡算開始說話。 */
    val on: Float,
    /** 開始之後，低於這裡才算停頓。比 [on] 低，句子中間比較小聲的地方才不會斷掉。 */
    val off: Float,
    val minSilenceSec: Float = 0.4f,
    val minSpeechSec: Float = 0.2f,
    /** 一段最長多久；更長就在後半段最不像說話的地方切開。 */
    val maxSpeechSec: Float = 10f,
    /** 前後各多留一點，句子開頭和結尾的字才不會被切掉（不會超過和鄰句的中間）。 */
    val padSec: Float = 0.1f,
)

/**
 * 一段段有人說話的範圍。機率一格一格餵進來，切好的馬上可以拿走，不用等整部影片。
 * 位置都是取樣數，從第一次餵的聲音算起。
 */
class SpeechGate(private val config: GateConfig, private val hop: Int, private val rate: Int = 16_000) {
    data class Span(val start: Long, val end: Long)

    private fun frames(sec: Float) = max(1, (sec * rate / hop).toInt())
    private val minSilence = frames(config.minSilenceSec)
    private val minSpeech = frames(config.minSpeechSec)
    private val maxSpeech = frames(config.maxSpeechSec)
    private val pad = (config.padSec * rate).toLong()

    /** 餵了幾格。 */
    private var frame = 0L

    /** 這段話從第幾格開始；−1 = 沒有人說話。 */
    private var start = -1L

    /** 從第幾格開始安靜；−1 = 還在說。 */
    private var quiet = -1L

    /** 這段話每一格的機率（找切點用）。 */
    private val probs = ArrayList<Float>()

    /** 切好、還不知道下一句從哪裡開始的那一段：等到夠遠了才送出，前後多留的部分才不會重疊。 */
    private var held: Span? = null
    private var lastEnd = 0L

    /** 之後切出來的段落不會早於這裡：更早的聲音可以丟掉。 */
    val keepFrom: Long
        get() {
            val h = held
            val from = when {
                h != null -> h.start
                start >= 0 -> start * hop
                else -> frame * hop
            }
            return max(0L, from - pad)
        }

    val speaking: Boolean get() = start >= 0

    /** 餵一格；回傳切好的段落（通常沒有）。 */
    fun push(p: Float): List<Span> {
        val out = ArrayList<Span>(0)
        val t = frame++
        if (start < 0) {
            if (p >= config.on) {
                start = t
                quiet = -1
                probs.clear()
                probs += p
            }
        } else {
            probs += p
            if (p < config.off) {
                if (quiet < 0) quiet = t
                if (t - quiet >= minSilence) close(quiet, out)
            } else {
                quiet = -1
            }
            if (start >= 0 && t - start > maxSpeech) split(out)
        }
        // 下一句還沒開始，而且已經安靜得比多留的部分久：這一段的結尾確定了
        held?.let { if (start < 0 && frame * hop - it.end >= pad) release(Long.MAX_VALUE, out) }
        return out
    }

    /** 聲音結束。 */
    fun finish(): List<Span> {
        val out = ArrayList<Span>(1)
        if (start >= 0) close(if (quiet >= 0) quiet else frame, out)
        release(frame * hop, out)
        return out
    }

    private fun split(out: MutableList<Span>) {
        val from = (maxSpeech / 2).coerceAtMost(probs.size - 1)
        var at = from
        for (i in from until probs.size) if (probs[i] < probs[at]) at = i
        val cut = start + at
        val rest = ArrayList(probs.subList(at, probs.size))
        hold(Span(start * hop, cut * hop), out)
        start = cut
        if (quiet in 0 until cut) quiet = cut
        probs.clear()
        probs += rest
    }

    private fun close(end: Long, out: MutableList<Span>) {
        if (end - start >= minSpeech) hold(Span(start * hop, end * hop), out)
        start = -1
        quiet = -1
        probs.clear()
    }

    private fun hold(span: Span, out: MutableList<Span>) {
        // 前一段的結尾最多留到兩段的中間
        release(span.start, out)
        held = span
    }

    private fun release(next: Long, out: MutableList<Span>) {
        val h = held ?: return
        held = null
        val limit = if (next == Long.MAX_VALUE) next else h.end + (next - h.end) / 2
        val end = min(h.end + pad, limit)
        out += Span(max(h.start - pad, lastEnd), end)
        lastEnd = end
    }
}

/** 聲音一塊塊進來 → [model] 判斷 → [SpeechGate] 切段 → 一段段聲音。記憶體裡只留還用得到的部分。 */
class SpeechCutter(private val model: SpeechModel, private val config: GateConfig) {
    /** 還留著的聲音；第一個取樣的位置是 [base]。 */
    private var kept = FloatArray(model.window * 2)
    private var size = 0
    private var base = 0L

    /** 判斷到哪裡了。 */
    private var judged = 0L

    /**
     * 每切好一段就呼叫 [emit]（開始位置、聲音）；每判斷完一塊再呼叫一次，聲音是 null，
     * scanned 是「這之前都處理完了」的位置。
     */
    suspend fun cut(audio: Flow<FloatArray>, emit: suspend (start: Long, samples: FloatArray?, scanned: Long) -> Unit) {
        val gate = SpeechGate(config, model.hop)

        suspend fun send(spans: List<SpeechGate.Span>) {
            for (s in spans) {
                val from = (s.start - base).toInt().coerceIn(0, size)
                val to = (s.end - base).toInt().coerceIn(from, size)
                if (to > from) emit(base + from, kept.copyOfRange(from, to), 0)
            }
        }

        suspend fun judge(count: Int) {
            val from = (judged - base).toInt()
            for (p in model.probabilities(kept.copyOfRange(from, from + count))) send(gate.push(p))
            judged += count
            val keep = min(gate.keepFrom, judged)
            emit(0, null, keep)
            // 用不到的丟掉
            val drop = (keep - base).toInt()
            if (drop > 0) {
                kept.copyInto(kept, 0, drop, size)
                size -= drop
                base += drop
            }
        }

        audio.collect { chunk ->
            if (size + chunk.size > kept.size) kept = kept.copyOf(max(kept.size * 2, size + chunk.size))
            chunk.copyInto(kept, size)
            size += chunk.size
            while (base + size - judged >= model.window) judge(model.window)
        }
        val rest = (base + size - judged).toInt()
        if (rest > 0) judge(rest)
        send(gate.finish())
        emit(0, null, base + size)
    }
}
