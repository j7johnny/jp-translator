package tw.jptranslator.models

import tw.jptranslator.core.ModelPack
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.NpuPlan

/** 在哪個硬體上算（顯示用）。 */
enum class Hardware(val label: String) {
    CPU("CPU"),
    NPU("NPU"),
    GPU("GPU"),

    /** 手機或 Google Play 服務提供的引擎（App 不知道它用什麼硬體）。 */
    SERVICE("系統服務"),
}

/**
 * 每一種用法的建議組合（模型＋在哪裡算）：「一鍵下載」下載的就是這些。依 ROG Phone 9 實測（docs/手機推論實測報告.md）：
 *
 * App 內建的測速（Hy-MT3 1.8B，8 句，不同時候量了四次）：NPU 一直是 3.5～3.6 秒；CPU 看手機的溫度和狀態，
 * 同時翻 4 句是 2.9～4.5 秒，一句一句翻是 4.6～7.2 秒。所以：
 *
 * - 一句一句來的（對話、字幕）：翻譯放 NPU，比 CPU 快約四分之一以上。
 * - 整頁很多句的（相機、螢幕）：也放 NPU。只跑翻譯時 CPU 同時翻 4 句快一點（3.1 對 3.6 秒），第一句一樣快；
 *   但實際用的時候 CPU 同時還要播影片、跑遊戲、辨識文字，所以差不多快時以 NPU 為主。
 *   各種用法共用同一份 NPU 上的 Hy-MT3，記憶體也少佔約 1.3 GB。
 * - 語音放 CPU：NPU 版的 SenseVoice 和 NPU 翻譯會互搶，已停用。
 * - 日文語音用 Haas v1.5：動畫、影片、歌曲、噪音下錯字都最少（電腦上測的），
 *   手機上 10 秒語音約 0.5 秒，忙的時候也只慢兩成（docs/抗噪與模型評估.md）。
 *   中文、要自動判斷語言時用 SenseVoice；影片用 Whisper turbo。
 * - 即時字幕：最快的 PLaMo 0.8B。
 *
 * 上面是「標準」組合，全部約 3.9 GB（Hy-MT3 1.8B、PLaMo 0.8B、Haas v1.5、SenseVoice、Whisper turbo、PP-OCRv6 漫畫版）。
 *
 * 2.0 起有三種組合（[ModelPack]），以記憶體 12 GB 的手機為基準：翻譯模型合計不超過記憶體的 35%（約 4 GB，見 LlmBudget），
 * 所以最大只放到 2.8 GB 的 GalTransl v4 4B；更大的模型只在專業模式的模型庫。
 * - 輕量（約 0.8 GB）：翻譯全部用最小最快的 PLaMo 0.8B；語音只下載一個中日文都會的 SenseVoice。
 * - 標準（約 3.9 GB）：上面實測出來的組合。
 * - 漫畫・動漫（約 5.7 GB）：螢幕、相機、影片轉字幕改用專門翻口語台詞的 GalTransl v4 4B（只會日翻中，
 *   方向是中翻日時自動改用 Hy-MT3）；即時字幕維持最快的 PLaMo 0.8B；影片的中文語音用 SenseVoice（不下載 Whisper）。
 */
object Recommended {

    const val HY_MT3 = "hy-mt3-1.8b"
    const val PLAMO_08 = "plamo-3-translate-0.8b"
    const val SENSE_VOICE = "sensevoice"
    const val HAAS = "haas-ja-v1.5"
    const val WHISPER = "whisper-large-v3-turbo"
    const val GALTRANSL = "galtransl-v4-4b"

    /**
     * 現在選的組合（設定讀進來、改動時由 SettingsStore 寫進來）。下面幾個函式沒有另外給組合時照它。
     * 放在這裡是因為問「建議哪個模型」的地方很多（準備卡、下載內容、挑模型），不想每一處都傳設定進來。
     */
    @Volatile
    var pack: ModelPack = ModelPack.STANDARD

