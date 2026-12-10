package tw.jptranslator.engine.audio

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.util.concurrent.atomic.AtomicBoolean

sealed interface SpeechEvent {
    /** 音量（0~1），畫音量條用。 */
    data class Level(val rms: Float) : SpeechEvent
    /** 偵測到開始說話。 */
    data object SpeechStarted : SpeechEvent
    /** 說話途中的即時辨識結果。 */
    data class Partial(val text: String) : SpeechEvent
    /** 一句話說完的最終辨識結果。 */
    data class Final(val result: AsrResult, val audioMs: Long) : SpeechEvent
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
) {
    companion object {
        /** 面對面對話：等對方說完一整句。 */
        val CONVERSATION = VadTuning(minSilence = 0.7f, maxSpeech = 15f)
        /** 影片字幕：句子短一點，字幕才不會延遲太久。 */
        val SUBTITLE = VadTuning(threshold = 0.45f, minSilence = 0.35f, maxSpeech = 6f, partialIntervalMs = 900)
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
) {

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
        val segments = Channel<FloatArray>(Channel.UNLIMITED)

        // 依序辨識切好的句子；辨識時不會擋住收音
        val decoder = launch {
            for (seg in segments) {
                busy.set(true)
                try {
                    val r = asr.transcribe(seg, lang(), useCase = useCase)
                    send(if (r.text.isBlank()) SpeechEvent.Discarded else SpeechEvent.Final(r, seg.size * 1000L / AudioFormat.SAMPLE_RATE))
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

        fun drainSegments() {
            while (!vad.empty()) {
                val seg = vad.front().samples
                vad.pop()
                if (seg.size >= AudioFormat.SAMPLE_RATE / 5) segments.trySend(seg)
                current.clear()
                currentSize = 0
                partialJob?.cancel()
            }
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
                drainSegments()

                // 說話途中定期做即時預覽（只在辨識器空閒時，避免拖慢正式辨識）
                val now = System.currentTimeMillis()
                if (speaking && tuning.partialIntervalMs > 0 &&
                    now - lastPartial >= tuning.partialIntervalMs &&
                    currentSize >= AudioFormat.SAMPLE_RATE / 2 &&
                    !busy.get() && partialJob?.isActive != true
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
