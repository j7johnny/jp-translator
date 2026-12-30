package tw.jptranslator.models

import tw.jptranslator.core.Lang

/**
 * App 的五種用法。每一種最適合的模型不一樣（對話要快、影片轉字幕要準、漫畫要懂口語……），
 * 所以各自選各自的，預設「自動」。
 */
enum class UseCase(val label: String, val blurb: String) {
    CONVERSATION("對話", "兩個方向都要會，回應要快"),
    CAMERA("相機", "招牌、菜單：句子短，一次很多塊"),
    SCREEN("螢幕翻譯", "漫畫、遊戲：口語的台詞"),
    LIVE_SUBTITLE("即時字幕", "跟著聲音走，越快越好"),
    VIDEO_SUBTITLE("影片轉字幕", "句子多、時間長：邊辨識邊翻"),
}

/** 一種用法裡要選的東西。 */
enum class ModelSlot(val label: String, val kind: ModelKind, val lang: Lang? = null) {
    LLM("翻譯模型", ModelKind.LLM),
    ASR_JA("日文語音", ModelKind.ASR, Lang.JA),
    ASR_ZH("中文語音", ModelKind.ASR, Lang.ZH),
    OCR("文字辨識", ModelKind.OCR),
}

/**
 * 每種用法「自動」時會挑哪個模型：照偏好的順序找第一個已經下載的。純邏輯，不碰 Android。
 *
 * 偏好的順序是照在電腦上實測的結果排的（同一組句子、同一批錄音，見 [ModelCatalog] 每個模型的說明）。
 * 樣本不大，所以只當預設值；每種用法都可以改成指定的模型。
 * 新增模型時，要在這裡把它排進每一種用法的順序（沒排進去的排在最後，照 [ModelCatalog.fallbackRank]）。
 */
object ModePlan {

    /** 這種用法需要選哪幾樣。 */
    fun slots(useCase: UseCase): List<ModelSlot> = when (useCase) {
        UseCase.CONVERSATION, UseCase.LIVE_SUBTITLE, UseCase.VIDEO_SUBTITLE -> listOf(ModelSlot.LLM, ModelSlot.ASR_JA, ModelSlot.ASR_ZH)
        UseCase.CAMERA, UseCase.SCREEN -> listOf(ModelSlot.LLM, ModelSlot.OCR)
    }

    /** 哪些用法會用到 [kind] 這類模型。 */
    fun useCases(kind: ModelKind): List<UseCase> = UseCase.entries.filter { u -> slots(u).any { it.kind == kind } }

    /**
     * 偏好的順序（最適合的在前）。
     *
     * 翻譯：
     * - 對話：兩個方向都要對、要快。Hy-MT3 1.8B 最均衡；Gemma 4 E4B 16 句全對但慢一些、檔案大。
     * - 相機：招牌菜單句子短、一次很多塊，速度優先。
     * - 螢幕（漫畫、遊戲）：口語台詞。GalTransl 專門翻這個（只會日翻中，中翻日時自動換下一個），再來是 Gemma 4 E4B。
     * - 即時字幕：聲音不等人，最快的 PLaMo 0.8B 優先。
     * - 影片轉字幕：NPU 上實測過的優先（和建議的一樣，先是 Hy-MT3 1.8B）。這樣翻譯不佔 CPU，能和辨識同時進行；
     *   Gemma 4 E4B、Hy-MT3 7B 只能在 CPU 上翻，要等辨識完才開始，整部片慢好幾倍也燙，要自己指定才用。
     *
     * Sakura 7B、14B 都排最後：又慢又燙，要自己指定才會用。
     *
     * 語音：
     * - 日文：Haas v1.5 在動畫、影片、歌曲、噪音下都最準，也夠快，每種用法都用它（docs/抗噪與模型評估.md）。
     *   對話的第二名是 Haas 對話版：只有噪音時完全不會亂出字，但背景有別人的聲音時，很短的回話有時會漏掉；
     *   所以它在字幕、影片排很後面。
     * - 中文：平常用 SenseVoice／X-ASR（快）；影片轉字幕用最準的 FireRedASR2 完整版、Qwen3-ASR。
     *
     * 不用下載的語音辨識（手機內建、ML Kit）排在最後：都沒下載語音模型時還是能用。
     *
     * 文字辨識：PP-OCRv6 漫畫版在漫畫頁、菜單照片、告示、App 畫面上都比官方版準、也比較快，所以相機、螢幕都排第一；
     * 都沒下載就用內建的 ML Kit。
     */
    fun preference(useCase: UseCase, slot: ModelSlot): List<String> {
        val own = builtInPreference(useCase, slot)
        // 線上清單排過的照它，沒排到的接在後面
        val remote = LiveCatalog.remote?.order?.get(key(useCase, slot)) ?: return own
        return (remote + own).distinct()
    }

