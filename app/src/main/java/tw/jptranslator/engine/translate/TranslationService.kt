package tw.jptranslator.engine.translate

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Glossaries
import tw.jptranslator.core.Term
import tw.jptranslator.core.Lang
import tw.jptranslator.core.MemoryMode
import tw.jptranslator.core.Settings
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.core.TaiwanTerms
import tw.jptranslator.engine.cloud.CloudException
import tw.jptranslator.engine.cloud.CloudService
import tw.jptranslator.engine.cloud.cloudConfig
import tw.jptranslator.engine.llm.EarlyTicket
import tw.jptranslator.engine.llm.ChatTemplater
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.TogetherPerf
import tw.jptranslator.engine.llm.LlmPerf
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.video.SubtitleBatch
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelChooser
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.Sampling
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.PromptStyle
import java.io.File

class TranslateException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 這一句譯文是怎麼來的（專業模式的除錯資訊）。 */
enum class Origin(val label: String) {
    NEW("新翻"),
    SESSION("這一次"),
    KEPT("跨次"),

    /** 最適合的模型還在載入，先用別的模型翻的；正式的模型好了會重翻。 */
    BORROWED("借用"),
    CLOUD("雲端"),
    ;

    /** 是從「記住翻過的句子」拿的，不是剛翻的。 */
    val remembered: Boolean get() = this == SESSION || this == KEPT
}

/**
 * 一句譯文的除錯資訊：誰翻的、在哪裡算、花多久、是新翻還是拿紀錄。專業模式才顯示。
 * [device]：CPU／NPU；雲端和從跨次紀錄拿的是 null。[fellBack]：本來要用 NPU、結果在 CPU 上算的原因。
 */
data class TranslationInfo(
    val model: String,
    val device: String?,
    val fellBack: String? = null,
    val ms: Long = 0,
    val origin: Origin = Origin.NEW,
) {
    /** 「Hy-MT3 1.8B・NPU→CPU」。 */
    val where: String
        get() = when {
            device == null -> model
            fellBack != null -> "$model・NPU→$device"
            else -> "$model・$device"
        }

    /** 一行小字：「Hy-MT3 1.8B・CPU｜翻譯 0.58s｜新翻」。 */
    fun line(): String = buildString {
        append(where)
        if (!origin.remembered && ms > 0) append("｜翻譯 ").append(seconds(ms))
        append("｜").append(origin.label)
    }

    companion object {
        fun seconds(ms: Long): String = String.format(java.util.Locale.US, "%.2fs", ms / 1000.0)
    }
}

data class Translation(
    val text: String,
    /** 顯示在譯文下方的小字，例如「本機・Hy-MT3 1.8B」 */
    val engineLabel: String,
    val local: Boolean,
    val info: TranslationInfo? = null,
) {
    /** 同一句譯文，改標成是從 [origin] 拿的。 */
    fun from(origin: Origin): Translation =
        copy(info = (info ?: TranslationInfo(engineLabel, null)).copy(origin = origin))
}

/** 這一次指定要用的本機翻譯模型（例如影片換一個模型重翻），不管設定裡選的。[device]：在哪裡算，null 是照建議。 */
data class LlmChoice(val modelId: String, val device: LlmDevice? = null)

/**
 * 決定這次要用本機模型還是雲端，並統一處理輸出：
 * 清掉多餘的說明、中文一律轉成台灣正體字與用語。
 */
