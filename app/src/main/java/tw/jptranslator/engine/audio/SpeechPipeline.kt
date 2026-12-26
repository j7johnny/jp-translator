package tw.jptranslator.engine.audio

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import tw.jptranslator.models.UseCase
import tw.jptranslator.core.Lang
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.engine.asr.AsrEngine
import tw.jptranslator.engine.asr.AsrResult
import tw.jptranslator.engine.asr.AudioFormat
import tw.jptranslator.engine.early.AudioHistory
import tw.jptranslator.engine.early.EarlyEndpoint
import tw.jptranslator.engine.early.EarlyStats
import java.util.concurrent.atomic.AtomicBoolean

sealed interface SpeechEvent {
    /** 音量（0~1），畫音量條用。 */
    data class Level(val rms: Float) : SpeechEvent
    /** 偵測到開始說話。 */
    data object SpeechStarted : SpeechEvent
    /** 說話途中的即時辨識結果。 */
    data class Partial(val text: String) : SpeechEvent
    /**
     * 停頓了一下，猜第 [id] 次「說完了」：到目前為止的辨識結果，可以先開始翻譯。
     * 之後一定會有 [EarlyDropped]（猜錯，不要了）或同一個 [Final.earlyId] 的 [Final]（猜對），除非整個停掉。
     */
    data class Early(val id: Long, val result: AsrResult) : SpeechEvent
    data class EarlyDropped(val id: Long) : SpeechEvent
    /**
     * 一句話說完的最終辨識結果。[earlyId]：就是第幾次猜的那一句（結果和那次的 [Early] 相同）；沒有提前的是 null。
     * [endedAt]：什麼時候判斷說完的（System.nanoTime）。
     */
    data class Final(val result: AsrResult, val audioMs: Long, val earlyId: Long? = null, val endedAt: Long = System.nanoTime()) : SpeechEvent
    /** 一段聲音沒有辨識出文字（雜音、咳嗽…）。 */
    data object Discarded : SpeechEvent
    data class Error(val message: String) : SpeechEvent
}

/** VAD（判斷有沒有人在說話）的參數。 */
data class VadTuning(
    val threshold: Float = 0.5f,
    /** 停頓多久算一句話說完 */
    val minSilence: Float = 0.6f,
    val minSpeech: Float = 0.25f,
    /** 一句話最長多久，超過就先切一段送去辨識 */
    val maxSpeech: Float = 12f,
    /** 說話途中多久更新一次即時預覽（毫秒），0 代表不要預覽 */
    val partialIntervalMs: Long = 700,
    /**
     * 停頓多久就先猜「說完了」、開始辨識和翻譯（見 EarlyEndpoint），0 代表不要。
     * 是 VAD 一格（32 毫秒）的整數倍，猜的範圍和正式切出來的才會剛好一樣。
     */
    val earlySilence: Float = 0f,
) {
    companion object {
        /** 面對面對話：等對方說完一整句。 */
        val CONVERSATION = VadTuning(minSilence = 0.7f, maxSpeech = 15f, earlySilence = 0.32f)
        /**
         * 影片字幕：句子短一點，字幕才不會延遲太久。
         * 門檻低一點：影片常有配樂，0.45 時整句話漏掉的情況多很多（docs/抗噪與模型評估.md）。
         */
        val SUBTITLE = VadTuning(threshold = 0.3f, minSilence = 0.35f, maxSpeech = 6f, partialIntervalMs = 900, earlySilence = 0.192f)
    }
}

/**
 * 音訊 → VAD 切句 → 語音辨識。
 *
 * 音訊來源的 Flow 正常結束時（使用者按「停止」），會把最後一段還沒說完的話也送去辨識；
 * 如果是被取消，則直接丟掉。
 */
