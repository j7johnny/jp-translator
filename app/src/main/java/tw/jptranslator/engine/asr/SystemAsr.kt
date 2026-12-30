package tw.jptranslator.engine.asr

import android.content.Context
import android.media.AudioFormat as AndroidAudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tw.jptranslator.core.Lang
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 手機內建的語音辨識（Android 的 SpeechRecognizer，「只在手機上」的版本）。
 * ROG Phone 9 上是 Android System Intelligence 提供的（和系統「即時字幕」同一套引擎），離線、不用下載模型到 App 裡。
 *
 * 用 Android 13 的 [RecognizerIntent.EXTRA_AUDIO_SOURCE] 把已經錄好的聲音（16 kHz 單聲道）直接餵進去，
 * 不經過麥克風、也不讀畫面上的字幕。實測 7.2 秒的日文錄音只錯一個字。
 *
 * 要注意：
 *  - 要有麥克風權限（就算只是餵錄音）；
 *  - Android System Intelligence 被停用、或沒有下載日文／中文語言包時不能用：
 *    第一次用到某個語言時會要求系統下載（約 1 分鐘），下載好之前回報錯誤。
 *  - 它不會自己判斷語言，一定要指定日文或中文。
 */
class SystemAsr(private val context: Context) {

    private val mutex = Mutex()

    /** 已經確認裝好語言包的語言（不用每次都問）。 */
    private val ready = mutableSetOf<String>()

    /** 已經要求下載過的語言。 */
    private val requested = mutableSetOf<String>()

    /** 這支手機有「只在手機上」的語音辨識服務。 */
    fun available(): Boolean = runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    suspend fun transcribe(samples: FloatArray, lang: Lang): String = mutex.withLock {
        if (!available()) throw AsrException("這支手機沒有內建的離線語音辨識（Android System Intelligence 可能被停用了）")
        val tag = tagOf(lang)
        // 一建立就記下來：剛建立好就被取消的話，下面也收得到，系統的辨識服務才不會一直留著
        var made: SpeechRecognizer? = null
        try {
            val rec = withContext(Dispatchers.Main) {
                runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrElse {
                    throw AsrException("無法啟動內建語音辨識：${it.message}")
                }.also { made = it }
            }
            ensureLanguage(rec, tag, lang)
            recognize(rec, samples, tag)
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { runCatching { made?.destroy() } }
        }
    }