    /** [useCase] 的 [slot] 建議用哪個模型（這個用法沒有這一樣時是 null）。 */
    fun model(useCase: UseCase, slot: ModelSlot, pack: ModelPack = this.pack): String? {
        if (slot !in ModePlan.slots(useCase)) return null
        val key = Catalogs.pickKey(pack, useCase, slot.name)
        return LiveCatalog.held[key] ?: LiveCatalog.latest(key) ?: builtIn(useCase, slot, pack)
    }

    /** App 內建的建議（線上清單沒有寫、或還沒讀到的時候）。 */
    private fun builtIn(useCase: UseCase, slot: ModelSlot, pack: ModelPack): String {
        return when (slot) {
            ModelSlot.LLM -> when {
                pack == ModelPack.LIGHT || useCase == UseCase.LIVE_SUBTITLE -> PLAMO_08
                pack == ModelPack.MANGA && useCase != UseCase.CONVERSATION -> GALTRANSL
                else -> HY_MT3
            }
            ModelSlot.ASR_JA -> if (pack == ModelPack.LIGHT) SENSE_VOICE else HAAS
            ModelSlot.ASR_ZH -> if (useCase == UseCase.VIDEO_SUBTITLE && pack == ModelPack.STANDARD) WHISPER else SENSE_VOICE
            ModelSlot.OCR -> ModelCatalog.OCR_MANGA
        }
    }

    /** [useCase] 的翻譯模型只會一個方向時（GalTransl 只會日翻中），另一個方向要用的模型；不需要時是 null。 */
    fun otherWay(useCase: UseCase, pack: ModelPack = this.pack): String? =
        if (model(useCase, ModelSlot.LLM, pack)?.let(LiveCatalog::oneWay) == true) {
            LiveCatalog.latest(Catalogs.pickKey(pack, useCase, Catalogs.REVERSE)) ?: HY_MT3
        } else {
            null
        }

    /** [useCase] 的翻譯模型建議在哪裡算：都用 NPU，把 CPU 留給別的事（沒實測過的模型例外，見 AppGraph.llmDevice）。 */
    @Suppress("UNUSED_PARAMETER")
    fun llmDevice(useCase: UseCase): LlmDevice = LlmDevice.NPU

    /** 為什麼這樣搭（顯示在用途卡片上）。 */
    fun why(useCase: UseCase): String = when (useCase) {
        UseCase.CONVERSATION -> "一次一句：翻譯放 NPU 比較快，語音放 CPU，互不搶運算"
        UseCase.CAMERA -> "翻譯和文字辨識都放 NPU，CPU 留給鏡頭；漫畫版文字辨識直排橫排都準"
        UseCase.SCREEN -> "翻譯和文字辨識都放 NPU，不和正在看的影片、遊戲搶 CPU；漫畫版文字辨識讀得到直排對話框和手寫字"
        UseCase.LIVE_SUBTITLE -> "跟著聲音、越快越好：最快的 PLaMo 0.8B 放 NPU；日文語音用又準又快的 Haas v1.5，放 CPU"
        UseCase.VIDEO_SUBTITLE -> "日文語音用 Haas v1.5：戲劇、動畫、歌曲、有配樂時都最準，又比 Whisper 快很多、比較不燙；翻譯放 NPU"
    }

    /** [useCase] 建議的所有模型 id。 */
    fun ids(useCase: UseCase, pack: ModelPack = this.pack): List<String> =
        (ModePlan.slots(useCase).mapNotNull { model(useCase, it, pack) } + listOfNotNull(otherWay(useCase, pack))).distinct()

    /** 所有用法建議的模型 id（一鍵下載用）。 */
    fun allIds(pack: ModelPack = this.pack): List<String> = UseCase.entries.flatMap { ids(it, pack) }.distinct()
}

/**
 * 模型的補充資料：一句話的特點、手機實測速度、用什麼推論。比較兩個模型（[diff]）時用。
 * 手機實測：翻譯是「一句的中位數（秒）」，語音是「10 秒語音要幾秒」。
 */
object ModelFacts {