class TranslationService(
    private val context: Context,
    private val settings: SettingsStore,
    private val models: ModelManager,
    private val chooser: ModelChooser,
    private val llm: LocalLlm,
    private val cloud: CloudService,
    private val openCC: OpenCC,
    /** 名詞表：開著的名詞表裡的詞（角色名、地名的固定翻法）。 */
    private val glossary: () -> List<Term> = { emptyList() },
    /** 各種用法的翻譯模型（檔案）在哪裡算（CPU／NPU，見 AppGraph.llmDevice）。 */
    private val deviceFor: (UseCase, ModelSpec, File, LlmChoice?) -> LlmDevice = { _, _, _, _ -> LlmDevice.CPU },
    /** 記住翻過的句子（相機、螢幕、即時字幕）。 */
    val memory: TranslationMemory = TranslationMemory(null, { MemoryMode.SESSION }),
    /** [ModelSpec] 這次開 App 在 NPU 上出過什麼事（載入失敗的原因）；沒有是 null。只用來寫除錯資訊。 */
    private val npuTrouble: (ModelSpec) -> String? = { null },
    /** 影片轉字幕處理中時的說明（這段時間只翻影片的字幕，見 VideoSubtitleBus.running）；平常是 null。 */
    private val busyWithVideo: () -> String? = { null },
) {
    /**
     * 「記住翻過的句子」的鍵：會影響譯文的東西都在裡面。
     * [engine]：誰翻的（[localId]／[cloudId]）——換了模型，同樣的字要重翻；換回來又能直接用。
     * 也帶著這句用到的名詞表的詞（名詞表改了，用到那些詞的句子要重翻）和要不要轉台灣用語。
     * 同一個模型在 CPU 還是 NPU 上算不分開：譯文幾乎一樣，不值得重翻。
     */
    private fun memoryKey(engine: String, text: String, from: Lang, to: Lang, terms: List<Term>, s: Settings) =
        "$engine|${if (s.forceTaiwanChinese) "tw" else "raw"}|${from.code}>${to.code}|${Glossaries.signature(terms)}:$text"

    private fun localId(spec: ModelSpec) = "L:${spec.id}"

    private fun cloudId(s: Settings) = "C:${s.cloudProvider.name}:${s.cloudModelId()}"

    /**
     * [useCase] 要用的本機翻譯模型（必須已下載）：指定的，或照那種用法的偏好自動挑的。
     * [from] 給了的話只挑會翻這個方向的（有的模型只會日翻中）。
     */
    fun localModel(useCase: UseCase, from: Lang? = null): ModelSpec? =
        chooser.choose(useCase, ModelSlot.LLM) { from == null || canTranslateFrom(it, from) }.spec

    /** [spec] 用在 [useCase] 時的模型（同一個模型在不同用法可能一個跑 NPU、一個跑 CPU，各自算一份）。 */
    fun llmModel(spec: ModelSpec, useCase: UseCase, choice: LlmChoice? = null): LlmModel {
        val file = models.primaryFile(spec)
        return LlmModel(file, spec.name, deviceFor(useCase, spec, file, choice))
    }

    /** 可以把 [from] 翻成另一種語言的已下載模型。 */
    fun localModels(from: Lang): List<ModelSpec> = models.installedModels(ModelKind.LLM).filter { !it.retired && canTranslateFrom(it, from) }

    /** [choice] 指定的模型；還沒下載、不會這個方向時丟出說明。 */
    fun chosen(choice: LlmChoice, from: Lang): ModelSpec {
        val spec = models.spec(choice.modelId)?.takeIf { it.kind == ModelKind.LLM }
            ?: throw TranslateException("找不到指定的翻譯模型（${choice.modelId}），請換一個模型")
        if (!models.isInstalled(spec)) throw TranslateException("指定的翻譯模型「${spec.shortName}」還沒下載或已經刪除，請先下載，或換一個模型")
        if (!canTranslateFrom(spec, from)) throw TranslateException("「${spec.shortName}」不會翻${from.label}，請換一個模型")
        return spec
    }

    /**
     * 這一句實際要用的本機模型。[standIn]：不是這個用法最適合的，只是先借用已經載入的；
     * [prefetchBest]：同時在背景載入最適合的。
     */
    data class Pick(
        val spec: ModelSpec,
        val standIn: Boolean,
        val prefetchBest: Boolean = false,
        /** 借用同一個模型在另一個硬體上已經載入的那一份（譯文一樣，只是快慢不同）；null 是照這個用法的。 */
        val on: LlmModel? = null,
    )

    /**
     * 這一句實際要用哪個本機模型。最適合的模型（[localModel]）還沒載入時：
     * 1. 載入它就得卸掉別的用法正在用的模型（例如背景的影片轉字幕、螢幕翻譯，記憶體放不下兩個）：
     *    不載入，先借用已經載入、也會這個方向的模型，免得兩邊輪流把對方卸掉、每一句都重新載入。
     * 2. 有另一個已經載入、也會這個方向的模型，而且兩個放得下：先用它翻（不用等），同時在背景載入最適合的，
     *    載好之後的句子就換過去。
     * 3. 都沒有：等最適合的載入（第一句會比較慢）。
     *
     * 影片轉字幕一律等自己的模型：處理時其他翻譯功能都停用，不會有人和它搶；
     * 借用剛才那個模型的話，換了模型卻還是舊的在翻。
     */
    private fun pickLocal(useCase: UseCase, from: Lang, choice: LlmChoice? = null): Pick? {
        if (choice != null) return Pick(chosen(choice, from), standIn = false)
        val best = localModel(useCase, from) ?: return null
        val bestModel = llmModel(best, useCase)
        if (useCase == UseCase.VIDEO_SUBTITLE || llm.isReady(bestModel)) return Pick(best, false)
        // 同一個模型已經在另一個硬體上（例如對話的在 NPU、相機要 CPU 的）：先用那一份翻，同時在背景載入這個用法的
        if (settings.current.llmBackgroundLoad && llm.backgroundLoadSupported()) {
            val twin = LlmDevice.entries.map { bestModel.copy(device = it) }.firstOrNull { it != bestModel && llm.isReady(it) }
            if (twin != null && llm.canKeepTogether(twin, bestModel)) {
                if (!llm.isLoading(bestModel)) llm.prefetch(bestModel, keep = twin)
                return Pick(best, standIn = false, on = twin)
            }
        }
        val order = ModePlan.preference(useCase, ModelSlot.LLM)
        val installed = models.installedModels(ModelKind.LLM)
        // 已經載入、會這個方向的，照這個用法的偏好排
        val ready = installed
            .filter { it.id != best.id && canTranslateFrom(it, from) && llm.isReady(llmModel(it, useCase)) }
            .sortedBy { order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
        val busy = installed.filter { llm.isBusy(llmModel(it, useCase)) }
        val pick = decideLocal(
            best = best,
            ready = ready,
            busy = busy,
            fitsWithBusy = busy.isEmpty() || llm.fits(bestModel, busy.map { llmModel(it, useCase) }),
            waitForBest = !settings.current.llmBackgroundLoad || !llm.backgroundLoadSupported(),
            canKeepTogether = { llm.canKeepTogether(llmModel(it, useCase), bestModel) },
        )
        // 每一句都會走到這裡：已經在載入就不要再叫一次
        if (pick.prefetchBest && !llm.isLoading(bestModel)) llm.prefetch(bestModel, keep = llmModel(pick.spec, useCase))
        return pick
    }

    /**
     * 在背景先把 [useCase] 要用的模型載好（進到那一頁、開始字幕或螢幕翻譯時呼叫）。
     * [from]：翻譯方向（例如螢幕翻譯中文畫面時，不要先載只會日翻中的模型）；null 是兩個方向都要。
     */
    fun prepare(useCase: UseCase, from: Lang? = null) {
        if (settings.current.engineMode == EngineMode.CLOUD_ONLY || busyWithVideo() != null) return
        val spec = localModel(useCase, from) ?: return
        val model = llmModel(spec, useCase)
        if (!llm.isReady(model) && !llm.isLoading(model)) llm.prefetch(model)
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
     * 畫面上很多塊文字一起翻時，同時送幾塊。本機模型照設定（幾句一起算比較快）；
     * 會先用雲端的時候最多 [CLOUD_PARALLEL] 塊，一次送太多容易被服務商限流。
     */
    fun blockParallel(useCase: UseCase, from: Lang): Int {
        val s = settings.current
        if (s.llmParallel <= CLOUD_PARALLEL) return s.llmParallel
        val localFirst = when (s.engineMode) {
            // 沒有會翻這個方向的本機模型時，實際上是送雲端
            EngineMode.LOCAL_ONLY, EngineMode.LOCAL_FIRST -> localModel(useCase, from) != null
            EngineMode.CLOUD_FIRST -> !cloudAvailable()
            EngineMode.CLOUD_ONLY -> false
        }
        return if (localFirst) s.llmParallel else minOf(s.llmParallel, CLOUD_PARALLEL)
    }

    /**
     * 現在可不可以提前翻一句（還不確定對方說完了沒）：不能影響真的要用的翻譯，所以只在
     * 會先用本機模型、那個模型已經載好、而且沒有任何翻譯在跑或排隊的時候。
     */
    fun canTranslateEarly(useCase: UseCase, from: Lang): Boolean {
        val s = settings.current
        if (!s.earlyTranslate || busyWithVideo() != null) return false
        val localFirst = s.engineMode.localFirst ||
            (s.engineMode == EngineMode.CLOUD_FIRST && !cloudAvailable())
        if (!localFirst || !llm.idle) return false
        val best = localModel(useCase, from) ?: return false
        return llm.isReady(llmModel(best, useCase))
    }

    suspend fun translate(
        text: String,
        from: Lang,
        to: Lang,
        contextLines: List<ContextLine> = emptyList(),
        purpose: Purpose = Purpose.CONVERSATION,
        /** 哪一種用法（決定用哪個本機模型）。 */
        useCase: UseCase = UseCase.CONVERSATION,
        /** 畫面上是漫畫（有直排的字）：「ガチャ」是開門聲，不是抽卡，見 [SoundWords]。 */
        comic: Boolean = false,
        /**
         * 要不要用「記住翻過的句子」（照設定的那一段）：預設只有相機、螢幕、即時字幕用。
         * 翻譯頁每一句都重新翻；影片轉字幕有自己的工作檔。
         */
        useCache: Boolean = useCase == UseCase.CAMERA || useCase == UseCase.SCREEN || useCase == UseCase.LIVE_SUBTITLE,
        /** 提前翻譯（見 [canTranslateEarly]）：只用本機模型，失敗就算了，不重試也不改用雲端。 */
        early: EarlyTicket? = null,
        /** 指定的本機模型：只用它，不看翻譯模式、也不改用雲端。 */
        choice: LlmChoice? = null,
        /** 指定用雲端服務：不看翻譯模式、也不改用本機模型（影片的某幾句另外請雲端翻）。[choice] 要是 null。 */
        cloudOnly: Boolean = false,
        onPartial: (String) -> Unit = {},
    ): Translation {
        val input = text.trim()
        if (input.isEmpty()) throw TranslateException("沒有要翻譯的文字")
        if (useCase != UseCase.VIDEO_SUBTITLE) busyWithVideo()?.let { throw TranslateException(it) }
        // 這句用得到的名詞表的詞
        val terms = Glossaries.relevant(glossary(), input, from)
        val s = settings.current
        val remember = useCache && choice == null && !cloudOnly
        // 這個用法最適合的本機模型（還沒決定這一句實際用哪個，見 pickLocal）
        val bestLocal = when {
            choice != null -> chosen(choice, from)
            cloudOnly || s.engineMode == EngineMode.CLOUD_ONLY -> null
            else -> localModel(useCase, from)
        }
        val canCloud = cloudAvailable()
        val localCan = bestLocal != null
        val order: List<Boolean> = when (if (choice != null) EngineMode.LOCAL_ONLY else if (cloudOnly) EngineMode.CLOUD_ONLY else s.engineMode) {
            EngineMode.LOCAL_ONLY -> listOf(true)
            EngineMode.LOCAL_FIRST -> listOf(true, false)
            EngineMode.CLOUD_FIRST -> if (isOnline()) listOf(false, true) else listOf(true, false)
            EngineMode.CLOUD_ONLY -> listOf(false)
        }.filter { useLocal -> if (useLocal) localCan else canCloud && early == null }

        // 畫面上的狀聲詞：模型不準，常見的查表；看起來是把線條讀成字的不翻（譯文和原文一樣，畫面上就不會蓋東西）
        if (from == Lang.JA && terms.isEmpty() && (useCase == UseCase.SCREEN || useCase == UseCase.CAMERA)) {
            val known = if (SoundWords.isNoise(input)) input else SoundWords.find(input, comic)
            if (known != null) return Translation(known, "狀聲詞對照表", local = true, info = TranslationInfo("狀聲詞對照表", null))
        }
        // 以前（這一次使用中、或跨次）是不是用同一個引擎翻過
        if (remember && order.isNotEmpty()) {
            val key = memoryKey(if (order[0]) localId(bestLocal!!) else cloudId(s), input, from, to, terms, s)
            val hit = if (s.memoryMode == MemoryMode.KEEP) withContext(Dispatchers.IO) { memory.get(useCase, key) } else memory.get(useCase, key)
            // 舊版記下來的有些是模型吐出來的指令：不用，重翻一次蓋掉
            if (hit != null && !Prompts.leaksInstruction(hit.text, input)) return hit
        }
        val pick = if (bestLocal == null) null else pickLocal(useCase, from, choice)
        val local = pick?.spec

        if (order.isEmpty()) {
            if (cloudOnly) throw TranslateException("請先到「設定 → 翻譯引擎」填雲端服務的 API 金鑰")
            // 有下載翻譯模型，但都只會另一個方向（例如只有只會日翻中的 GalTransl）
            val oneWay = models.installedModels(ModelKind.LLM).firstOrNull { !canTranslateFrom(it, from) }
            if (oneWay != null && s.engineMode != EngineMode.CLOUD_ONLY) {
                val only = oneWay.promptStyle.onlyFrom!!
                throw TranslateException(
                    "「${oneWay.shortName}」只會把${only.label}翻成${only.other.label}。" +
                        "要把${from.label}翻成${to.label}，請到「更多 → 下載內容」再下載一個兩個方向都會的模型，或到「設定 → 翻譯引擎」設定雲端服務",
                )
            }
            throw TranslateException(
                when (s.engineMode) {
                    EngineMode.LOCAL_ONLY -> "請先到「更多 → 下載內容」下載翻譯模型"
                    EngineMode.CLOUD_ONLY -> "請先到「設定 → 翻譯引擎」填雲端服務的 API 金鑰"
                    else -> "請先到「更多 → 下載內容」下載翻譯模型，或到「設定 → 翻譯引擎」填雲端服務的 API 金鑰"
                },
            )
        }

        var lastError: Throwable? = null
        var lastWhere = ""
        for ((n, useLocal) in order.withIndex()) {
            // 等本機翻的時候改成了「只用本機」：不送雲端
            if (!useLocal && !cloudOnly && settings.current.engineMode == EngineMode.LOCAL_ONLY) {
                if (lastError == null) lastError = TranslateException("現在是「只用本機」，沒有送到雲端")
                continue
            }
            val started = System.nanoTime()
            lastWhere = if (useLocal) "${local!!.name}・${(pick?.on ?: llmModel(local, useCase, choice)).device?.label ?: "CPU"}" else "雲端・${s.cloudLabel}"
            try {
                val result = if (useLocal) {
                    translateLocal(local!!, pick?.on ?: llmModel(local, useCase, choice), useCase, input, from, to, contextLines, purpose, terms, early, choice, onPartial)
                } else {
                    translateCloud(input, from, to, contextLines, purpose, terms, onPartial)
                }
                if (result.text.isNotBlank()) {
                    val standIn = useLocal && pick?.standIn == true
                    val out = result.copy(
                        info = result.info?.copy(
                            ms = (System.nanoTime() - started) / 1_000_000,
                            origin = if (standIn) Origin.BORROWED else if (useLocal) Origin.NEW else Origin.CLOUD,
                        ),
                    )
                    if (remember) {
                        // 借用的模型翻的不記：最適合的模型載好之後，同樣的字要用它重翻
                        if (standIn) {
                            memory.noteFresh(useCase)
                        } else {
                            val key = memoryKey(if (useLocal) localId(local!!) else cloudId(s), input, from, to, terms, s)
                            if (s.memoryMode == MemoryMode.KEEP) withContext(Dispatchers.IO) { memory.put(useCase, key, out) } else memory.put(useCase, key, out)
                        }
                    }
                    if (useLocal && early == null) countLocal()
                    return out
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                val noCloud = !cloudOnly && settings.current.engineMode == EngineMode.LOCAL_ONLY
                if (n < order.lastIndex && (order[n + 1] || !noCloud)) AppLog.w("翻譯", "$lastWhere 失敗，改用${if (order[n + 1]) "本機模型" else "雲端"}：${e.message}", AppLog.cause(e))
            }
        }
        val message = lastError?.message ?: "翻譯失敗"
        // 提前翻的失敗不算數（真的說完時會照平常的方式再翻一次）
        if (early == null) {
            AppLog.e(
                "翻譯", "失敗：$message（${useCase.label}，${AppLog.text(input)}）", lastError, user = message,
                where = "階段：翻譯（${useCase.label}，${from.label} → ${to.label}，${input.length} 字）\n模型：$lastWhere",
            )
        }
        throw TranslateException(message, lastError)
    }

    /** 用本機模型翻了一次：只數到夠顯示「檢測 NPU」的提醒為止（見「更多」頁）。 */
    private fun countLocal() {
        val s = settings.current
        if (s.npuNudgeOff || s.npuCheck != tw.jptranslator.core.NpuCheckState.NONE || s.localTranslations >= tw.jptranslator.core.NPU_NUDGE_AFTER) return
        settings.update { it.copy(localTranslations = it.localTranslations + 1) }
    }

    /**
     * 好幾句日文字幕一起翻成中文，每句各有自己的譯文（時間才對得上）。
     * 回傳 null：現在用的模型沒有實測過這種寫法、會先用雲端，或這次的句數對不上——請改成一句一句翻。
     */
    suspend fun translateLines(texts: List<String>, contextLines: List<ContextLine>, useCase: UseCase, choice: LlmChoice? = null): List<Translation>? {
        val s = settings.current
        if (choice == null && !s.engineMode.localFirst && (s.engineMode == EngineMode.CLOUD_ONLY || cloudAvailable())) return null
        if (texts.size < 2 || texts.any { it.isBlank() }) return null
        val pick = pickLocal(useCase, Lang.JA, choice) ?: return null
        val spec = pick.spec
        // Hy-MT3 要編號才對得準；GalTransl、Sakura 本來就是一次好幾行、一行對一行訓練的
        val plain = spec.promptStyle == PromptStyle.GALTRANSL || spec.promptStyle == PromptStyle.SAKURA
        if (!plain && spec.promptStyle != PromptStyle.HY_MT3) return null
        val terms = Glossaries.relevant(glossary(), texts.joinToString("\n"), Lang.JA)
        val input = if (plain) SubtitleBatch.plain(texts) else SubtitleBatch.number(texts)
        val ctx = contextLines.takeLast(3)
        val raw = try {
            llm.generate(
                model = pick.on ?: llmModel(spec, useCase, choice),
                sampling = spec.sampling,
                maxTokens = (texts.sumOf { it.length } * 3 + texts.size * 12 + 48).coerceIn(64, 960),
                stop = { if (plain) SubtitleBatch.overrunPlain(it, texts.size) else SubtitleBatch.overrun(it, texts.size) },
            ) { template ->
                if (plain) {
                    Prompts.localPrompt(spec.promptStyle, input, Lang.JA, Lang.ZH, ctx, Purpose.SUBTITLE, terms) { system, user -> template(system, user) }
                } else {
                    Prompts.hyMt3Lines(input, Lang.ZH, ctx, terms)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 一句一句翻的那條路會自己改用 CPU 或雲端重試
            return null
        }
        if (Prompts.leaksInstruction(raw, texts.minBy { it.length })) return null
        val text = Prompts.stripThink(raw)
        val lines = (if (plain) SubtitleBatch.parsePlain(text, texts) else SubtitleBatch.parse(text, texts)) ?: return null
        val where = if (llm.lastDevice == LlmDevice.NPU) "（NPU）" else ""
        val info = TranslationInfo(spec.name, llm.lastDevice.label)
        return lines.map { Translation(Glossaries.enforce(finish(it, Lang.ZH), terms), "本機・${spec.name}$where", local = true, info = info) }
            .takeIf { all -> all.none { it.text.isBlank() } }
    }

    /** 最近一次本機翻譯是不是在 NPU 上算的（CPU 可以同時做別的事）。 */
    val lastOnNpu: Boolean get() = llm.lastDevice == LlmDevice.NPU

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
        model: LlmModel,
        useCase: UseCase,
        text: String,
        from: Lang,
        to: Lang,
        contextLines: List<ContextLine>,
        purpose: Purpose,
        terms: List<Term>,
        early: EarlyTicket?,
        choice: LlmChoice?,
        onPartial: (String) -> Unit,
    ): Translation {
        val ctx = contextLines.takeLast(3)
        // 名詞表：看得懂的模型放進提示；看不懂的先把原文裡的詞換成譯文（譯文多半會照抄）
        val withTerms = if (terms.isEmpty() || Prompts.takesGlossary(spec.promptStyle)) text else Glossaries.substitute(text, terms)
        val promptTerms = if (Prompts.takesGlossary(spec.promptStyle)) terms else emptyList()
        // 本機模型多半看不懂台灣用語（實測「便利商店」會被翻成「便利な店舗」），先換成大陸說法
        val input = if (from == Lang.ZH) TaiwanTerms.toMainland(withTerms) else withTerms
        // 譯文長度大約和原文相當；留足空間但避免小模型停不下來
        val maxTokens = (text.length * 3 + 48).coerceIn(64, 768)
        suspend fun run(on: LlmModel) = llm.generate(
            model = on,
            sampling = spec.sampling,
            maxTokens = maxTokens,
            onText = { partial -> if (!Prompts.leaksInstruction(partial, text)) onPartial(Glossaries.enforce(finish(partial, to), terms)) },
            // 已經翻完一段又開始寫說明、或把指令吐出來時就停
            stop = { Prompts.localStop(it) || Prompts.leaksInstruction(it, text) },
            early = early,
        ) { template ->
            // 輪到這一句時才組提示（在翻譯執行緒上，用當時載入的模型的 chat template）
            Prompts.localPrompt(spec.promptStyle, input, from, to, ctx, purpose, promptTerms) { system, user -> template(system, user) }
        }
        var fellBack: String? = null
        val raw = try {
            run(model)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 在 NPU 上失敗、而這個用法是照建議的（自動），或 NPU 整個沒有回應：這一句馬上用 CPU 重翻，之後也都用 CPU
            // （提前翻的不重試：真的說完時會照平常的方式再翻一次）
            val retry = llmModel(spec, useCase, choice)
            if (early != null || model.device?.wantsNpu != true || retry.device != LlmDevice.CPU) throw e
            fellBack = "在 NPU 上翻譯失敗：${e.message ?: e.javaClass.simpleName}"
            AppLog.w("模型", "${spec.name} 在 NPU 上翻譯失敗 → 這一句改用 CPU 重翻，這次開 App 都用 CPU", AppLog.cause(e))
            run(retry)
        }
        // 小模型有時把人名照抄成原文：換成名詞表的譯文
        // 把指令吐出來了：原文多半沒有意義，當作沒有翻（留著原文）
        val leaked = Prompts.leaksInstruction(raw, text)
        if (leaked) AppLog.i("翻譯", "${spec.name} 輸出的是指令，不是譯文，保留原文（${useCase.label}，${AppLog.text(text)}）")
        val out = if (leaked) text else Glossaries.enforce(finish(raw, to), terms).let { if (from == Lang.JA) SoundWords.tidy(text, it) else it }
        if (out.isBlank()) throw TranslateException("本機模型沒有產生譯文")
        val placed = llm.lastDevice
        val where = if (placed == LlmDevice.NPU) "（NPU）" else ""
        // 本來要放 NPU、結果在 CPU 上算（載入失敗自動改用 CPU）
        if (fellBack == null && model.device?.wantsNpu == true && placed != LlmDevice.NPU) {
            fellBack = npuTrouble(spec) ?: "NPU 沒有載入成功，改用 CPU"
        }
        return Translation(out, "本機・${spec.name}$where", local = true, info = TranslationInfo(spec.name, placed.label, fellBack))
    }

    /**
     * 用螢幕翻譯的本機模型測速：在 [device] 上用 [threads] 條執行緒、同時翻 [parallel] 句，把幾句固定的日文各翻一遍。
     * 要指定 [device]：執行緒數、同時翻幾句只對 CPU 有用，NPU 一次只翻一句。
     */
    suspend fun benchmark(
        threads: Int,
        parallel: Int,
        device: LlmDevice,
        /** 用不用效能提示；null 是照設定。 */
        perfHint: Boolean? = null,
        spec: ModelSpec = localModel(UseCase.SCREEN, Lang.JA) ?: throw TranslateException("還沒有下載本機翻譯模型"),
        /** 改成像影片那樣一次翻好幾句、帶前文，而且重複幾次；0 是翻平常那 8 個短句。 */
        videoRounds: Int = 0,
        /** 影片的句子從第幾組開始（連續測很久時，每次的內容不一樣）。 */
        videoFrom: Int = 0,
    ): LlmPerf {
        return llm.benchmark(
            model = LlmModel(models.primaryFile(spec), spec.name, device),
            sampling = spec.sampling,
            threads = threads,
            parallel = parallel,
            maxTokens = if (videoRounds > 0) 300 else 64,
            prompts = if (videoRounds > 0) List(videoRounds) { videoPrompt(spec, videoFrom + it) } else benchPrompts(spec),
            perfHint = perfHint,
        )
    }

    /**
     * 實驗：在 [device] 上把 [lines]（日文）一句一句翻成中文，不給前文，每一步都選機率最高的字，所以同一個模型每次都一樣。
     * [LlmPerf.texts] 是整理過（台灣用語）的譯文；沒有譯文、或吐出指令的那一句是空的。
     */
    suspend fun translateForCompare(spec: ModelSpec, device: LlmDevice, lines: List<String>): LlmPerf {
        val perf = llm.benchmark(
            model = LlmModel(models.primaryFile(spec), spec.name, device),
            // 溫度給 0 的話，GenieX 的編譯版會當成沒有指定、改用模型檔裡的 0.8；topK = 1 才一定是選最高的
            sampling = Sampling(temperature = 0.1f, topK = 1, topP = 1f, minP = 0f, repeatPenalty = 1f),
            threads = settings.current.llmThreads,
            parallel = 1,
            maxTokens = 128,
            prompts = lines.map { text ->
                { template -> Prompts.localPrompt(spec.promptStyle, text, Lang.JA, Lang.ZH, emptyList(), Purpose.SUBTITLE) { system, user -> template(system, user) } }
            },
        )
        return perf.copy(texts = perf.texts.mapIndexed { i, raw -> if (Prompts.leaksInstruction(raw, lines[i])) "" else finish(raw, Lang.ZH) })
    }

    /** 實驗：CPU 和 NPU 一起翻同樣那幾句，見 [LocalLlm.benchmarkTogether]。 */
    suspend fun benchmarkTogether(spec: ModelSpec, threads: Int, parallel: Int): TogetherPerf {
        val file = models.primaryFile(spec)
        return llm.benchmarkTogether(
            LlmModel(file, spec.name, LlmDevice.CPU), LlmModel(file, spec.name, LlmDevice.AUTO),
            spec.sampling, threads, parallel, maxTokens = 64, prompts = benchPrompts(spec),
        )
    }

    /** 同上，但翻的是影片那樣的組，一直翻到 [stop]。 */
    suspend fun benchmarkTogetherVideo(spec: ModelSpec, threads: Int, stop: () -> Boolean): TogetherPerf {
        val file = models.primaryFile(spec)
        return llm.benchmarkTogether(
            LlmModel(file, spec.name, LlmDevice.CPU), LlmModel(file, spec.name, LlmDevice.NPU),
            spec.sampling, threads, 1, maxTokens = 300, prompts = List(MANY_ROUNDS) { videoPrompt(spec, it) }, stop = stop,
        )
    }

    private fun benchPrompts(spec: ModelSpec): List<(ChatTemplater) -> String> = BENCH_TEXTS.map { text ->
        { template ->
            Prompts.localPrompt(spec.promptStyle, text, Lang.JA, Lang.ZH, emptyList(), Purpose.SCREEN) { system, user ->
                template(system, user)
            }
        }
    }

    /** 影片的一組字幕：[BENCH_TEXTS] 從不同的地方開始（每次的內容不一樣），前文是另外三句。 */
    private fun videoPrompt(spec: ModelSpec, round: Int): (ChatTemplater) -> String = { template ->
        val lines = BENCH_TEXTS.indices.map { BENCH_TEXTS[(it + round) % BENCH_TEXTS.size] }
        val context = BENCH_TEXTS.takeLast(3).map { ContextLine(Lang.JA, it, it) }
        Prompts.localPrompt(spec.promptStyle, SubtitleBatch.plain(lines), Lang.JA, Lang.ZH, context, Purpose.SUBTITLE) { system, user ->
            template(system, user)
        }
    }

    private suspend fun translateCloud(
        text: String,
        from: Lang,
        to: Lang,
        contextLines: List<ContextLine>,
        purpose: Purpose,
        terms: List<Term>,
        onPartial: (String) -> Unit,
    ): Translation {
        val cfg = settings.current.cloudConfig()
        val raw = try {
            cloud.translate(cfg, text, from, to, contextLines.takeLast(4), purpose, terms) { partial ->
                onPartial(Glossaries.enforce(finish(partial, to), terms))
            }
        } catch (e: CloudException) {
            throw TranslateException(e.message ?: "雲端翻譯失敗", e)
        }
        return Translation(
            Glossaries.enforce(finish(raw, to), terms), "雲端・${cfg.label}", local = false,
            info = TranslationInfo(cfg.label, null, origin = Origin.CLOUD),
        )
    }

    companion object {
        /**
         * [pickLocal] 的決定（純邏輯，方便測試）。[best] 是這個用法最適合、還沒載入的模型；
         * [ready]：已經載入、會這個方向的其他模型（照偏好排好）；[busy]：最近有人在用的已載入模型；
         * [fitsWithBusy]：載入 [best] 時 [busy] 能不能全部留著；[waitForBest]：這個用法寧可等（關掉了背景載入、用 GPU）。
         */
        fun decideLocal(
            best: ModelSpec,
            ready: List<ModelSpec>,
            busy: List<ModelSpec>,
            fitsWithBusy: Boolean,
            waitForBest: Boolean,
            canKeepTogether: (ModelSpec) -> Boolean,
        ): Pick {
            if (!fitsWithBusy) {
                // 載入最適合的就得卸掉別人正在用的：借用已經載入的（優先借正在用的那個），不載入也不卸載。
                val borrow = ready.firstOrNull { it in busy } ?: ready.firstOrNull()
                return if (borrow != null) Pick(borrow, standIn = true) else Pick(best, standIn = false)
            }
            if (waitForBest) return Pick(best, standIn = false)
            val stand = ready.firstOrNull(canKeepTogether) ?: return Pick(best, standIn = false)
            return Pick(stand, standIn = true, prefetchBest = true)
        }

        /** 用雲端翻畫面上的多塊文字時，最多同時送幾塊。 */
        const val CLOUD_PARALLEL = 4

        /** 「一直翻到叫停」時先準備幾組（幾分鐘內翻不完）。 */
        private const val MANY_ROUNDS = 2_000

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
