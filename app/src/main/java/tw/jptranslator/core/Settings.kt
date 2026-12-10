package tw.jptranslator.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** 翻譯引擎的使用順序。 */
enum class EngineMode(val label: String, val description: String) {
    LOCAL_ONLY("只用本地", "完全離線，不會連到任何雲端服務"),
    LOCAL_FIRST("本地優先", "用手機上的模型；本地失敗或沒有模型時才改用雲端"),
    CLOUD_FIRST("雲端優先", "有網路時用雲端 AI；沒網路或失敗時改用本地模型"),
    CLOUD_ONLY("只用雲端", "一律用雲端 AI（需要網路與 API Key）"),
}

/** 介面的深淺色。 */
enum class ThemeMode(val label: String) {
    SYSTEM("跟隨系統"),
    LIGHT("淺色"),
    DARK("深色"),
}

/** 介面的風格：配色、字體、形狀、裝飾整套一起換。每一種都有淺色和深色。 */
enum class AppStyle(val label: String, val blurb: String) {
    WAFU("和風・藍染", "藍染布條、和紙、朱印，明體標題"),
    STATION("車站看板", "案內看板、路線色、站號牌、黃色出口牌"),
    HUD("電競 HUD", "純黑底、霓虹紅與青、斜切角面板"),
    MAGAZINE("極簡雜誌", "大量留白、明體大標、黑白加一點朱"),
}

data class Settings(
    val engineMode: EngineMode = EngineMode.LOCAL_FIRST,
    /** 本地翻譯模型（模型清單的 id） */
    val llmModelId: String? = null,
    /** 辨識日文用的語音模型 */
    val asrJaModelId: String = "sensevoice",
    /** 辨識中文用的語音模型 */
    val asrZhModelId: String = "sensevoice",
    val llmThreads: Int = 6,
    val llmContext: Int = 4096,
    /** 本地模型同時翻幾句（連續批次）。一次只算一句時大部分時間花在讀記憶體，幾句一起算總速度快很多。 */
    val llmParallel: Int = 4,
    /** 實驗性：把本地翻譯模型放到 GPU（Adreno，OpenCL）上跑。 */
    val llmGpu: Boolean = false,
    val asrThreads: Int = 4,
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
     * 相機與螢幕翻譯的方式：false = 即時（畫面上的文字自動翻譯），
     * true = 按住按鈕才暫停畫面並翻譯，放開就回到即時畫面。
     */
    val holdToTranslate: Boolean = false,
    /** 直排文字（漫畫對話框）緊鄰的欄合併成一句再翻。 */
    val mergeVertical: Boolean = true,
    /** 相機與螢幕翻譯用哪一套文字辨識（模型清單的 id）；預設是內建的 ML Kit。 */
    val ocrModelId: String = "mlkit",

    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val style: AppStyle = AppStyle.WAFU,
    /** 上次停留的分頁，下次打開 App 直接回到這裡 */
    val lastTab: String = "camera",
) {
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

    fun update(transform: (Settings) -> Settings) {
        val next = transform(_state.value)
        _state.value = next
        save(next)
    }

    private fun load(): Settings {
        val d = Settings()
        return Settings(
            engineMode = prefs.getString("engineMode", null)
                ?.let { runCatching { EngineMode.valueOf(it) }.getOrNull() } ?: d.engineMode,
            llmModelId = prefs.getString("llmModelId", null),
            asrJaModelId = prefs.getString("asrJaModelId", d.asrJaModelId)!!,
            asrZhModelId = prefs.getString("asrZhModelId", d.asrZhModelId)!!,
            llmThreads = prefs.getInt("llmThreads", d.llmThreads),
            llmContext = prefs.getInt("llmContext", d.llmContext),
            llmParallel = prefs.getInt("llmParallel", d.llmParallel),
            llmGpu = prefs.getBoolean("llmGpu", d.llmGpu),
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
            mergeVertical = prefs.getBoolean("mergeVertical", d.mergeVertical),
            ocrModelId = prefs.getString("ocrModelId", d.ocrModelId)!!,
            themeMode = prefs.getString("themeMode", null)
                ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.themeMode,
            style = prefs.getString("style", null)
                ?.let { runCatching { AppStyle.valueOf(it) }.getOrNull() } ?: d.style,
            lastTab = prefs.getString("lastTab", d.lastTab)!!,
        )
    }

    private fun save(s: Settings) {
        val e = prefs.edit()
        for (p in CloudProvider.entries) {
            e.putString("cloudKey_${p.name}", s.cloudKeys[p].orEmpty())
            e.putString("cloudModel_${p.name}", s.cloudModels[p].orEmpty())
        }
        e.remove("claudeApiKey").remove("cloudModel")
        e
            .putString("engineMode", s.engineMode.name)
            .putString("llmModelId", s.llmModelId)
            .putString("asrJaModelId", s.asrJaModelId)
            .putString("asrZhModelId", s.asrZhModelId)
            .putInt("llmThreads", s.llmThreads)
            .putInt("llmContext", s.llmContext)
            .putInt("llmParallel", s.llmParallel)
            .putBoolean("llmGpu", s.llmGpu)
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
            .putBoolean("mergeVertical", s.mergeVertical)
            .putString("ocrModelId", s.ocrModelId)
            .putString("themeMode", s.themeMode.name)
            .putString("style", s.style.name)
            .putString("lastTab", s.lastTab)
            .apply()
    }
}