    /** 一句話的特點（和建議的比較時顯示）。 */
    private val taglines = mapOf(
        "hy-mt3-1.8b" to "速度、品質、大小最均衡；會參考前幾句",
        "plamo-3-translate-0.8b" to "最快、最小；長句比較直譯",
        "plamo-3-translate-2b" to "中翻日的日文最自然（禮貌體）",
        "index-translate-2b" to "短句快又通順；不參考前幾句，車站廣播會翻錯",
        "gemma-4-e4b" to "翻得最好（16 句全對、用詞自然），檔案最大",
        "translategemma-4b" to "中翻日很有禮貌；有 2 句翻錯",
        "qwen3.5-4b" to "日翻中流暢；中翻日不穩（過敏、用藥別用它）",
        "galtransl-v4-4b" to "漫畫、遊戲口語最自然；只會日翻中",
        "index-translate-9b" to "高品質，車站廣播最道地；慢、檔案大",
        "hy-mt3-7b" to "高品質、中翻日自然有禮；慢、吃記憶體",
        "galtransl-7b-v3.7" to "口語自然，比 4B 好一點點；慢，只會日翻中",
        "sakura-14b-v2" to "Sakura 家族最通順；最慢、最燙，只能用 CPU，只會日翻中",
        ModelCatalog.SAKURA_14B_NPU to "Sakura 14B 的 NPU 版；最通順，檔案最大、要 24 GB 記憶體",
        "sensevoice" to "中日自動判斷、有標點；偶爾聽錯專有名詞",
        ModelCatalog.ASR_SENSE_VOICE_NPU to "已停用：會和 NPU 翻譯互搶",
        "qwen3-asr-0.6b" to "中文最準（含中英夾雜）；日文較弱",
        "whisper-large-v3-turbo" to "乾淨的聲音很準、短句不漏；有配樂時會自己編句子，慢、耗電",
        "cohere-transcribe" to "日文專有名詞準；不會自動判斷語言，檔案最大",
        "reazonspeech-k2-v2" to "日文專有名詞準、最快；沒有標點",
        "moonshine-base-ja" to "日文、最小；偶爾聽錯",
        "parakeet-tdt-ctc-0.6b-ja" to "日文專有名詞準、有標點；有配樂時比 Whisper 穩",
        "haas-ja-v1.5" to "日文最準（動畫、影片、歌曲、噪音），又很快",
        "haas-ja-v1.0-dialogue" to "只有噪音時不亂出字；吵的時候短回話會漏，不適合影片",
        "haas-ja-v1.0-lite" to "比 Parakeet 準、檔案較小；比 v1.5 慢",
        "cohere-transcribe-2-nano" to "中日文都會、噪音下穩；要指定語言",
        "x-asr-zh-en" to "中英夾雜最漂亮、有標點",
        "fire-red-asr2-ctc" to "國語比 SenseVoice 準；英文會拼錯、沒有標點",
        "fire-red-asr2-aed" to "中文最準（含英文）；慢、沒有標點",
        ModelCatalog.ASR_SYSTEM to "不用下載、邊聽邊辨識的系統引擎；要指定語言",
        ModelCatalog.ASR_MLKIT to "不用下載、有標點；要指定語言",
        ModelCatalog.OCR_BUILT_IN to "不用下載；直排漫畫常讀錯",
        ModelCatalog.OCR_MANGA to "直排、橫排、手寫狀聲詞都準",
        "pp-ocrv6-small" to "直排也能讀；漫畫版更準更快",
    )

