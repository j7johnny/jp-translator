package tw.jptranslator.engine.translate

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.core.TaiwanTerms
import tw.jptranslator.engine.cloud.ClaudeCloud
import tw.jptranslator.engine.cloud.CloudException
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.PromptStyle

class TranslateException(message: String) : Exception(message)

data class Translation(
    val text: String,
    /** 顯示在譯文下方的小字，例如「本地・HY-MT1.5 1.8B」 */
    val engineLabel: String,
    val local: Boolean,
)

/**
 * 決定這次要用本地模型還是雲端，並統一處理輸出：
 * 清掉多餘的說明、中文一律轉成台灣正體字與用語。
 */
class TranslationService(
    private val context: Context,
    private val settings: SettingsStore,
    private val models: ModelManager,
    private val llm: LocalLlm,
    private val cloud: ClaudeCloud,
    private val openCC: OpenCC,
) {
    /** 相機會反覆看到同樣的文字，翻過的直接拿快取。 */
    private val cache = LruCache<String, Translation>(500)

    fun cached(text: String, from: Lang, to: Lang): Translation? = cache.get(key(text, from, to))

    private fun key(text: String, from: Lang, to: Lang) = "${from.code}>${to.code}:${text.trim()}"

    /** 目前選用的本地翻譯模型（必須已下載）。 */
    fun localModel(): ModelSpec? {
        val s = settings.current
        val chosen = models.spec(s.llmModelId)?.takeIf { it.kind == ModelKind.LLM && models.isInstalled(it) }
        return chosen ?: models.installedModels(ModelKind.LLM).firstOrNull()
    }

    fun cloudAvailable(): Boolean = settings.current.claudeApiKey.isNotBlank()

    fun isOnline(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    suspend fun translate(
        text: String,
        from: Lang,
        to: Lang,
        contextLines: List<ContextLine> = emptyList(),
        purpose: Purpose = Purpose.CONVERSATION,
        useCache: Boolean = purpose == Purpose.SIGN,
        onPartial: (String) -> Unit = {},
    ): Translation {
        val input = text.trim()
        if (input.isEmpty()) throw TranslateException("沒有要翻譯的文字")
        if (useCache) cached(input, from, to)?.let { return it }

        val s = settings.current
        val local = localModel()
        val canCloud = cloudAvailable()
        val order: List<Boolean> = when (s.engineMode) {
            EngineMode.LOCAL_ONLY -> listOf(true)
            EngineMode.LOCAL_FIRST -> listOf(true, false)
            EngineMode.CLOUD_FIRST -> if (isOnline()) listOf(false, true) else listOf(true, false)
            EngineMode.CLOUD_ONLY -> listOf(false)
        }.filter { useLocal -> if (useLocal) local != null else canCloud }

        if (order.isEmpty()) {
            throw TranslateException(
                when (s.engineMode) {
                    EngineMode.LOCAL_ONLY -> "請先到「模型」頁下載翻譯模型"
                    EngineMode.CLOUD_ONLY -> "請先到「設定」輸入 Claude API Key"
                    else -> "請先到「模型」頁下載翻譯模型，或到「設定」輸入 Claude API Key"
                },
            )
        }

        var lastError: Exception? = null
        for (useLocal in order) {
            try {
                val result = if (useLocal) {
                    translateLocal(local!!, input, from, to, contextLines, purpose, onPartial)
                } else {
                    translateCloud(input, from, to, contextLines, purpose, onPartial)
                }
                if (result.text.isNotBlank()) {
                    if (useCache || purpose == Purpose.SIGN) cache.put(key(input, from, to), result)
                    return result
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw TranslateException(lastError?.message ?: "翻譯失敗")
    }

    private fun finish(raw: String, to: Lang): String {
        val cleaned = Prompts.clean(raw)
        return if (to == Lang.ZH && settings.current.forceTaiwanChinese) {
            TaiwanTerms.toTaiwan(openCC.s2twp(cleaned))
        } else {
            cleaned
        }
    }

    private suspend fun translateLocal(
        spec: ModelSpec,
        text: String,
        from: Lang,
        to: Lang,
        contextLines: List<ContextLine>,
        purpose: Purpose,
        onPartial: (String) -> Unit,
    ): Translation {
        val s = settings.current
        llm.ensureLoaded(models.primaryFile(spec), spec.name, s.llmContext, s.llmThreads)
        val ctx = contextLines.takeLast(3)
        // 本地模型多半看不懂台灣用語（實測「便利商店」會被翻成「便利な店舗」），先換成大陸說法
        val input = if (from == Lang.ZH) TaiwanTerms.toMainland(text) else text
        val prompt = when (spec.promptStyle) {
            PromptStyle.HY_MT ->
                llm.applyTemplate(null, Prompts.hyMt(input, to, ctx))
                    ?: Prompts.hyMt(input, to, ctx)
            PromptStyle.TRANSLATE_GEMMA -> Prompts.translateGemma(input, from, to)
            PromptStyle.CHAT -> {
                val system = Prompts.localChatSystem(from, to, ctx, purpose)
                llm.applyTemplate(system, input) ?: Prompts.chatMl(system, input)
            }
        }
        // 譯文長度大約和原文相當；留足空間但避免小模型停不下來
        val maxTokens = (text.length * 3 + 48).coerceIn(64, 768)
        val raw = llm.generate(
            prompt = prompt,
            sampling = spec.sampling,
            maxTokens = maxTokens,
            onText = { partial -> onPartial(finish(partial, to)) },
            // 已經翻完一段又開始寫說明時就停
            stop = { partial -> Prompts.stripThink(partial).trimStart().contains("\n\n") },
        )
        val out = finish(raw, to)
        if (out.isBlank()) throw TranslateException("本地模型沒有產生譯文")
        return Translation(out, "本地・${spec.name}", local = true)
    }

    private suspend fun translateCloud(
        text: String,
        from: Lang,
        to: Lang,
        contextLines: List<ContextLine>,
        purpose: Purpose,
        onPartial: (String) -> Unit,
    ): Translation {
        val s = settings.current
        val raw = try {
            cloud.translate(s.claudeApiKey, s.cloudModel, text, from, to, contextLines.takeLast(4), purpose) { partial ->
                onPartial(finish(partial, to))
            }
        } catch (e: CloudException) {
            throw TranslateException(e.message ?: "雲端翻譯失敗")
        }
        return Translation(finish(raw, to), "雲端・${s.cloudModel.label}", local = false)
    }
}
