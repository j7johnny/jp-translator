package tw.jptranslator.engine.asr

import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.SettingsStore
import tw.jptranslator.core.TaiwanTerms
import tw.jptranslator.models.AsrArch
import tw.jptranslator.models.ModelChooser
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.ModelSpec
import java.util.concurrent.Executors

object AudioFormat {
    /** 所有語音處理都用 16 kHz 單聲道 float。 */
    const val SAMPLE_RATE = 16000
}

class AsrException(message: String) : Exception(message)

/** 本地語音辨識模型的狀態，給 UI 顯示用（時間都是毫秒）。 */
sealed interface AsrStatus {
    data object Idle : AsrStatus
    data class Loading(val name: String, val since: Long = 0) : AsrStatus
    data class Ready(val name: String, val loadMs: Long = 0, val at: Long = 0) : AsrStatus
    data class Error(val message: String) : AsrStatus
}

data class AsrResult(
    val text: String,
    /** 辨識出的語言；模型無法判斷時用呼叫端指定的語言或用文字猜。 */
    val lang: Lang,
    val engineLabel: String,
    val decodeMs: Long,
    /** 用哪個本地模型（[ModelSpec.id]）；雲端是空的。 */
    val modelId: String = "",
)

/**
 * 語音辨識：本地 sherpa-onnx 模型為主，可選擇用雲端（相容 OpenAI 的 API）備援。
 * 所有本地辨識都在同一條執行緒上依序執行。
 */
