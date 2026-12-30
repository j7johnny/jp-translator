package tw.jptranslator.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ModelPack

/*
 * 線上模型清單（site/models.json，放在 GitHub Pages 上）的格式。欄位的說明和怎麼改見 site/README.md。
 * 清單只是資料：能用的架構、提示格式還是 App 裡寫好的那幾種，不認得的模型略過，不會讓 App 壞掉。
 */

@Serializable
data class CatalogDoc(
    /** 格式的版本。比 App 認得的新（[Catalogs.FORMAT]）就整份不用。 */
    val format: Int,
    /** 越大越新：年月日加兩位流水號，例如 2026122901。 */
    val revision: Long,
    val updated: String = "",
    /** 這次改了什麼（推薦有變時給使用者看）。 */
    val note: String = "",
    /** 組合 → 功能（或 "default"）→ 種類 → 模型 id。 */
    val packs: Map<String, Map<String, Map<String, String>>> = emptyMap(),
    /** 種類 → 功能（或 "default"）→ 自動挑選時的先後順序。 */
    val order: Map<String, Map<String, List<String>>> = emptyMap(),
    val models: List<ModelDoc> = emptyList(),
)

@Serializable
data class FileDoc(val path: String, val url: String, val size: Long, val sha256: String = "")

@Serializable
data class SamplingDoc(
    val temperature: Float = 0.3f,
    val topK: Int = 20,
    val topP: Float = 0.8f,
    val minP: Float = 0f,
    val repeatPenalty: Float = 1.05f,
)

@Serializable
data class ModelDoc(
    val id: String,
    /** LLM、ASR、OCR。 */
    val kind: String,
    val name: String,
    val publisher: String = "",
    val released: String = "",
    val speed: String = "",
    val tagline: String = "",
    val description: String = "",
    val languages: List<String> = listOf("JA", "ZH"),
    val autoDetect: Boolean = true,
    val livePreview: Boolean = true,
    /** 語音辨識的架構（[AsrArch]）。 */
    val asr: String = "",
    /** 翻譯模型的提示格式（[PromptStyle]）。 */
    val prompt: String = "",
    val sampling: SamplingDoc? = null,
    /** 文字辨識用哪一套參數：manga 或空的（官方版）。 */
    val ocr: String = "",
    /** 手機上實測的秒數：CPU、NPU、GPU。寫了 NPU 就代表在 NPU 上測過、可以放上去跑。 */
    val phone: Map<String, Double> = emptyMap(),
    val recommended: Boolean = false,
    val retired: Boolean = false,
    /** App 至少要這個 versionCode 才能用。 */
    val minApp: Int = 0,
    val files: List<FileDoc> = emptyList(),
)

/** 讀好、檢查過的線上清單。[picks]、[order] 的鍵見 [Catalogs.pickKey]、[ModePlan.key]。 */
class RemoteCatalog(
    val revision: Long,
    val updated: String,
    val note: String,
    val models: List<ModelSpec>,
    val picks: Map<String, String>,
    val order: Map<String, List<String>>,
    /** 這一版 App 還不能用的模型（要更新 App）。 */
    val needsApp: List<String>,
    /** 寫錯、略過的地方（寫進紀錄檔；site/models.json 不能有）。 */
    val problems: List<String>,
)

class CatalogException(message: String) : Exception(message)

object Catalogs {
    const val FORMAT = 1

    /** 內建清單（[ModelCatalog]、[Recommended]）相當於哪一版。線上的要比它新或一樣新才會用。 */
    const val BUILT_IN_REVISION = 2026122901L

    /** 翻譯模型只會一個方向時，另一個方向用的。 */
    const val REVERSE = "LLM_REVERSE"
    private const val DEFAULT = "default"

    /** 模型只能從這些網站下載。 */
    private val HOSTS = setOf("huggingface.co", "github.com", "raw.githubusercontent.com", "j7johnny.github.io", "modelscope.cn", "www.modelscope.cn")

    private val ID = Regex("[a-z0-9][a-z0-9._-]{1,63}")
    private val SEGMENT = Regex("[A-Za-z0-9_][A-Za-z0-9._-]*")
    private val SHA = Regex("[0-9a-f]{64}")

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun pickKey(pack: ModelPack, useCase: UseCase, slot: String): String = "${pack.name}.${useCase.name}.$slot"

    /** 讀清單。整份不能用（格式太新、不是 JSON）丟 [CatalogException]；個別寫錯的略過，記在 problems。 */
    fun parse(text: String, appVersion: Int): RemoteCatalog {
        val doc = try {
            json.decodeFromString<CatalogDoc>(text)
        } catch (e: IllegalArgumentException) {
            throw CatalogException("清單的內容讀不懂：${e.message?.lineSequence()?.firstOrNull()}")
        }
        if (doc.format > FORMAT) throw CatalogException("清單的格式比較新，要更新 App 才能用")
        val problems = ArrayList<String>()
        val needsApp = ArrayList<String>()
        val models = LinkedHashMap<String, ModelSpec>()
        for (m in doc.models) {
            if (m.minApp > appVersion) {
                needsApp += m.name
                continue
            }
            if (m.id in models) {
                problems += "${m.id}：重複"
                continue
            }
            val spec = toSpec(m) { problems += "${m.id}：$it" }
            if (spec != null) models[m.id] = spec
        }
        if (models.isEmpty()) throw CatalogException("清單裡沒有能用的模型")
        // 內建、不用下載的一定在，也可以被推薦
        val known = models + ModelCatalog.builtIn.filter { it.bundled }.associateBy { it.id }
        return RemoteCatalog(
            doc.revision, doc.updated, doc.note, models.values.toList(),
            picks(doc, known, problems), order(doc, problems), needsApp, problems,
        )
    }