    /** ROG Phone 9 上實測的速度（見 docs/手機推論實測報告.md）。 */
    private val phone: Map<String, Map<Hardware, Double>> = mapOf(
        "hy-mt3-1.8b" to mapOf(Hardware.CPU to 0.54, Hardware.NPU to 0.37),
        "plamo-3-translate-0.8b" to mapOf(Hardware.CPU to 0.14, Hardware.NPU to 0.11),
        "plamo-3-translate-2b" to mapOf(Hardware.CPU to 0.47, Hardware.NPU to 0.35),
        "index-translate-2b" to mapOf(Hardware.CPU to 0.55, Hardware.NPU to 0.30),
        // 整頁 8 句 6.5 秒、第一句 1.4 秒（CPU 一句一句翻沒有量；同時翻 4 句時整頁 7.6 秒，手機在忙時 23.8 秒）
        "galtransl-v4-4b" to mapOf(Hardware.NPU to 0.8),
        // 1.9.0-beta8 的「大模型放 NPU」：7B 分三區、8 句 12.0／12.2 秒；14B 分四區、8 句 17.0 秒
        // （第二次 26.8 秒，多寫了約 50 個 token，每秒的速度一樣）
        "hy-mt3-7b" to mapOf(Hardware.NPU to 1.5),
        ModelCatalog.SAKURA_14B_NPU to mapOf(Hardware.NPU to 2.1),
        "sensevoice" to mapOf(Hardware.CPU to 0.22),
        "haas-ja-v1.5" to mapOf(Hardware.CPU to 0.47),
        "whisper-large-v3-turbo" to mapOf(Hardware.CPU to 5.2),
        ModelCatalog.ASR_SENSE_VOICE_NPU to mapOf(Hardware.NPU to 0.13, Hardware.GPU to 0.26, Hardware.CPU to 0.96),
        // 1080×2400 的畫面、15 行字
        ModelCatalog.OCR_MANGA to mapOf(Hardware.CPU to 1.32, Hardware.NPU to 0.50),
        ModelCatalog.ASR_SYSTEM to mapOf(Hardware.SERVICE to 1.5),
        ModelCatalog.ASR_MLKIT to mapOf(Hardware.SERVICE to 1.6),
    )

    /** 翻譯模型第一個字出來要幾秒（手機實測；CPU 只量了 Hy-MT3 1.8B）。 */
    private val firstToken: Map<String, Map<Hardware, Double>> = mapOf(
        "hy-mt3-1.8b" to mapOf(Hardware.NPU to 0.04, Hardware.CPU to 0.23),
        "plamo-3-translate-0.8b" to mapOf(Hardware.NPU to 0.02),
        "plamo-3-translate-2b" to mapOf(Hardware.NPU to 0.06),
        "index-translate-2b" to mapOf(Hardware.NPU to 0.05),
    )

    fun firstTokenSec(spec: ModelSpec, hw: Hardware): Double? = firstToken[spec.id]?.get(hw)

    fun tagline(spec: ModelSpec): String = spec.tagline.ifEmpty { taglines[spec.id] ?: if (spec.custom) "自己匯入的模型" else "" }

    /**
     * 在手機的 NPU 上實測過能正常翻譯的模型，照建議時先試 NPU（記憶體不夠、載入失敗會自動改用 CPU）。
     * 沒測過的（Gemma 4、Index-Translate 9B、自己匯入的…）照建議時用 CPU。
     */
    fun npuTested(spec: ModelSpec): Boolean = spec.kind == ModelKind.LLM && phoneSec(spec, Hardware.NPU) != null

    /** 檔案的壓縮格式 NPU 不會算時，是那個格式的名稱。 */
    fun npuUnsupported(spec: ModelSpec): String? =
        if (spec.kind != ModelKind.LLM) null else spec.files.firstNotNullOfOrNull { NpuPlan.unsupportedFormat(it.path.substringAfterLast('/')) }

    fun phoneSec(spec: ModelSpec, hw: Hardware): Double? = spec.phone[hw] ?: phone[spec.id]?.get(hw)

    /** 用什麼推論（框架）。 */
    fun runtime(spec: ModelSpec): String = when (spec.kind) {
        ModelKind.LLM -> "llama.cpp"
        ModelKind.ASR -> when (spec.asrArch) {
            AsrArch.SENSE_VOICE_ACCEL -> "ONNX Runtime（QNN）"
            AsrArch.HAAS_V15, AsrArch.COHERE_V2 -> "ONNX Runtime"
            AsrArch.SYSTEM -> "Android 語音辨識服務"
            AsrArch.MLKIT -> "Google ML Kit"
            else -> "sherpa-onnx"
        }
        ModelKind.OCR -> if (spec.bundled) "Google ML Kit" else "ONNX Runtime"
    }

