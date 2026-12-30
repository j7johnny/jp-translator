package tw.jptranslator.ui.engine

import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ModelPack
import tw.jptranslator.models.Hardware
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.kindLabel
import tw.jptranslator.models.shortModelName

/*
 * 「功能 × 組合」要哪些模型、還缺什麼、怎麼說（設計規格 S1、S8、「缺東西時怎麼說」）。
 * 準備卡、下載內容、第一次使用都從這裡算，三個地方說的才會一樣。
 * 整個檔案是純邏輯：模型清單和「哪些已經下載」都由呼叫的人傳進來，不碰 Android，可以直接測。
 */

/**
 * 功能頁在介面上的名稱。[UseCase.label] 還是 1.x 的叫法（「對話」「螢幕翻譯」）；
 * 2.0 把文字和對話合成「翻譯」頁，介面上不再有「對話」這個功能。
 */
internal val UseCase.pageLabel: String
    get() = when (this) {
        UseCase.CONVERSATION -> "翻譯"
        UseCase.CAMERA -> "相機"
        UseCase.SCREEN -> "螢幕"
        UseCase.LIVE_SUBTITLE -> "即時字幕"
        UseCase.VIDEO_SUBTITLE -> "影片轉字幕"
    }

private fun langName(lang: Lang): String = if (lang == Lang.JA) "日文" else "中文"

private fun kindOrder(kind: ModelKind): Int = when (kind) {
    ModelKind.LLM -> 0
    ModelKind.ASR -> 1
    ModelKind.OCR -> 2
}

/**
 * 一個功能要的其中一樣。[label]：種類的名稱，同一種有兩個模型時標出差別
 * （「語音辨識模型（日文）」「翻譯模型（中文 → 日文）」）；[spec]：這個組合裡是哪一個模型。
 */
data class Part(val label: String, val spec: ModelSpec)

/** 還缺的東西照種類分：簡易模式只說「缺哪一種、多大」。 */
data class Need(val kind: ModelKind, val specs: List<ModelSpec>) {
    val bytes: Long get() = specs.sumOf { it.totalBytes }
}

/**
 * 從 [from] 換成 [to] 會怎樣。
 * [kept]：現在已經準備好的功能（換過去之後要讓它們照樣能用）；[download]：為此要多下載的；
 * [removable]：已經下載、但新組合用不到的（只是告訴使用者可以刪，不會自動刪）；
 * [resetsPins]：專業模式裡個別指定過的模型會改回自動。
 */
data class PackChange(
    val from: ModelPack,
    val to: ModelPack,
    val kept: List<Feature>,
    val download: List<ModelSpec>,
    val removable: List<ModelSpec>,
    val resetsPins: Boolean,
) {
    val downloadBytes: Long get() = download.sumOf { it.totalBytes }
    val removableBytes: Long get() = removable.sumOf { it.totalBytes }
}

object PackPlan {

