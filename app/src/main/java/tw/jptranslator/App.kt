package tw.jptranslator

import tw.jptranslator.engine.llm.LlmModel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.collectLatest
import tw.jptranslator.core.NpuPower
import android.content.Intent
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.res.Configuration
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.GlossaryStore
import tw.jptranslator.core.Heat
import tw.jptranslator.engine.selftest.SelfTest
import tw.jptranslator.core.ThermalWatch
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.ui.HomeActivity
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.LeaveWatch
import tw.jptranslator.core.LeftContent
import tw.jptranslator.core.LeftPage
import tw.jptranslator.core.LeftStore
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.core.NpuGate
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.core.StartupGuard
import tw.jptranslator.engine.asr.AsrEngine
import tw.jptranslator.engine.asr.AsrTimes
import tw.jptranslator.engine.asr.AccelAsrs
import tw.jptranslator.engine.asr.AsrAccel
import tw.jptranslator.engine.asr.CloudAsr
import tw.jptranslator.engine.asr.MlKitAsr
import tw.jptranslator.engine.asr.SystemAsr
import tw.jptranslator.engine.audio.SpeechPipeline
import tw.jptranslator.engine.early.EarlyStats
import tw.jptranslator.engine.cloud.CloudService
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.llm.NpuBackends
import tw.jptranslator.engine.llm.NpuPlan
import tw.jptranslator.engine.llm.JniLlmBackend
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.engine.llm.RoutingLlmBackend
import tw.jptranslator.engine.llm.LlamaNative
import tw.jptranslator.engine.llm.LlmBudget
import tw.jptranslator.engine.llm.LlmConfig
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.experiment.Experiments
import tw.jptranslator.engine.experiment.HeatTrial
import tw.jptranslator.engine.npu.NpuCheck
import tw.jptranslator.engine.npu.NpuCheckDevice
import tw.jptranslator.engine.npu.NpuCheckPrefs
import tw.jptranslator.engine.ocr.AccelOcrs
import tw.jptranslator.engine.ocr.NpuOcr
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.translate.Benchmark
import tw.jptranslator.engine.translate.LlmChoice
import tw.jptranslator.engine.translate.TranslationService
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.engine.translate.TranslationStore
import tw.jptranslator.engine.tts.Speaker
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelChooser
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.CatalogUpdater
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.QuickTiles
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.ScreenTranslateService
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleService
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        // 正常情況下 EarlyInitProvider 已經叫過了；這裡保險再叫一次（重複呼叫沒關係）
        StartupGuard.begin(this)
        // 上次一打開就閃退：這次什麼都不載入，只顯示原因（HomeActivity 會換成安全模式的畫面）
        if (StartupGuard.safeMode) return
        NativeGuard.init(this)
        // ML Kit 原本由它自己的 ContentProvider 在啟動時初始化（manifest 裡拿掉了）：
        // 改在這裡做，失敗也不會讓 App 打不開
        runCatching { com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(this) }
            .onFailure { Log.e("App", "ML Kit 初始化失敗", it) }
        // 讀 PDF 文字要用的對照表（日文、中文 PDF 沒有它讀出來會是亂碼）；失敗只影響文件翻譯讀 PDF
        runCatching { tw.jptranslator.engine.doc.PdfSupport.init(this) }.onFailure { Log.e("App", "PDF 元件初始化失敗", it) }
        try {
            graph = AppGraph(this)
        } catch (t: Throwable) {
            Log.e("App", "建立 App 元件失敗", t)
            StartupGuard.failed(t)
            return
        }
        // 這裡不預先載入模型：行程也可能只是為了快速設定面板的方塊而啟動，
        // 那時載入 1 GB 以上的模型只會拖慢正在用的其他 App。等有畫面或服務時才 warmUp()
        QuickTiles.watch(this, graph.scope)
        // 記憶體吃緊（App 退到背景很久、或系統快不夠用了）：翻譯模型只留一個
        registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                @Suppress("DEPRECATION")
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                    graph.onLowMemory()
                }
            }

            override fun onConfigurationChanged(newConfig: Configuration) {}

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = graph.onLowMemory()
        })
    }

    companion object {
        lateinit var graph: AppGraph
            private set

        /** 元件建好了。上次一打開就閃退、這次在安全模式時沒有 [graph]。 */
        val ready: Boolean get() = ::graph.isInitialized

        /**
         * 服務從建立到結束都登記著，這段時間不會把 App 收掉（見 LeaveWatch）。
         * 安全模式時沒有 [graph]，服務（例如按了留在通知列的「停止」）一樣會被建立，那時不用登記。
         */
        fun hold(name: String) {
            if (ready) graph.leave.holds.begin(name)
        }

        fun release(name: String) {
            if (ready) graph.leave.holds.end(name)
        }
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

    init {
        // 紀錄檔：記憶體裡一直記；寫進檔案、記原文和譯文只在專業模式（見 AppLog）
        AppLog.withText = { settings.current.proMode && settings.current.logText }
        AppLog.open(File(app.filesDir, "log")) { settings.current.proMode }
        AppLog.i(
            "App",
            "啟動・${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）・${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}・" +
                "${android.os.Build.SOC_MODEL}・Android ${android.os.Build.VERSION.RELEASE}",
        )
    }

    /** 線上的模型清單（推薦哪些、去哪裡下載）。 */
    val catalog = CatalogUpdater(File(app.filesDir, "catalog"), BuildConfig.VERSION_CODE, scope)
    val models = ModelManager(app, scope, catalog.remote).also { catalog.attach(it, settings) }
    val chooser = ModelChooser(models, settings)
    val openCC = OpenCC(app.assets)

    /** 手機的記憶體（決定翻譯模型可以同時留幾個）。 */
    val totalMemBytes: Long = runCatching {
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem
    }.getOrDefault(8L shl 30)

    /** 實驗進行中：暫時改用這種等待方式（null 是照設定）。 */
    @Volatile
    var npuBusyWaitTest: Boolean? = null

    /** 手機偏熱（[ThermalWatch.npuWarm]）。測速、實驗進行中先不跟著變：測到一半換模式，前後就不能比了。 */
    private val npuWarm = MutableStateFlow(false)

    /** 正在測速、做實驗或檢測 NPU。 */
    private val measuring: Boolean
        get() = benchmark.state.value.running || experiments.state.value.running != null || npuCheck.running

    /** 現在該用的 NPU 供電模式：處理影片時和平常不一樣。 */
    private val npuPowerWanted: NpuPower get() = settings.current.npuPower(VideoSubtitleBus.running.value, npuWarm.value)

    /** 實驗進行中：NPU 用這種供電模式（null 是照設定）。下次載入翻譯模型時才會生效。 */
    @Volatile
    var npuPowerModeTest: String? = null

    /**
     * 翻譯模型的執行位置：CPU（正式版的 llama.cpp）或 NPU（GenieX）。
     * 沒有打包 GenieX 的版本（-Pnpu=false）只有 CPU。
     */
    /** 翻譯和文字辨識輪流用 NPU。 */
    private val npuGate = NpuGate()
    val llmBackend: RoutingLlmBackend = RoutingLlmBackend(
        gate = npuGate,
        cpu = JniLlmBackend {
            LlamaNative.init(
                app.applicationInfo.nativeLibraryDir,
                CrashReporter.nativeAbortFile(app).path,
                File(app.cacheDir, "cl-cache").apply { mkdirs() }.path,
            )
        },
        npu = NpuBackends.create(app, busyWait = { npuBusyWaitTest ?: settings.current.npuBusyWait }, powerMode = { npuPowerModeTest ?: npuPowerWanted.mode }) { what ->
            CrashReporter.note("NPU 沒有回應", "$what\n\n── 誰用過 NPU ──\n${npuGate.report()}\n\n── NPU 相關記錄 ──\n${npuLog()}")
            // 卡住的執行緒和模型的記憶體要重新啟動 App 才收得回來：離開 App 之後很快就收掉（見 LeavePlan.STUCK_MS），下次打開會再試 NPU
            scope.launch(Dispatchers.Main) { leave.refresh() }
        },
        shared = { npuGate.usedByOcr || speechUsesNpu() },
    )

    private fun speechUsesNpu() = asr.accelUsed == AsrAccel.NPU

    /**
     * 上次是在 NPU 上載入或翻譯時被關掉的：這次「自動」先用 CPU，避免一打開就又閃退。
     * （使用者明確選了 NPU 就照選的。）
     */
    val npuCrashedLastTime: Boolean = NativeGuard.interrupted.any { LocalLlm.NPU_MARK in it }

    /** [npuCrashedLastTime] 時 [spec] 要不要避開 NPU：大模型出的事不影響其他模型，順利用了很久才出事的也不避開。 */
    fun avoidNpu(spec: ModelSpec): Boolean = npuCrashedLastTime &&
        NpuPlan.avoid(NativeGuard.interrupted, LocalLlm.NPU_MARK, spec.name, ModelCatalog.llm.filter { NpuPlan.isBig(it.totalBytes) }.map { it.name })

    /**
     * [useCase] 用 [spec] 翻譯時要在哪裡算（交給 LocalLlm）。使用者指定的照指定；沒指定就照建議用 NPU
     * （[LlmDevice.AUTO]：載入失敗自動改用 CPU），下面幾種情況改用 CPU：
     * 這個模型沒在 NPU 上實測過；上次在 NPU 上被關掉；語音也用 NPU（兩個互搶，實測翻譯慢四倍）。
     */
    /**
     * 這支手機有沒有可能用 NPU 加速：這個版本有打包 NPU 執行環境，而且是 Qualcomm 的晶片。
     * 只是「值得檢測」，真的能不能用要跑過「設定 → NPU 加速」的檢測才知道。
     */
    val npuMaybe: Boolean
        get() = llmBackend.npuBundled &&
            android.os.Build.SOC_MANUFACTURER.orEmpty().let { it.equals("QTI", true) || it.contains("Qualcomm", true) }

    fun llmDevice(useCase: UseCase, spec: ModelSpec, s: Settings = settings.current): LlmDevice {
        // NPU 沒有回應過：指定要用 NPU 的也只能用 CPU
        return if (llmBackend.npuNeedsRestart) LlmDevice.CPU else plannedDevice(useCase, spec, s)
    }

    /** NPU 正常時會在哪裡算（見 [llmDevice]）。 */
    private fun plannedDevice(useCase: UseCase, spec: ModelSpec, s: Settings): LlmDevice {
        if (!llmBackend.npuBundled || ModelFacts.npuUnsupported(spec) != null) return LlmDevice.CPU
        // NPU 加速沒開（預設；要先通過「設定 → NPU 加速」的檢測），或檢測裡這種用法的那一項沒過：指定了 NPU 的也只用 CPU
        if (!s.npuAllowed(useCase)) return LlmDevice.CPU
        s.pinnedDevice(useCase)?.let { return it }
        return when {
            Recommended.llmDevice(useCase) == LlmDevice.CPU || !ModelFacts.npuTested(spec) || avoidNpu(spec) -> LlmDevice.CPU
            speechOnNpu(useCase, s) -> LlmDevice.CPU
            else -> LlmDevice.AUTO
        }
    }

    /** NPU 已經被語音辨識佔用，或 [useCase] 的語音等一下就會用 NPU。 */
    fun speechOnNpu(useCase: UseCase, s: Settings = settings.current): Boolean {
        if (asr.accelUsed == AsrAccel.NPU) return true
        if (s.asrAccel != AsrAccel.AUTO && s.asrAccel != AsrAccel.NPU) return false
        return ModePlan.slots(useCase).any { it.kind == ModelKind.ASR && chooser.choose(useCase, it).spec?.id == ModelCatalog.ASR_SENSE_VOICE_NPU }
    }

    /** 影片的翻譯這次不能用 NPU 的原因（重開 App 就會再試）；可以用、或本來就設定成 CPU 時是 null。 */
    fun videoNpuTrouble(from: Lang = Lang.JA): String? {
        val spec = translator.localModel(UseCase.VIDEO_SUBTITLE, from) ?: return null
        if (!llmBackend.npuBundled || !ModelFacts.npuTested(spec)) return null
        val pinned = settings.current.pinnedDevice(UseCase.VIDEO_SUBTITLE)
        if (pinned == LlmDevice.CPU || settings.current.engineMode == EngineMode.CLOUD_ONLY) return null
        return when {
            // 開始、繼續時會自己先重新開啟 App（見 needsRestart）
            llmBackend.npuNeedsRestart -> null
            pinned != null -> null
            avoidNpu(spec) -> "上次用 NPU 時 App 被關閉過，這次先不用"
            llmBackend.npuFailed(models.primaryFile(spec).path) -> "這個翻譯模型這次在 NPU 上失敗過"
            else -> null
        }
    }

    /**
     * 開始處理 [job] 之前要不要先重新開啟 App：
     *  - NPU 這次沒有回應過：整個重來才會恢復；
     *  - 要用大模型，但這次開 App 已經用 NPU 做過文字辨識。大模型要佔好幾個工作區，在這種情況下載入時
     *    NPU 卡住過（1.9.0-beta9，見 RoutingLlmBackend）；從乾淨的狀態開始最保險，也只要一兩秒。
     */
    fun needsRestart(job: VideoJob, assumeOcr: Boolean = false): Boolean {
        val choice = videoChoice(job)
        val spec = videoModel(job) ?: return false
        val s = if (choice != null) settings.current.withDevice(UseCase.VIDEO_SUBTITLE, choice.device) else settings.current
        val file = models.primaryFile(spec)
        val onNpu = plannedDevice(UseCase.VIDEO_SUBTITLE, spec, s).wantsNpu
        return NpuPlan.freshStart(
            onNpu = onNpu, hung = llmBackend.npuNeedsRestart, usedByOcr = assumeOcr || npuGate.usedByOcr, bytes = file.length(),
            // 已經好好地放在 NPU 上的，接著用就好
            loaded = !assumeOcr && llm.placementOf(translator.llmModel(spec, UseCase.VIDEO_SUBTITLE, choice)) == LlmDevice.NPU,
        ) || videoBlocked(job)
    }

    /**
     * 溫度變了要換即時翻譯的供電模式：換一次要重新載入模型，挑沒有在翻的時候。
     * 變熱時最多等 [SWITCH_WAIT_MS]（一直在翻的話，正是最需要換的時候）；降溫了不急，等到一陣子沒有用再換。
     */
    private suspend fun waitToSwitch(to: NpuPower) {
        if (to == NpuPower.FULL) {
            while (llm.usedWithin(UNUSED_MS)) delay(5_000)
        } else {
            withTimeoutOrNull(SWITCH_WAIT_MS) { while (llm.usedWithin(GAP_MS)) delay(500) }
        }
        while (measuring) delay(1_000)
    }

    /** 供電模式和現在該用的不一樣，就把 NPU 上的翻譯模型卸掉，下次載入時換過來。換不了的話照原本的用。 */
    suspend fun fitNpuPower(): List<LlmModel> = llm.reopenNpu {
        val now = llmBackend.npuPower
        npuPowerModeTest == null && now != null && now != npuPowerWanted.mode && llmBackend.npuCanReopen
    }

    /**
     * [job] 想用的供電模式換不過去：NPU 已經用別的模式開著，文字辨識也開著，不能收掉重開。
     * 重新開啟 App 就可以；不方便的話照原本的模式翻也沒有問題，只是比較熱。
     */
    fun npuPowerStuck(job: VideoJob): Boolean {
        val spec = videoModel(job) ?: return false
        val s = videoChoice(job)?.let { settings.current.withDevice(UseCase.VIDEO_SUBTITLE, it.device) } ?: settings.current
        val now = llmBackend.npuPower ?: return false
        return now != s.npuPower(video = true, warm = false).mode && !llmBackend.npuCanReopen && plannedDevice(UseCase.VIDEO_SUBTITLE, spec, s).wantsNpu
    }

    /** 這次開 App 不能翻 [job] 了：NPU 沒有回應，卡住的大模型還佔著記憶體。 */
    fun videoBlocked(job: VideoJob): Boolean = videoModel(job)?.let { llmBackend.refusal(models.primaryFile(it).path) } != null

    private fun videoChoice(job: VideoJob): LlmChoice? = job.options.llmModelId?.let { LlmChoice(it, job.options.llmDevice) }

    /** [job] 要用的本地翻譯模型；只用雲端、模型不見了是 null。 */
    private fun videoModel(job: VideoJob): ModelSpec? {
        if (settings.current.engineMode == EngineMode.CLOUD_ONLY) return null
        val choice = videoChoice(job)
        return runCatching {
            if (choice != null) translator.chosen(choice, job.options.from) else translator.localModel(UseCase.VIDEO_SUBTITLE, job.options.from)
        }.getOrNull()
    }

    /** [needsRestart] 之後有可能變成 true（要用 NPU 上的大模型，現在還沒用過文字辨識）。 */
    fun mayNeedRestart(job: VideoJob): Boolean = needsRestart(job, assumeOcr = true)

    /** 關掉並重新打開 App（NPU 卡住時，要整個重來才會恢復）。[continueVideo]：打開後接著處理這部影片；[tab]：打開後停在哪一頁。 */
    fun restartApp(continueVideo: String? = null, tab: String? = null) {
        val main = ComponentName(app, HomeActivity::class.java)
        // 設定寫完、正在做的步驟不要算成當機（不然下次會避開 NPU）
        runCatching { settings.flush() }
        NativeGuard.leaving()
        app.startActivity(
            Intent.makeRestartActivityTask(main).apply {
                if (tab != null) putExtra(HomeActivity.EXTRA_TAB, tab)
                if (continueVideo != null) HomeActivity.continueVideo(this, continueVideo, restarted = true)
            },
        )
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    val llm = LocalLlm(
        llmBackend,
        config = {
            val s = settings.current
            LlmConfig(
                nCtx = s.llmContext, threads = s.llmThreads, parallel = s.llmParallel, gpuLayers = if (s.llmGpu) 99 else 0,
                perfHint = s.perfHint,
            )
        },
        budget = { LlmBudget.forDevice(totalMemBytes, settings.current.llmKeepLoaded) },
    )
    val cloud = CloudService()
    val glossary = GlossaryStore(app)
    val thermal = ThermalWatch(app) { settings.current.heatLimits }

    /** 現在的溫度狀態和可用記憶體（錯誤的詳細資訊、匯出診斷資料用）。 */
    fun ambient(): String {
        val heat = when (thermal.heat.value) {
            Heat.NORMAL -> "溫度正常"
            Heat.WARM -> "有點熱（放慢中）"
            Heat.HOT -> "很熱（暫停降溫）"
        }
        val free = runCatching {
            val info = ActivityManager.MemoryInfo()
            app.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
            String.format(java.util.Locale.US, "可用記憶體 %.1f GB", info.availMem / 1073741824.0)
        }.getOrDefault("")
        return listOf(heat, free).filter { it.isNotBlank() }.joinToString("・")
    }

    init {
        AppLog.ambient = ::ambient
        // 譯文疊圖的霧化程度、底色：跟著設定
        settings.current.let { tw.jptranslator.engine.vision.OverlayStyle.set(it.overlayBlur, it.overlayTint, it.overlayCover) }
        scope.launch {
            settings.state.collect { tw.jptranslator.engine.vision.OverlayStyle.set(it.overlayBlur, it.overlayTint, it.overlayCover) }
        }
        // NPU 供電：影片開始、結束，改了設定，或（即時翻譯、自動）手機變熱、降溫時換
        scope.launch {
            var before = false
            combine(VideoSubtitleBus.running, settings.state, npuWarm) { video, s, warm -> video to s.npuPower(video, warm) }
                .distinctUntilChanged().drop(1).collectLatest { (video, power) ->
                    val live = !video && !before
                    before = video
                    if (live && settings.current.npuPowerAuto) waitToSwitch(power)
                    val recent = llm.usedWithin(RECENT_MS)
                    val closed = fitNpuPower()
                    if (closed.isEmpty()) return@collectLatest
                    AppLog.i("NPU", "供電換成「${power.label}」")
                    // 剛剛還在用即時翻譯：馬上載回來，不要等到下一句才載。很久沒用的就等要用時再載，手機已經熱了
                    if (live && recent) llm.prefetch(closed.last())
                }
        }
        // 溫度的界線改了馬上生效
        scope.launch(Dispatchers.Main) {
            settings.state.map { it.heatLimits }.distinctUntilChanged().drop(1).collect {
                thermal.limitsChanged()
                AppLog.i("溫度", "界線改成 ${settings.current.heatMode.label}：背景工作 ${it.stop}°C 停、即時翻譯 ${it.livePause}°C 暫停")
            }
        }
        // 溫度變化、模型載入都記進紀錄檔
        scope.launch {
            thermal.heat.collect { h ->
                when (h) {
                    Heat.NORMAL -> AppLog.i("溫度", "正常 → 全速")
                    Heat.WARM -> AppLog.w("溫度", "有點熱 → 即時翻譯放慢")
                    Heat.HOT -> AppLog.w("溫度", "很熱 → 即時翻譯暫停，等降溫")
                }
            }
        }
        scope.launch {
            llm.status.collect { st ->
                when (st) {
                    is LlmStatus.Loading -> AppLog.i("模型", "${st.name} 載入中${if (st.background) "（背景）" else ""}${st.previous?.takeIf { it != st.name }?.let { "，原本是 $it" } ?: ""}")
                    is LlmStatus.Ready -> AppLog.i("模型", "${st.name} 載入完成 ${String.format(java.util.Locale.US, "%.1f", st.loadMs / 1000.0)}s・${st.info}")
                    is LlmStatus.Error -> AppLog.e("模型", "${st.name ?: "翻譯模型"} 出錯：${st.message}", user = st.message)
                    LlmStatus.Idle -> {}
                }
            }
        }
        scope.launch {
            llmBackend.npuError.filterNotNull().collect { AppLog.w("模型", "NPU 載入失敗 → 改用 CPU：$it") }
        }
        // 每個翻譯模型載入花多久（專業模式的引擎面板每個模型一列要寫；引擎自己只記得最近載入的那一個）
        scope.launch {
            llm.status.collect { st -> if (st is LlmStatus.Ready) tw.jptranslator.ui.common.EngineLoads.noteLlm(st.name, st.loadMs) }
        }
    }
    /** 記住翻過的句子（相機、螢幕、即時字幕；設定見 MemoryMode）。跨次保留的存在 App 自己的資料夾。 */
    val memory = TranslationMemory(
        TranslationStore(File(app.filesDir, "translations.jsonl"), version = BuildConfig.VERSION_CODE),
        mode = { settings.current.memoryMode },
    )
    val translator = TranslationService(
        app, settings, models, chooser, llm, cloud, openCC, { glossary.activeTerms() },
        deviceFor = { u, spec, file, choice ->
            // 照建議（自動）用 NPU、但這個模型在 NPU 上失敗過：這次開 App 都改用 CPU
            llmDevice(u, spec, if (choice != null) settings.current.withDevice(u, choice.device) else settings.current).let { if (it == LlmDevice.AUTO && llmBackend.npuFailed(file.path)) LlmDevice.CPU else it }
        },
        memory = memory,
        npuTrouble = { spec -> llmBackend.npuError.value?.takeIf { llmBackend.npuFailed(models.primaryFile(spec).path) } },
        // NPU 檢測進行中也一樣：其他翻譯先停，不然會互相排隊、量到的時間不準（檢測自己不經過這裡，直接用模型）
        busyWithVideo = { VideoSubtitleBus.busyMessage() ?: npuCheck.busyMessage() },
    )
    private val systemAsr = SystemAsr(app)
    /** SenseVoice NPU／GPU 版（ONNX Runtime QNN 版）；-Pnpu=false 的版本沒有。 */
    private val accelAsr = AccelAsrs.create(app)?.also { a ->
        // 上次是在載入或使用它的時候被關掉的：這次「自動」先只用 CPU，避免每次說話都閃退（下次開 App 再試 NPU）
        val name = ModelCatalog.asr.first { it.id == ModelCatalog.ASR_SENSE_VOICE_NPU }.shortName
        if (NativeGuard.interrupted.any { name in it }) {
            a.avoid(AsrAccel.NPU)
            a.avoid(AsrAccel.GPU)
        }
    }
    val asr = AsrEngine(models, chooser, settings, openCC, CloudAsr(), systemAsr, MlKitAsr(app), accelAsr, AsrTimes(File(app.filesDir, "asr-times.json"))).also {
        // 手機內建的語音辨識要有 Android System Intelligence（被停用時不列為可用）；查一次要問套件管理員，30 秒內沿用
        var checkedAt = 0L
        var systemOk = false
        models.builtInAvailable = { spec ->
            if (spec.id != ModelCatalog.ASR_SYSTEM) true else {
                val now = System.currentTimeMillis()
                if (now - checkedAt > 30_000) {
                    systemOk = systemAsr.available()
                    checkedAt = now
                }
                systemOk
            }
        }
    }
    init {
        // 語音模型載入花多久（引擎面板用）；全部釋放之後（刪除模型、改執行緒數）就不算載入了
        scope.launch {
            asr.status.collect { st ->
                when (st) {
                    is tw.jptranslator.engine.asr.AsrStatus.Ready -> tw.jptranslator.ui.common.EngineLoads.noteAsr(st.name, st.loadMs)
                    tw.jptranslator.engine.asr.AsrStatus.Idle -> tw.jptranslator.ui.common.EngineLoads.asrReleased()
                    else -> {}
                }
            }
        }
    }
    val benchmark = Benchmark(
        scope, translator, settings, npuBundled = llmBackend.npuBundled,
        npuError = { llmBackend.npuError.value }, npuLog = { npuLog() },
    ) { llm.systemInfo() }
    /** 提前辨識、翻譯的成績（設定 → 實驗）。 */
    val earlyStats = EarlyStats()
    val speech = SpeechPipeline(app.assets, asr, earlyStats)
    private val accelOcr = AccelOcrs.create(app)
    val ocr = OcrEngine(
        models, chooser,
        accelOcr?.let { a ->
            NpuOcr(
                a, File(app.filesDir, "ocr-npu"),
                // 翻譯那邊 NPU 沒有回應過的話，文字辨識也不要用；SenseVoice 在 NPU 上時也讓開
                // 處理影片時也不要準備：翻譯的大模型在 NPU 上
                enabled = { settings.current.npuEnabled && settings.current.ocrNpu && !llmBackend.npuHung && asr.accelUsed != AsrAccel.NPU && !VideoSubtitleBus.running.value },
                npuBusy = { llmBackend.npuBusy },
                gate = npuGate,
                logTo = { Log.i("NpuOcr", it) },
                onHung = { what -> CrashReporter.note("文字辨識時 NPU 沒有回應，已改用 CPU", "$what\n\n── 誰用過 NPU ──\n${npuGate.report()}\n\n── NPU 相關記錄 ──\n${npuLog()}") },
                guarded = { what, block -> NativeGuard.step("ocr-npu", "${OcrEngine.NPU_STEP}：$what", block) },
            )
        },
    )
    val selfTest = SelfTest(app, scope, ocr, translator, settings)
    val speaker = Speaker(app, settings)
    val experiments = Experiments(app, scope, translator, llm, settings, ocr, chooser, accelOcr, { npuBusyWaitTest = it }, ::npuLog, { llmBackend.npuError.value }, npuGate, asr, models,
        setPowerMode = { npuPowerModeTest = it },
        powerModeSeen = { runCatching { HeatTrial.powerModeIn(logcat(5000)) }.getOrNull() },
        npuTrouble = {
            when {
                llmBackend.npuNeedsRestart -> "NPU 這次開 App 已經不能用了"
                // 這時翻譯模型會先留在 NPU 上不關，工作區沒有重開，換供電模式不會生效（見 RoutingLlmBackend）
                npuGate.usedByOcr || speechUsesNpu() -> "這次開 App 已經用 NPU 做過文字或語音辨識，換 NPU 模式不會生效"
                else -> null
            }
        },
        restart = {
            scope.launch(Dispatchers.Main) {
                if (ScreenTranslateBus.running.value) runCatching { ScreenTranslateService.stop(app) }
                if (SubtitleBus.running.value) runCatching { SubtitleService.stop(app) }
                delay(500)
                restartApp(tab = HomeActivity.TAB_HEAT)
            }
        },
    )

    /**
     * 「設定 → NPU 加速」的檢測。建立時會順便看上次是不是檢測到一半 App 被關掉（是的話記成「中斷」、NPU 加速維持關閉）。
     * 要排在 translator、asr、ocr 後面。
     */
    val npuCheck: NpuCheck = NpuCheck(
        NpuCheckDevice(app, settings, models, chooser, translator, llm, llmBackend, ocr, asr, openCC),
        NpuCheckPrefs(settings, File(app.filesDir, "npu-check.running")),
        scope,
        version = BuildConfig.VERSION_NAME,
    )

    // 要排在 benchmark、experiments、npuCheck 後面
    init {
        scope.launch {
            combine(thermal.npuWarm, benchmark.state, experiments.state, npuCheck.progress) { warm, _, _, _ -> warm }
                .collect { if (!measuring) npuWarm.value = it }
        }
    }

    /** 這個 App 最近 [lines] 行 logcat。 */
    private fun logcat(lines: Int): String =
        ProcessBuilder("logcat", "-d", "-v", "time", "-t", "$lines").redirectErrorStream(true).start()
            .inputStream.bufferedReader().use { it.readText() }

    /** 這個 App 最近和 NPU 有關的 logcat（測速發現 NPU 失敗時附在報告裡）。 */
    private fun npuLog(): String = runCatching {
        val want = Regex("geniex|RoutingLlm|QnnSenseVoice|NpuOcr|ggml|hexagon|htp|qnn|adsprpc|fastrpc|linker", RegexOption.IGNORE_CASE)
        logcat(3000).lineSequence().filter { want.containsMatchIn(it) }.toList()
            .let(NpuGate::collapse).takeLast(60).joinToString("\n") { it.take(300) }
    }.getOrElse { "讀不到 logcat：$it" }

    init {
        // 上次在用 NPU 時被關掉：趁系統的記錄還沒被蓋掉，把當時的經過留下來
        if (npuCrashedLastTime) {
            scope.launch(Dispatchers.IO) { CrashReporter.note("上次用 NPU 時的記錄", "${NativeGuard.interrupted.joinToString("\n")}\n\n${npuLog()}") }
        }
    }

    private val warmedUp = AtomicBoolean(false)

    /** 上次收掉 App 時留下的內容：字幕馬上放回去，翻譯頁的等那一頁回來再拿（[takeLeftPage]）。 */
    private val leftStore = LeftStore(File(app.filesDir, "left.json"))
    internal var leftPage: LeftPage? = null

    /** 翻譯頁現在的內容；那一頁不在了（從最近使用的 App 滑掉）是 null。 */
    var translatePage: (() -> LeftPage)? = null

    /** 相機停在一張照片上：回來還要看，多留一下。 */
    @Volatile
    var photoOpen = false

    init {
        leftStore.take().let {
            if (it.subtitles.isNotEmpty()) SubtitleBus._lines.value = it.subtitles
            leftPage = it.page
        }
    }

    /** 收掉之前翻譯頁的內容（只拿得到一次）。 */
    fun takeLeftPage(): LeftPage? = leftPage.also { leftPage = null }

    /** 沒在用的時候把 App 整個收掉。要排在所有會「正在做事」的元件後面。 */
    val leave: LeaveWatch = LeaveWatch(
        app, scope,
        mode = { settings.current.leaveMode },
        used = { warmedUp.get() },
        running = {
            listOfNotNull(
                "即時字幕".takeIf { SubtitleBus.running.value },
                "螢幕翻譯".takeIf { ScreenTranslateBus.running.value },
                "影片、文件".takeIf { VideoSubtitleBus.running.value },
                "下載".takeIf { models.hasActiveDownloads },
                "測速、實驗、NPU 檢測".takeIf { measuring },
                "自我測試".takeIf { selfTest.state.value.running },
            )
        },
        stuck = { llmBackend.npuHung },
        // 測速的結果只在記憶體裡：剛測完切出去貼給別人，回來還要看得到
        returning = { photoOpen || benchmark.state.value.rows.isNotEmpty() },
        save = {
            leftStore.write(LeftContent(withContext(Dispatchers.Main) { translatePage?.invoke() } ?: leftPage ?: LeftPage(), SubtitleBus.lines.value))
            settings.flush()
            VideoSubtitleBus.store.flush()
            AppLog.i("App", "離開一陣子了，也沒有工作在跑：收掉 App，把記憶體和 NPU 還給手機")
            AppLog.drain()
            NativeGuard.leaving()
        },
        exit = { exit() },
    )

    /** 結束 App。測試裡換成別的。 */
    var exit: () -> Unit = { android.os.Process.killProcess(android.os.Process.myPid()) }

    init {
        leave.start(
            SubtitleBus.running, ScreenTranslateBus.running, VideoSubtitleBus.running, models.states,
            benchmark.state, experiments.state, npuCheck.progress, selfTest.state,
            settings.state.map { it.leaveMode }.distinctUntilChanged(),
        )
    }

    /** 沒有服務、但要做完的工作（重新匯出字幕檔、匯入模型…）：做完之前不會收掉 App。 */
    fun work(name: String, block: suspend CoroutineScope.() -> Unit): Job = scope.launch(Dispatchers.IO) {
        leave.holds.during(name) { coroutineScope(block) }
    }

    /** 使用者現在在用哪一種（看著的分頁、剛開始的字幕或螢幕翻譯）：它要的模型先在背景載好。 */
    private val focus = MutableStateFlow<UseCase?>(null)

    /**
     * 在背景預先載入字典與模型（第一次翻譯時不用等），之後跟著設定自動換模型。
     * 只有第一次呼叫有作用；由真的會用到翻譯的地方呼叫（主畫面、字幕與螢幕翻譯服務）。
     */
    fun warmUp() {
        if (!warmedUp.compareAndSet(false, true)) return
        scope.launch { openCC.warmUp() }
        watchModelSelection()
    }

    /**
     * 要開始用 [useCase] 了（進到那一頁、開始字幕或螢幕翻譯）：在背景把它要的翻譯模型和語音模型載好。
     * 翻譯模型是背景載入：這段時間已經載入的其他模型照常翻譯（見 [TranslationService]），不用等。
     */
    fun prepare(useCase: UseCase) {
        warmUp()
        focus.value = useCase
    }

    /**
     * 換了用法、換了模型、下載好新模型或改了執行緒設定時，馬上在背景載入，
     * 畫面左上角立刻看得到「載入中」，而不是等到下一次翻譯才卡住。
     */
    @OptIn(FlowPreview::class)
    private fun watchModelSelection() {
        // 上次是在原生步驟中被關掉的：這次都等到真的要用時才載入，避免一開 App 就又閃退
        if (NativeGuard.interrupted.isNotEmpty()) {
            Log.w("App", "上次在「${NativeGuard.interrupted.joinToString()}」時被關閉，不預先載入模型")
            return
        }
        // 下載進度會一直更新 states，只在「已安裝的模型」有變時才重新檢查
        val installed = models.states
            .map { st -> st.filterValues { it is InstallState.Installed }.keys }
            .distinctUntilChanged()

        scope.launch {
            combine(focus.filterNotNull(), settings.state, installed, ScreenTranslateBus.source, VideoSubtitleBus.running) { u, s, _, src, video ->
                // 影片轉字幕在背景慢慢跑，開始做的時候才載入它的（大）模型；只是看看那一頁不用先載。
                // 正在處理影片時也不載別的：其他功能這時不能用，載了只會和影片搶 NPU 和記憶體
                if (u == UseCase.VIDEO_SUBTITLE || video) return@combine null
                val from = preloadDirection(u, src)
                val llmId = if (s.engineMode == EngineMode.CLOUD_ONLY) null else translator.localModel(u, from)?.id
                val needsAsr = ModePlan.slots(u).any { it.kind == ModelKind.ASR }
                listOf(
                    u, from, llmId, s.llmContext, s.llmThreads, s.llmGpu, s.modeDevices,
                    if (needsAsr) asr.modelFor(Lang.JA, u)?.id else null,
                    if (needsAsr) asr.modelFor(Lang.ZH, u)?.id else null,
                    s.asrThreads, s.asrAccel,
                )
            }
                .distinctUntilChanged()
                .debounce(400) // 快速切換分頁、拉動執行緒數的滑桿時不要每一下都載入
                .collect { key ->
                    if (key == null) return@collect
                    val u = key[0] as UseCase
                    if (u == UseCase.CAMERA || u == UseCase.SCREEN) scope.launch { ocr.prepare(u) }
                    translator.prepare(u, key[1] as Lang?)
                    if (key[7] != null) asr.warmUp(Lang.JA, u)
                    if (key[8] != null && key[8] != key[7]) asr.warmUp(Lang.ZH, u)
                }
        }
    }

    /** 預先載入時用哪個翻譯方向挑模型：相機、螢幕照目前的方向，字幕是日翻中，對話兩個方向都要。 */
    fun preloadDirection(useCase: UseCase, screenSource: Lang = ScreenTranslateBus.source.value): Lang? = when (useCase) {
        UseCase.CAMERA, UseCase.SCREEN -> screenSource
        UseCase.LIVE_SUBTITLE, UseCase.VIDEO_SUBTITLE -> Lang.JA
        UseCase.CONVERSATION -> null
    }

    /** 系統說記憶體不夠了：翻譯模型只留最近用的一個。 */
    fun onLowMemory() {
        llm.trimTo(1)
    }
}

/** 等空檔換 NPU 供電模式，見 AppGraph.waitToSwitch。 */
private const val SWITCH_WAIT_MS = 30_000L
private const val GAP_MS = 3_000L
private const val UNUSED_MS = 60_000L
private const val RECENT_MS = 5 * 60_000L