    private fun picks(doc: CatalogDoc, known: Map<String, ModelSpec>, problems: MutableList<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (pack in ModelPack.entries) {
            val byUse = doc.packs[pack.name] ?: continue
            for (u in UseCase.entries) {
                fun at(slot: String): String? = byUse[u.name]?.get(slot) ?: byUse[DEFAULT]?.get(slot)
                for (slot in ModePlan.slots(u)) {
                    val id = at(slot.name) ?: continue
                    val spec = known[id]
                    when {
                        spec == null -> problems += "${pack.name}.${u.name}.${slot.name}：沒有 $id 這個模型"
                        spec.retired || spec.kind != slot.kind || (slot.lang != null && slot.lang !in spec.languages) ->
                            problems += "${pack.name}.${u.name}.${slot.name}：$id 不能用在這裡"
                        else -> out[pickKey(pack, u, slot.name)] = id
                    }
                }
                val llm = out[pickKey(pack, u, ModelSlot.LLM.name)]?.let(known::get) ?: continue
                if (llm.promptStyle.onlyFrom == null) continue
                val back = at(REVERSE)?.let(known::get)
                if (back == null || back.kind != ModelKind.LLM || back.promptStyle.onlyFrom != null) {
                    problems += "${pack.name}.${u.name}：${llm.id} 只會一個方向，要寫 $REVERSE"
                } else {
                    out[pickKey(pack, u, REVERSE)] = back.id
                }
            }
        }
        return out
    }

