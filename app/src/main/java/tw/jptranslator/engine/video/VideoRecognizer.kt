package tw.jptranslator.engine.video

import android.content.res.AssetManager
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import tw.jptranslator.models.UseCase
import tw.jptranslator.core.Lang
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.engine.asr.AsrEngine
import tw.jptranslator.engine.asr.AudioFormat
import tw.jptranslator.engine.audio.FireRedVad
import tw.jptranslator.engine.audio.ForgivingSpeechModel
import tw.jptranslator.engine.audio.SpeechCutter
import tw.jptranslator.engine.audio.SpeechModel
import tw.jptranslator.engine.audio.VadTuning
import tw.jptranslator.models.ModelSpec
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

sealed interface RecognitionEvent {
    /** 辨識出一段話。 */
    data class Recognized(val segment: RecognizedSegment) : RecognitionEvent

    /** 影片在 [positionMs] 之前的聲音都處理完了（顯示進度、記錄中斷點用）。 */
    data class Position(val positionMs: Long) : RecognitionEvent
}

/**
 * 整部影片的聲音 → 語音偵測（FireRedVAD，不能用時 Silero）切成一段段話 → 逐段語音辨識。
 *
 * 三個步驟各自在自己的協程裡、用有上限的佇列串起來：辨識比較慢時，切句和解碼會停下來等，
 * 不會把還沒辨識的聲音一直堆在記憶體裡。
 */
