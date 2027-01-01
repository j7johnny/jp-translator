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
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 網址是哪一台伺服器（協定、主機、連接埠）；不是完整的網址是空的。金鑰照這個認，後面的路徑改了沒關係。 */
fun originOf(url: String): String = url.trim().toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }.orEmpty()

/** 翻譯引擎的使用順序。 */
enum class EngineMode(val label: String, val description: String) {
    LOCAL_ONLY("只用本機", "不會自動用雲端；自己按「雲端精翻」、選雲端重翻或測試連線時才會送出"),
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

/** 浮動按鈕靠邊時，圓圈藏到螢幕邊外面多少。 */
enum class BubbleTuck(val label: String) {
    NONE("完整顯示"),
    SOME("藏一點"),
    MORE("藏多一點"),
}

/**
 * 組合：一次決定所有功能用哪一組模型，不用認識模型名稱。以記憶體 12 GB 的手機為基準，
 * 每一種實際對應哪些模型在 [tw.jptranslator.models.Recommended.model]。
 */
enum class ModelPack(val label: String, val blurb: String, val fit: String) {
    LIGHT("輕量", "最快、最省空間；長句翻得比較直", "空間不多、想要最快"),
    STANDARD("標準", "速度和品質最均衡，日文中文雙向", "一般使用"),
    MANGA("漫畫・動漫", "日文翻中文專用：漫畫、遊戲、動畫的口語台詞翻得最自然；比較慢", "看漫畫、玩遊戲、追動畫"),
}

/** 「翻譯」頁的方向。 */
enum class TextDirection(val label: String) {
    AUTO("自動判斷"),
    JA_ZH("日文 → 中文"),
    ZH_JA("中文 → 日文"),
}

/** 相機、螢幕、即時字幕翻過的句子要不要記、記多久（見 tw.jptranslator.engine.translate.TranslationMemory）。 */
enum class MemoryMode(val label: String, val blurb: String) {
    OFF("不紀錄", "每次都重新翻譯。字離開畫面就忘記"),
    SESSION("只在這一次使用", "同樣的字不用再翻；停止或離開就清空"),
    KEEP("跨次保留", "存在這支手機裡，下次看到同樣的字直接用"),
}

/** NPU 檢測的結果（「設定 → NPU 加速」）。 */
enum class NpuCheckState(val label: String) {
    NONE("還沒檢測"),
    PASSED("可以用，而且比較快"),
    SLOWER("可以用，但沒有比較快"),
    PARTIAL("只有一部分通過"),
    UNSUPPORTED("這支手機不支援"),
    FAILED("檢測沒有通過"),
    INTERRUPTED("檢測中 App 被關掉"),
    ;

    /** 通過到可以打開開關的程度。 */
    val usable: Boolean get() = this == PASSED || this == SLOWER || this == PARTIAL
}

/** 用本機翻譯過這麼多次、還沒做過 NPU 檢測，就在「更多」上方提醒一次（漫畫・動漫組合早一點）。 */
const val NPU_NUDGE_AFTER = 20
const val NPU_NUDGE_AFTER_MANGA = 5

/** 介面的深淺色。 */
enum class ThemeMode(val label: String) {
    SYSTEM("跟隨系統"),
    LIGHT("淺色"),
    DARK("深色"),
}

/**
 * App 裡面的樣子（「換個包裝」）。原味是 Material 3；其他的配色、花紋、標題字體不同，按鈕的位置和功能都一樣。
 * [hasDark]：有沒有深色版；沒有的，手機切到深色時也維持淺色。
 */
enum class UiSkin(val label: String, val note: String, val hasDark: Boolean) {
    PLAIN("原味", "原本的樣子，乾淨耐看。", true),
    MANGA("漫畫", "墨線、網點、對話框。", true),
    AIZOME("藍染", "暖簾、青海波、白色縫線。", false),
    SUMI("水墨", "宣紙和毛筆字的樣子。", true),
    TILE("花磚", "老屋的磁磚和鐵窗花。", false),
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
    /** 本機模型同時翻幾句（連續批次）。一次只算一句時大部分時間花在讀記憶體，幾句一起算總速度快很多。 */
    val llmParallel: Int = 4,
    /** 實驗性：把本機翻譯模型放到 GPU（Adreno，OpenCL）上跑。 */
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