    private fun baseIntent(tag: String) = android.content.Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)

    /** 確認這個語言的語言包裝好了；沒裝就要求系統下載，並回報錯誤（下載好之前不能用）。 */
    private suspend fun ensureLanguage(rec: SpeechRecognizer, tag: String, lang: Lang) {
        if (tag in ready) return
        val support = withTimeoutOrNull(15_000) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<RecognitionSupport?> { cont ->
                    runCatching {
                        rec.checkRecognitionSupport(baseIntent(tag), context.mainExecutor, object : RecognitionSupportCallback {
                            override fun onSupportResult(s: RecognitionSupport) {
                                if (cont.isActive) cont.resume(s)
                            }

                            override fun onError(error: Int) {
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
        }
        // 問不到（舊版服務）就直接試試看
        if (support == null) return
        val prefix = tag.substringBefore('-')
        fun List<String>.has() = any { it.equals(tag, true) || it.startsWith(prefix, true) }
        if (support.installedOnDeviceLanguages.has()) {
            ready += tag
            return
        }
        if (support.pendingOnDeviceLanguages.has()) {
            throw AsrException("手機正在下載${lang.label}的語音辨識語言包，下載好就能用（約 1 分鐘）")
        }
        if (support.supportedOnDeviceLanguages.has()) {
            if (requested.add(tag)) {
                withContext(Dispatchers.Main) { runCatching { rec.triggerModelDownload(baseIntent(tag)) } }
            }
            throw AsrException("已請手機下載${lang.label}的語音辨識語言包，下載好就能用（約 1 分鐘，需要網路）")
        }
        throw AsrException("手機內建的語音辨識不支援${lang.label}")
    }

    private suspend fun recognize(rec: SpeechRecognizer, samples: FloatArray, tag: String): String {
        val pipe = ParcelFileDescriptor.createPipe()
        var feeding = false
        try {
            return recognize(rec, samples, tag, pipe) { feeding = true }
        } finally {
            runCatching { pipe[0].close() }
            // 開始寫之後由寫的那一邊自己關
            if (!feeding) runCatching { pipe[1].close() }
        }
    }

    private suspend fun recognize(
        rec: SpeechRecognizer,
        samples: FloatArray,
        tag: String,
        pipe: Array<ParcelFileDescriptor>,
        onFeed: () -> Unit,
    ): String {
        val intent = baseIntent(tag)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AndroidAudioFormat.ENCODING_PCM_16BIT)
            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioFormat.SAMPLE_RATE)
        val done = CompletableDeferred<String>()
        // 在主執行緒上更新、在這裡讀
        val partial = java.util.concurrent.atomic.AtomicReference("")
        withContext(Dispatchers.Main) {
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        ?.takeIf { it.isNotBlank() }?.let { partial.set(it) }
                }

                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    // 實測：餵錄音時最終結果常常是空的，內容在最後一次的部分結果裡
                    done.complete(text.ifBlank { partial.get() })
                }

                override fun onError(error: Int) {
                    when (error) {
                        // 沒聽到話：當作沒有辨識出文字
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> done.complete(partial.get())
                        else -> done.completeExceptionally(AsrException("內建語音辨識失敗：${errorName(error)}"))
                    }
                }
            })
            runCatching { rec.startListening(intent) }.onFailure {
                done.completeExceptionally(AsrException("無法啟動內建語音辨識：${it.message}"))
            }
        }
        // 把錄音寫進 pipe：比即時快（每 0.1 秒的聲音停 10 毫秒），最後補 1.5 秒靜音讓它判斷說完了
        val pcm = toPcm16(samples)
        onFeed()
        thread(name = "system-asr-feed") {
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { os ->
                    var i = 0
                    while (i < pcm.size) {
                        val n = minOf(CHUNK, pcm.size - i)
                        os.write(pcm, i, n)
                        i += n
                        Thread.sleep(10)
                    }
                    os.write(ByteArray(AudioFormat.SAMPLE_RATE * 3))
                }
            }.onFailure { Log.w(TAG, "寫入錄音失敗", it) }
        }
        val audioMs = samples.size * 1000L / AudioFormat.SAMPLE_RATE
        val text = withTimeoutOrNull(audioMs + 15_000) { done.await() }
        return text ?: partial.get().ifBlank { throw AsrException("內建語音辨識沒有回應") }
    }

    companion object {
        private const val TAG = "SystemAsr"

        /** 0.1 秒的 16 kHz 16-bit 聲音。 */
        private const val CHUNK = 3200

        fun tagOf(lang: Lang): String = if (lang == Lang.JA) "ja-JP" else "zh-TW"

        fun toPcm16(samples: FloatArray): ByteArray {
            val b = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val v = (samples[i] * 32767f).toInt().coerceIn(-32768, 32767)
                b[2 * i] = (v and 0xff).toByte()
                b[2 * i + 1] = (v shr 8).toByte()
            }
            return b
        }

        fun errorName(e: Int) = when (e) {
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK -> "網路錯誤"
            SpeechRecognizer.ERROR_AUDIO -> "聲音格式錯誤"
            SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "辨識服務中斷"
            SpeechRecognizer.ERROR_CLIENT -> "用戶端錯誤"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "辨識服務忙碌中"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "需要麥克風權限"
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "不支援這個語言"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "語言包還沒下載"
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "要求太頻繁（Android System Intelligence 可能被停用了）"
            else -> "代碼 $e"
        }
    }
}