    /**
     * [useCases] 在 [pack] 裡要的每一樣（同一個模型只列一次）。[slots] 給了就只看那幾項（翻譯頁打字只用翻譯模型）。
     * 翻譯模型只會一個方向時（漫畫・動漫組合的相機、螢幕），另一個方向要用的也列出來。
     */
    fun parts(useCases: List<UseCase>, pack: ModelPack, catalog: List<ModelSpec>, slots: List<ModelSlot>? = null): List<Part> {
        val byId = catalog.associateBy { it.id }
        // 每個模型被哪幾項用到（照出現的順序）
        val used = LinkedHashMap<String, LinkedHashSet<ModelSlot>>()
        val otherWay = LinkedHashSet<String>()
        for (u in useCases) {
            for (slot in ModePlan.slots(u)) {
                if (slots != null && slot !in slots) continue
                val id = Recommended.model(u, slot, pack) ?: continue
                used.getOrPut(id) { LinkedHashSet() } += slot
                if (slot == ModelSlot.LLM) Recommended.otherWay(u, pack)?.let(otherWay::add)
            }
        }
        val speechModels = used.count { (_, s) -> s.any { it.kind == ModelKind.ASR } }
        val out = ArrayList<Part>()
        for ((id, s) in used) {
            val spec = byId[id] ?: continue
            val oneWay = spec.promptStyle.onlyFrom.takeIf { spec.kind == ModelKind.LLM && otherWay.isNotEmpty() }
            val detail = when {
                spec.kind == ModelKind.ASR && speechModels > 1 -> s.mapNotNull { it.lang }.distinct().joinToString("、", transform = ::langName)
                oneWay != null -> "${langName(oneWay)} → ${langName(oneWay.other)}"
                else -> ""
            }
            out += Part(kindLabel(spec.kind) + if (detail.isEmpty()) "" else "（$detail）", spec)
            if (oneWay != null) {
                otherWay.filter { it !in used }.mapNotNull(byId::get).forEach {
                    out += Part("${kindLabel(ModelKind.LLM)}（${langName(oneWay.other)} → ${langName(oneWay)}）", it)
                }
            }
        }
        return out.sortedBy { kindOrder(it.spec.kind) }
    }

    fun parts(feature: Feature, pack: ModelPack, catalog: List<ModelSpec>): List<Part> = parts(feature.useCases, pack, catalog)

    /** 要下載才有的（內建的不用下載；自己匯入的不是下載來的）。和 ModelManager.missing 同一套規則。 */
    fun downloadable(spec: ModelSpec): Boolean = !spec.bundled && !spec.custom

    /** [ids] 裡還沒下載的。[installed]：已經下載好的模型 id。 */
    fun missing(ids: List<String>, catalog: List<ModelSpec>, installed: Set<String>): List<ModelSpec> {
        val byId = catalog.associateBy { it.id }
        return ids.distinct().mapNotNull(byId::get).filter { downloadable(it) && it.id !in installed }
    }

    /** 照種類分（翻譯 → 語音辨識 → 文字辨識）。 */
    fun needs(specs: List<ModelSpec>): List<Need> =
        specs.distinctBy { it.id }.groupBy { it.kind }.map { Need(it.key, it.value) }.sortedBy { kindOrder(it.kind) }

    /**
     * [features] 在 [pack] 裡還要下載多少（好幾個功能共用的模型只算一次）。
     * [installed] 不給就是全部的大小（第一次使用、選項卡上的「合計」）。
     */
    fun bytes(features: Collection<Feature>, pack: ModelPack, catalog: List<ModelSpec>, installed: Set<String> = emptySet()): Long =
        missing(Feature.ids(features, pack), catalog, installed).sumOf { it.totalBytes }

    /**
     * 已經勾了 [selected]，再多勾 [feature] 要多下載多少。功能之間會共用模型（例如相機和字幕用同一個翻譯模型），
     * 所以這個數字會跟著已經勾的項目變：共用的那一份不會再算一次，有可能是 0。
     */
    fun extraBytes(feature: Feature, selected: Collection<Feature>, pack: ModelPack, catalog: List<ModelSpec>, installed: Set<String> = emptySet()): Long =
        (bytes(selected + feature, pack, catalog, installed) - bytes(selected, pack, catalog, installed)).coerceAtLeast(0L)

    /** 下載時除了檔案本身，再留這麼多空間（解壓、暫存，也不要把手機塞到全滿）。 */
    const val SPACE_MARGIN = 200L * 1024 * 1024

    /** 手機剩下 [free]，放不放得下還要下載的 [bytes]。 */
    fun fits(bytes: Long, free: Long): Boolean = bytes == 0L || bytes + SPACE_MARGIN <= free

    /** [feature] 在 [pack] 裡要的東西都下載好了。 */
    fun ready(feature: Feature, pack: ModelPack, catalog: List<ModelSpec>, installed: Set<String>): Boolean =
        missing(feature.ids(pack), catalog, installed).isEmpty()

