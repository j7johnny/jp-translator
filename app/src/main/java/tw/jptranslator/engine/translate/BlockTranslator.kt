package tw.jptranslator.engine.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.jptranslator.core.Lang
import java.util.concurrent.ConcurrentHashMap

/**
 * 畫面上一塊一塊的文字（相機、螢幕）排隊翻譯：一次翻一塊，翻完再看畫面上還有什麼沒翻。
 *
 * 呼叫端只要一直用 [want] 告訴它「現在畫面上想翻的文字」（依重要程度排序），
 * 再從 [translations] 拿已經翻好的結果。
 */
class BlockTranslator(
    scope: CoroutineScope,
    source: Lang = Lang.JA,
    private val onError: (String) -> Unit = {},
    private val translate: suspend (text: String, from: Lang) -> String,
) {
    private val _translations = MutableStateFlow<Map<String, String>>(emptyMap())

    /** 原文 → 譯文。 */
    val translations: StateFlow<Map<String, String>> = _translations.asStateFlow()

    /**
     * 目前想翻的文字。[epoch] 只是用來叫醒翻譯工作：StateFlow 遇到相同的內容不會通知，
     * 「重試」「換方向」時文字清單可能和之前一樣，所以另外加一個每次都會變的數字。
     */
    private data class Request(val texts: List<String> = emptyList(), val epoch: Int = 0)

    private val wanted = MutableStateFlow(Request())
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 翻譯失敗、暫時不會再試的文字；呼叫 [retryFailed] 之後才會再試。 */
    val failedTexts: Set<String> get() = failed

    /** 文字的語言。 */
    @Volatile
    var source: Lang = source
        private set

    init {
        scope.launch {
            while (true) {
                val next = nextWanted() ?: run {
                    wanted.first { request -> request.texts.any(::needsTranslation) }
                    null
                } ?: continue
                val src = this@BlockTranslator.source
                try {
                    val text = translate(next, src)
                    // 翻到一半換了方向（日→中 改成 中→日）：這筆結果不要了
                    if (src == this@BlockTranslator.source) {
                        _translations.update { old -> trim(old) + (next to text) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failed += next
                    e.message?.let(onError)
                }
            }
        }
    }

    private fun needsTranslation(text: String) = text !in _translations.value && text !in failed

    private fun nextWanted(): String? = wanted.value.texts.firstOrNull(::needsTranslation)

    /** 長時間開著（螢幕翻譯）時不要無限累積：太多就丟掉最舊、目前畫面上也沒有的。 */
    private fun trim(old: Map<String, String>): Map<String, String> {
        if (old.size < MAX_ENTRIES) return old
        val keep = wanted.value.texts.toSet()
        var drop = old.size - MAX_ENTRIES * 3 / 4
        return old.filter { (k, _) -> k in keep || drop-- <= 0 }
    }

    /** 目前畫面上想翻譯的文字（排在前面的先翻）。 */
    fun want(texts: List<String>) {
        wanted.update { it.copy(texts = texts) }
    }

    /** 換翻譯方向：之前的結果都不適用了。 */
    fun setSource(lang: Lang) {
        if (lang == source) return
        source = lang
        failed.clear()
        _translations.value = emptyMap()
        wanted.update { Request(emptyList(), it.epoch + 1) }
    }

    /** 失敗過的文字再試一次。 */
    fun retryFailed() {
        failed.clear()
        wanted.update { it.copy(epoch = it.epoch + 1) }
    }

    companion object {
        const val MAX_ENTRIES = 400
    }
}