    /** 這個模型能在哪些硬體上跑（模型頁上顯示）。 */
    fun hardwareChoices(spec: ModelSpec, npuBundled: Boolean): String = when (spec.kind) {
        ModelKind.LLM -> when {
            !npuBundled -> "CPU"
            npuUnsupported(spec) != null -> "CPU（檔案的壓縮格式 NPU 不支援）"
            npuTested(spec) -> "CPU 或 NPU（每個用法各自選）"
            else -> "CPU（NPU 還沒實測過，可以自己指定試試）"
        }
        ModelKind.ASR -> when (spec.asrArch) {
            AsrArch.SENSE_VOICE_ACCEL -> "NPU、GPU 或 CPU（設定裡選）"
            AsrArch.SYSTEM -> "手機內建的語音服務（Android System Intelligence）"
            AsrArch.MLKIT -> "Google Play 服務"
            else -> "CPU"
        }
        ModelKind.OCR -> when {
            spec.bundled -> "Google ML Kit（CPU）"
            npuBundled && spec.id == ModelCatalog.OCR_MANGA -> "NPU 或 CPU（NPU 可以在「一般 → 實驗」關掉）"
            else -> "CPU"
        }
    }

    /** 電腦上量的速度（[ModelSpec.speed] 裡的數字），沒有就是 null。 */
    fun pcSec(spec: ModelSpec): Double? {
        if ("實機" in spec.speed) return null
        return Regex("約 ([\\d.]+) 秒").find(spec.speed)?.groupValues?.get(1)?.toDoubleOrNull()
    }

    /**
     * [alt] 和建議的 [rec] 差在哪裡（一行）：速度、下載大小、能翻的方向／語言。
     * [altHw]、[recHw]：兩邊各在哪個硬體上算（用來挑手機實測的數字）。
     */
    fun diff(alt: ModelSpec, altHw: Hardware, rec: ModelSpec, recHw: Hardware): String {
        val parts = mutableListOf<String>()
        speedDiff(alt, altHw, rec, recHw)?.let(parts::add)
        val delta = alt.totalBytes - rec.totalBytes
        when {
            alt.bundled && !rec.bundled -> parts += "不用下載"
            kotlin.math.abs(delta) >= 50_000_000 ->
                parts += (if (delta > 0) "多 " else "少 ") + ModelManager.formatBytes(kotlin.math.abs(delta))
        }
        if (alt.kind == ModelKind.LLM) alt.promptStyle.onlyFrom?.let { parts += "只會${it.label}翻${it.other.label}" }
        if (alt.kind == ModelKind.ASR) {
            if (alt.languages.size == 1) parts += "只認${alt.languages.first().label}"
            if (!alt.autoDetect && rec.autoDetect) parts += "不會自動判斷語言"
        }
        return parts.joinToString("・")
    }

    private fun speedDiff(alt: ModelSpec, altHw: Hardware, rec: ModelSpec, recHw: Hardware): String? {
        val a = phoneSec(alt, altHw)
        val r = phoneSec(rec, recHw)
        if (a != null && r != null) return ratio(a, r, "手機實測")
        val ap = pcSec(alt)
        val rp = pcSec(rec)
        // 兩邊都在 CPU 上算才能用電腦的數字比；建議的在 NPU 上時，寫出建議的手機數字給人參考
        if (ap != null && rp != null && altHw == recHw) return ratio(ap, rp, "電腦實測")
        if (ap != null && r != null) return "速度：${unit(alt)}約 $ap 秒（電腦）；建議的約 $r 秒（手機 ${recHw.label}）"
        return null
    }

    private fun unit(spec: ModelSpec) = when (spec.kind) {
        ModelKind.LLM -> "一句"
        ModelKind.ASR -> "10 秒語音"
        ModelKind.OCR -> "一張畫面"
    }

    private fun ratio(a: Double, r: Double, basis: String): String {
        val x = a / r
        return when {
            x >= 1.25 -> "慢約 ${"%.1f".format(x)} 倍（$basis）"
            x <= 0.8 -> "快約 ${"%.1f".format(1 / x)} 倍（$basis）"
            else -> "速度差不多（$basis）"
        }
    }
}