    private fun builtInPreference(useCase: UseCase, slot: ModelSlot): List<String> = when (slot) {
        ModelSlot.LLM -> when (useCase) {
            UseCase.CONVERSATION -> listOf(
                "hy-mt3-1.8b", "gemma-4-e4b", "plamo-3-translate-2b", "plamo-3-translate-0.8b", "index-translate-2b",
                "translategemma-4b", "hy-mt3-7b", "index-translate-9b", "qwen3.5-4b", "galtransl-v4-4b",
                "galtransl-7b-v3.7", "sakura-14b-v2", ModelCatalog.SAKURA_14B_NPU,
            )
            UseCase.CAMERA -> listOf(
                "hy-mt3-1.8b", "plamo-3-translate-0.8b", "plamo-3-translate-2b", "index-translate-2b", "gemma-4-e4b",
                "translategemma-4b", "qwen3.5-4b", "hy-mt3-7b", "index-translate-9b", "galtransl-v4-4b",
                "galtransl-7b-v3.7", "sakura-14b-v2", ModelCatalog.SAKURA_14B_NPU,
            )
            UseCase.SCREEN -> listOf(
                "galtransl-v4-4b", "gemma-4-e4b", "hy-mt3-1.8b", "plamo-3-translate-2b", "index-translate-2b",
                "plamo-3-translate-0.8b", "translategemma-4b", "qwen3.5-4b", "index-translate-9b", "hy-mt3-7b",
                "galtransl-7b-v3.7", "sakura-14b-v2", ModelCatalog.SAKURA_14B_NPU,
            )
            UseCase.LIVE_SUBTITLE -> listOf(
                "plamo-3-translate-0.8b", "hy-mt3-1.8b", "plamo-3-translate-2b", "index-translate-2b", "gemma-4-e4b",
                "translategemma-4b", "qwen3.5-4b", "galtransl-v4-4b", "index-translate-9b", "hy-mt3-7b",
                "galtransl-7b-v3.7", "sakura-14b-v2", ModelCatalog.SAKURA_14B_NPU,
            )
            UseCase.VIDEO_SUBTITLE -> listOf(
                "hy-mt3-1.8b", "galtransl-v4-4b", "plamo-3-translate-2b", "index-translate-2b", "plamo-3-translate-0.8b",
                "gemma-4-e4b", "hy-mt3-7b", "index-translate-9b", "translategemma-4b", "qwen3.5-4b",
                "galtransl-7b-v3.7", "sakura-14b-v2", ModelCatalog.SAKURA_14B_NPU,
            )
        }
        ModelSlot.ASR_JA -> when (useCase) {
            UseCase.VIDEO_SUBTITLE -> listOf(
                "haas-ja-v1.5", "haas-ja-v1.0-lite", "cohere-transcribe-2-nano", "parakeet-tdt-ctc-0.6b-ja",
                "whisper-large-v3-turbo", "cohere-transcribe", "reazonspeech-k2-v2",
                "qwen3-asr-0.6b", "sensevoice", "moonshine-base-ja", "haas-ja-v1.0-dialogue",
                ModelCatalog.ASR_SYSTEM, ModelCatalog.ASR_MLKIT,
            )
            UseCase.LIVE_SUBTITLE -> listOf(
                "haas-ja-v1.5", "parakeet-tdt-ctc-0.6b-ja", "cohere-transcribe-2-nano", "haas-ja-v1.0-lite",
                "reazonspeech-k2-v2", "sensevoice", "moonshine-base-ja", "haas-ja-v1.0-dialogue",
                "qwen3-asr-0.6b", "whisper-large-v3-turbo", "cohere-transcribe",
                ModelCatalog.ASR_SYSTEM, ModelCatalog.ASR_MLKIT,
            )
            else -> listOf(
                "haas-ja-v1.5", "haas-ja-v1.0-dialogue", "parakeet-tdt-ctc-0.6b-ja", "haas-ja-v1.0-lite",
                "cohere-transcribe-2-nano", "reazonspeech-k2-v2", "sensevoice", "moonshine-base-ja",
                "qwen3-asr-0.6b", "whisper-large-v3-turbo", "cohere-transcribe",
                ModelCatalog.ASR_SYSTEM, ModelCatalog.ASR_MLKIT,
            )
        }
        ModelSlot.ASR_ZH -> when (useCase) {
            UseCase.VIDEO_SUBTITLE -> listOf(
                "fire-red-asr2-aed", "qwen3-asr-0.6b", "fire-red-asr2-ctc", "whisper-large-v3-turbo",
                "cohere-transcribe-2-nano", "cohere-transcribe", "x-asr-zh-en", "sensevoice",
                ModelCatalog.ASR_SYSTEM, ModelCatalog.ASR_MLKIT,
            )
            else -> listOf(
                "sensevoice", "x-asr-zh-en", "qwen3-asr-0.6b", "cohere-transcribe-2-nano", "fire-red-asr2-ctc",
                "whisper-large-v3-turbo", "cohere-transcribe", "fire-red-asr2-aed",
                ModelCatalog.ASR_SYSTEM, ModelCatalog.ASR_MLKIT,
            )
        }
        ModelSlot.OCR -> listOf(ModelCatalog.OCR_MANGA, "pp-ocrv6-small", ModelCatalog.OCR_BUILT_IN)
    }

