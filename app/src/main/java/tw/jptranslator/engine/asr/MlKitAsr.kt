package tw.jptranslator.engine.asr

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import tw.jptranslator.core.Lang
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Google ML Kit 的裝置上語音辨識（GenAI Speech Recognition 的「基本模式」：傳統的裝置上模型，靠 Google Play 服務）。
 * 實測 7.2 秒的日文錄音整段送進去 1.1 秒出結果、有標點。第一次用到某個語言時要下載它的模型（Google Play 服務負責）。
 * 進階模式（Gemini Nano）要手機有 AICore，ROG Phone 9 沒有，所以不用。
 */
class MlKitAsr(private val context: Context) {

    private val mutex = Mutex()
    private val clients = mutableMapOf<Lang, SpeechRecognizer>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 正在下載模型的語言（下載好之前回報錯誤，不擋住其他辨識）。 */
    private val downloading = mutableSetOf<Lang>()

    private fun client(lang: Lang): SpeechRecognizer = clients.getOrPut(lang) {
        // ML Kit 平常由 ContentProvider 在主行程初始化；保險起見自己再叫一次（重複呼叫沒關係）
        runCatching { com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(context) }
        SpeechRecognition.getClient(
            speechRecognizerOptions {
                locale = if (lang == Lang.JA) Locale.JAPAN else Locale.TAIWAN
                preferredMode = SpeechRecognizerOptions.Mode.MODE_BASIC
            },
        )
    }

    suspend fun transcribe(samples: FloatArray, lang: Lang): String = mutex.withLock {
        val rec = try {
            client(lang)
        } catch (t: Throwable) {
            throw AsrException("無法啟動 ML Kit 語音辨識：${t.message}")
        }
        val status = runCatching { rec.checkStatus() }.getOrElse { throw AsrException("ML Kit 語音辨識不能用：${describe(it)}") }
        when (status) {
            FeatureStatus.AVAILABLE -> {}
            FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING -> {
                if (downloading.add(lang)) {
                    scope.launch {
                        runCatching {
                            rec.download().collect { d ->
                                if (d is DownloadStatus.DownloadFailed) Log.w(TAG, "ML Kit ${lang.label}模型下載失敗", d.e)
                            }
                        }.onFailure { Log.w(TAG, "ML Kit ${lang.label}模型下載失敗", it) }
                        mutex.withLock { downloading.remove(lang) }
                    }
                }
                throw AsrException("正在下載 ML Kit 的${lang.label}語音模型，下載好就能用（需要網路）")
            }
            else -> throw AsrException("這支手機的 ML Kit 不支援${lang.label}語音辨識")
        }
        val pcm = SystemAsr.toPcm16(samples)
        val pipe = ParcelFileDescriptor.createPipe()
        // ONE_SHOT：整段一次寫進去，比照即時速度送快
        val src = AudioSource.fromPfd(pipe[0], AudioSource.Mode.ONE_SHOT)
        thread(name = "mlkit-asr-feed") {
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(pcm) } }
                .onFailure { Log.w(TAG, "寫入錄音失敗", it) }
        }
        val text = StringBuilder()
        var error: Throwable? = null
        try {
            val audioMs = samples.size * 1000L / AudioFormat.SAMPLE_RATE
            withTimeoutOrNull(audioMs + 20_000) {
                rec.startRecognition(speechRecognizerRequest { audioSource = src }).collect { r ->
                    when (r) {
                        is SpeechRecognizerResponse.FinalTextResponse -> text.append(r.text)
                        is SpeechRecognizerResponse.ErrorResponse -> error = r.e
                        else -> {}
                    }
                }
            } ?: throw AsrException("ML Kit 語音辨識沒有回應")
        } finally {
            runCatching { src.close() }
        }
        error?.let { if (text.isEmpty()) throw AsrException("ML Kit 語音辨識失敗：${describe(it)}") }
        text.toString()
    }

    private fun describe(t: Throwable): String =
        if (t is GenAiException) "${t.message}（錯誤碼 ${t.errorCode}）" else t.message ?: t.toString()

    companion object {
        private const val TAG = "MlKitAsr"
    }
}