    /**
     * 已經下載、但 [pack] 用不到的模型：可以刪掉釋放空間。
     * 自己匯入的、專業模式裡指定給某個功能的（[pinned]）不算，那是使用者自己要留的。
     * 建議的還沒下載好時，現在頂替它的那一個也不算：刪了的話，新的下載完之前這個功能就不能用了。
     */
    fun removable(pack: ModelPack, catalog: List<ModelSpec>, installed: Set<String>, pinned: Collection<String> = emptyList()): List<ModelSpec> {
        val wanted = Recommended.allIds(pack).toSet()
        val inUse = standIns(pack, catalog, installed)
        return catalog.filter { downloadable(it) && it.id in installed && it.id !in wanted && it.id !in pinned && it.id !in inUse }
    }

    /** [pack] 建議的還沒下載時，實際上由哪些已經下載的頂替（和 [ModePlan.choose] 挑的一樣）。 */
    private fun standIns(pack: ModelPack, catalog: List<ModelSpec>, installed: Set<String>): Set<String> {
        val out = HashSet<String>()
        fun fill(u: UseCase, slot: ModelSlot, wanted: String?, accept: (ModelSpec) -> Boolean = { true }) {
            if (wanted == null || wanted in installed) return
            ModePlan.choose(u, slot, catalog, { it.id in installed }, accept = accept, preferId = wanted).spec?.let { out += it.id }
        }
        for (u in UseCase.entries) {
            for (slot in ModePlan.slots(u)) fill(u, slot, Recommended.model(u, slot, pack))
            fill(u, ModelSlot.LLM, Recommended.otherWay(u, pack)) { it.promptStyle.onlyFrom == null }
        }
        // 「自己判斷語言」要同時會兩種語言的（和 AsrEngine.modelFor(null) 一樣）：建議的那個還沒下載時，留著現在頂替的
        val both = { s: ModelSpec -> s.languages.size > 1 && s.autoDetect }
        for (u in UseCase.entries) {
            val slots = ModePlan.slots(u).filter { it.kind == ModelKind.ASR }
            val auto = slots.mapNotNull { Recommended.model(u, it, pack) }.filter { id -> catalog.any { it.id == id && both(it) } }
            if (auto.any { it in installed }) continue
            for (slot in slots) ModePlan.choose(u, slot, catalog, { it.id in installed }, accept = both).spec?.let { out += it.id }
        }
        return out
    }

    /**
     * 換組合之前要先告訴使用者的事。要多下載的只算「現在已經準備好的功能」：
     * 原本能用的換過去之後照樣能用；本來就還沒下載的功能，之後在那一列自己按下載。
     * [hasPins]：專業模式裡有沒有個別指定過模型或運算位置（換組合會改回自動，所以可以刪的也不用替它們留）。
     */
    fun change(from: ModelPack, to: ModelPack, catalog: List<ModelSpec>, installed: Set<String>, hasPins: Boolean): PackChange {
        val kept = Feature.entries.filter { ready(it, from, catalog, installed) }
        val download = missing(Feature.ids(kept, to), catalog, installed)
        return PackChange(
            from, to, kept,
            download = download,
            // 說的是下載完之後可以刪的
            removable = removable(to, catalog, installed + download.map { it.id }).filter { it.id in installed },
            resetsPins = hasPins,
        )
    }
}

/** 「還缺什麼」的各種說法。大小一律用 [ModelManager.formatBytes]，和 App 其他地方一致。 */
object NeedText {

    private fun size(bytes: Long): String = ModelManager.formatBytes(bytes)

    private fun kinds(needs: List<Need>): String = needs.joinToString("、") { kindLabel(it.kind) }

    /** 簡易模式的準備卡：「還缺翻譯模型（1.35 GB）」；缺好幾種就都列出來，各寫各的大小。 */
    fun missing(needs: List<Need>): String = "還缺" + needs.joinToString("、") { "${kindLabel(it.kind)}（${size(it.bytes)}）" }

