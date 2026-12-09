package tw.jptranslator.engine.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.SettingsStore
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** 用手機內建的語音合成（Google TTS）把譯文念出來。完全離線即可使用（需先下載語音資料）。 */
class Speaker(context: Context, private val settings: SettingsStore) {

    private val ready = CompletableDeferred<Boolean>()
    private val pending = ConcurrentHashMap<String, CancellableContinuation<Boolean>>()
    private val ids = AtomicInteger()

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready.complete(status == TextToSpeech.SUCCESS)
    }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {
                _speaking.value = true
            }

            override fun onDone(utteranceId: String) = finish(utteranceId, true)

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) = finish(utteranceId, false)

            override fun onError(utteranceId: String, errorCode: Int) = finish(utteranceId, false)

            // 被新的一句或使用者打斷不是錯誤
            override fun onStop(utteranceId: String, interrupted: Boolean) = finish(utteranceId, true)
        })
    }

    private fun finish(id: String, ok: Boolean) {
        pending.remove(id)?.let { if (it.isActive) it.resume(ok) }
        if (pending.isEmpty()) _speaking.value = false
    }

    private fun localesFor(lang: Lang): List<Locale> = when (lang) {
        Lang.JA -> listOf(Locale.JAPAN, Locale.JAPANESE)
        Lang.ZH -> listOf(Locale.TAIWAN, Locale.forLanguageTag("cmn-TW"), Locale.TRADITIONAL_CHINESE, Locale.CHINESE)
    }

    /** 手機有沒有這個語言的語音。 */
    suspend fun isAvailable(lang: Lang): Boolean {
        if (!ready.await()) return false
        return localesFor(lang).any { tts.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
    }

    /** 念出文字，念完才回傳；被取消時立即停止。回傳 false 代表無法念出（沒有語音或語音引擎出錯）。 */
    suspend fun speak(text: String, lang: Lang): Boolean {
        if (text.isBlank() || !ready.await()) return false
        val locale = localesFor(lang).firstOrNull { tts.isLanguageAvailable(it) >= TextToSpeech.LANG_AVAILABLE }
            ?: return false
        tts.language = locale
        tts.setSpeechRate(settings.current.speechRate)
        val id = "u${ids.incrementAndGet()}"
        return suspendCancellableCoroutine { cont ->
            pending[id] = cont
            cont.invokeOnCancellation {
                pending.remove(id)
                tts.stop()
                _speaking.value = false
            }
            val result = tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
            if (result != TextToSpeech.SUCCESS) finish(id, false)
        }
    }

    fun stop() {
        tts.stop()
        pending.keys.toList().forEach { finish(it, true) }
        _speaking.value = false
    }
}
