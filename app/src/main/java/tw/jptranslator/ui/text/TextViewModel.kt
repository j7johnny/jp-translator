package tw.jptranslator.ui.text

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.models.UseCase

/** 文字頁翻的一段文字。 */
data class TextResult(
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

/**
 * 「文字」頁：輸入、貼上或分享進來的文字 → 譯文。
 * 用的是「對話」這個功能的翻譯模型（兩個方向都要會、要快）。
 */
class TextViewModel(app: Application) : AndroidViewModel(app) {
    private val g = App.graph

    /** 輸入框的內容。 */
    var input by mutableStateOf("")

    /** 來源語言；null 是自動偵測。 */
    var source by mutableStateOf<Lang?>(null)

    private val _current = MutableStateFlow<TextResult?>(null)
    val current: StateFlow<TextResult?> = _current.asStateFlow()

    /** 最近翻過的（新的在前面），只留在記憶體裡，關掉 App 就沒有了。 */
    private val _history = MutableStateFlow<List<TextResult>>(emptyList())
    val history: StateFlow<List<TextResult>> = _history.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var job: Job? = null
    private var nextId = 1L

    fun consumeMessage() {
        _message.value = null
    }

    /** 翻譯輸入框裡的文字。一行一行翻（每行參考前幾行），譯文邊翻邊出現。 */
    fun translate() {
        val text = input.trim()
        if (text.isEmpty()) return
        job?.cancel()
        archive()
        val from = source ?: Lang.detect(text)
        val id = nextId++
        _current.value = TextResult(id, from, text)
        job = viewModelScope.launch {
            val lines = text.lines()
            val done = ArrayList<String>()
            val context = ArrayList<ContextLine>()
            var engine = ""
            try {
                for (line in lines) {
                    if (line.isBlank()) {
                        done += ""
                        continue
                    }
                    val t = g.translator.translate(
                        line, from, from.other, context.takeLast(3), Purpose.CONVERSATION, UseCase.CONVERSATION,
                        onPartial = { partial -> update(id) { it.copy(translation = (done + partial).joinToString("\n")) } },
                    )
                    done += t.text
                    engine = t.engineLabel
                    context += ContextLine(from, line.trim(), t.text)
                    update(id) { it.copy(translation = done.joinToString("\n"), engine = engine) }
                }
                update(id) { it.copy(translation = done.joinToString("\n").trim(), engine = engine, pending = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                update(id) { it.copy(pending = false, error = e.message ?: "翻譯失敗") }
            }
        }
    }

    /** 停止還在翻的這一段（已經翻出來的留著）。 */
    fun stop() {
        job?.cancel()
        job = null
        _current.update { it?.copy(pending = false) }
    }

    /** 清掉輸入框和目前的結果（結果收進「最近翻過」）。 */
    fun clear() {
        job?.cancel()
        job = null
        archive()
        _current.value = null
        input = ""
    }

    /** 從「最近翻過」叫回來。 */
    fun restore(item: TextResult) {
        job?.cancel()
        job = null
        archive()
        _history.update { list -> list.filterNot { it.id == item.id } }
        _current.value = item
        input = item.source
    }

    fun clearHistory() {
        _history.value = emptyList()
    }

    fun speak(text: String, lang: Lang) {
        viewModelScope.launch {
            if (!g.speaker.isAvailable(lang)) {
                _message.value = "手機沒有${lang.label}語音，請到系統設定的「文字轉語音」下載"
                return@launch
            }
            g.speaker.speak(text, lang)
        }
    }

    /** 目前的結果翻完了就收進「最近翻過」。 */
    private fun archive() {
        val c = _current.value ?: return
        if (c.translation.isBlank() || c.error != null) return
        _history.update { list -> (listOf(c.copy(pending = false)) + list.filterNot { it.source == c.source && it.from == c.from }).take(30) }
    }

    private fun update(id: Long, transform: (TextResult) -> TextResult) {
        _current.update { if (it?.id == id) transform(it) else it }
    }
}
