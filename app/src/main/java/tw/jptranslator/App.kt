package tw.jptranslator

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.engine.asr.AsrEngine
import tw.jptranslator.engine.asr.CloudAsr
import tw.jptranslator.engine.audio.SpeechPipeline
import tw.jptranslator.engine.cloud.CloudService
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.translate.TranslationService
import tw.jptranslator.engine.tts.Speaker
import tw.jptranslator.models.ModelManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        NativeGuard.init(this)
        graph = AppGraph(this)
        graph.warmUp()
    }

    companion object {
        lateinit var graph: AppGraph
            private set
    }
}

/** 整個 App 共用的元件（簡單的手動依賴注入）。 */
class AppGraph(val app: Application) {
    /** 背景工作的錯誤只記錄，不讓整個 App 閃退。 */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Log.e("App", "背景工作失敗", e) },
    )

    val settings = SettingsStore(app)
    val models = ModelManager(app, scope)
    val openCC = OpenCC(app.assets)
    val llm = LocalLlm(app)
    val cloud = CloudService()
    val translator = TranslationService(app, settings, models, llm, cloud, openCC)
    val asr = AsrEngine(models, settings, openCC, CloudAsr())
    val speech = SpeechPipeline(app.assets, asr)
    val ocr = OcrEngine()
    val speaker = Speaker(app, settings)

    /** 背景預先載入字典與模型，第一次翻譯時不用等。 */
    fun warmUp() {
        scope.launch { openCC.warmUp() }
        scope.launch { preloadModels() }
    }

    suspend fun preloadModels() {
        val s = settings.current
        if (s.engineMode == EngineMode.CLOUD_ONLY) return
        // 上次是在載入或使用模型時被關掉的：這次先不自動載入，避免一開 App 就又閃退
        if (NativeGuard.interrupted.isNotEmpty()) {
            Log.w("App", "上次在「${NativeGuard.interrupted.joinToString()}」時被關閉，略過預先載入")
            return
        }
        translator.localModel()?.let { spec ->
            runCatching {
                llm.ensureLoaded(models.primaryFile(spec), spec.name, s.llmContext, s.llmThreads)
            }.onFailure { Log.w("App", "預載翻譯模型失敗：${it.message}") }
        }
        asr.warmUp(null)
    }
}