    /** 文字辨識（PP-OCRv6 漫畫版）也放到 NPU 上算（見 NpuOcr）；[npuEnabled] 開著才有用。專業模式的選項，預設關。 */
    val ocrNpu: Boolean = false,
    /** CPU 翻譯時告訴系統「正在趕工」（Android 的效能提示），不要太早降頻。 */
    val perfHint: Boolean = true,
    /** 等 NPU 回覆時空轉：可能快一點，但每次翻譯都多佔滿一顆核心。 */
    val npuBusyWait: Boolean = false,
    /** 相機、螢幕、即時字幕翻過的句子要不要記。 */
    val memoryMode: MemoryMode = MemoryMode.SESSION,
    /** 離開 App 之後多久整個收掉，見 [LeaveWatch]。 */
    val leaveMode: LeaveMode = LeaveMode.MINUTE,
    /**
     * 相機、螢幕翻譯疊在畫面上的譯文（百分比，見 engine/vision/OverlayStyle）：
     * 背景模糊到多遠、模糊完再疊多少底色（100 是整塊純色）。
     * （1.9.9 以前是 overlayFog、overlayOpacity，意思不一樣，不沿用。）
     */
    val overlayBlur: Int = 60,
    val overlayTint: Int = 40,
    /** 螢幕即時翻譯完全蓋住原文（淺色的底會變暗）；關著時底色和相機一樣，會隱約透出一點原文。 */
    val overlayCover: Boolean = false,
    /** 中文譯文一律轉成台灣正體字與台灣用語（OpenCC s2twp） */
    val forceTaiwanChinese: Boolean = true,

    /** 雲端備援用哪一家服務 */
    val cloudProvider: CloudProvider = CloudProvider.ANTHROPIC,
    /** 各家服務的 API 金鑰（切換服務時不會弄丟） */
    val cloudKeys: Map<CloudProvider, String> = emptyMap(),
    /** 各家服務選用的模型（沒選就用推薦清單的第一個） */
    val cloudModels: Map<CloudProvider, String> = emptyMap(),
    /** 「自訂」服務的 API 網址 */
    val cloudCustomBaseUrl: String = "",

