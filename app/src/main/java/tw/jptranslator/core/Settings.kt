package tw.jptranslator.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.jptranslator.engine.asr.AsrAccel
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.UseCase
import java.util.UUID

/** 翻譯引擎的使用順序。 */
enum class EngineMode(val label: String, val description: String) {
    LOCAL_ONLY("只用本機", "完全離線，不會連到任何雲端服務"),
    LOCAL_FIRST("本機優先", "用手機上的模型；失敗或沒有模型時才改用雲端"),
    CLOUD_FIRST("雲端優先", "有網路時用雲端 AI；沒網路或失敗時改用手機上的模型"),
    CLOUD_ONLY("只用雲端", "一律用雲端 AI（需要網路與 API 金鑰）"),
    ;

    /** 會先用手機上的模型。 */
    val localFirst: Boolean get() = this == LOCAL_ONLY || this == LOCAL_FIRST
}

/** 螢幕翻譯的方式（浮動按鈕「譯」怎麼用）。 */
enum class ScreenMode(val label: String, val blurb: String) {
    LIVE("即時翻譯", "畫面一停下來就自動翻"),
    TAP("點一下翻譯", "翻目前的畫面，畫面一動就清掉"),
    HOLD("按住翻譯", "按著時暫停畫面看譯文，放開就收起"),
    TAP_HOLD("點一下＋按住", "點一下翻目前的畫面；按住暫停畫面看譯文"),
    ;

    /** 點一下浮動按鈕就翻目前的畫面。 */
    val taps: Boolean get() = this == TAP || this == TAP_HOLD

    /** 按住浮動按鈕時暫停畫面並翻譯。 */
    val holds: Boolean get() = this == HOLD || this == TAP_HOLD
}

/** 螢幕翻譯浮動按鈕「譯」的大小（圓圈的直徑）。 */
enum class BubbleSize(val label: String, val sealDp: Float) {
    SMALL("小", 50f),
    MEDIUM("中", 60f),
    LARGE("大", 70f),
}

/** 從邊上把浮動按鈕往內拉多遠，放開才打開選單。 */
enum class BubblePull(val label: String, val dp: Float) {
    SHORT("短", 40f),
    MEDIUM("中", 56f),
    LONG("長", 80f),
}

/** 浮動按鈕靠邊時，圓圈吃進螢幕邊多少。 */
enum class BubbleTuck(val label: String) {
    NONE("整顆露出"),
    SOME("吃進一點"),
    MORE("吃進多一點"),
}

/** 介面的深淺色。 */
enum class ThemeMode(val label: String) {
    SYSTEM("跟隨系統"),
    LIGHT("淺色"),
    DARK("深色"),
}

