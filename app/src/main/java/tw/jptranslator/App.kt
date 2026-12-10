package tw.jptranslator

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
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
import tw.jptranslator.engine.llm.LlmConfig
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.translate.Benchmark
import tw.jptranslator.engine.translate.TranslationService
import tw.jptranslator.engine.tts.Speaker
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelManager
import tw.jptranslator.service.QuickTiles
import java.util.concurrent.atomic.AtomicBoolean

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        NativeGuard.init(this)
        graph = AppGraph(this)
        // 這裡不預先載入模型：行程也可能只是為了快速設定面板的方塊而啟動，
        // 那時載入 1 GB 以上的模型只會拖慢正在用的其他 App。等有畫面或服務時才 warmUp()
        QuickTiles.watch(this, graph.scope)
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
    val llm = LocalLlm(app) {
        val s = settings.current
        LlmConfig(nCtx = s.llmContext, threads = s.llmThreads, parallel = s.llmParallel, gpuLayers = if (s.llmGpu) 99 else 0)
    }
    val cloud = CloudService()
    val translator = TranslationService(app, settings, models, llm, cloud, openCC)
    val benchmark = Benchmark(scope, translator, settings) { llm.systemInfo() }
    val asr = AsrEngine(models, settings, openCC, CloudAsr())
    val speech = SpeechPipeline(app.assets, asr)
    val ocr = OcrEngine(models, settings)
    val speaker = Speaker(app, settings)

    private val warmedUp = AtomicBoolean(false)

    /**
     * 在背景預先載入字典與模型（第一次翻譯時不用等），之後跟著設定自動換模型。
     * 只有第一次呼叫有作用；由真的會用到翻譯的地方呼叫（主畫面、字幕與螢幕翻譯服務）。
     */
    fun warmUp() {
        if (!warmedUp.compareAndSet(false, true)) return
        scope.launch { openCC.warmUp() }
        scope.launch { preloadModels() }
        watchModelSelection()
    }

    suspend fun preloadModels() {
        if (settings.current.engineMode == EngineMode.CLOUD_ONLY) return
        // 上次是在載入或使用模型時被關掉的：這次先不自動載入，避免一開 App 就又閃退
        if (NativeGuard.interrupted.isNotEmpty()) {
            Log.w("App", "上次在「${NativeGuard.interrupted.joinToString()}」時被關閉，略過預先載入")
            return
        }
        loadSelectedLlm()
        asr.warmUp(null)
    }

    /** 載入目前選用的本地翻譯模型（已經載入就什麼都不做）。 */
    private suspend fun loadSelectedLlm() {
        val spec = translator.localModel() ?: return
        runCatching {
            llm.ensureLoaded(LlmModel(models.primaryFile(spec), spec.name))
        }.onFailure { Log.w("App", "預載翻譯模型失敗：${it.message}") }
    }

    /**
     * 使用者換了模型、下載好新模型或改了執行緒設定時，馬上在背景載入，
     * 畫面左上角立刻看得到「切換中／載入中」，而不是等到下一次翻譯才卡住。
     */
    @OptIn(FlowPreview::class)
    private fun watchModelSelection() {
        // 上次是在原生步驟中被關掉的：這次都等到真的要用時才載入（同 preloadModels）
        if (NativeGuard.interrupted.isNotEmpty()) return
        // 下載進度會一直更新 states，只在「已安裝的模型」有變時才重新檢查
        val installed = models.states
            .map { st -> st.filterValues { it is InstallState.Installed }.keys }
            .distinctUntilChanged()

        scope.launch {
            combine(settings.state, installed) { s, _ ->
                if (s.engineMode == EngineMode.CLOUD_ONLY) null
                else translator.localModel()?.let { listOf(it.id, s.llmContext, s.llmThreads, s.llmGpu) }
            }
                .distinctUntilChanged()
                .drop(1) // 啟動時那一次由 preloadModels() 處理
                .debounce(600) // 拉動執行緒數的滑桿時不要每一格都重新載入
                .collect { if (it != null) loadSelectedLlm() }
        }

        scope.launch {
            var previous: Triple<String?, String?, Int>? = null
            combine(settings.state, installed) { s, _ ->
                Triple(asr.modelFor(Lang.JA)?.id, asr.modelFor(Lang.ZH)?.id, s.asrThreads)
            }
                .distinctUntilChanged()
                .debounce(600)
                .collect { now ->
                    val old = previous
                    previous = now
                    if (old == null) return@collect // 啟動時那一次由 preloadModels() 處理
                    val threadsChanged = now.third != old.third
                    if (now.first != null && (threadsChanged || now.first != old.first)) asr.warmUp(Lang.JA)
                    if (now.second != null && (threadsChanged || now.second != old.second)) asr.warmUp(Lang.ZH)
                }
        }
    }
}