class SpeechPipeline(
    private val assets: AssetManager,
    private val asr: AsrEngine,
    private val stats: EarlyStats = EarlyStats(),
) {
    /** 正在提前辨識的那一句。 */
    private class Ahead(val id: Long, val result: Deferred<AsrResult?>)

    /** 切好、等著辨識的一句。[ahead]：提前辨識的就是這一句。 */
    private class Sentence(val samples: FloatArray, val ahead: Ahead?, val endedAt: Long)

    /** 建立 Silero VAD。原生函式庫載入失敗是 Error，轉成 IOException 讓呼叫端顯示錯誤而不是閃退。 */
    private fun createVad(tuning: VadTuning): Vad = try {
        NativeGuard.step("vad", "啟動語音偵測（Silero VAD）") { newVad(tuning) }
    } catch (t: Throwable) {
        throw java.io.IOException("無法啟動語音偵測（${t.javaClass.simpleName}: ${t.message}）", t)
    }

    private fun newVad(tuning: VadTuning): Vad =
        Vad(
            assetManager = assets,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = "silero_vad.onnx",
                    threshold = tuning.threshold,
                    minSilenceDuration = tuning.minSilence,
                    minSpeechDuration = tuning.minSpeech,
                    windowSize = 512,
                    maxSpeechDuration = tuning.maxSpeech,
                ),
                sampleRate = AudioFormat.SAMPLE_RATE,
                numThreads = 1,
            ),
        )

    fun run(
        audio: Flow<FloatArray>,
        tuning: VadTuning,
        /** 哪一種用法（決定用哪個語音模型）。 */
        useCase: UseCase,
        lang: () -> Lang?,
    ): Flow<SpeechEvent> = channelFlow {
        val vad = createVad(tuning)
        val busy = AtomicBoolean(false)
        val segments = Channel<Sentence>(Channel.UNLIMITED)

        // 依序辨識切好的句子；辨識時不會擋住收音
        val decoder = launch {
            for (seg in segments) {
                busy.set(true)
                try {
                    val early = seg.ahead?.result?.await()
                    val r = early ?: asr.transcribe(seg.samples, lang(), useCase = useCase)
                    if (early != null) {
                        stats.used()
                    } else if (seg.ahead != null) {
                        // 提前辨識失敗了：照平常的方式重新辨識
                        stats.dropped()
                        send(SpeechEvent.EarlyDropped(seg.ahead.id))
                    }
                    if (r.text.isNotBlank()) asr.times.heard(r.modelId, useCase, seg.endedAt)
                    send(
                        if (r.text.isBlank()) SpeechEvent.Discarded
                        else SpeechEvent.Final(
                            r, seg.samples.size * 1000L / AudioFormat.SAMPLE_RATE,
                            earlyId = seg.ahead?.id.takeIf { early != null }, endedAt = seg.endedAt,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    send(SpeechEvent.Error(e.message ?: "語音辨識失敗"))
                } finally {
                    busy.set(false)
                }
            }
        }

        val preRollSamples = AudioFormat.SAMPLE_RATE * 3 / 10
        val preRoll = ArrayDeque<FloatArray>()
        var preRollSize = 0
        val current = ArrayList<FloatArray>()
        var currentSize = 0
        var speaking = false
        var lastPartial = 0L
        var partialJob: Job? = null

        // ── 提前開始：第二個 VAD 停頓比較短，只用來猜「說完了」──
        // 建立失敗就只是沒有提前（多一個 VAD 約佔一個核心的 0.5%）
        val blocker = asr.earlyBlocker(lang(), useCase)
        if (tuning.earlySilence > 0) stats.listening(blocker)
        val earlyVad = if (tuning.earlySilence > 0 && blocker == null) {
            runCatching { createVad(tuning.copy(minSilence = tuning.earlySilence)) }.getOrNull()
        } else {
            null
        }
        val endpoint = EarlyEndpoint(tolerance = AudioFormat.SAMPLE_RATE / 10)
        val history = AudioHistory()
        var ahead: Ahead? = null

        /** 猜錯了：還沒開始辨識的不辨識，辨識完的不要，正在翻的由收事件的人停掉。 */
        suspend fun dropAhead() {
            val a = ahead ?: return
            ahead = null
            a.result.cancel()
            stats.dropped()
            send(SpeechEvent.EarlyDropped(a.id))
        }

        suspend fun drainSegments() {
            while (!vad.empty()) {
                val front = vad.front()
                val seg = front.samples
                vad.pop()
                val guess = endpoint.onSentence(EarlyEndpoint.Span(front.start, front.start + seg.size))
                val mine = ahead?.takeIf { it.id == guess?.id }
                if (seg.size >= AudioFormat.SAMPLE_RATE / 5) {
                    if (mine == null) dropAhead() else ahead = null
                    if (tuning.earlySilence > 0) stats.sentence()
                    segments.trySend(Sentence(seg, mine, System.nanoTime()))
                } else {
                    dropAhead()
                }
                current.clear()
                currentSize = 0
                partialJob?.cancel()
            }
        }

        /** 提早的 VAD 也聽這一小段聲音，看要不要開始猜、或把猜錯的丟掉。 */
        suspend fun listenAhead(chunk: FloatArray, speaking: Boolean): Boolean {
            val v = earlyVad ?: return speaking
            history.add(chunk)
            v.acceptWaveform(chunk)
            val spans = ArrayList<EarlyEndpoint.Span>()
            while (!v.empty()) {
                val f = v.front()
                spans += EarlyEndpoint.Span(f.start, f.start + f.samples.size)
                v.pop()
            }
            val voice = v.isSpeechDetected()
            val step = endpoint.onAudio(speaking, voice, spans)
            if (step.dropped != null) dropAhead()
            val g = step.begun
            val samples = g?.let { history.slice(it.start, it.end) }
            if (g != null && samples != null && samples.size >= AudioFormat.SAMPLE_RATE / 5 && asr.canTranscribeEarly(lang(), useCase)) {
                // 即時預覽的內容已經舊了，不要排在前面擋路
                partialJob?.cancel()
                stats.begun()
                ahead = Ahead(g.id, async {
                    try {
                        asr.transcribeEarly(samples, lang(), useCase)
                            ?.also { if (it.text.isNotBlank()) send(SpeechEvent.Early(g.id, it)) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                })
            }
            // 沒在說話時只要留一小段（下一句的開頭會比偵測到的時間早一點）
            if (!speaking) history.keepLast(AudioFormat.SAMPLE_RATE)
            return voice
        }

        try {
            audio.collect { chunk ->
                send(SpeechEvent.Level(AudioSources.rms(chunk)))
                vad.acceptWaveform(chunk)
                val nowSpeaking = vad.isSpeechDetected()
                if (nowSpeaking) {
                    if (!speaking) {
                        send(SpeechEvent.SpeechStarted)
                        current.clear()
                        current.addAll(preRoll)
                        currentSize = preRollSize
                        lastPartial = System.currentTimeMillis()
                    }
                    current.add(chunk)
                    currentSize += chunk.size
                } else {
                    preRoll.addLast(chunk)
                    preRollSize += chunk.size
                    while (preRollSize - preRoll.first().size >= preRollSamples) {
                        preRollSize -= preRoll.removeFirst().size
                    }
                }
                speaking = nowSpeaking
                val voice = listenAhead(chunk, nowSpeaking)
                drainSegments()

                // 說話途中定期做即時預覽（只在辨識器空閒時，避免拖慢正式辨識）
                val now = System.currentTimeMillis()
                if (speaking && tuning.partialIntervalMs > 0 &&
                    now - lastPartial >= tuning.partialIntervalMs &&
                    currentSize >= AudioFormat.SAMPLE_RATE / 2 &&
                    !busy.get() && partialJob?.isActive != true &&
                    voice && ahead == null // 停頓時已經在提前辨識整句了
                ) {
                    lastPartial = now
                    val snapshot = concat(current, currentSize)
                    partialJob = launch {
                        busy.set(true)
                        try {
                            val r = asr.transcribe(snapshot, lang(), partial = true, useCase = useCase)
                            if (r.text.isNotBlank()) send(SpeechEvent.Partial(r.text))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 預覽失敗不影響正式辨識
                        } finally {
                            busy.set(false)
                        }
                    }
                }
            }
            // 音源正常結束：把還沒說完的那一段也辨識
            vad.flush()
            drainSegments()
            segments.close()
            decoder.join()
        } finally {
            segments.close()
            vad.release()
            earlyVad?.release()
        }
    }.flowOn(Dispatchers.Default)

    private fun concat(parts: List<FloatArray>, size: Int): FloatArray {
        val out = FloatArray(size)
        var off = 0
        for (p in parts) {
            val n = minOf(p.size, size - off)
            if (n <= 0) break
            System.arraycopy(p, 0, out, off, n)
            off += n
        }
        return out
    }
}