data class Settings(
    val engineMode: EngineMode = EngineMode.LOCAL_FIRST,
    /**
     * 各種用法指定的模型：「用法.項目」（見 [ModePlan.key]）→ 模型清單的 id。
     * 沒有寫在這裡的就是「自動」：照那種用法偏好的順序，用已經下載的裡面最適合的。
     */
    val modeModels: Map<String, String> = emptyMap(),
    /**
     * 記憶體裡同時留幾個翻譯模型（各種用法的模型不同時，留著就不用每次切換都重新載入）。
     * 0 = 依手機的記憶體自動決定；1 = 只留一個（舊版的行為）。
     */
    val llmKeepLoaded: Int = 0,
    /** 換模型時在背景載入，載入期間先用手上已經載入的模型翻（關掉就是舊版的行為：等載完才翻）。 */
    val llmBackgroundLoad: Boolean = true,
    val llmThreads: Int = 6,
    val llmContext: Int = 4096,
    /** 本地模型同時翻幾句（連續批次）。一次只算一句時大部分時間花在讀記憶體，幾句一起算總速度快很多。 */
    val llmParallel: Int = 4,
    /** 實驗性：把本地翻譯模型放到 GPU（Adreno，OpenCL）上跑。 */
    val llmGpu: Boolean = false,
    /**
     * 各種用法的翻譯模型在哪裡算（用法名稱 → NPU／CPU）。沒有寫在這裡的就照建議組合（[tw.jptranslator.models.Recommended.llmDevice]），
     * NPU 載入失敗時自動改用 CPU。
     */
    val modeDevices: Map<String, LlmDevice> = emptyMap(),
    /** SenseVoice NPU／GPU 版的執行位置。 */
    val asrAccel: AsrAccel = AsrAccel.AUTO,
    val asrThreads: Int = 4,
    /** 對話、字幕：停頓一下就先開始辨識和翻譯，真的說完時直接用；接著說就丟掉。 */
    val earlyTranslate: Boolean = true,

    /** 文字辨識（PP-OCRv6 漫畫版）放到 NPU 上算（見 NpuOcr）。 */
    val ocrNpu: Boolean = true,
    /** CPU 翻譯時告訴系統「正在趕工」（Android 的效能提示），不要太早降頻。 */
    val perfHint: Boolean = true,
    /** 等 NPU 回覆時空轉：可能快一點，但每次翻譯都多佔滿一顆核心。 */
    val npuBusyWait: Boolean = false,
    /** 實驗：相機、螢幕翻過的句子存在手機裡，下次直接用（見 TranslationStore）。 */
    val rememberTranslations: Boolean = false,
    /** 中文譯文一律轉成台灣正體字與台灣用語（OpenCC s2twp） */
    val forceTaiwanChinese: Boolean = true,

    /** 雲端備援用哪一家服務 */
    val cloudProvider: CloudProvider = CloudProvider.ANTHROPIC,
    /** 各家服務的 API Key（切換服務時不會弄丟） */
    val cloudKeys: Map<CloudProvider, String> = emptyMap(),
    /** 各家服務選用的模型（沒選就用推薦清單的第一個） */
    val cloudModels: Map<CloudProvider, String> = emptyMap(),
    /** 「自訂」服務的 API 網址 */
    val cloudCustomBaseUrl: String = "",

    /** 雲端語音辨識（OpenAI 相容的 /audio/transcriptions），只在本地辨識模型不能用時使用 */
    val cloudAsrEnabled: Boolean = false,
    val cloudAsrBaseUrl: String = "https://api.openai.com/v1",
    val cloudAsrApiKey: String = "",
    val cloudAsrModel: String = "gpt-transcribe",

    val autoSpeak: Boolean = true,
    val speechRate: Float = 1.0f,

    val subtitleFontSp: Int = 22,
    val subtitleShowOriginal: Boolean = true,
    val subtitleOpacity: Float = 0.75f,
    /** 字幕的聲音來源用麥克風（false＝手機播放的聲音） */
    val subtitleUseMic: Boolean = false,
    /** 字幕自動判斷中日文（false＝只有日文） */
    val subtitleAutoLang: Boolean = false,
    /** 已經把「螢幕翻譯」「影音字幕」加到快速設定面板（加了就不再顯示提示） */
    val screenTileAdded: Boolean = false,
    val subtitleTileAdded: Boolean = false,

    /**
     * 相機翻譯的方式：false = 即時（畫面上的文字自動翻譯），
     * true = 按住按鈕才暫停畫面並翻譯，放開就回到即時畫面。
     */
    val holdToTranslate: Boolean = false,
    /** 螢幕翻譯的方式。 */
    val screenMode: ScreenMode = ScreenMode.LIVE,
    /** 螢幕翻譯浮動按鈕的大小、靠邊時吃進螢幕邊多少、靠邊時要不要畫底座。 */
    val bubbleSize: BubbleSize = BubbleSize.MEDIUM,
    val bubbleTuck: BubbleTuck = BubbleTuck.SOME,
    val bubbleHolder: Boolean = false,
    val bubblePull: BubblePull = BubblePull.MEDIUM,
    /** 拖曳浮動按鈕時顯示文字提示（「放開打開選單」、✕ 下面的「結束」）。 */
    val bubbleHints: Boolean = true,
    /** 手機變熱、即時翻譯放慢或暫停時跳提醒（可以一鍵結束翻譯）。 */
    val heatReminder: Boolean = true,
    /** 直排文字（漫畫對話框）緊鄰的欄合併成一句再翻。 */
    val mergeVertical: Boolean = true,

    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** 介面的顏色跟隨系統（Material You，從桌布取色）；關掉用 App 自己的配色。 */
    val dynamicColor: Boolean = false,
    /** 上次停留的分頁，下次打開 App 直接回到這裡 */
    val lastTab: String = "text",
    /** 第一次使用的導引走完了（或跳過了）。 */
    val onboardingDone: Boolean = false,
    /** 從 1.x 升級上來的人看過「2.0 有什麼不一樣」了。 */
    val whatsNewSeen: Boolean = true,
    /** 哪些功能的「下載建議的模型」提示被關掉了（[UseCase] 的名稱）。 */
    val setupHintsOff: Set<String> = emptySet(),
) {
    /** [useCase] 的 [slot] 指定的模型 id；null 是自動。 */
    fun pinned(useCase: UseCase, slot: ModelSlot): String? = modeModels[ModePlan.key(useCase, slot)]

    /** 指定（[id] 給 null 是改回自動）。 */
    fun withPinned(useCase: UseCase, slot: ModelSlot, id: String?): Settings {
        val key = ModePlan.key(useCase, slot)
        return copy(modeModels = if (id == null) modeModels - key else modeModels + (key to id))
    }

    /** [useCase] 指定的翻譯執行位置；null 是照建議組合。 */
    fun pinnedDevice(useCase: UseCase): LlmDevice? = modeDevices[useCase.name]

    fun withDevice(useCase: UseCase, device: LlmDevice?): Settings =
        copy(modeDevices = if (device == null) modeDevices - useCase.name else modeDevices + (useCase.name to device))

    /** 全部改回建議組合（模型、執行位置都不指定）。 */
    fun resetToRecommended(): Settings = copy(modeModels = emptyMap(), modeDevices = emptyMap())

    fun cloudKey(p: CloudProvider = cloudProvider): String = cloudKeys[p].orEmpty()

    fun cloudModelId(p: CloudProvider = cloudProvider): String =
        cloudModels[p]?.takeIf { it.isNotBlank() } ?: p.models.firstOrNull()?.id.orEmpty()

    fun cloudBaseUrl(p: CloudProvider = cloudProvider): String =
        if (p == CloudProvider.CUSTOM) cloudCustomBaseUrl.trim() else p.baseUrl

    /** 目前選的雲端服務已經可以用（有金鑰、網址與模型） */
    val cloudReady: Boolean
        get() = (cloudKey().isNotBlank() || cloudProvider.keyOptional) &&
            cloudBaseUrl().isNotBlank() && cloudModelId().isNotBlank()

    /** 雲端語音辨識的金鑰：沒有另外填時，網址和某家翻譯服務相同就共用那把（例如 OpenAI、Groq） */
    val cloudAsrKey: String
        get() = cloudAsrApiKey.trim().ifBlank {
            val url = cloudAsrBaseUrl.trim().trimEnd('/')
            CloudProvider.entries
                .firstOrNull { it.baseUrl.isNotBlank() && it.baseUrl.trimEnd('/') == url }
                ?.let { cloudKey(it) }
                .orEmpty()
        }

    /** 顯示用的名稱，例如「Gemini・Gemini 2.5 Flash」 */
    val cloudLabel: String
        get() {
            val id = cloudModelId()
            return "${cloudProvider.shortName}・${cloudProvider.option(id)?.label ?: id}"
        }
}