    /** 下載之後可以做什麼（接在 [missing] 後面的那一句；規格 §8：「還缺翻譯模型（1.35 GB）。下載後不用網路也能翻。」）。 */
    fun after(needs: List<Need>): String = when {
        needs.any { it.kind == ModelKind.LLM } -> "下載後不用網路也能翻"
        needs.any { it.kind == ModelKind.ASR } -> "下載後不用網路也能聽"
        // 沒下載也能用內建的文字辨識，只是直排的字常讀錯
        else -> "下載後直排、手寫的字也讀得準"
    }

    /** 下載內容每一列的第二行：「還缺語音辨識模型・0.69 GB」；好幾種寫合計。 */
    fun short(needs: List<Need>): String = "還缺${kinds(needs)}・${size(needs.sumOf { it.bytes })}"

    /** 已經能用、只是這個組合建議的還沒下載（不擋路的那一行）。 */
    fun suggest(needs: List<Need>): String = "建議的${kinds(needs)}還沒下載（${size(needs.sumOf { it.bytes })}）"

    // ── 專業模式：說是哪一個模型 ─────────────────────────────

    /** 「還缺翻譯模型：Hy-MT3 1.8B」 */
    fun title(part: Part): String = "還缺${part.label}：${part.spec.shortName}"

    /** 專業模式不擋路的那一行：「建議再下載 Hy-MT3 1.8B（1.35 GB）」。 */
    fun suggestNamed(parts: List<Part>): String {
        val names = if (parts.size == 1) parts.first().spec.shortName else "${parts.first().spec.shortName} 等 ${parts.size} 個模型"
        return "建議再下載 $names（${size(parts.sumOf { it.spec.totalBytes })}）"
    }

    /**
     * 速度：手機上實測的。預設都在 CPU 上算，所以先拿 CPU 的數字；只在 NPU 上量過的註明是 NPU；
     * 手機上沒量過就用模型目錄裡電腦上量的，也註明。都沒有是 null。
     * 數字都是現成的（[ModelFacts]、模型目錄），這裡不另外寫。
     */
    fun speed(spec: ModelSpec): String? {
        val unit = when (spec.kind) {
            ModelKind.LLM -> "一句"
            ModelKind.ASR -> "10 秒語音"
            ModelKind.OCR -> "一張畫面"
        }
        ModelFacts.phoneSec(spec, Hardware.CPU)?.let { return "${unit}約 $it 秒" }
        ModelFacts.phoneSec(spec, Hardware.NPU)?.let { return "${unit}約 $it 秒（NPU）" }
        ModelFacts.pcSec(spec)?.let { return "${unit}約 $it 秒（電腦上量的）" }
        return null
    }

    /** 「中國 騰訊混元・1.35 GB・一句約 0.54 秒」：出品者、大小、速度。 */
    fun facts(spec: ModelSpec): String = listOfNotNull(
        shortModelName(spec.publisher).takeIf { spec.publisher.isNotEmpty() },
        if (spec.bundled) "內建，不用下載" else size(spec.totalBytes),
        speed(spec),
    ).joinToString("・")

    /** 限制：只會一個方向、只辨識一種語言、不會自動判斷語言、授權只限非商業用途…有才寫。 */
    fun limits(spec: ModelSpec): List<String> = buildList {
        if (spec.kind == ModelKind.LLM) spec.promptStyle.onlyFrom?.let { add("只會${langName(it)}翻${langName(it.other)}") }
        if (spec.kind == ModelKind.ASR) {
            // 只會一種語言的本來就不用判斷；會好幾種卻要人先選的才要說
            if (spec.languages.size == 1) add("只辨識${langName(spec.languages.first())}") else if (!spec.autoDetect) add("不會自動判斷語言")
        }
        if ("非商業" in spec.description) add("授權只限非商業用途")
    }

