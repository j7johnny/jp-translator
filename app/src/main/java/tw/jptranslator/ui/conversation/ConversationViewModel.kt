package tw.jptranslator.ui.conversation

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tw.jptranslator.models.UseCase
import tw.jptranslator.App
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.audio.AudioSources
import tw.jptranslator.engine.audio.SpeechEvent
import tw.jptranslator.engine.audio.VadTuning
import tw.jptranslator.engine.translate.Purpose

data class Message(
    val id: Long,
    val from: Lang,
    val source: String,
    val translation: String = "",
    val engine: String = "",
    val pending: Boolean = true,
    val error: String? = null,
) {
    val to: Lang get() = from.other
}

/** 正在用哪個按鈕收音。 */
enum class ListenMode { NONE, ZH, JA, AUTO }

data class ListenState(
    val mode: ListenMode = ListenMode.NONE,
    val speaking: Boolean = false,
    val partial: String = "",
    val level: Float = 0f,
    val status: String? = null,
)

class ConversationViewModel(app: Application) : AndroidViewModel(app) {
    private val g = App.graph

    private val _messages = MutableStateFlow<List<Message>>(emptyList())
    val messages: StateFlow<List<Message>> = _messages.asStateFlow()

    private val _listen = MutableStateFlow(ListenState())
    val listen: StateFlow<ListenState> = _listen.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    private var listenJob: Job? = null
    @Volatile private var stopRequested = false
    private var nextId = 1L
    /** 翻譯依序進行，前一句翻完才翻下一句（上下文才正確）。 */
    private val translateLock = Mutex()

    fun consumeToast() {
        _toast.value = null
    }

    /**
     * 按下收音按鈕。再按一次同一個按鈕 = 說完了（立即辨識）；按另一個按鈕 = 換語言。
     */
    fun toggleListening(mode: ListenMode) {
        val current = _listen.value.mode
        if (current == mode) {
            finishListening()
            return
        }
        cancelListening()
        g.speaker.stop()
        startListening(mode)
    }

    private fun startListening(mode: ListenMode) {
        stopRequested = false
        val lang = when (mode) {
            ListenMode.ZH -> Lang.ZH
            ListenMode.JA -> Lang.JA
            else -> null
        }
        if (!g.asr.hasLocalModel(lang) && !g.settings.current.cloudAsrEnabled) {
            _toast.value = if (lang == null) {
                "自動模式需要能同時辨識中日文的語音模型，請先到「設定 → 語音模型」下載 SenseVoice 或 Qwen3-ASR"
            } else {
                "請先到「設定 → 語音模型」下載${lang.label}語音辨識模型"
            }
            return
        }
        _listen.value = ListenState(mode = mode, status = statusText(mode))
        listenJob = viewModelScope.launch {
            try {
                val audio = AudioSources.microphone()
                    .takeWhile { !stopRequested }
                    // 自動模式時，手機自己在念譯文的時候不要收音，避免把譯文又翻一次
                    .map { chunk -> if (g.speaker.speaking.value) FloatArray(chunk.size) else chunk }
                g.speech.run(audio, VadTuning.CONVERSATION, UseCase.CONVERSATION) { lang }.collect { ev ->
                    when (ev) {
                        is SpeechEvent.Level -> _listen.update { it.copy(level = ev.rms) }
                        SpeechEvent.SpeechStarted -> _listen.update { it.copy(speaking = true, status = "聆聽中…") }
                        is SpeechEvent.Partial -> _listen.update { it.copy(partial = ev.text) }
                        is SpeechEvent.Final -> {
                            _listen.update { it.copy(partial = "", speaking = false, status = statusText(mode)) }
                            // 譯文下方的小字也寫是哪一種語音辨識（例如「SenseVoice（NPU）0.06 秒」）
                            val asr = ev.result.engineLabel.removePrefix("本地・").takeIf { it.isNotBlank() }
                                ?.let { "$it ${"%.2f".format(ev.result.decodeMs / 1000.0)} 秒" }
                            submit(ev.result.text, ev.result.lang, speak = true, asrLabel = asr)
                            if (mode != ListenMode.AUTO) stopRequested = true
                        }
                        SpeechEvent.Discarded -> _listen.update { it.copy(partial = "", speaking = false) }
                        is SpeechEvent.Error -> {
                            _toast.value = ev.message
                            if (mode != ListenMode.AUTO) stopRequested = true
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _toast.value = e.message ?: "無法收音"
            } finally {
                if (listenJob == coroutineContext[Job]) _listen.value = ListenState()
            }
        }
    }

    private fun statusText(mode: ListenMode) = when (mode) {
        ListenMode.ZH -> "請說中文…（說完會自動翻譯，也可以再按一次）"
        ListenMode.JA -> "日本語でどうぞ…（話し終わると自動で翻訳します）"
        ListenMode.AUTO -> "自動對話中：雙方輪流說話即可"
        ListenMode.NONE -> null
    }

    /** 說完了：把目前這段聲音送去辨識，然後停止收音。 */
    fun finishListening() {
        stopRequested = true
        _listen.update { it.copy(status = "辨識中…") }
    }

    fun cancelListening() {
        listenJob?.cancel()
        listenJob = null
        _listen.value = ListenState()
    }

    /** 送出一句話（語音辨識結果、打字、分享進來的文字）。 */
    fun submit(text: String, from: Lang, speak: Boolean, asrLabel: String? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val id = nextId++
        _messages.update { it + Message(id, from, clean) }
        viewModelScope.launch {
            val translated: String? = translateLock.withLock {
                val context = _messages.value
                    .filter { it.id < id && !it.pending && it.error == null }
                    .takeLast(4)
                    .map { ContextLine(it.from, it.source, it.translation) }
                try {
                    val t = g.translator.translate(clean, from, from.other, context, Purpose.CONVERSATION, UseCase.CONVERSATION) { partial ->
                        updateMessage(id) { it.copy(translation = partial) }
                    }
                    val engine = if (asrLabel != null) "辨識：$asrLabel｜翻譯：${t.engineLabel}" else t.engineLabel
                    updateMessage(id) { it.copy(translation = t.text, engine = engine, pending = false) }
                    t.text
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    updateMessage(id) { it.copy(pending = false, error = e.message ?: "翻譯失敗") }
                    null
                }
            }
            // 我說的中文翻成日文後，自動念給對方聽
            if (translated != null && speak && from == Lang.ZH && g.settings.current.autoSpeak) {
                g.speaker.speak(translated, Lang.JA)
            }
        }
    }

    /** 打字輸入：有假名就當日文，否則當中文；也可以指定方向。 */
    fun submitTyped(text: String, forced: Lang?) {
        submit(text, forced ?: Lang.detect(text), speak = false)
    }

    fun retry(message: Message) {
        _messages.update { list -> list.filterNot { it.id == message.id } }
        submit(message.source, message.from, speak = false)
    }

    fun delete(message: Message) {
        _messages.update { list -> list.filterNot { it.id == message.id } }
    }

    fun clear() {
        _messages.value = emptyList()
    }

    fun speak(text: String, lang: Lang) {
        viewModelScope.launch {
            // 只有真的沒有語音資料時才提示；念到一半被打斷不算
            if (!g.speaker.isAvailable(lang)) {
                _toast.value = "手機沒有${lang.label}語音，請到系統設定 → 文字轉語音 下載語音資料"
                return@launch
            }
            g.speaker.speak(text, lang)
        }
    }

    private fun updateMessage(id: Long, transform: (Message) -> Message) {
        _messages.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    override fun onCleared() {
        cancelListening()
        super.onCleared()
    }
}