/** 設定存在 App 私有的 SharedPreferences（只有這支手機、這個 App 讀得到）。 */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<Settings> = _state.asStateFlow()
    val current: Settings get() = _state.value

    /**
     * 這次安裝專屬的隨機代碼。快速設定方塊、桌面捷徑的 Intent 會帶著它，
     * 主畫面看到正確的代碼才會「打開就直接開始」；其他 App 送來的 Intent 不知道代碼，只能打開分頁。
     */
    val launchToken: String = prefs.getString("launchToken", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("launchToken", it).apply() }

    /** 等還沒寫進磁碟的設定寫完（App 要自己重新開啟之前）。 */
    fun flush() {
        prefs.edit().commit()
    }

    fun update(transform: (Settings) -> Settings) {
        val next = transform(_state.value)
        _state.value = next
        save(next)
    }

    private fun load(): Settings {
        val d = Settings()
        val upgraded = prefs.contains("engineMode")
        return Settings(
            engineMode = prefs.getString("engineMode", null)
                ?.let { runCatching { EngineMode.valueOf(it) }.getOrNull() } ?: d.engineMode,
            modeModels = loadModeModels(),
            llmKeepLoaded = prefs.getInt("llmKeepLoaded", d.llmKeepLoaded),
            llmBackgroundLoad = prefs.getBoolean("llmBackgroundLoad", d.llmBackgroundLoad),
            llmThreads = prefs.getInt("llmThreads", d.llmThreads),
            llmContext = prefs.getInt("llmContext", d.llmContext),
            llmParallel = prefs.getInt("llmParallel", d.llmParallel),
            llmGpu = prefs.getBoolean("llmGpu", d.llmGpu),
            modeDevices = UseCase.entries.mapNotNull { u ->
                prefs.getString("device.${u.name}", null)?.let { v -> LlmDevice.entries.firstOrNull { it.name == v } }?.let { u.name to it }
            }.toMap(),
            asrAccel = prefs.getString("asrAccel", null)?.let { v -> AsrAccel.entries.firstOrNull { it.name == v } } ?: d.asrAccel,
            asrThreads = prefs.getInt("asrThreads", d.asrThreads),
            forceTaiwanChinese = prefs.getBoolean("forceTaiwanChinese", d.forceTaiwanChinese),
            cloudProvider = CloudProvider.fromName(prefs.getString("cloudProvider", null)),
            cloudKeys = CloudProvider.entries.associateWith { p ->
                prefs.getString("cloudKey_${p.name}", null)
                    // 舊版只有 Claude 一家，金鑰存在 claudeApiKey
                    ?: if (p == CloudProvider.ANTHROPIC) prefs.getString("claudeApiKey", "")!! else ""
            }.filterValues { it.isNotBlank() },
            cloudModels = CloudProvider.entries.associateWith { p ->
                prefs.getString("cloudModel_${p.name}", null)
                    ?: if (p == CloudProvider.ANTHROPIC) prefs.getString("cloudModel", "")!! else ""
            }.filterValues { it.isNotBlank() },
            cloudCustomBaseUrl = prefs.getString("cloudCustomBaseUrl", "")!!,
            cloudAsrEnabled = prefs.getBoolean("cloudAsrEnabled", d.cloudAsrEnabled),
            cloudAsrBaseUrl = prefs.getString("cloudAsrBaseUrl", d.cloudAsrBaseUrl)!!,
            cloudAsrApiKey = prefs.getString("cloudAsrApiKey", "")!!,
            cloudAsrModel = prefs.getString("cloudAsrModel", d.cloudAsrModel)!!,
            autoSpeak = prefs.getBoolean("autoSpeak", d.autoSpeak),
            speechRate = prefs.getFloat("speechRate", d.speechRate),
            subtitleFontSp = prefs.getInt("subtitleFontSp", d.subtitleFontSp),
            subtitleShowOriginal = prefs.getBoolean("subtitleShowOriginal", d.subtitleShowOriginal),
            subtitleOpacity = prefs.getFloat("subtitleOpacity", d.subtitleOpacity),
            subtitleUseMic = prefs.getBoolean("subtitleUseMic", d.subtitleUseMic),
            subtitleAutoLang = prefs.getBoolean("subtitleAutoLang", d.subtitleAutoLang),
            screenTileAdded = prefs.getBoolean("screenTileAdded", d.screenTileAdded),
            subtitleTileAdded = prefs.getBoolean("subtitleTileAdded", d.subtitleTileAdded),
            holdToTranslate = prefs.getBoolean("holdToTranslate", d.holdToTranslate),
            // 舊版相機和螢幕共用 holdToTranslate：第一次照它決定
            screenMode = prefs.getString("screenMode", null)
                ?.let { runCatching { ScreenMode.valueOf(it) }.getOrNull() }
                ?: if (prefs.getBoolean("holdToTranslate", false)) ScreenMode.HOLD else d.screenMode,
            bubbleSize = prefs.getString("bubbleSize", null)
                ?.let { runCatching { BubbleSize.valueOf(it) }.getOrNull() } ?: d.bubbleSize,
            bubbleTuck = prefs.getString("bubbleTuck", null)
                ?.let { runCatching { BubbleTuck.valueOf(it) }.getOrNull() } ?: d.bubbleTuck,
            bubbleHolder = prefs.getBoolean("bubbleHolder", d.bubbleHolder),
            bubbleHints = prefs.getBoolean("bubbleHints", d.bubbleHints),
            heatReminder = prefs.getBoolean("heatReminder", d.heatReminder),
            earlyTranslate = prefs.getBoolean("earlyTranslate", d.earlyTranslate),
            ocrNpu = prefs.getBoolean("ocrNpu", d.ocrNpu),
            perfHint = prefs.getBoolean("perfHint", d.perfHint),
            npuBusyWait = prefs.getBoolean("npuBusyWait", d.npuBusyWait),
            rememberTranslations = prefs.getBoolean("rememberTranslations", d.rememberTranslations),
            bubblePull = prefs.getString("bubblePull", null)
                ?.let { runCatching { BubblePull.valueOf(it) }.getOrNull() } ?: d.bubblePull,
            mergeVertical = prefs.getBoolean("mergeVertical", d.mergeVertical),
            themeMode = prefs.getString("themeMode", null)
                ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.themeMode,
            dynamicColor = prefs.getBoolean("dynamicColor", d.dynamicColor),
            lastTab = prefs.getString("lastTab", d.lastTab)!!,
            // 從 1.x 升級上來的（已經存過設定）：不用走第一次使用的導引，改成看一次「2.0 有什麼不一樣」
            onboardingDone = prefs.getBoolean("onboardingDone", upgraded),
            whatsNewSeen = prefs.getBoolean("whatsNewSeen", !upgraded),
            setupHintsOff = prefs.getStringSet("setupHintsOff", null)?.toSet() ?: d.setupHintsOff,
        )
    }

    /**
     * 各種用法指定的模型。第一次從舊版（整個 App 共用一個模型）升級上來時搬一次：
     * 舊版選的如果是自己匯入的模型，就替每種用法都指定它（「自動」不會挑自己匯入的模型）；
     * 選的是內建的模型就不搬，全部改成自動——新版會替每種用法各挑最適合的。
     */
    private fun loadModeModels(): Map<String, String> {
        val out = HashMap<String, String>()
        for (u in UseCase.entries) {
            for (slot in ModePlan.slots(u)) {
                val key = ModePlan.key(u, slot)
                prefs.getString("mode.$key", null)?.takeIf { it.isNotBlank() }?.let { out[key] = it }
            }
        }
        if (!prefs.getBoolean("modeModelsMigrated", false)) {
            val old = prefs.getString("llmModelId", null)
            if (old != null && ModelCatalog.builtIn.none { it.id == old }) {
                for (u in UseCase.entries) out.putIfAbsent(ModePlan.key(u, ModelSlot.LLM), old)
            }
        }
        return out
    }

    private fun save(s: Settings) {
        val e = prefs.edit()
        for (u in UseCase.entries) {
            for (slot in ModePlan.slots(u)) {
                val key = ModePlan.key(u, slot)
                val id = s.modeModels[key]
                if (id == null) e.remove("mode.$key") else e.putString("mode.$key", id)
            }
        }
        // 舊版的「整個 App 共用一個模型」已經搬過了（見 loadModeModels）
        e.putBoolean("modeModelsMigrated", true)
            .remove("llmModelId").remove("asrJaModelId").remove("asrZhModelId").remove("ocrModelId")
        for (u in UseCase.entries) {
            val d = s.modeDevices[u.name]
            if (d == null) e.remove("device.${u.name}") else e.putString("device.${u.name}", d.name)
        }
        for (p in CloudProvider.entries) {
            e.putString("cloudKey_${p.name}", s.cloudKeys[p].orEmpty())
            e.putString("cloudModel_${p.name}", s.cloudModels[p].orEmpty())
        }
        e.remove("claudeApiKey").remove("cloudModel")
        e
            .putString("engineMode", s.engineMode.name)
            .putInt("llmKeepLoaded", s.llmKeepLoaded)
            .putBoolean("llmBackgroundLoad", s.llmBackgroundLoad)
            .putInt("llmThreads", s.llmThreads)
            .putInt("llmContext", s.llmContext)
            .putInt("llmParallel", s.llmParallel)
            .putBoolean("llmGpu", s.llmGpu)
            .remove("llmDevice")
            .putString("asrAccel", s.asrAccel.name)
            .putInt("asrThreads", s.asrThreads)
            .putBoolean("forceTaiwanChinese", s.forceTaiwanChinese)
            .putString("cloudProvider", s.cloudProvider.name)
            .putString("cloudCustomBaseUrl", s.cloudCustomBaseUrl)
            .putBoolean("cloudAsrEnabled", s.cloudAsrEnabled)
            .putString("cloudAsrBaseUrl", s.cloudAsrBaseUrl)
            .putString("cloudAsrApiKey", s.cloudAsrApiKey)
            .putString("cloudAsrModel", s.cloudAsrModel)
            .putBoolean("autoSpeak", s.autoSpeak)
            .putFloat("speechRate", s.speechRate)
            .putInt("subtitleFontSp", s.subtitleFontSp)
            .putBoolean("subtitleShowOriginal", s.subtitleShowOriginal)
            .putFloat("subtitleOpacity", s.subtitleOpacity)
            .putBoolean("subtitleUseMic", s.subtitleUseMic)
            .putBoolean("subtitleAutoLang", s.subtitleAutoLang)
            .putBoolean("screenTileAdded", s.screenTileAdded)
            .putBoolean("subtitleTileAdded", s.subtitleTileAdded)
            .putBoolean("holdToTranslate", s.holdToTranslate)
            .putString("screenMode", s.screenMode.name)
            .putString("bubbleSize", s.bubbleSize.name)
            .putString("bubbleTuck", s.bubbleTuck.name)
            .putBoolean("bubbleHolder", s.bubbleHolder)
            .putBoolean("bubbleHints", s.bubbleHints)
            .putBoolean("heatReminder", s.heatReminder)
            .putBoolean("earlyTranslate", s.earlyTranslate)
            .putBoolean("ocrNpu", s.ocrNpu)
            .putBoolean("perfHint", s.perfHint)
            .putBoolean("npuBusyWait", s.npuBusyWait)
            .putBoolean("rememberTranslations", s.rememberTranslations)
            .putString("bubblePull", s.bubblePull.name)
            .putBoolean("mergeVertical", s.mergeVertical)
            .putString("themeMode", s.themeMode.name)
            .remove("style")
            .putBoolean("dynamicColor", s.dynamicColor)
            .putString("lastTab", s.lastTab)
            .putBoolean("onboardingDone", s.onboardingDone)
            .putBoolean("whatsNewSeen", s.whatsNewSeen)
            .putStringSet("setupHintsOff", s.setupHintsOff)
            .apply()
    }
}