    private fun order(doc: CatalogDoc, problems: MutableList<String>): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        for (name in doc.order.keys) if (ModelSlot.entries.none { it.name == name }) problems += "order：不認得 $name"
        for (u in UseCase.entries) for (slot in ModePlan.slots(u)) {
            val byUse = doc.order[slot.name] ?: continue
            (byUse[u.name] ?: byUse[DEFAULT])?.let { out[ModePlan.key(u, slot)] = it }
        }
        return out
    }

    /** 一個模型。寫錯或這一版 App 不認得的架構回傳 null，原因交給 [problem]。 */
    fun toSpec(m: ModelDoc, problem: (String) -> Unit = {}): ModelSpec? {
        fun bad(why: String): ModelSpec? {
            problem(why)
            return null
        }
        if (!ID.matches(m.id) || m.id.startsWith("custom-")) return bad("id 只能用小寫英文、數字、點和減號")
        val kind = ModelKind.entries.firstOrNull { it.name == m.kind } ?: return bad("不認得種類 ${m.kind}")
        val arch = AsrArch.entries.firstOrNull { it.name == m.asr }
        if (kind == ModelKind.ASR && (arch == null || arch == AsrArch.SYSTEM || arch == AsrArch.MLKIT)) return bad("這一版 App 不認得語音架構「${m.asr}」")
        val prompt = PromptStyle.entries.firstOrNull { it.name == m.prompt }
        if (kind == ModelKind.LLM && prompt == null) return bad("這一版 App 不認得提示格式「${m.prompt}」")
        val languages = m.languages.mapNotNull { l -> Lang.entries.firstOrNull { it.name == l } }.toSet()
        if (languages.isEmpty()) return bad("沒有寫語言")
        if (m.files.isEmpty()) return bad("沒有檔案")
        for (f in m.files) fileProblem(f)?.let { return bad("${f.path}：$it") }
        if (m.files.map { it.path }.toSet().size != m.files.size) return bad("檔名重複")
        if (kind == ModelKind.LLM && !m.files.first().path.endsWith(".gguf")) return bad("翻譯模型要是 .gguf")
        if (kind == ModelKind.OCR) {
            val paths = m.files.map { it.path }
            val complete = ModelCatalog.OCR_DET in paths && ModelCatalog.OCR_REC in paths && (ModelCatalog.OCR_KEYS in paths || ModelCatalog.OCR_KEYS_TXT in paths)
            if (!complete) return bad("文字辨識要有 det.onnx、rec.onnx 和字表")
        }
        val s = m.sampling ?: SamplingDoc()
        return ModelSpec(
            id = m.id, kind = kind, name = m.name.take(80), description = m.description,
            files = m.files.map { ModelFile(it.path, it.url, it.size, it.sha256) },
            publisher = m.publisher, released = m.released, speed = m.speed,
            languages = languages, autoDetect = m.autoDetect, asrArch = arch.takeIf { kind == ModelKind.ASR },
            promptStyle = prompt ?: PromptStyle.CHAT,
            sampling = Sampling(s.temperature, s.topK, s.topP, s.minP, s.repeatPenalty),
            recommended = m.recommended, livePreview = m.livePreview, retired = m.retired,
            tagline = m.tagline,
            phone = m.phone.mapNotNull { (k, v) -> Hardware.entries.firstOrNull { it.name == k }?.let { it to v } }.toMap(),
            mangaOcr = m.ocr == "manga",
        )
    }

    private fun fileProblem(f: FileDoc): String? {
        val host = Regex("https://([^/:@?#]+)/.+").matchEntire(f.url)?.groupValues?.get(1)?.lowercase()
        return when {
            // 檔名會變成手機裡的路徑：不能跑到模型自己的資料夾外面
            f.path.length > 120 || f.path.split('/').any { !SEGMENT.matches(it) } -> "檔名不能用"
            host == null -> "網址要是 https"
            host !in HOSTS -> "不能從 $host 下載"
            f.size <= 0 -> "沒有寫大小"
            !SHA.matches(f.sha256) -> "sha256 不對"
            else -> null
        }
    }

    /** 反過來：下載過的模型記在它自己的資料夾裡（清單以後不管怎麼改，都照下載時的樣子用）。 */
    fun toDoc(s: ModelSpec): ModelDoc = ModelDoc(
        id = s.id, kind = s.kind.name, name = s.name, publisher = s.publisher, released = s.released, speed = s.speed,
        tagline = ModelFacts.tagline(s), description = s.description, languages = s.languages.map { it.name },
        autoDetect = s.autoDetect, livePreview = s.livePreview, asr = s.asrArch?.name.orEmpty(),
        prompt = if (s.kind == ModelKind.LLM) s.promptStyle.name else "",
        sampling = s.sampling.takeIf { s.kind == ModelKind.LLM }?.let { SamplingDoc(it.temperature, it.topK, it.topP, it.minP, it.repeatPenalty) },
        ocr = if (s.mangaOcr) "manga" else "",
        phone = Hardware.entries.mapNotNull { h -> ModelFacts.phoneSec(s, h)?.let { h.name to it } }.toMap(),
        recommended = s.recommended, retired = s.retired,
        files = s.files.map { FileDoc(it.path, it.url, it.size, it.sha256) },
    )

    /**
     * 把線上清單、內建清單、手機裡下載過的合成一份。
     *
     * 已經下載的（[installed]）照下載時的檔案和用法，只換說明文字：清單改了，手機裡的檔案不會跟著變，
     * 照新的寫法會變成「還沒下載」或載入失敗。[recorded]：下載時記下來的樣子；[busy]：正在下載的，也不能換。
     * 清單上拿掉的模型標成 [ModelSpec.delisted]：下載過的照樣能用，沒下載的不再列出來。
     */
    fun merge(
        remote: RemoteCatalog?,
        builtIn: List<ModelSpec>,
        recorded: Map<String, ModelSpec>,
        busy: Map<String, ModelSpec>,
        installed: (ModelSpec) -> Boolean,
    ): List<ModelSpec> {
        val own = builtIn.associateBy { it.id }
        val listed = remote?.models ?: builtIn
        fun settle(latest: ModelSpec): ModelSpec {
            busy[latest.id]?.let { return it }
            val had = listOfNotNull(recorded[latest.id], latest, own[latest.id]).firstOrNull(installed) ?: return latest
            return if (had === latest) latest else latest.copy(
                files = had.files, asrArch = had.asrArch, promptStyle = had.promptStyle, mangaOcr = had.mangaOcr, languages = had.languages, autoDetect = had.autoDetect,
            )
        }
        val out = LinkedHashMap<String, ModelSpec>()
        for (s in listed) out[s.id] = settle(s)
        for (s in builtIn) if (s.id !in out) out[s.id] = if (s.bundled) s else settle(s).copy(delisted = !s.retired)
        for (s in recorded.values) if (s.id !in out && installed(s)) out[s.id] = s.copy(delisted = true)
        for (s in busy.values) out.putIfAbsent(s.id, s)
        return out.values.toList()
    }
}

/**
 * 現在用的線上清單。放在這裡是因為問「建議哪個模型」的地方很多（[Recommended]、[ModePlan]），不想每一處都傳進來。
 * 由 [CatalogUpdater] 寫。
 */
object LiveCatalog {
    @Volatile
    var remote: RemoteCatalog? = null

    /** 推薦換了、但使用者還沒按「更新」的那幾樣：先照舊的（[Catalogs.pickKey] → 舊的模型 id）。 */
    @Volatile
    var held: Map<String, String> = emptyMap()

    fun latest(key: String): String? = remote?.picks?.get(key)

    fun oneWay(id: String): Boolean =
        ((remote?.models?.firstOrNull { it.id == id } ?: ModelCatalog.builtIn.firstOrNull { it.id == id })?.promptStyle?.onlyFrom) != null
}
