package tw.jptranslator.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 翻譯引擎的使用順序。 */
enum class EngineMode(val label: String, val description: String) {
    LOCAL_ONLY("只用本地", "完全離線，不會連到任何雲端服務"),
    LOCAL_FIRST("本地優先", "用手機上的模型；本地失敗或沒有模型時才改用雲端"),
    CLOUD_FIRST("雲端優先", "有網路時用 Claude；沒網路或失敗時改用本地模型"),
    CLOUD_ONLY("只用雲端", "一律用 Claude（需要網路與 API Key）"),
}

/** 雲端翻譯可選的 Claude 模型。 */
enum class CloudModel(val id: String, val label: String, val note: String) {
    OPUS("claude-opus-5-5", "Claude Opus 5.5", "品質最好"),
    SONNET("claude-sonnet-5-5", "Claude Sonnet 5.5", "品質與速度平衡"),
    HAIKU("claude-haiku-5-5", "Claude Haiku 5.5", "最快、最便宜"),
    ;

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: OPUS
    }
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
    val asrThreads: Int = 4,
    /** 中文譯文一律轉成台灣正體字與台灣用語（OpenCC s2twp） */
    val forceTaiwanChinese: Boolean = true,

    val claudeApiKey: String = "",
    val cloudModel: CloudModel = CloudModel.OPUS,

    /** 雲端語音辨識（OpenAI 相容的 /audio/transcriptions），只在本地辨識模型不能用時使用 */
    val cloudAsrEnabled: Boolean = false,
    val cloudAsrBaseUrl: String = "https://api.openai.com/v1",
    val cloudAsrApiKey: String = "",
    val cloudAsrModel: String = "whisper-1",

    val autoSpeak: Boolean = true,
    val speechRate: Float = 1.0f,

    val subtitleFontSp: Int = 22,
    val subtitleShowOriginal: Boolean = true,
    val subtitleOpacity: Float = 0.75f,
)

/** 設定存在 App 私有的 SharedPreferences（只有這支手機、這個 App 讀得到）。 */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<Settings> = _state.asStateFlow()
    val current: Settings get() = _state.value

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
            asrThreads = prefs.getInt("asrThreads", d.asrThreads),
            forceTaiwanChinese = prefs.getBoolean("forceTaiwanChinese", d.forceTaiwanChinese),
            claudeApiKey = prefs.getString("claudeApiKey", "")!!,
            cloudModel = CloudModel.fromId(prefs.getString("cloudModel", null)),
            cloudAsrEnabled = prefs.getBoolean("cloudAsrEnabled", d.cloudAsrEnabled),
            cloudAsrBaseUrl = prefs.getString("cloudAsrBaseUrl", d.cloudAsrBaseUrl)!!,
            cloudAsrApiKey = prefs.getString("cloudAsrApiKey", "")!!,
            cloudAsrModel = prefs.getString("cloudAsrModel", d.cloudAsrModel)!!,
            autoSpeak = prefs.getBoolean("autoSpeak", d.autoSpeak),
            speechRate = prefs.getFloat("speechRate", d.speechRate),
            subtitleFontSp = prefs.getInt("subtitleFontSp", d.subtitleFontSp),
            subtitleShowOriginal = prefs.getBoolean("subtitleShowOriginal", d.subtitleShowOriginal),
            subtitleOpacity = prefs.getFloat("subtitleOpacity", d.subtitleOpacity),
        )
    }

    private fun save(s: Settings) {
        prefs.edit()
            .putString("engineMode", s.engineMode.name)
            .putString("llmModelId", s.llmModelId)
            .putString("asrJaModelId", s.asrJaModelId)
            .putString("asrZhModelId", s.asrZhModelId)
            .putInt("llmThreads", s.llmThreads)
            .putInt("llmContext", s.llmContext)
            .putInt("asrThreads", s.asrThreads)
            .putBoolean("forceTaiwanChinese", s.forceTaiwanChinese)
            .putString("claudeApiKey", s.claudeApiKey)
            .putString("cloudModel", s.cloudModel.id)
            .putBoolean("cloudAsrEnabled", s.cloudAsrEnabled)
            .putString("cloudAsrBaseUrl", s.cloudAsrBaseUrl)
            .putString("cloudAsrApiKey", s.cloudAsrApiKey)
            .putString("cloudAsrModel", s.cloudAsrModel)
            .putBoolean("autoSpeak", s.autoSpeak)
            .putFloat("speechRate", s.speechRate)
            .putInt("subtitleFontSp", s.subtitleFontSp)
            .putBoolean("subtitleShowOriginal", s.subtitleShowOriginal)
            .putFloat("subtitleOpacity", s.subtitleOpacity)
            .apply()
    }
}