    /**
     * 選出來的結果。
     * [spec]：實際會用的模型（一個都沒有時是 null）。
     * [pinned]：是使用者指定的（不是自動挑的）。
     * [better]：這種用法最建議的模型，但還沒下載（已經在用最建議的、或是使用者指定的時候是 null）。
     */
    data class Choice(val spec: ModelSpec?, val pinned: Boolean, val better: ModelSpec?)

    /**
     * 替 [useCase] 的 [slot] 選模型。
     * [all]：所有模型；[installed]：這個模型下載好了沒；[pinnedId]：使用者指定的模型（沒指定是 null）。
     * [accept]：額外的條件，例如翻譯方向（有的模型只會日翻中）、要不要能自動判斷語言。
     * [preferId]：自動挑的時候排最前面的模型（現在選的組合要用的那一個，見 [Recommended.model]）。
     * 指定的模型不能用（沒下載、不符合條件）時照自動的方式挑。
     */
    fun choose(
        useCase: UseCase,
        slot: ModelSlot,
        all: List<ModelSpec>,
        installed: (ModelSpec) -> Boolean,
        pinnedId: String? = null,
        accept: (ModelSpec) -> Boolean = { true },
        preferId: String? = null,
    ): Choice {
        val candidates = all.filter { !it.retired && (!it.delisted || installed(it)) && it.kind == slot.kind && (slot.lang == null || slot.lang in it.languages) && accept(it) }
        candidates.firstOrNull { it.id == pinnedId && installed(it) }?.let { return Choice(it, pinned = true, better = null) }
        val order = preference(useCase, slot)
        fun rank(spec: ModelSpec): Int =
            if (spec.id == preferId) -1 else order.indexOf(spec.id).let { if (it >= 0) it else order.size + 1 }
        // 偏好相同（都沒排進去）的照備用順位；自己匯入的模型排最後
        val sorted = candidates.sortedWith(compareBy({ rank(it) }, { ModelCatalog.fallbackRank(it.id) }))
        val spec = sorted.firstOrNull(installed)
        val top = sorted.firstOrNull()?.takeIf { rank(it) < order.size }
        return Choice(spec, pinned = false, better = top?.takeIf { it.id != spec?.id && !installed(it) })
    }

    /** 設定裡存「這種用法的這一樣指定哪個模型」用的名稱。 */
    fun key(useCase: UseCase, slot: ModelSlot): String = "${useCase.name}.${slot.name}"
}

/** 依目前的設定與已下載的模型，替每種用法挑模型（[ModePlan.choose] 接上實際的資料）。 */
class ModelChooser(private val models: ModelManager, private val settings: tw.jptranslator.core.SettingsStore) {
    fun choose(useCase: UseCase, slot: ModelSlot, accept: (ModelSpec) -> Boolean = { true }): ModePlan.Choice {
        val pack = settings.current.pack
        val main = Recommended.model(useCase, slot, pack)
        // 建議的翻譯模型只會另一個方向時，這個方向照建議清單上「反過來用的」那一個
        val prefer = if (slot == ModelSlot.LLM && models.spec(main)?.let(accept) == false) Recommended.otherWay(useCase, pack) ?: main else main
        return ModePlan.choose(useCase, slot, models.models.value, models::isInstalled, settings.current.pinned(useCase, slot), accept, preferId = prefer)
    }

    /** [spec] 現在被哪些用法的哪一樣用到（自動挑到的或指定的）。 */
    fun usedBy(spec: ModelSpec): List<kotlin.Pair<UseCase, ModelSlot>> =
        UseCase.entries.flatMap { u ->
            ModePlan.slots(u).filter { it.kind == spec.kind }.mapNotNull { slot ->
                if (choose(u, slot).spec?.id == spec.id) u to slot else null
            }
        }
}