class VideoRecognizer(
    private val assets: AssetManager,
    private val asr: AsrEngine,
    /** 抗噪的語音偵測；建立不了時丟例外，改用 Silero。 */
    private val speechModel: () -> SpeechModel,
) {
    private sealed interface Item

    /** 切出來的一段話；[startSample] 是從這次開始解碼的位置算起的取樣數。 */
    private class Clip(val startSample: Long, val samples: FloatArray) : Item

    /** 沒有人說話，已經掃到這個取樣位置。 */
    private class Scanned(val sample: Long) : Item

    /**
     * @param audio 16 kHz 單聲道 float（[VideoAudioDecoder.decode] 的輸出）
     * @param startMs [audio] 的第一個取樣在影片裡的時間
     * @param lang 影片的語言；null = 每段自動判斷
     * @param model 指定用哪個本地模型；null = 照設定（[AsrEngine.transcribe]）
     */
    fun recognize(
        audio: Flow<FloatArray>,
        startMs: Long,
        lang: Lang?,
        model: ModelSpec?,
        tuning: VadTuning = TUNING,
        /**
         * 每辨識完一段就呼叫，參數是花了幾毫秒；在裡面等多久，辨識就停多久（降溫用）。
         * 要放在這裡而不是收結果的那一頭：結果有緩衝，那邊停下來時辨識還會繼續跑好幾十段。
         */
        pace: suspend (workMs: Long) -> Unit = {},
    ): Flow<RecognitionEvent> = channelFlow {
        val items = Channel<Item>(QUEUED_ITEMS)
        launch {
            val model = try {
                NativeGuard.step("vad", "啟動語音偵測（FireRedVAD）") { speechModel() }
            } catch (t: Throwable) {
                Log.w(TAG, "抗噪語音偵測不能用，改用 Silero：${t.message}")
                null
            }
            if (model != null) {
                model.use { vad ->
                    segment(audio, ForgivingSpeechModel(vad) { Log.w(TAG, "抗噪語音偵測出錯，這一塊全部送去辨識", it) }, items)
                }
            } else {
                val vad = createVad(tuning)
                try {
                    segment(audio, vad, tuning, items)
                } finally {
                    vad.release()
                }
            }
            items.close()
        }

        var recognizedAny = false
        var failures = 0
        for (item in items) {
            when (item) {
                is Scanned -> send(RecognitionEvent.Position(startMs + item.sample * 1000 / RATE))
                is Clip -> {
                    val from = startMs + item.startSample * 1000 / RATE
                    val to = startMs + (item.startSample + item.samples.size) * 1000 / RATE
                    val started = System.nanoTime()
                    try {
                        val result = if (model != null) {
                            asr.transcribeWith(model, item.samples, lang, UseCase.VIDEO_SUBTITLE)
                        } else {
                            asr.transcribe(item.samples, lang, useCase = UseCase.VIDEO_SUBTITLE)
                        }
                        recognizedAny = true
                        failures = 0
                        val text = AsrTextFilter.clean(result.text, to - from)
                        if (text.isNotEmpty()) {
                            // 中文影片：模型偶爾把中文標成日文，那一句就不會翻；看有沒有假名比較準
                            val spoken = if (lang == Lang.ZH) Lang.detect(text) else result.lang
                            send(RecognitionEvent.Recognized(RecognizedSegment(from, to, text, spoken.code)))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failures++
                        // 一開始就失敗（模型還沒下載、載入不了）或連續失敗：停下來把原因告訴使用者；
                        // 偶爾一段失敗就跳過，不要讓整部影片前功盡棄
                        if (!recognizedAny || failures >= MAX_CONSECUTIVE_FAILURES) throw e
                        Log.w(TAG, "有一段聲音辨識失敗，跳過：${e.message}")
                    }
                    send(RecognitionEvent.Position(to))
                    pace((System.nanoTime() - started) / 1_000_000)
                }
            }
        }
    }.flowOn(Dispatchers.Default)

    /** 一次看一大塊聲音，切好的段落放進 [out]。 */
    private suspend fun segment(audio: Flow<FloatArray>, model: SpeechModel, out: SendChannel<Item>) {
        SpeechCutter(model, FireRedVad.GATE).cut(audio) { start, samples, scanned ->
            if (samples != null) {
                if (samples.size >= MIN_CLIP) out.send(Clip(start, samples))
            } else {
                out.send(Scanned(scanned))
            }
        }
    }

    /** 把聲音餵給 VAD，切好的段落放進 [out]。 */
    private suspend fun segment(audio: Flow<FloatArray>, vad: Vad, tuning: VadTuning, out: SendChannel<Item>) {
        // 一次餵一個視窗（512 個取樣）：一次餵太多的話，VAD 只知道「這一大塊裡有沒有人說話」，停頓會抓不準
        val window = FloatArray(WINDOW)
        var filled = 0

        /** 已經餵給 VAD 幾個取樣。 */
        var fed = 0L

        /** 上一段話的結尾。 */
        var lastEnd = 0L
        var lastMarker = 0L

        /** 從哪裡開始一直有人說話而沒有切出段落；−1 = 現在沒有人說話。 */
        var speechSince = -1L
        val silenceSamples = (tuning.minSilence * RATE).toLong()

        suspend fun drain(): Boolean {
            var any = false
            while (!vad.empty()) {
                val seg = vad.front()
                vad.pop()
                any = true
                val samples = seg.samples
                var start = seg.start
                // 位置明顯不合理時（和已經餵進去的量對不上）自己估：段落大約結束在「現在 − 停頓長度」
                if (start < lastEnd - RATE || start + samples.size > fed + RATE) {
                    start = fed - silenceSamples - samples.size
                }
                start = max(start, max(0L, lastEnd - RATE))
                lastEnd = max(lastEnd, start + samples.size)
                if (samples.size < MIN_CLIP) continue
                if (samples.size <= HARD_MAX) {
                    out.send(Clip(start, samples))
                } else {
                    // 太長的段落（例如一直沒有停頓的歌聲）平均切開：有些模型一次最多只吃 30 秒
                    val parts = (samples.size + SPLIT_TARGET - 1) / SPLIT_TARGET
                    val size = (samples.size + parts - 1) / parts
                    var off = 0
                    while (off < samples.size) {
                        val end = min(samples.size, off + size)
                        out.send(Clip(start + off, samples.copyOfRange(off, end)))
                        off = end
                    }
                }
            }
            return any
        }

        suspend fun feedWindow() {
            vad.acceptWaveform(window)
            fed += WINDOW
            val emitted = drain()
            val speaking = vad.isSpeechDetected()
            when {
                !speaking -> speechSince = -1
                emitted || speechSince < 0 -> speechSince = fed
                fed - speechSince > FORCE_CUT -> {
                    // 說了很久都沒有停頓，VAD 自己也沒切：強制切一段，免得它的緩衝區一直長大
                    vad.flush()
                    drain()
                    speechSince = -1
                }
            }
            if (!speaking && fed - lastMarker >= MARKER_EVERY) {
                lastMarker = fed
                // 留一點餘裕：VAD 判斷「開始說話」時會往回抓一小段
                val safe = fed - SAFE_MARGIN
                if (safe > lastEnd) out.send(Scanned(safe))
            }
        }

        audio.collect { chunk ->
            var off = 0
            while (off < chunk.size) {
                val n = min(WINDOW - filled, chunk.size - off)
                System.arraycopy(chunk, off, window, filled, n)
                filled += n
                off += n
                if (filled == WINDOW) {
                    filled = 0
                    feedWindow()
                }
            }
        }
        // 聲音結束：最後不滿一個視窗的補 0，再把還沒說完的那一段也切出來
        if (filled > 0) {
            java.util.Arrays.fill(window, filled, WINDOW, 0f)
            filled = 0
            feedWindow()
        }
        vad.flush()
        drain()
        out.send(Scanned(fed))
    }

    /** 原生函式庫載入失敗是 Error，轉成 IOException 讓工作顯示錯誤而不是閃退。 */
    private fun createVad(tuning: VadTuning): Vad = try {
        NativeGuard.step("vad", "啟動語音偵測（Silero VAD）") {
            Vad(
                assetManager = assets,
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = "silero_vad.onnx",
                        threshold = tuning.threshold,
                        minSilenceDuration = tuning.minSilence,
                        minSpeechDuration = tuning.minSpeech,
                        windowSize = WINDOW,
                        maxSpeechDuration = tuning.maxSpeech,
                    ),
                    sampleRate = RATE,
                    numThreads = 1,
                ),
            )
        }
    } catch (t: Throwable) {
        throw IOException("無法啟動語音偵測（${t.javaClass.simpleName}: ${t.message}）", t)
    }

    companion object {
        private const val TAG = "VideoRecognizer"
        private const val RATE = AudioFormat.SAMPLE_RATE
        private const val WINDOW = 512

        /**
         * 做字幕檔用的切句參數：停頓 0.4 秒就算一句說完，一句最長約 10 秒
         * （比即時字幕長一點：不趕時間，句子完整一點辨識和翻譯都比較準）。
         */
        val TUNING = VadTuning(threshold = 0.5f, minSilence = 0.4f, minSpeech = 0.25f, maxSpeech = 10f, partialIntervalMs = 0)

        /** 切句最多領先辨識這麼多段。 */
        private const val QUEUED_ITEMS = 2

        /** 短於 0.2 秒的當成雜音。 */
        private const val MIN_CLIP = RATE / 5
        private const val HARD_MAX = RATE * 20
        private const val SPLIT_TARGET = RATE * 12
        private const val FORCE_CUT = RATE * 20L
        private const val MARKER_EVERY = RATE * 5L
        private const val SAFE_MARGIN = RATE * 1L
        private const val MAX_CONSECUTIVE_FAILURES = 3
    }
}
