package tw.jptranslator.engine.npu

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.jptranslator.core.Lang
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.core.TaiwanTerms
import tw.jptranslator.engine.asr.AsrEngine
import tw.jptranslator.engine.asr.AudioFormat
import tw.jptranslator.engine.experiment.BusyLoad
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.llm.LlmModel
import tw.jptranslator.engine.llm.LocalLlm
import tw.jptranslator.engine.llm.RoutingLlmBackend
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.selftest.SelfTestScenes
import tw.jptranslator.engine.selftest.SelfTestScore
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.translate.TranslationService
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.models.AsrArch
import tw.jptranslator.models.ModelChooser
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.VideoSubtitleBus
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * NPU 檢測用到的手機和引擎（真的那一份；流程和判定在 [NpuCheck]，不依賴這裡）。
 *
 * 翻譯不走 TranslationService.translate：NPU 加速沒開時它一律用 CPU（那正是檢測要解開的鎖），
 * 所以這裡直接叫 [LocalLlm] 把模型放到指定的地方，提示、清理譯文的方式和平常翻譯一樣。
 */
class NpuCheckDevice(
    private val app: Context,
    private val settings: SettingsStore,
    private val models: ModelManager,
    private val chooser: ModelChooser,
    private val translator: TranslationService,
    private val llm: LocalLlm,
    private val llmBackend: RoutingLlmBackend,
    private val ocr: OcrEngine,
    private val asr: AsrEngine,
    private val openCC: OpenCC,
) : NpuCheckEnv {

    /** 測試圖（畫一次，整次檢測共用）。 */
    @Volatile
    private var scene: SelfTestScenes.Scene? = null

    private val audio = HashMap<String, FloatArray>()

    override fun now(): Long = SystemClock.elapsedRealtime()

    override fun batteryPercent(): Int? {
        val battery = app.getSystemService(BatteryManager::class.java) ?: return null
        return runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrNull()?.takeIf { it in 0..100 }
    }

    override fun videoRunning(): Boolean = VideoSubtitleBus.running.value

    override fun obstacles(): List<String> = buildList {
        // 這兩個一直在用文字辨識／語音辨識和翻譯：一起跑的話量到的時間不準，它們的翻譯也會被檢測卡住
        if (ScreenTranslateBus.running.value) add("螢幕翻譯正在執行，先停止螢幕翻譯")
        if (SubtitleBus.running.value) add("即時字幕正在執行，先停止即時字幕")
        // 省電模式會限制 CPU：CPU 量起來特別慢，NPU 會顯得比實際上快
        if (runCatching { app.getSystemService(PowerManager::class.java)?.isPowerSaveMode }.getOrNull() == true) {
            add("省電模式開著，量到的速度會不準，先關掉省電模式")
        }
        if (llmBackend.npuHung) add("NPU 剛才沒有回應，重新開啟 App 之後才能再檢測")
    }

    override fun chip(): NpuChip {
        val maker = Build.SOC_MANUFACTURER.orEmpty()
        val name = listOf(maker, Build.SOC_MODEL.orEmpty()).filter { it.isNotBlank() && it != Build.UNKNOWN }.joinToString(" ")
        return when {
            !llmBackend.npuBundled -> NpuChip(name, false, "這個版本的 App 沒有包含 NPU 的執行環境")
            // 和 AppGraph.npuMaybe 同一個條件：NPU 的執行環境（Qualcomm GenieX）只認 Snapdragon
            !(maker.equals("QTI", true) || maker.contains("Qualcomm", true)) ->
                NpuChip(name, false, "這支手機的晶片不是 Snapdragon，NPU 加速只支援 Snapdragon")
            else -> NpuChip(name, true)
        }
    }

    private fun useCase(use: NpuUse): UseCase = when (use) {
        NpuUse.TEXT -> UseCase.CONVERSATION
        NpuUse.VISION -> UseCase.SCREEN
        NpuUse.SPEECH -> UseCase.LIVE_SUBTITLE
    }

    /**
     * [use] 實際會用的翻譯模型。它的檔案格式 NPU 不會算時（打開 NPU 加速之後它本來就會留在 CPU），
     * 改用另一個放得上 NPU 的已下載模型來測，不然整個檢測會因為「現在剛好選了這個模型」而沒過。
     */
    private fun spec(use: NpuUse): ModelSpec? {
        val chosen = translator.localModel(useCase(use), Lang.JA)
        if (chosen != null && ModelFacts.npuUnsupported(chosen) == null) return chosen
        return translator.localModels(Lang.JA).firstOrNull { ModelFacts.npuUnsupported(it) == null } ?: chosen
    }

    override fun model(use: NpuUse): NpuModel? = spec(use)?.let { NpuModel(it.id, it.name) }

    /** 字幕實際會用的語音辨識模型；它不是在 CPU 上跑的（手機內建的服務、NPU 版）時，改用另一個已下載、在 CPU 上跑的。 */
    private fun asrSpec(): ModelSpec? {
        fun onCpu(s: ModelSpec) = Lang.JA in s.languages && !s.bundled &&
            s.asrArch != AsrArch.SYSTEM && s.asrArch != AsrArch.MLKIT && s.asrArch != AsrArch.SENSE_VOICE_ACCEL
        return asr.modelFor(Lang.JA, UseCase.LIVE_SUBTITLE)?.takeIf(::onCpu)
            ?: models.installedModels(ModelKind.ASR).firstOrNull { !it.retired && onCpu(it) }
    }

    override fun missing(item: NpuItem): String? = when (item) {
        // 沒下載文字辨識模型的人，相機和螢幕平常用的是手機內建的（Google ML Kit）：檢測也用它測，不略過。
        // 下載的那個壞掉時（paddleError），文字辨識本來就會自己改用內建的，所以也照常測
        NpuItem.VISION -> null
        NpuItem.SPEECH -> if (asrSpec() == null) "還沒下載語音辨識模型" else null
        else -> null
    }

    /** 這次文字辨識用的是手機內建的（沒下載文字辨識模型，或下載的那個現在不能用）。 */
    private fun usesBuiltInOcr(): Boolean =
        chooser.choose(UseCase.SCREEN, ModelSlot.OCR).spec?.takeIf { !it.bundled } == null || ocr.paddleError.value != null

    override fun sentences(): List<String> = TranslationService.BENCH_TEXTS

    private fun llmModel(spec: ModelSpec, where: NpuWhere): LlmModel =
        LlmModel(models.primaryFile(spec), spec.name, if (where == NpuWhere.NPU) LlmDevice.NPU else LlmDevice.CPU)

    /** [model] 實際放在哪裡。指定 NPU 的那一份只能放 NPU（放不上去載入就失敗），查不到時就是指定的地方。 */
    private fun placed(model: LlmModel, where: NpuWhere): NpuWhere = when (llm.placementOf(model)) {
        LlmDevice.NPU -> NpuWhere.NPU
        null -> where
        else -> NpuWhere.CPU
    }

    override suspend fun load(model: NpuModel, where: NpuWhere): NpuLoad {
        val spec = models.spec(model.id)?.takeIf { models.isInstalled(it) } ?: return NpuLoad(null, "找不到翻譯模型，可能被刪除了")
        if (where == NpuWhere.NPU) {
            if (llmBackend.npuHung) return NpuLoad(null, "NPU 沒有回應，重新開啟 App 之後才能再檢測")
            ModelFacts.npuUnsupported(spec)?.let {
                return NpuLoad(null, "已下載的翻譯模型都不能放上 NPU（檔案格式不支援）", "${spec.name}：NPU 不會算 $it 這種格式")
            }
        }
        val m = llmModel(spec, where)
        return try {
            llm.ensureLoaded(m)
            NpuLoad(placed(m, where))
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val raw = t.message ?: t.javaClass.simpleName
            // GenieXLlmBackend 啟動失敗時的訊息開頭（「NPU（GenieX）無法初始化：…」）。
            // NPU 的執行環境要到第一次載入模型才會啟動，所以驅動有沒有問題只能在這裡看出來
            val driver = where == NpuWhere.NPU && DRIVER_FAILED in raw
            val problem = when {
                driver -> "NPU 的驅動程式啟動不了"
                where == NpuWhere.NPU && llmBackend.npuHung -> "把翻譯模型放上 NPU 時，NPU 沒有回應"
                where == NpuWhere.NPU -> "翻譯模型放不上 NPU"
                else -> "翻譯模型在 CPU 上載入失敗"
            }
            NpuLoad(null, problem, raw, driver)
        }
    }

    override suspend fun translate(model: NpuModel, where: NpuWhere, text: String, use: NpuUse): NpuText {
        val spec = models.spec(model.id) ?: throw IllegalStateException("找不到翻譯模型")
        val m = llmModel(spec, where)
        val purpose = when (use) {
            NpuUse.TEXT -> Purpose.CONVERSATION
            NpuUse.VISION -> Purpose.SCREEN
            NpuUse.SPEECH -> Purpose.SUBTITLE
        }
        // 和 TranslationService 一樣的長度上限、一樣的提前停止條件
        val raw = llm.generate(m, spec.sampling, (text.length * 3 + 48).coerceIn(64, 768), stop = Prompts::localStop) { template ->
            Prompts.localPrompt(spec.promptStyle, text, Lang.JA, Lang.ZH, emptyList(), purpose) { system, user -> template(system, user) }
        }
        val cleaned = Prompts.clean(raw)
        val out = if (settings.current.forceTaiwanChinese) TaiwanTerms.toTaiwan(openCC.s2twp(cleaned)) else cleaned
        return NpuText(out, placed(m, where))
    }

    override suspend fun readTestImage(): NpuPage {
        val s = scene ?: run {
            // 之前把文字辨識也放上 NPU 的：先放掉，這次檢測重新載入到 CPU（檢測期間 NPU 加速是關的）
            if (settings.current.ocrNpu) ocr.release()
            withContext(Dispatchers.Default) { SelfTestScenes.render(SCENE) }.also { scene = it }
        }
        val blocks = ocr.recognize(s.bitmap, Lang.JA, UseCase.SCREEN, settings.current.mergeVertical, thorough = true)
        val found = blocks.map { SelfTestScore.Found(Box(it.box.left, it.box.top, it.box.right, it.box.bottom), it.text) }
        val matches = SelfTestScore.match(s.expected, found)
        return NpuPage(
            texts = blocks.filter { it.translatable }.map { it.text },
            accuracy = SelfTestScore.overall(matches),
            engine = ocr.lastTiming.value?.engine.orEmpty(),
            builtIn = usesBuiltInOcr(),
            misread = matches.filter { it.accuracy < 1f }.map { "${it.expected} → ${it.read.ifBlank { "（沒有讀到）" }}" },
        )
    }

    override fun clips(): List<NpuClip> = CLIPS.map { (name, anchors) ->
        NpuClip(name, samples(name).size * 1000L / AudioFormat.SAMPLE_RATE, anchors)
    }

    /** 內建的測試錄音（16 kHz、單聲道、16 位元的 WAV；Mozilla Common Voice 日文，CC0）。 */
    private fun samples(name: String): FloatArray = synchronized(audio) {
        audio.getOrPut(name) {
            val bytes = app.assets.open("asr_test_$name.wav").use { it.readBytes() }
            val pcm = ByteBuffer.wrap(bytes, WAV_HEADER, bytes.size - WAV_HEADER).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }
        }
    }

    override suspend fun transcribe(clip: NpuClip): String {
        val spec = asrSpec() ?: throw IllegalStateException("還沒下載語音辨識模型")
        // useCase = null：不要記進「語音辨識平常花多久」的統計
        return asr.transcribeWith(spec, samples(clip.name), Lang.JA, useCase = null).text.trim()
    }

    override fun busy(): AutoCloseable = BusyLoad()

    override suspend fun restore() {
        // 辨識可能還在讀那張圖（被取消時）：不回收，交給 GC
        scene = null
        // 文字辨識：下次用的時候照當時的設定重新載入（要不要放 NPU）
        if (settings.current.ocrNpu) ocr.release()
        // 檢測載入的翻譯模型（NPU 上的、CPU 上的）全部放掉：之後哪個功能要用，照設定載入到該在的地方
        llm.unload()
    }

    companion object {
        private const val WAV_HEADER = 44
        private const val SCENE = "app"

        /** NPU 的執行環境啟動失敗時，錯誤訊息裡會有的字（見 GenieXLlmBackend）。 */
        const val DRIVER_FAILED = "無法初始化"

        /**
         * 三段錄音裡應該聽得到的字。只挑每個語音辨識模型寫法都一樣的片段——數字（「7時」「七時」「50円」）、
         * 「3ヶ月／三か月」這種每個模型不一樣的不比。
         * 這是用電腦上的 Whisper large-v3-turbo 聽出來的，沒有人工對過原始的逐字稿。
         */
        private val CLIPS = listOf(
            "short" to listOf("午後", "時です"),
            "middle" to listOf("アメリカで英語を", "勉強しました"),
            "long" to listOf("うちの中学は", "弁当", "学校販売のパンを買う", "寝ました"),
        )
    }
}