    /** 一句特點，後面接限制：「日文最準（動畫、影片、歌曲、噪音），又很快；只辨識日文」。特點裡已經講過的限制不重複。 */
    fun traits(spec: ModelSpec): String {
        val tagline = ModelFacts.tagline(spec)
        val oneWay = spec.promptStyle.onlyFrom?.let { "只會${it.short}翻${it.other.short}" }
        val extra = limits(spec).filter { it !in tagline && !(oneWay != null && oneWay in tagline && it.startsWith("只會")) }
        return (listOf(tagline) + extra).filter { it.isNotEmpty() }.joinToString("；")
    }

    /** 規格 §8 專業那一句的後半：「中國 騰訊混元・1.35 GB・一句約 0.54 秒。速度、品質、大小最均衡；會參考前幾句。」 */
    fun paragraph(spec: ModelSpec): String = listOf(facts(spec), traits(spec)).filter { it.isNotEmpty() }.joinToString("") { "$it。" }
}

// ── 下載內容：每個功能現在的狀態 ─────────────────────────────

/** 一個功能（或一張準備卡）現在的下載狀態。 */
sealed interface FeatureStatus {
    data object Ready : FeatureStatus

    data class Missing(val needs: List<Need>) : FeatureStatus

    /** 正在下載的那幾個加起來的進度。[waiting]：全部都連線中斷、正在等著自己接著下載。 */
    data class Downloading(val kinds: List<ModelKind>, val downloaded: Long, val total: Long, val waiting: Boolean = false) : FeatureStatus {
        val fraction: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
        val percent: Int get() = (fraction * 100).toInt()
    }

    /** [spec] 下載失敗（[message] 是原因）；[needs] 是包含它在內還缺的全部。 */
    data class Failed(val spec: ModelSpec, val message: String, val needs: List<Need>) : FeatureStatus
}

/** [parts] 現在的狀態：正在下載 → 有失敗的 → 還缺 → 已就緒。 */
fun featureStatus(parts: List<Part>, states: Map<String, InstallState>): FeatureStatus {
    val missing = parts.map { it.spec }.distinctBy { it.id }
        .filter { PackPlan.downloadable(it) && states[it.id] != InstallState.Installed }
    val downloading = missing.mapNotNull { s -> (states[s.id] as? InstallState.Downloading)?.let { s to it } }
    val failed = missing.firstNotNullOfOrNull { s -> (states[s.id] as? InstallState.Failed)?.let { s to it } }
    return when {
        downloading.isNotEmpty() -> FeatureStatus.Downloading(
            downloading.map { it.first.kind }.distinct().sortedBy(::kindOrder),
            downloading.sumOf { it.second.downloaded },
            downloading.sumOf { it.second.total },
            waiting = downloading.all { it.second.waiting },
        )
        failed != null -> FeatureStatus.Failed(failed.first, failed.second.message, PackPlan.needs(missing))
        missing.isNotEmpty() -> FeatureStatus.Missing(PackPlan.needs(missing))
        else -> FeatureStatus.Ready
    }
}

/** 下載內容（簡易模式）每個功能第二行的字。沒有模型名稱。 */
fun featureLine(feature: Feature, status: FeatureStatus): String = when (status) {
    FeatureStatus.Ready -> "已就緒"
    is FeatureStatus.Missing -> when {
        // 翻譯頁：翻譯模型有了就能打字、貼上，缺的只是語音輸入要的
        feature == Feature.TRANSLATE && status.needs.none { it.kind == ModelKind.LLM } -> "打字可以用；用說的${NeedText.short(status.needs)}"
        else -> NeedText.short(status.needs)
    }
    is FeatureStatus.Downloading ->
        (if (status.waiting) "連線中斷，會自動接著下載" else "正在下載${status.kinds.joinToString("、", transform = ::kindLabel)}") + "・${status.percent}%"
    is FeatureStatus.Failed -> "${kindLabel(status.spec.kind)}下載失敗"
}

// ── 準備卡 ───────────────────────────────────────────────────

/** 準備卡（功能頁最上面那一張）現在要顯示哪一種。 */
sealed interface SetupState {
    /** 正在下載：每一樣的進度。 */
    data class Downloading(val items: List<Item>) : SetupState {
        data class Item(val part: Part, val downloaded: Long, val total: Long)
    }