class AsrEngine(
    private val models: ModelManager,
    private val chooser: ModelChooser,
    private val settings: SettingsStore,
    private val openCC: OpenCC,
    private val cloudAsr: CloudAsr,
    /** 手機內建的語音辨識（[AsrArch.SYSTEM]）；單元測試沒有。 */
    private val systemAsr: SystemAsr? = null,
    /** ML Kit 語音辨識（[AsrArch.MLKIT]）；單元測試沒有。 */
    private val mlKitAsr: MlKitAsr? = null,
    /** SenseVoice NPU／GPU 版（[AsrArch.SENSE_VOICE_ACCEL]）；沒有打包 ONNX Runtime QNN 版時是 null。 */
    private val accelAsr: AccelAsr? = null,
    /** 記下實際使用時每個模型花多久。 */
    val times: AsrTimes = AsrTimes(null),
) {
    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "asr").apply { priority = Thread.MAX_PRIORITY - 1 }
    }.asCoroutineDispatcher()

    /**
     * 同時留在記憶體裡的辨識器（例如日文用 Parakeet、中文用 SenseVoice，影片轉字幕再用 Whisper），
     * 上限見 [MAX_LOADED]、[MAX_LOADED_BYTES]，最久沒用的先卸。
     */
    private val recognizers = LinkedHashMap<String, Loaded>(4, 0.75f, true)

    private class Loaded(val spec: ModelSpec, val engine: Engine)

    /** 載入好的辨識器：大多用 sherpa-onnx，它還不支援的（[AsrArch.HAAS_V15]、[AsrArch.COHERE_V2]）用 [OrtAsr]。 */
    private sealed interface Engine {
        fun release()

        /** [configLang] 是目前設定裡的語言（SenseVoice、Whisper 的語言寫在設定裡，換語言要 setConfig）。 */
        class Sherpa(val recognizer: OfflineRecognizer, var configLang: String) : Engine {
            override fun release() = recognizer.release()
        }

        class Ort(val asr: OrtAsr) : Engine {
            override fun release() = asr.close()
        }
    }

    private val _status = MutableStateFlow<AsrStatus>(AsrStatus.Idle)
    /** 最近一次載入辨識模型的狀態（UI 顯示「載入中」用）。 */
    val status: StateFlow<AsrStatus> = _status.asStateFlow()

    /**
     * [useCase] 要用的辨識模型（指定的，或照那種用法的偏好自動挑的）。
     * [lang] 為 null 代表要自動判斷語言，此時必須用能辨識兩種語言、而且會自己判斷語言的模型：
     * 日文那一格指定的符合就用它，再來是中文那一格指定的，都沒有就自動挑。
     */
    fun modelFor(lang: Lang?, useCase: UseCase = UseCase.CONVERSATION): ModelSpec? = when (lang) {
        Lang.JA -> chooser.choose(useCase, ModelSlot.ASR_JA).spec
        Lang.ZH -> chooser.choose(useCase, ModelSlot.ASR_ZH).spec
        null -> {
            val both = { s: ModelSpec -> s.languages.size > 1 && s.autoDetect }
            val ja = chooser.choose(useCase, ModelSlot.ASR_JA, both)
            val zh = chooser.choose(useCase, ModelSlot.ASR_ZH, both)
            when {
                ja.pinned -> ja.spec
                zh.pinned -> zh.spec
                else -> ja.spec ?: zh.spec
            }
        }
    }

    fun hasLocalModel(lang: Lang?, useCase: UseCase = UseCase.CONVERSATION): Boolean = modelFor(lang, useCase) != null

    private fun cloudEnabled(): Boolean {
        val s = settings.current
        return s.cloudAsrEnabled && s.cloudAsrBaseUrl.isNotBlank()
    }

    /** 預先載入常用的辨識模型，第一次說話時就不用等。 */
    suspend fun warmUp(lang: Lang?, useCase: UseCase = UseCase.CONVERSATION) {
        val spec = modelFor(lang, useCase) ?: return
        if (spec.asrArch.external) return
        if (spec.asrArch == AsrArch.SENSE_VOICE_ACCEL) {
            runCatching { withContext(dispatcher) { loadAccel(spec) } }
            return
        }
        runCatching { withContext(dispatcher) { recognizer(spec, useCase) } }
    }

    /**
     * 辨識一段語音。[partial] 為 true 時是說話途中的即時預覽，只用本地模型、不做雲端備援。
     */
    suspend fun transcribe(
        samples: FloatArray,
        lang: Lang?,
        partial: Boolean = false,
        useCase: UseCase = UseCase.CONVERSATION,
    ): AsrResult {
        val s = settings.current
        val local = modelFor(lang, useCase)
        // 慢的模型（例如 Whisper）不做即時預覽，免得預覽卡住整句的正式辨識
        if (partial && local != null && !local.livePreview) return AsrResult("", lang ?: Lang.JA, "", 0)
        // NPU 版還沒載入（第一次要編譯約 2 分鐘）：即時預覽先跳過，不要為了預覽卡住
        if (partial && local?.asrArch == AsrArch.SENSE_VOICE_ACCEL && accelAsr?.isLoaded(models.fileOf(local, local.files.first()), settings.current.asrAccel) != true) {
            return AsrResult("", lang ?: Lang.JA, "", 0)
        }
        if (!partial && cloudFirst(local)) {
            try {
                return transcribeCloud(samples, lang)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (local == null || s.engineMode == EngineMode.CLOUD_ONLY) throw AsrException(e.message ?: "雲端語音辨識失敗")
                Log.w(TAG, "雲端辨識失敗，改用本地：${e.message}")
            }
        }
        if (local == null) {
            throw AsrException(
                if (lang == null) "請先到「設定 → 語音模型」下載可同時辨識中日文的語音模型（例如 SenseVoice）"
                else "請先到「設定 → 語音模型」下載${lang.label}語音辨識模型",
            )
        }
        return try {
            transcribeLocal(local, samples, lang, useCase, partial)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!partial && cloudEnabled() && s.engineMode != EngineMode.LOCAL_ONLY) {
                transcribeCloud(samples, lang)
            } else {
                throw AsrException(e.message ?: "語音辨識失敗")
            }
        }
    }

    /** 這一句會先送雲端辨識。 */
    private fun cloudFirst(local: ModelSpec?): Boolean {
        val mode = settings.current.engineMode
        return cloudEnabled() && (mode == EngineMode.CLOUD_FIRST || mode == EngineMode.CLOUD_ONLY || local == null)
    }

    /**
     * 可不可以提前辨識（還不確定說完了沒，見 EarlyEndpoint）：辨識到一半停不下來，所以只用夠快的本地模型
     * （SenseVoice 十秒語音約 0.3 秒），雲端、慢的模型、手機內建的都不做。
     */
    fun canTranscribeEarly(lang: Lang?, useCase: UseCase): Boolean = earlyBlocker(lang, useCase) == null

    /** 不能提前辨識的原因；可以的話是 null。 */
    fun earlyBlocker(lang: Lang?, useCase: UseCase): String? {
        if (!settings.current.earlyTranslate) return "開關是關著的"
        val local = modelFor(lang, useCase) ?: return "沒有本地語音模型"
        return when {
            cloudFirst(local) -> "語音辨識用雲端"
            !local.livePreview || local.asrArch.external || local.asrArch == AsrArch.SENSE_VOICE_ACCEL -> "${local.shortName} 不適合（要用 SenseVoice 這類夠快的）"
            else -> null
        }
    }

    /** 提前辨識：和 [transcribe] 用同一個本地模型，失敗就算了（正式的會照平常的方式再辨識）。 */
    suspend fun transcribeEarly(samples: FloatArray, lang: Lang?, useCase: UseCase): AsrResult? =
        modelFor(lang, useCase)?.let { transcribeLocal(it, samples, lang, useCase) }

    /**
     * 用指定的本地模型辨識：不看設定裡選的是哪個模型，也不會改用雲端。
     * 影片轉字幕用，可以替單一工作指定比較準（比較慢）的模型而不影響平常的設定。
     * [useCase]：記運作時間用；null 是不要記（測速）。
     */
    suspend fun transcribeWith(spec: ModelSpec, samples: FloatArray, lang: Lang?, useCase: UseCase? = null): AsrResult =
        try {
            transcribeLocal(spec, samples, lang, useCase)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AsrException) {
            throw e
        } catch (e: Exception) {
            throw AsrException(e.message ?: "語音辨識失敗")
        }

    private suspend fun transcribeCloud(samples: FloatArray, lang: Lang?): AsrResult {
        val s = settings.current
        val t0 = System.currentTimeMillis()
        val raw = cloudAsr.transcribe(s.cloudAsrBaseUrl, s.cloudAsrKey, s.cloudAsrModel, samples, lang)
        val detected = lang ?: Lang.detect(raw)
        return AsrResult(finish(raw, detected), detected, "雲端・${s.cloudAsrModel}", System.currentTimeMillis() - t0)
    }

    /** 不是 sherpa-onnx 的辨識方式（手機內建、ML Kit）：各自有自己的執行緒，不佔用 [dispatcher]。 */
    private val AsrArch?.external: Boolean get() = this == AsrArch.SYSTEM || this == AsrArch.MLKIT

    private suspend fun transcribeExternal(spec: ModelSpec, samples: FloatArray, lang: Lang?): AsrResult {
        // 這兩種都不會自己判斷語言：沒指定時（不該發生：modelFor(null) 不會選它們）當作日文
        val l = lang ?: Lang.JA
        val t0 = System.currentTimeMillis()
        val raw = when (spec.asrArch) {
            AsrArch.SYSTEM -> (systemAsr ?: throw AsrException("這個版本沒有內建語音辨識")).transcribe(samples, l)
            AsrArch.MLKIT -> (mlKitAsr ?: throw AsrException("這個版本沒有 ML Kit 語音辨識")).transcribe(samples, l)
            else -> throw AsrException("${spec.name} 不是這種辨識方式")
        }
        return AsrResult(finish(raw, l), l, "本地・${spec.shortName}", System.currentTimeMillis() - t0)
    }

    /** SenseVoice NPU 版實際用的執行位置（還沒載入是 null）。 */
    @Volatile
    var accelUsed: AsrAccel? = null
        private set

    /** 在 [dispatcher] 上呼叫：載入 SenseVoice NPU 版（第一次用 NPU 要編譯約 2 分鐘，狀態顯示「載入中」）。 */
    private fun loadAccel(spec: ModelSpec): AccelAsr {
        val accel = accelAsr ?: throw AsrException("這個版本沒有 NPU／GPU 語音辨識")
        val model = models.fileOf(spec, spec.files.first { it.path.endsWith(".onnx") })
        val tokens = models.fileOf(spec, spec.files.first { it.path == "tokens.txt" })
        val want = settings.current.asrAccel
        if (accel.isLoaded(model, want)) return accel
        val t0 = System.currentTimeMillis()
        _status.value = AsrStatus.Loading(spec.name, t0)
        try {
            val used = NativeGuard.step("asr", "載入語音模型 ${spec.name}（${want.label}）") {
                accel.load(model, tokens, want, settings.current.asrThreads.coerceIn(1, 8)) {
                    _status.value = AsrStatus.Loading("${spec.shortName}（第一次在 NPU 上編譯，約 2 分鐘）", t0)
                }
            }
            accelUsed = used
            val now = System.currentTimeMillis()
            _status.value = AsrStatus.Ready("${spec.shortName}（${used.label}）", now - t0, now)
            return accel
        } catch (e: Throwable) {
            _status.value = AsrStatus.Error(e.message ?: "無法載入 ${spec.name}")
            if (e is AsrException) throw e
            throw AsrException("無法載入 ${spec.name}（${e.javaClass.simpleName}: ${e.message}）")
        }
    }

    private suspend fun transcribeAccel(spec: ModelSpec, samples: FloatArray, lang: Lang?): AsrResult =
        withContext(dispatcher) {
            val t0 = System.currentTimeMillis()
            fun once(): Pair<String, Lang?> {
                val accel = loadAccel(spec)
                return NativeGuard.step("asr", "用 ${spec.name}（${accelUsed?.label ?: ""}）辨識語音") { accel.transcribe(samples, lang) }
            }
            var out: Pair<String, Lang?>? = null
            while (out == null) {
                out = try {
                    once()
                } catch (e: AsrException) {
                    throw e
                } catch (e: Exception) {
                    // 載入成功、辨識時才失敗：「自動」的話換下一個（NPU → GPU → CPU）重新辨識這一段
                    val used = accelUsed
                    if (settings.current.asrAccel != AsrAccel.AUTO || used == null || used == AsrAccel.CPU) throw e
                    Log.w(TAG, "SenseVoice 在 ${used.label} 上辨識失敗，換下一個", e)
                    accelAsr?.avoid(used)
                    accelAsr?.release()
                    null
                }
            }
            val (raw, found) = out
            val detected = lang ?: found ?: Lang.detect(raw)
            AsrResult(finish(raw, detected), detected, "本地・SenseVoice（${accelUsed?.label ?: "NPU 版"}）", System.currentTimeMillis() - t0)
        }

    /** 用本地模型辨識，並記下花多久（[useCase] 是 null 時不記）。 */
    private suspend fun transcribeLocal(spec: ModelSpec, samples: FloatArray, lang: Lang?, useCase: UseCase?, partial: Boolean = false): AsrResult {
        val r = decodeLocal(spec, samples, lang, useCase).copy(modelId = spec.id)
        if (useCase != null) {
            if (partial) times.preview(spec.id, useCase, r.decodeMs)
            else times.sentence(spec.id, useCase, samples.size * 1000L / AudioFormat.SAMPLE_RATE, r.decodeMs)
        }
        return r
    }

    /** 載入 [spec]（已經載好就馬上回來），回傳花了幾毫秒。測速用。 */
    suspend fun load(spec: ModelSpec): Long = withContext(dispatcher) {
        val t0 = System.nanoTime()
        recognizer(spec, null)
        (System.nanoTime() - t0) / 1_000_000
    }

    private suspend fun decodeLocal(spec: ModelSpec, samples: FloatArray, lang: Lang?, useCase: UseCase?): AsrResult =
        if (spec.asrArch.external) transcribeExternal(spec, samples, lang)
        else if (spec.asrArch == AsrArch.SENSE_VOICE_ACCEL) transcribeAccel(spec, samples, lang)
        else withContext(dispatcher) {
            val loaded = when (val engine = recognizer(spec, useCase).engine) {
                is Engine.Ort -> return@withContext transcribeOrt(spec, engine.asr, samples, lang)
                is Engine.Sherpa -> engine
            }
            val rec = loaded.recognizer
            // SenseVoice、Whisper 的語言設定在辨識時才讀取，可以直接換；空字串 = 自動判斷
            val want = lang?.code ?: ""
            if (loaded.configLang != want) {
                val mc = rec.config.modelConfig
                val changed = when (spec.asrArch) {
                    AsrArch.SENSE_VOICE -> mc.copy(senseVoice = mc.senseVoice.copy(language = want))
                    AsrArch.WHISPER -> mc.copy(whisper = mc.whisper.copy(language = want))
                    else -> null
                }
                if (changed != null) rec.setConfig(rec.config.copy(modelConfig = changed))
                loaded.configLang = want
            }
            val t0 = System.currentTimeMillis()
            val stream = rec.createStream()
            try {
                if (spec.asrArch == AsrArch.QWEN3_ASR && lang != null) {
                    stream.setOption("language", if (lang == Lang.JA) "Japanese" else "Chinese")
                }
                if (spec.asrArch == AsrArch.WHISPER) {
                    // 預設一秒最多輸出 6 個符號：日文講得快一點，句子後半就會被切掉
                    stream.setOption("max_tokens_per_second", WHISPER_TOKENS_PER_SECOND)
                }
                if (spec.asrArch == AsrArch.COHERE_TRANSCRIBE) {
                    // 沒有指定語言時（不該發生：modelFor(null) 不會選它）用這個模型的第一個語言
                    stream.setOption("language", (lang ?: spec.languages.first()).code)
                }
                stream.acceptWaveform(samples, AudioFormat.SAMPLE_RATE)
                NativeGuard.step("asr", "用 ${spec.name} 辨識語音") { rec.decode(stream) }
                val r = rec.getResult(stream)
                val detected = when {
                    spec.languages.size == 1 -> spec.languages.first()
                    !spec.autoDetect -> lang ?: spec.languages.first()
                    r.lang.contains("ja") -> Lang.JA
                    r.lang.contains("zh") || r.lang.contains("yue") -> Lang.ZH
                    lang != null -> lang
                    else -> Lang.detect(r.text)
                }
                AsrResult(finish(r.text, detected), detected, "本地・${spec.name}", System.currentTimeMillis() - t0)
            } finally {
                stream.release()
            }
        }

    /** 直接用 ONNX Runtime 跑的模型。這兩種都不會說出它判斷的語言：沒指定時用這個模型的第一個語言。 */
    private fun transcribeOrt(spec: ModelSpec, engine: OrtAsr, samples: FloatArray, lang: Lang?): AsrResult {
        val want = lang?.takeIf { it in spec.languages } ?: spec.languages.first()
        val t0 = System.currentTimeMillis()
        val raw = NativeGuard.step("asr", "用 ${spec.name} 辨識語音") { engine.transcribe(samples, want) }
        return AsrResult(finish(raw, want), want, "本地・${spec.name}", System.currentTimeMillis() - t0)
    }

    /** 清掉雜訊產生的單獨標點、多餘空白；中文轉成台灣正體。 */
    private fun finish(raw: String, lang: Lang): String {
        var t = raw.trim()
        if (lang == Lang.JA || lang == Lang.ZH) {
            t = fullWidthMarks(tidyCjkSpaces(t), lang)
        }
        if (t.none { it.isLetterOrDigit() }) return ""
        if (lang == Lang.ZH && settings.current.forceTaiwanChinese) t = TaiwanTerms.toTaiwan(openCC.s2twp(t))
        return t
    }

    private fun recognizer(spec: ModelSpec, useCase: UseCase?): Loaded {
        val threads = settings.current.asrThreads.coerceIn(1, 8)
        val key = "${spec.id}|$threads"
        recognizers[key]?.let { return it }
        // 換掉執行緒設定不同的舊辨識器，並限制同時載入的數量與大小（最久沒用的先卸）
        recognizers.keys.filter { it.startsWith("${spec.id}|") }.forEach { recognizers.remove(it)?.engine?.release() }
        while (recognizers.isNotEmpty() &&
            (recognizers.size >= MAX_LOADED || recognizers.values.sumOf { it.spec.totalBytes } + spec.totalBytes > MAX_LOADED_BYTES)
        ) {
            val eldest = recognizers.keys.first()
            recognizers.remove(eldest)?.engine?.release()
        }
        val t0 = System.currentTimeMillis()
        _status.value = AsrStatus.Loading(spec.name, t0)
        try {
            val engine = try {
                NativeGuard.step("asr", "載入語音模型 ${spec.name}") {
                    if (spec.asrArch == AsrArch.HAAS_V15 || spec.asrArch == AsrArch.COHERE_V2) {
                        Engine.Ort(OrtAsr.load(spec.asrArch, threads) { name -> models.fileOf(spec, spec.files.first { it.path == name }) })
                    } else {
                        // buildConfig 一律從自動判斷語言開始
                        Engine.Sherpa(OfflineRecognizer(assetManager = null, config = buildConfig(spec, threads)), configLang = "")
                    }
                }
            } catch (e: IllegalArgumentException) {
                throw AsrException("無法載入 ${spec.name}，請刪除後重新下載")
            } catch (t: Throwable) {
                // 原生函式庫載入失敗（UnsatisfiedLinkError 等）不是 Exception，轉成一般錯誤避免閃退
                Log.e(TAG, "載入 ${spec.name} 失敗", t)
                throw AsrException("無法載入 ${spec.name}（${t.javaClass.simpleName}: ${t.message}）")
            }
            val now = System.currentTimeMillis()
            Log.i(TAG, "載入 ${spec.name} 花了 ${now - t0} ms")
            val loaded = Loaded(spec, engine)
            recognizers[key] = loaded
            _status.value = AsrStatus.Ready(spec.name, now - t0, now)
            if (useCase != null) times.loaded(spec.id, useCase, now - t0)
            return loaded
        } catch (e: Throwable) {
            _status.value = AsrStatus.Error(e.message ?: "無法載入 ${spec.name}")
            throw e
        }
    }

    private fun buildConfig(spec: ModelSpec, threads: Int): OfflineRecognizerConfig {
        fun path(name: String) = models.fileOf(spec, spec.files.first { it.path == name }).path
        val dir = models.dirOf(spec).path
        val model = when (spec.asrArch) {
            AsrArch.SENSE_VOICE -> OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = path("model.int8.onnx"),
                    language = "",
                    useInverseTextNormalization = true,
                ),
                tokens = path("tokens.txt"),
            )
            AsrArch.QWEN3_ASR -> OfflineModelConfig(
                qwen3Asr = OfflineQwen3AsrModelConfig(
                    convFrontend = path("conv_frontend.onnx"),
                    encoder = path("encoder.int8.onnx"),
                    decoder = path("decoder.int8.onnx"),
                    tokenizer = "$dir/tokenizer",
                    maxNewTokens = 256,
                ),
                tokens = "",
            )
            AsrArch.TRANSDUCER -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = path(spec.files.first { it.path.startsWith("encoder") }.path),
                    decoder = path(spec.files.first { it.path.startsWith("decoder") }.path),
                    joiner = path(spec.files.first { it.path.startsWith("joiner") }.path),
                ),
                tokens = path("tokens.txt"),
                modelType = "transducer",
            )
            // 日文專用的 FastConformer＋TDT（Haas v1.0）：解碼的方式和一般 transducer 不同，要指定 nemo_transducer
            AsrArch.NEMO_TRANSDUCER -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = path("encoder.quantized.onnx"),
                    decoder = path("decoder.onnx"),
                    joiner = path("joiner.onnx"),
                ),
                tokens = path("tokens.txt"),
                modelType = "nemo_transducer",
            )
            AsrArch.MOONSHINE -> OfflineModelConfig(
                moonshine = OfflineMoonshineModelConfig(
                    encoder = path("encoder_model.ort"),
                    mergedDecoder = path("decoder_model_merged.ort"),
                ),
                tokens = path("tokens.txt"),
            )
            AsrArch.NEMO_CTC -> OfflineModelConfig(
                nemo = OfflineNemoEncDecCtcModelConfig(model = path("model.int8.onnx")),
                tokens = path("tokens.txt"),
            )
            AsrArch.FIRE_RED_CTC -> OfflineModelConfig(
                fireRedAsrCtc = OfflineFireRedAsrCtcModelConfig(model = path("model.int8.onnx")),
                tokens = path("tokens.txt"),
            )
            AsrArch.FIRE_RED_AED -> OfflineModelConfig(
                fireRedAsr = OfflineFireRedAsrModelConfig(
                    encoder = path("encoder.int8.onnx"),
                    decoder = path("decoder.int8.onnx"),
                ),
                tokens = path("tokens.txt"),
            )
            AsrArch.COHERE_TRANSCRIBE -> OfflineModelConfig(
                // 這個模型不會自己判斷語言：這裡先給日文，實際辨識時再用 stream 的 language 選項指定
                cohereTranscribe = OfflineCohereTranscribeModelConfig(
                    encoder = path("encoder.int8.onnx"),
                    decoder = path("decoder.int8.onnx"),
                    language = Lang.JA.code,
                    usePunct = true,
                    useItn = true,
                ),
                tokens = path("tokens.txt"),
            )
            AsrArch.WHISPER -> OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = path(spec.files.first { "encoder" in it.path }.path),
                    decoder = path(spec.files.first { "decoder" in it.path }.path),
                    language = "",
                    task = "transcribe",
                ),
                tokens = path(spec.files.first { it.path.endsWith("tokens.txt") }.path),
                modelType = "whisper",
            )
            AsrArch.HAAS_V15, AsrArch.COHERE_V2, AsrArch.SYSTEM, AsrArch.MLKIT, AsrArch.SENSE_VOICE_ACCEL, null -> throw AsrException("${spec.name} 不是 sherpa-onnx 的語音辨識模型")
        }.apply {
            numThreads = threads
            provider = "cpu"
        }
        return OfflineRecognizerConfig(
            // Haas 用 128 維的特徵；其他的不是 80 維就是模型自己會改
            featConfig = FeatureConfig(sampleRate = AudioFormat.SAMPLE_RATE, featureDim = if (spec.asrArch == AsrArch.NEMO_TRANSDUCER) 128 else 80),
            modelConfig = model,
            decodingMethod = "greedy_search",
        )
    }

    /** 釋放所有辨識器（例如刪除模型、改執行緒數之後）。 */
    suspend fun releaseAll() = withContext(dispatcher) {
        recognizers.values.forEach { it.engine.release() }
        recognizers.clear()
        accelAsr?.release()
        accelUsed = null
        _status.value = AsrStatus.Idle
    }

    companion object {
        private const val TAG = "AsrEngine"

        /** 最多同時留幾個辨識器（各種用法的日文、中文模型可能都不一樣）。 */
        private const val MAX_LOADED = 3
        private const val WHISPER_TOKENS_PER_SECOND = "15"

        /** 加起來最大多少（照模型檔的大小算）；一個自己就超過時還是可以載入，只是會先把其他的卸掉。 */
        private const val MAX_LOADED_BYTES = 3L * 1024 * 1024 * 1024

        private val CJK_GAP =
            Regex("(?<=[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー、。，！？])\\s+(?=[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー、。，！？])")
        private val AFTER_FULL_WIDTH = Regex("(?<=[、。，！？；：])\\s+")

        /**
         * 中日文之間不需要空白（部分模型會在詞與詞之間插空白），全形標點後面的空白也拿掉；
         * 英文單字前後的空白留著。
         */
        fun tidyCjkSpaces(text: String): String = text.replace(CJK_GAP, "").replace(AFTER_FULL_WIDTH, "")

        private val HALF_MARK = Regex("(?<=[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー])[,?!]+")

        /** 有的模型（Haas、Cohere）用半形的 , ? !：接在中日文字後面的換成全形，斷句和字幕才一致。 */
        fun fullWidthMarks(text: String, lang: Lang): String = text.replace(HALF_MARK) { m ->
            m.value.map { c -> when (c) { '?' -> '？'; '!' -> '！'; else -> if (lang == Lang.JA) '、' else '，' } }.joinToString("")
        }
    }
}
