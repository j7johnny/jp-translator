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
import tw.jptranslator.engine.cloud.CloudException
import tw.jptranslator.engine.cloud.CloudService
import tw.jptranslator.engine.cloud.cloudConfig
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.LlmPerf
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.PromptStyle

class TranslateException(message: String) : Exception(message)

data class Translation(
    val text: String,
    /** 顯示在譯文下方的小字，例如「本地・Hy-MT3 1.8B」 */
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
    private val cloud: CloudService,
    private val openCC: OpenCC,
) {
    /** 相機與螢幕翻譯會反覆看到同樣的文字，翻過的直接拿快取。 */
    private val cache = LruCache<String, Translation>(500)

    fun cached(text: String, from: Lang, to: Lang): Translation? = cache.get(key(text, from, to))

    private fun key(text: String, from: Lang, to: Lang) = "${from.code}>${to.code}:${text.trim()}"

    /** 目前選用的本地翻譯模型（必須已下載）。 */
    fun localModel(): ModelSpec? {
        val s = settings.current
        val chosen = models.spec(s.llmModelId)?.takeIf { it.kind == ModelKind.LLM && models.isInstalled(it) }
        return chosen ?: models.installedModels(ModelKind.LLM).minByOrNull { ModelCatalog.fallbackRank(it.id) }
    }

    /** [spec] 能不能翻 [from] 這個方向（有些模型只會一個方向，例如只會日翻中）。 */
    private fun canTranslateFrom(spec: ModelSpec?, from: Lang): Boolean =
        spec != null && (spec.promptStyle.onlyFrom == null || spec.promptStyle.onlyFrom == from)

    fun cloudAvailable(): Boolean = settings.current.cloudReady

    fun isOnline(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * 畫面上很多塊文字一起翻時，同時送幾塊。本地模型照設定（幾句一起算比較快）；
     * 會先用雲端的時候最多 [CLOUD_PARALLEL] 塊，一次送太多容易被服務商限流。
     */
    fun blockParallel(from: Lang): Int {
        val s = settings.current
        if (s.llmParallel <= CLOUD_PARALLEL) return s.llmParallel
        val localFirst = when (s.engineMode) {
            // 本地模型不會這個方向時，實際上是送雲端
            EngineMode.LOCAL_ONLY, EngineMode.LOCAL_FIRST -> canTranslateFrom(localModel(), from)
            EngineMode.CLOUD_FIRST -> !cloudAvailable()
            EngineMode.CLOUD_ONLY -> false
        }
        return if (localFirst) s.llmParallel else minOf(s.llmParallel, CLOUD_PARALLEL)
    }

    suspend fun translate(
        text: String,
        from: Lang,
        to: Lang,
        contextLines: List<ContextLine> = emptyList(),
        purpose: Purpose = Purpose.CONVERSATION,
        useCache: Boolean = purpose == Purpose.SIGN || purpose == Purpose.SCREEN,
        onPartial: (String) -> Unit = {},
    ): Translation {
        val input = text.trim()
        if (input.isEmpty()) throw TranslateException("沒有要翻譯的文字")
        if (useCache) cached(input, from, to)?.let { return it }

        val s = settings.current
        val local = localModel()
        val canCloud = cloudAvailable()
        // 有些本地模型只會一個方向（例如只會日翻中）：另一個方向就當作沒有本地模型，有雲端的話用雲端
        val oneWay = local?.promptStyle?.onlyFrom
        val localCan = canTranslateFrom(local, from)
        val order: List<Boolean> = when (s.engineMode) {
            EngineMode.LOCAL_ONLY -> listOf(true)
            EngineMode.LOCAL_FIRST -> listOf(true, false)
            EngineMode.CLOUD_FIRST -> if (isOnline()) listOf(false, true) else listOf(true, false)
            EngineMode.CLOUD_ONLY -> listOf(false)
        }.filter { useLocal -> if (useLocal) localCan else canCloud }

        if (order.isEmpty()) {
            if (local != null && !localCan && s.engineMode != EngineMode.CLOUD_ONLY) {
                throw TranslateException(
                    "「${local.shortName}」只會把${oneWay!!.label}翻成${oneWay.other.label}。" +
                        "要把${from.label}翻成${to.label}，請到「設定 → 翻譯模型」換一個模型，或在「一般設定」設定雲端備援",
                )
            }
            throw TranslateException(
                when (s.engineMode) {
                    EngineMode.LOCAL_ONLY -> "請先到「設定 → 翻譯模型」下載翻譯模型"
                    EngineMode.CLOUD_ONLY -> "請先到「設定」輸入雲端服務的 API Key"
                    else -> "請先到「設定 → 翻譯模型」下載翻譯模型，或到「設定 → 一般設定」輸入雲端服務的 API Key"
                },
            )
        }

        var lastError: Throwable? = null
        for (useLocal in order) {
            try {
                val result = if (useLocal) {
                    translateLocal(local!!, input, from, to, contextLines, purpose, onPartial)
                } else {
                    translateCloud(input, from, to, contextLines, purpose, onPartial)
                }
                if (result.text.isNotBlank()) {
                    if (useCache) cache.put(key(input, from, to), result)
                    return result
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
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
        val ctx = contextLines.takeLast(3)
        // 本地模型多半看不懂台灣用語（實測「便利商店」會被翻成「便利な店舗」），先換成大陸說法
        val input = if (from == Lang.ZH) TaiwanTerms.toMainland(text) else text
        // 譯文長度大約和原文相當；留足空間但避免小模型停不下來
        val maxTokens = (text.length * 3 + 48).coerceIn(64, 768)
        val raw = llm.generate(
            model = LlmModel(models.primaryFile(spec), spec.name),
            sampling = spec.sampling,
            maxTokens = maxTokens,
            onText = { partial -> onPartial(finish(partial, to)) },
            // 已經翻完一段又開始寫說明時就停
            stop = Prompts::localStop,
        ) { template ->
            // 輪到這一句時才組提示（在翻譯執行緒上，用當時載入的模型的 chat template）
            Prompts.localPrompt(spec.promptStyle, input, from, to, ctx, purpose) { system, user -> template(system, user) }
        }
        val out = finish(raw, to)
        if (out.isBlank()) throw TranslateException("本地模型沒有產生譯文")
        return Translation(out, "本地・${spec.name}", local = true)
    }

    /**
     * 用目前選的本地模型測速：[threads] 條執行緒、同時翻 [parallel] 句，把幾句固定的日文各翻一遍。
     */
    suspend fun benchmark(threads: Int, parallel: Int): LlmPerf {
        val spec = localModel() ?: throw TranslateException("還沒有下載本地翻譯模型")
        return llm.benchmark(
            model = LlmModel(models.primaryFile(spec), spec.name),
            sampling = spec.sampling,
            threads = threads,
            parallel = parallel,
            maxTokens = 64,
            prompts = BENCH_TEXTS.map { text ->
                { template ->
                    Prompts.localPrompt(spec.promptStyle, text, Lang.JA, Lang.ZH, emptyList(), Purpose.SCREEN) { system, user ->
                        template(system, user)
                    }
                }
            },
        )
    }

    private suspend fun translateCloud(
        text: String,
        from: Lang,
        to: Lang,
        contextLines: List<ContextLine>,
        purpose: Purpose,
        onPartial: (String) -> Unit,
    ): Translation {
        val cfg = settings.current.cloudConfig()
        val raw = try {
            cloud.translate(cfg, text, from, to, contextLines.takeLast(4), purpose) { partial ->
                onPartial(finish(partial, to))
            }
        } catch (e: CloudException) {
            throw TranslateException(e.message ?: "雲端翻譯失敗")
        }
        return Translation(finish(raw, to), "雲端・${cfg.label}", local = false)
    }

    companion object {
        /** 用雲端翻畫面上的多塊文字時，最多同時送幾塊。 */
        const val CLOUD_PARALLEL = 4

        /** 測速用的句子：招牌、廣播、對話、漫畫台詞，長短都有。 */
        val BENCH_TEXTS = listOf(
            "まもなく、3番線に電車が参ります。危ないですから、黄色い線の内側までお下がりください。",
            "いらっしゃいませ。何名様ですか？",
            "この先、工事中のため通行止めです。",
            "お会計は現金のみとなっております。",
            "すみません、この近くにコンビニはありますか？",
            "本日は定休日です。またのご来店をお待ちしております。",
            "お前、本気で言ってるのか？",
            "逃げろ！ここは俺に任せて先に行け！",
        )
    }
}