    /** 下載失敗：原因＋再試一次。 */
    data class Failed(val part: Part, val message: String) : SetupState

    /** 翻譯來源是「只用雲端」，但雲端還沒設定。 */
    data object CloudNotSet : SetupState

    /** 還不能翻譯，要先下載 [parts]。[canUseCloud]：可以改用雲端（不是「只用本機」）。 */
    data class Blocked(val parts: List<Part>, val canUseCloud: Boolean) : SetupState

    /** 還不能翻譯，而且這個組合要的都下載了（例如模型只會另一個方向）：只能去管理模型。 */
    data object NoModel : SetupState

    /** 已經能用，只是這個組合建議的 [parts] 還沒下載：不擋路的一行。 */
    data class Suggest(val parts: List<Part>) : SetupState
}

/**
 * 準備卡要顯示什麼；沒有要處理的事是 null。
 * [parts]：這一頁在目前的組合裡要的每一樣；[hasLocal]：現在有沒有能用的本機翻譯模型；
 * [hintOff]：使用者關掉過這一頁「建議再下載」的提醒。
 * [required]：[parts] 缺了就不能用（呼叫端只問語音辨識那幾樣時：能翻譯不代表能用說的），缺了一定顯示、關不掉。
 */
fun setupState(
    parts: List<Part>,
    states: Map<String, InstallState>,
    engineMode: EngineMode,
    cloudReady: Boolean,
    hasLocal: Boolean,
    hintOff: Boolean,
    required: Boolean = false,
): SetupState? {
    val missing = parts.distinctBy { it.spec.id }.filter { PackPlan.downloadable(it.spec) && states[it.spec.id] != InstallState.Installed }
    val blocked = when (engineMode) {
        EngineMode.CLOUD_ONLY -> !cloudReady
        EngineMode.LOCAL_ONLY -> !hasLocal
        else -> !hasLocal && !cloudReady
    }
    val downloading = missing.mapNotNull { p -> (states[p.spec.id] as? InstallState.Downloading)?.let { SetupState.Downloading.Item(p, it.downloaded, it.total) } }
    val failed = missing.firstNotNullOfOrNull { p -> (states[p.spec.id] as? InstallState.Failed)?.let { SetupState.Failed(p, it.message) } }
    return when {
        downloading.isNotEmpty() -> SetupState.Downloading(downloading)
        failed != null -> failed
        required && missing.isNotEmpty() -> SetupState.Blocked(missing, canUseCloud = false)
        blocked && engineMode == EngineMode.CLOUD_ONLY -> SetupState.CloudNotSet
        blocked && missing.isNotEmpty() -> SetupState.Blocked(missing, canUseCloud = engineMode != EngineMode.LOCAL_ONLY)
        blocked -> SetupState.NoModel
        missing.isNotEmpty() && !hintOff -> SetupState.Suggest(missing)
        else -> null
    }
}

// ── 換組合 ───────────────────────────────────────────────────

/**
 * 換組合的確認視窗裡的幾句話（一項一句）。簡易模式只說種類和大小；[pro] 時說是哪幾個模型。
 */
fun packChangeLines(change: PackChange, pro: Boolean): List<String> = buildList {
    fun what(specs: List<ModelSpec>): String =
        if (pro) specs.joinToString("、") { it.shortName } else PackPlan.needs(specs).joinToString("、") { kindLabel(it.kind) }
    fun size(bytes: Long): String = ModelManager.formatBytes(bytes)
    when {
        change.kept.isEmpty() -> add("現在還沒有準備好的功能。換了之後，各功能要下載的內容會跟著改變。")
        change.download.isEmpty() -> add("不用多下載：已經準備好的功能要用的，手機裡都有了。")
        else -> add("要多下載 ${size(change.downloadBytes)}（${what(change.download)}）。下載好之前，已經準備好的功能先用手機裡現有的翻。")
    }
    if (change.removable.isNotEmpty()) {
        add("換了之後有 ${size(change.removableBytes)} 用不到（${what(change.removable)}）。不會自動刪；要釋放空間，到這一頁下面的「儲存空間」刪除。")
    }
    if (change.resetsPins) add("專業模式裡個別指定過的模型和運算位置會改回自動。")
}