    /** 雲端語音辨識（OpenAI 相容的 /audio/transcriptions），只在本機辨識模型不能用時使用 */
    val cloudAsrEnabled: Boolean = false,
    val cloudAsrBaseUrl: String = "https://api.openai.com/v1",
    val cloudAsrApiKey: String = "",
    /** [cloudAsrApiKey] 是替哪個網址填的（[originOf]）：網址換成別的就不能把它送過去。 */
    val cloudAsrKeyFor: String = "",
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
    /** 手機多熱才放慢、停下來；[HeatMode.CUSTOM] 時照 [heatCustom]。實際生效的看 [heatLimits]。 */
    val heatMode: HeatMode = HeatMode.STANDARD,
    val heatCustom: HeatLimits = HeatLimits.STANDARD,
    /** NPU 的供電模式：影片轉字幕、即時翻譯（螢幕、相機、對話、字幕）各選一個；即時翻譯的 null 是照溫度自動。實際生效的看 [npuPower]。 */
    val npuPowerVideo: NpuPower = NpuPower.VIDEO,
    val npuPowerLive: NpuPower? = null,
    /** 直排文字（漫畫對話框）緊鄰的欄合併成一句再翻。 */
    val mergeVertical: Boolean = true,

    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** App 裡面的包裝；不是原味時，配色用包裝自己的（[dynamicColor] 不作用）。 */
    val skin: UiSkin = UiSkin.PLAIN,
    /** 介面的顏色跟隨系統（Material You，從桌布取色）；關掉用 App 自己的配色。 */
    val dynamicColor: Boolean = false,
    /**
     * 專業模式：顯示模型名稱、引擎晶片、每個功能各自指定模型，以及找問題用的資訊。只決定看不看得到，不改變行為
     * （關掉之後，之前指定過的模型照樣生效）。預設關：一般使用只要選組合（[pack]）。
     */
    val proMode: Boolean = false,
    /** 專業模式時在各頁顯示除錯資訊（模型、運算位置、每一步的時間）。 */
    val debugOverlay: Boolean = true,
    /** 紀錄檔連原文和譯文一起記（預設只記長度）。 */
    val logText: Boolean = false,
    /** 螢幕翻譯：在別的 App 上面也顯示除錯資訊那一行。 */
    val screenDebugLine: Boolean = false,
    /** 即時字幕：浮動字幕上也顯示除錯資訊那一行。 */
    val subtitleDebugLine: Boolean = false,
    /** 組合：沒有另外指定模型的功能照這個挑。 */
    val pack: ModelPack = ModelPack.STANDARD,
    /**
     * NPU 加速的總開關。預設關：所有翻譯、文字辨識都在 CPU 上算，每支手機都能用。
     * 要先在「設定 → NPU 加速」做過檢測（[npuCheck] 通過）才開得起來。
     */
    val npuEnabled: Boolean = false,
    val npuCheck: NpuCheckState = NpuCheckState.NONE,
    /** 檢測裡「看圖」那一項沒過：相機、螢幕不用 NPU。 */
    val npuVisionOk: Boolean = true,
    /** 檢測裡「聽聲音」那一項沒過：翻譯頁、字幕、影片不用 NPU。 */
    val npuSpeechOk: Boolean = true,
    /** 上次檢測的結果（給畫面用的 JSON，見 tw.jptranslator.engine.npu.NpuCheckReport；沒做過是空的）。 */
    val npuCheckReport: String = "",
    /** 「到設定檢測 NPU」的提醒已經關掉。 */
    val npuNudgeOff: Boolean = false,
    /** 用本機模型翻了幾次（只數到夠顯示 NPU 的提醒為止）。 */
    val localTranslations: Int = 0,
    /** 「翻譯」頁的方向。 */
    val textDirection: TextDirection = TextDirection.AUTO,
    /** 「語音輸入還是 Beta」的說明已經看過。 */
    val speechBetaSeen: Boolean = false,
    /** 上次停留的分頁，下次打開 App 直接回到這裡 */
    val lastTab: String = "translate",
    /** 第一次使用的導引走完了（或跳過了）。 */
    val onboardingDone: Boolean = false,
    /** 從 1.x 升級上來的人看過「2.0 有什麼不一樣」了。 */
    val whatsNewSeen: Boolean = true,
    /** 哪些功能的「下載建議的模型」提示被關掉了（[UseCase] 的名稱）。 */
    val setupHintsOff: Set<String> = emptySet(),
) {
    /** 現在要不要顯示找問題用的資訊（簡易模式一律不顯示）。 */
    val showDebug: Boolean get() = proMode && debugOverlay

    /** 現在生效的溫度界線。自訂的只在專業模式有用：簡易模式看不到那些數字，照標準。 */
    val heatLimits: HeatLimits get() = when (heatMode) {
        HeatMode.STANDARD -> HeatLimits.STANDARD
        HeatMode.RELAXED -> HeatLimits.RELAXED
        HeatMode.CUSTOM -> if (proMode) heatCustom else HeatLimits.STANDARD
    }

    /** 即時翻譯的 NPU 供電照溫度自動（簡易模式一律是）。 */
    val npuPowerAuto: Boolean get() = !proMode || npuPowerLive == null

    /** 現在生效的 NPU 供電模式；[warm]：手機偏熱。自己選的只在專業模式有用：簡易模式看不到這個選項，一律照建議。 */
    fun npuPower(video: Boolean, warm: Boolean): NpuPower = when {
        video -> if (proMode) npuPowerVideo else NpuPower.VIDEO
        else -> npuPowerLive.takeIf { !npuPowerAuto } ?: NpuPower.live(warm)
    }

    /** [useCase] 的翻譯可不可以放 NPU（總開關開著，而且檢測裡對應的那一項沒有失敗）。 */
    fun npuAllowed(useCase: UseCase): Boolean = npuEnabled && npuCheck.usable && when (useCase) {
        UseCase.CAMERA, UseCase.SCREEN -> npuVisionOk
        UseCase.CONVERSATION, UseCase.LIVE_SUBTITLE, UseCase.VIDEO_SUBTITLE -> npuSpeechOk
    }

    /** [useCase] 的 [slot] 指定的模型 id；null 是自動。 */
    /**
     * 要不要在「更多」上方提醒去做 NPU 檢測：[maybeSupported]（手機可能支援）、還沒檢測過、沒關掉提醒，
     * 而且已經用本機翻譯過一陣子（漫畫・動漫組合在 CPU 上最吃力，早一點提醒）。
     */
    fun npuNudge(maybeSupported: Boolean): Boolean =
        maybeSupported && !npuNudgeOff && npuCheck == NpuCheckState.NONE &&
            localTranslations >= if (pack == ModelPack.MANGA) NPU_NUDGE_AFTER_MANGA else NPU_NUDGE_AFTER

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
    val cloudReady: Boolean get() = cloudReady(cloudProvider)

    /** [p] 這一家設定齊了沒（不一定是正在用的那一家）。 */
    fun cloudReady(p: CloudProvider): Boolean =
        (cloudKey(p).isNotBlank() || p.keyOptional) && cloudBaseUrl(p).isNotBlank() && cloudModelId(p).isNotBlank()

    /** 現在可以把聲音送給雲端辨識：開關開著、有網址，而且不是「只用本機」（那時不會自動送任何東西出去；使用者自己按的雲端精翻、雲端重翻不算）。 */
    val cloudAsrUsable: Boolean
        get() = cloudAsrEnabled && cloudAsrBaseUrl.isNotBlank() && engineMode != EngineMode.LOCAL_ONLY

    /** 另外填的語音辨識金鑰。只給當初填的那個網址用；網址換成別家時是空的（改回來就恢復）。 */
    val cloudAsrOwnKey: String
        get() = if (cloudAsrKeyFor.isNotEmpty() && cloudAsrKeyFor == originOf(cloudAsrBaseUrl)) cloudAsrApiKey.trim() else ""

    /** 填了語音辨識的金鑰：記下是替哪一台伺服器填的（[server]：填的當下畫面上那一台，見 [originOf]）。網址還沒填好就不收。 */
    fun withAsrKey(key: String, server: String = originOf(cloudAsrBaseUrl)): Settings =
        if (server.isEmpty()) this else copy(cloudAsrApiKey = key, cloudAsrKeyFor = if (key.isBlank()) "" else server)

    /** 雲端語音辨識的金鑰：沒有另外填時，網址和某家翻譯服務相同就共用那把（例如 OpenAI、Groq） */
    val cloudAsrKey: String
        get() = cloudAsrOwnKey.ifBlank {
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

    private val _state = MutableStateFlow(load().also { Recommended.pack = it.pack })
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

    @Synchronized
    fun update(transform: (Settings) -> Settings) {
        val next = transform(_state.value)
        Recommended.pack = next.pack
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
            // 以前沒有記：當作是替現在的網址填的
            cloudAsrKeyFor = prefs.getString("cloudAsrKeyFor", null)
                ?: if (prefs.getString("cloudAsrApiKey", "")!!.isBlank()) "" else originOf(prefs.getString("cloudAsrBaseUrl", d.cloudAsrBaseUrl)!!),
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
            leaveMode = prefs.getString("leaveMode", null)?.let { v -> LeaveMode.entries.firstOrNull { it.name == v } } ?: d.leaveMode,
            heatMode = prefs.getString("heatMode", null)?.let { v -> HeatMode.entries.firstOrNull { it.name == v } } ?: d.heatMode,
            npuPowerVideo = NpuPower.entries.firstOrNull { it.name == prefs.getString("npuPowerVideo", null) } ?: d.npuPowerVideo,
            npuPowerLive = NpuPower.entries.firstOrNull { it.name == prefs.getString("npuPowerLiveMode", null) },
            heatCustom = d.heatCustom.let { h ->
                HeatLimits(
                    prefs.getFloat("heat.SLOW", h.slow), prefs.getFloat("heat.HALF", h.half),
                    prefs.getFloat("heat.STOP", h.stop), prefs.getFloat("heat.RESUME", h.resume),
                    prefs.getFloat("heat.LIVE_SLOW", h.liveSlow), prefs.getFloat("heat.LIVE_PAUSE", h.livePause),
                ).tidy()
            },
            earlyTranslate = prefs.getBoolean("earlyTranslate", d.earlyTranslate),
            ocrNpu = prefs.getBoolean("ocrOnNpu", d.ocrNpu),
            perfHint = prefs.getBoolean("perfHint", d.perfHint),
            npuBusyWait = prefs.getBoolean("npuBusyWait", d.npuBusyWait),
            // 1.x 的實驗功能「記住翻過的句子」開著的人：改成跨次保留
            memoryMode = prefs.getString("memoryMode", null)?.let { v -> MemoryMode.entries.firstOrNull { it.name == v } }
                ?: if (prefs.getBoolean("rememberTranslations", false)) MemoryMode.KEEP else d.memoryMode,
            overlayBlur = prefs.getInt("overlayBlur", d.overlayBlur).coerceIn(0, 100),
            overlayTint = prefs.getInt("overlayTint", d.overlayTint).coerceIn(0, 100),
            overlayCover = prefs.getBoolean("overlayCover", d.overlayCover),
            bubblePull = prefs.getString("bubblePull", null)
                ?.let { runCatching { BubblePull.valueOf(it) }.getOrNull() } ?: d.bubblePull,
            mergeVertical = prefs.getBoolean("mergeVertical", d.mergeVertical),
            themeMode = prefs.getString("themeMode", null)
                ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.themeMode,
            skin = prefs.getString("skin", null)
                ?.let { runCatching { UiSkin.valueOf(it) }.getOrNull() } ?: d.skin,
            dynamicColor = prefs.getBoolean("dynamicColor", d.dynamicColor),
            proMode = prefs.getBoolean("proMode", d.proMode),
            debugOverlay = prefs.getBoolean("debugOverlay", d.debugOverlay),
            logText = prefs.getBoolean("logText", d.logText),
            screenDebugLine = prefs.getBoolean("screenDebugLine", d.screenDebugLine),
            subtitleDebugLine = prefs.getBoolean("subtitleDebugLine", d.subtitleDebugLine),
            pack = prefs.getString("pack", null)?.let { v -> ModelPack.entries.firstOrNull { it.name == v } } ?: d.pack,
            npuEnabled = prefs.getBoolean("npuEnabled", d.npuEnabled),
            npuCheck = prefs.getString("npuCheck", null)?.let { v -> NpuCheckState.entries.firstOrNull { it.name == v } } ?: d.npuCheck,
            npuVisionOk = prefs.getBoolean("npuVisionOk", d.npuVisionOk),
            npuSpeechOk = prefs.getBoolean("npuSpeechOk", d.npuSpeechOk),
            npuCheckReport = prefs.getString("npuCheckReport", d.npuCheckReport)!!,
            npuNudgeOff = prefs.getBoolean("npuNudgeOff", d.npuNudgeOff),
            localTranslations = prefs.getInt("localTranslations", d.localTranslations),
            textDirection = prefs.getString("textDirection", null)?.let { v -> TextDirection.entries.firstOrNull { it.name == v } } ?: d.textDirection,
            speechBetaSeen = prefs.getBoolean("speechBetaSeen", d.speechBetaSeen),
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
            .putString("cloudAsrKeyFor", s.cloudAsrKeyFor)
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
            .putString("heatMode", s.heatMode.name)
            .putString("leaveMode", s.leaveMode.name)
            .putString("npuPowerVideo", s.npuPowerVideo.name)
            // 換了名字：preview8-beta3 沒有「自動」，沒動過的人也存成「全速」
            .putString("npuPowerLiveMode", s.npuPowerLive?.name)
            .remove("npuPowerLive")
            .also { e -> HeatLimits.Item.entries.forEach { e.putFloat("heat.${it.name}", s.heatCustom[it]) } }
            .putBoolean("earlyTranslate", s.earlyTranslate)
            .putBoolean("ocrOnNpu", s.ocrNpu)
            .remove("ocrNpu")
            .putBoolean("perfHint", s.perfHint)
            .putBoolean("npuBusyWait", s.npuBusyWait)
            .putString("memoryMode", s.memoryMode.name)
            .putInt("overlayBlur", s.overlayBlur)
            .putInt("overlayTint", s.overlayTint)
            .putBoolean("overlayCover", s.overlayCover)
            .remove("overlayFog").remove("overlayOpacity")
            .remove("rememberTranslations")
            .putString("bubblePull", s.bubblePull.name)
            .putBoolean("mergeVertical", s.mergeVertical)
            .putString("themeMode", s.themeMode.name)
            .putString("skin", s.skin.name)
            .remove("style")
            .putBoolean("dynamicColor", s.dynamicColor)
            .putBoolean("proMode", s.proMode)
            .putBoolean("debugOverlay", s.debugOverlay)
            .putBoolean("logText", s.logText)
            .putBoolean("screenDebugLine", s.screenDebugLine)
            .putBoolean("subtitleDebugLine", s.subtitleDebugLine)
            .putString("pack", s.pack.name)
            .putBoolean("npuEnabled", s.npuEnabled)
            .putString("npuCheck", s.npuCheck.name)
            .putBoolean("npuVisionOk", s.npuVisionOk)
            .putBoolean("npuSpeechOk", s.npuSpeechOk)
            .putString("npuCheckReport", s.npuCheckReport)
            .putBoolean("npuNudgeOff", s.npuNudgeOff)
            .putInt("localTranslations", s.localTranslations)
            .putString("textDirection", s.textDirection.name)
            .putBoolean("speechBetaSeen", s.speechBetaSeen)
            .putString("lastTab", s.lastTab)
            .putBoolean("onboardingDone", s.onboardingDone)
            .putBoolean("whatsNewSeen", s.whatsNewSeen)
            .putStringSet("setupHintsOff", s.setupHintsOff)
            .apply()
    }
}