/**
 * 檢測的結果存在設定裡；「正在跑第幾項」另外寫成一個檔案（[marker]）：
 * 設定是晚一點才寫進磁碟的，NPU 的驅動把 App 弄掛時會來不及；這個檔案每次都馬上寫完才往下做。
 */
class NpuCheckPrefs(private val settings: SettingsStore, private val marker: File) : NpuCheckStore {

    override fun running(): Int? {
        if (!marker.exists()) return null
        return runCatching { marker.readText().trim().toInt() }.getOrDefault(0)
    }

    override fun markRunning(number: Int) {
        runCatching {
            FileOutputStream(marker).use {
                it.write(number.toString().toByteArray())
                it.fd.sync()
            }
        }
    }

    override fun clearRunning() {
        runCatching { marker.delete() }
    }

    override fun load(): NpuSaved = settings.current.let { NpuSaved(it.npuCheck, it.npuVisionOk, it.npuSpeechOk, it.npuCheckReport, it.npuEnabled) }

    override fun save(saved: NpuSaved) {
        settings.update {
            it.copy(
                npuCheck = saved.state,
                npuVisionOk = saved.visionOk,
                npuSpeechOk = saved.speechOk,
                npuCheckReport = saved.report,
                // 沒通過的結果不能配「已開啟」（Settings.npuAllowed 也會擋，這裡讓開關的樣子一致）
                npuEnabled = saved.enabled && saved.state.usable,
            )
        }
        // 馬上寫進磁碟：接下來就要動 NPU 了，出事時「NPU 加速已經關掉」一定要留得住
        settings.flush()
    }
}