// ── 下載內容整頁的狀態 ───────────────────────────────────────

/**
 * 下載內容裡一個功能的那一塊。[parts]：這個功能在目前的組合裡要的每一樣；[status]：合起來的狀態；
 * [modelStates]：[parts] 裡每個模型各自的下載狀態（專業模式一個模型一列）；
 * [pins]：專業模式裡另外指定了別的模型的說明（「相機的翻譯模型已指定 Gemma 4 E4B」）。
 */
data class FeatureUi(
    val feature: Feature,
    val parts: List<Part>,
    val status: FeatureStatus,
    val modelStates: Map<String, InstallState> = emptyMap(),
    val pins: List<String> = emptyList(),
)

/**
 * 「下載內容」整頁要畫的東西。[packBytes]：三種組合各自的合計（全部功能都下載）；
 * [missingBytes]：目前的組合所有功能還缺的（共用的只算一次）；[usedBytes]、[freeBytes]：已下載、手機還有；
 * [removable]：已經下載、但目前的組合用不到的；[library]：模型庫每一類已經下載幾個（專業模式用）。
 */
data class DownloadsUi(
    val pack: ModelPack,
    val packBytes: Map<ModelPack, Long>,
    val features: List<FeatureUi>,
    val missingBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long,
    val removable: List<ModelSpec>,
    val library: Map<ModelKind, Int> = emptyMap(),
) {
    /** 還沒準備好、也沒有在下載的功能有幾個（兩個以上才顯示「全部下載」）。 */
    val waiting: Int get() = features.count { it.status is FeatureStatus.Missing || it.status is FeatureStatus.Failed }

    val downloading: Boolean get() = features.any { it.status is FeatureStatus.Downloading }
}

/**
 * 算出「下載內容」整頁的狀態。[states]：每個模型的下載狀態；[pinned]：專業模式裡各功能指定的模型
 * （設定的 modeModels：「功能.項目」→ 模型 id）。
 */
fun downloadsUi(
    pack: ModelPack,
    catalog: List<ModelSpec>,
    states: Map<String, InstallState>,
    freeBytes: Long,
    pinned: Map<String, String> = emptyMap(),
): DownloadsUi {
    val installed = states.filterValues { it == InstallState.Installed }.keys
    val byId = catalog.associateBy { it.id }
    val features = Feature.entries.map { f ->
        val parts = PackPlan.parts(f, pack, catalog)
        val pins = f.useCases.flatMap { u ->
            ModePlan.slots(u).mapNotNull { slot ->
                val id = pinned[ModePlan.key(u, slot)] ?: return@mapNotNull null
                if (id == Recommended.model(u, slot, pack)) return@mapNotNull null
                "${u.pageLabel}的${slot.label}已指定 ${byId[id]?.shortName ?: id}"
            }
        }
        FeatureUi(f, parts, featureStatus(parts, states), parts.associate { it.spec.id to (states[it.spec.id] ?: InstallState.NotInstalled) }, pins)
    }
    return DownloadsUi(
        pack = pack,
        packBytes = ModelPack.entries.associateWith { PackPlan.bytes(Feature.entries, it, catalog) },
        features = features,
        missingBytes = PackPlan.bytes(Feature.entries, pack, catalog, installed),
        usedBytes = catalog.filter { !it.bundled && it.id in installed }.sumOf { it.totalBytes },
        freeBytes = freeBytes,
        removable = PackPlan.removable(pack, catalog, installed, pinned.values),
        library = ModelKind.entries.associateWith { kind -> catalog.count { it.kind == kind && !it.bundled && it.id in installed } },
    )
}
