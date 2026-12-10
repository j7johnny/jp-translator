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
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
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
)

/**
 * 語音辨識：本地 sherpa-onnx 模型為主，可選擇用雲端（相容 OpenAI 的 API）備援。
 * 所有本地辨識都在同一條執行緒上依序執行。
 */
class AsrEngine(
    private val models: ModelManager,
    private val settings: SettingsStore,
    private val openCC: OpenCC,
    private val cloudAsr: CloudAsr,
) {
    private val dispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "asr").apply { priority = Thread.MAX_PRIORITY - 1 }
    }.asCoroutineDispatcher()

    /** 最多同時留兩個辨識器在記憶體（例如日文用 ReazonSpeech、中文用 SenseVoice）。 */
    private val recognizers = LinkedHashMap<String, Loaded>(4, 0.75f, true)

    /** [configLang] 是目前設定裡的語言（SenseVoice、Whisper 的語言寫在設定裡，換語言要 setConfig）。 */
    private class Loaded(val spec: ModelSpec, val recognizer: OfflineRecognizer, var configLang: String)

    private val _status = MutableStateFlow<AsrStatus>(AsrStatus.Idle)
    /** 最近一次載入辨識模型的狀態（UI 顯示「載入中」用）。 */
    val status: StateFlow<AsrStatus> = _status.asStateFlow()

    /**
     * 選擇適合的辨識模型。[lang] 為 null 代表要自動判斷語言，此時必須用能辨識兩種語言的模型。
     */
    fun modelFor(lang: Lang?): ModelSpec? {
        val s = settings.current
        // 設定的模型不在時照備用順位找，不照畫面上的排列順序（見 ModelCatalog.fallbackRank）
        val installed = models.installedModels(ModelKind.ASR).sortedBy { ModelCatalog.fallbackRank(it.id) }
        fun pick(id: String?) = installed.firstOrNull { it.id == id }
        return when (lang) {
            Lang.JA -> pick(s.asrJaModelId)?.takeIf { Lang.JA in it.languages }
                ?: installed.firstOrNull { Lang.JA in it.languages }
            Lang.ZH -> pick(s.asrZhModelId)?.takeIf { Lang.ZH in it.languages }
                ?: installed.firstOrNull { Lang.ZH in it.languages }
            null -> listOfNotNull(pick(s.asrZhModelId), pick(s.asrJaModelId))
                .firstOrNull { it.languages.size > 1 && it.autoDetect }
                ?: installed.firstOrNull { it.languages.size > 1 && it.autoDetect }
        }
    }

    fun hasLocalModel(lang: Lang?): Boolean = modelFor(lang) != null

    private fun cloudEnabled(): Boolean {
        val s = settings.current
        return s.cloudAsrEnabled && s.cloudAsrBaseUrl.isNotBlank()
    }

    /** 預先載入常用的辨識模型，第一次說話時就不用等。 */
    suspend fun warmUp(lang: Lang?) {
        val spec = modelFor(lang) ?: return
        runCatching { withContext(dispatcher) { recognizer(spec) } }
    }

    /**
     * 辨識一段語音。[partial] 為 true 時是說話途中的即時預覽，只用本地模型、不做雲端備援。
     */
    suspend fun transcribe(samples: FloatArray, lang: Lang?, partial: Boolean = false): AsrResult {
        val s = settings.current
        val local = modelFor(lang)
        // 慢的模型（例如 Whisper）不做即時預覽，免得預覽卡住整句的正式辨識
        if (partial && local != null && !local.livePreview) return AsrResult("", lang ?: Lang.JA, "", 0)
        val useCloudFirst = !partial && cloudEnabled() &&
            (s.engineMode == EngineMode.CLOUD_FIRST || s.engineMode == EngineMode.CLOUD_ONLY || local == null)

        if (useCloudFirst) {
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
            transcribeLocal(local, samples, lang)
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

    /**
     * 用指定的本地模型辨識：不看設定裡選的是哪個模型，也不會改用雲端。
     * 影片轉字幕用，可以替單一工作指定比較準（比較慢）的模型而不影響平常的設定。
     */
    suspend fun transcribeWith(spec: ModelSpec, samples: FloatArray, lang: Lang?): AsrResult =
        try {
            transcribeLocal(spec, samples, lang)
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

    private suspend fun transcribeLocal(spec: ModelSpec, samples: FloatArray, lang: Lang?): AsrResult =
        withContext(dispatcher) {
            val loaded = recognizer(spec)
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

    /** 清掉雜訊產生的單獨標點、多餘空白；中文轉成台灣正體。 */
    private fun finish(raw: String, lang: Lang): String {
        var t = raw.trim()
        if (lang == Lang.JA || lang == Lang.ZH) {
            t = tidyCjkSpaces(t)
        }
        if (t.none { it.isLetterOrDigit() }) return ""
        if (lang == Lang.ZH && settings.current.forceTaiwanChinese) t = TaiwanTerms.toTaiwan(openCC.s2twp(t))
        return t
    }

    private fun recognizer(spec: ModelSpec): Loaded {
        val threads = settings.current.asrThreads.coerceIn(1, 8)
        val key = "${spec.id}|$threads"
        recognizers[key]?.let { return it }
        // 換掉執行緒設定不同的舊辨識器，並限制同時載入的數量
        recognizers.keys.filter { it.startsWith("${spec.id}|") }.forEach { recognizers.remove(it)?.recognizer?.release() }
        while (recognizers.size >= 2) {
            val eldest = recognizers.keys.first()
            recognizers.remove(eldest)?.recognizer?.release()
        }
        val t0 = System.currentTimeMillis()
        _status.value = AsrStatus.Loading(spec.name, t0)
        try {
            val config = buildConfig(spec, threads)
            val rec = try {
                NativeGuard.step("asr", "載入語音模型 ${spec.name}") {
                    OfflineRecognizer(assetManager = null, config = config)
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
            // buildConfig 一律從自動判斷語言開始
            val loaded = Loaded(spec, rec, configLang = "")
            recognizers[key] = loaded
            _status.value = AsrStatus.Ready(spec.name, now - t0, now)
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
            null -> throw AsrException("${spec.name} 不是語音辨識模型")
        }.apply {
            numThreads = threads
            provider = "cpu"
        }
        return OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = AudioFormat.SAMPLE_RATE, featureDim = 80),
            modelConfig = model,
            decodingMethod = "greedy_search",
        )
    }

    /** 釋放所有辨識器（例如刪除模型、改執行緒數之後）。 */
    suspend fun releaseAll() = withContext(dispatcher) {
        recognizers.values.forEach { it.recognizer.release() }
        recognizers.clear()
        _status.value = AsrStatus.Idle
    }

    companion object {
        private const val TAG = "AsrEngine"

        private val CJK_GAP =
            Regex("(?<=[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー、。，！？])\\s+(?=[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}ー、。，！？])")
        private val AFTER_FULL_WIDTH = Regex("(?<=[、。，！？；：])\\s+")

        /**
         * 中日文之間不需要空白（部分模型會在詞與詞之間插空白），全形標點後面的空白也拿掉；
         * 英文單字前後的空白留著。
         */
        fun tidyCjkSpaces(text: String): String = text.replace(CJK_GAP, "").replace(AFTER_FULL_WIDTH, "")
    }
}
