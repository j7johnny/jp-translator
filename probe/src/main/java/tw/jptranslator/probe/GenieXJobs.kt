package tw.jptranslator.probe

import android.content.Context
import android.os.Bundle
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.ModelManagerWrapper
import com.geniex.sdk.bean.ChatMessage
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.HubSource
import com.geniex.sdk.bean.LlmCreateInput
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.ModelConfig
import com.geniex.sdk.bean.ModelPullInput
import com.geniex.sdk.bean.ModelType
import com.geniex.sdk.bean.ProfilingData
import com.geniex.sdk.bean.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Qualcomm GenieX（Maven：com.qualcomm.qti:geniex-android）：
 *  - llama_cpp 執行環境：GenieX 內附預編譯的 llama.cpp，含 Hexagon（NPU）、OpenCL（GPU）、CPU 後端，直接吃 GGUF
 *  - qairt 執行環境：Qualcomm AI Hub 預先編好給這顆晶片的模型（只能跑在 NPU）
 */
object GenieXJobs {

    /** 測試用的提示：一段日文，要求翻成繁體中文（輸出有意義，順便看 NPU 算出來的字對不對）。 */
    const val SOURCE_JA =
        "東京駅から新幹線に乗って京都へ向かいました。車内では駅弁を食べながら、窓の外に広がる富士山の景色を楽しみました。" +
            "京都に着いてからは、まず清水寺を訪れ、その後は祇園の古い町並みを散策しました。夜は旅館に泊まり、温泉に入ってゆっくり休みました。" +
            "翌朝は早起きして伏見稲荷大社の千本鳥居を歩き、昼には錦市場で湯豆腐と抹茶のお菓子を味わいました。"
    const val INSTRUCTION = "請把下面的日文翻譯成繁體中文，只輸出譯文：\n"

    /** Qwen3 的 ChatML 格式（關掉思考），GGUF 用；AI Hub 的模型改用它自己的對話格式。 */
    fun qwenPrompt(user: String) =
        "<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"

    fun initSdk(context: Context, out: Out): Boolean {
        val latch = CountDownLatch(1)
        var err: String? = null
        val t0 = System.nanoTime()
        try {
            GenieXSdk.getInstance().init(context, object : GenieXSdk.InitCallback {
                override fun onSuccess() = latch.countDown()
                override fun onFailure(reason: String) {
                    err = reason
                    latch.countDown()
                }
            })
        } catch (e: Throwable) {
            out.line("GenieX 初始化丟出例外：$e")
            return false
        }
        if (!latch.await(60, TimeUnit.SECONDS)) {
            out.line("GenieX 初始化 60 秒沒有回應")
            return false
        }
        out.line("GenieX 初始化：${err?.let { "失敗：$it" } ?: "成功"}（%.1f 秒）".format((System.nanoTime() - t0) / 1e9))
        return err == null
    }

    fun info(context: Context, out: Out, result: Bundle) {
        if (!BuildConfig.WITH_GENIEX) {
            out.line("這個 APK 建置時關閉了 GenieX（-PprobeGeniex=false），略過")
            return
        }
        if (!initSdk(context, out)) return
        val sdk = GenieXSdk.getInstance()
        out.line("GenieX SDK 版本：${runCatching { sdk.getSdkVersion() }.getOrElse { "讀不到（$it）" }}（Maven ${BuildConfig.GENIEX_VERSION}）")
        for (p in listOf(GenieXSdk.PLUGIN_ID_LLAMA_CPP, GenieXSdk.PLUGIN_ID_QAIRT)) {
            out.line("外掛 $p 版本：${runCatching { sdk.getPluginVersion(p) }.getOrElse { "讀不到（$it）" }}")
        }
        out.line("QAIRT 執行環境路徑：${runCatching { sdk.getQairtRuntimePath() }.getOrElse { "讀不到（$it）" }}")
        runBlocking {
            val chipset = runCatching { ModelManagerWrapper.detectChipset() }.getOrElse { "（偵測失敗：$it）" } ?: "（偵測失敗：null）"
            out.line("GenieX 偵測到的晶片：$chipset")
            if (!chipset.startsWith("（")) result.putString(Jobs.R_CHIPSET, chipset)
            runCatching { ModelManagerWrapper.listChipsets() }
                .onSuccess { l -> out.line("GenieX 支援的晶片：" + l.joinToString("；") { "${it.name}（${it.aliases.joinToString("/")}）" }) }
                .onFailure { out.line("列出晶片失敗：$it") }
            runCatching { ModelManagerWrapper.listHubModels(chipset) }
                .onSuccess { l ->
                    out.line("AI Hub 上給這顆晶片的預編譯模型（${l.size} 個）：")
                    l.forEach { m -> out.line("  ${m.name}（${m.model_type}）") }
                }
                .onFailure { out.line("列出 AI Hub 模型失敗：$it") }
        }
        Jobs.appendLogcat(out, Regex("geniex|qairt|qnn|hexagon|htp|chipset", RegexOption.IGNORE_CASE), maxLines = 40)
    }

    // 偏好的 AI Hub 模型（小的優先，翻譯能力比較好的優先）
    private val PREFERRED = listOf(
        "qwen3.?1[._-]?7b", "qwen2[._-]?5.?1[._-]?5b", "llama.?3[._-]?2.?1b", "qwen3.?0[._-]?6b",
        "qwen2[._-]?5.?0[._-]?5b", "qwen3.?4b", "llama.?3[._-]?2.?3b", "phi", "gemma",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    /** 從 AI Hub 下載一個給這顆晶片預編譯的 LLM。回傳模型路徑。 */
    fun pull(context: Context, args: Bundle, out: Out, result: Bundle) {
        if (!BuildConfig.WITH_GENIEX) {
            out.line("這個 APK 建置時關閉了 GenieX，略過")
            return
        }
        if (!initSdk(context, out)) return
        runBlocking {
            val chipset = args.getString("chipset") ?: runCatching { ModelManagerWrapper.detectChipset() }.getOrNull()
            if (chipset == null) {
                out.line("偵測不到晶片，無法挑模型")
                return@runBlocking
            }
            val models = runCatching { ModelManagerWrapper.listHubModels(chipset) }.getOrElse {
                out.line("列出 AI Hub 模型失敗：$it")
                return@runBlocking
            }.filter { it.model_type == ModelType.LLM }
            if (models.isEmpty()) {
                out.line("AI Hub 上沒有給 $chipset 的 LLM")
                return@runBlocking
            }
            val wanted = args.getString("name")
            if (wanted != null && models.none { it.name == wanted }) {
                out.line("AI Hub 上沒有給 $chipset 的 $wanted（可選：${models.joinToString { it.name }}）")
                return@runBlocking
            }
            val pick = models.firstOrNull { it.name == wanted }
                ?: PREFERRED.firstNotNullOfOrNull { re -> models.firstOrNull { re.containsMatchIn(it.name) } }
                ?: models.first()
            out.line("晶片 $chipset，選用：${pick.name}（可選：${models.joinToString { it.name }}）")
            fun input(precision: String?) = ModelPullInput(pick.name, precision, HubSource.AUTO, null, null, chipset, null, ModelType.LLM)
            val q = NativeMm.query(input(null))
            q?.candidates?.forEach { c -> out.line("  可下載的精度：${c.precision}，${SysInfo.mib(c.size)}") }
            val precision = q?.candidates?.minByOrNull { it.size }?.precision
            out.line("下載精度：${precision ?: "（預設）"}，執行環境 ${q?.runtime_id ?: "?"}")
            val t0 = System.nanoTime()
            var lastLog = 0L
            var error: String? = null
            ModelManagerWrapper.pullFlow(input(precision)).collect { e ->
                when (e) {
                    is ModelManagerWrapper.PullEvent.Progress -> {
                        val now = System.nanoTime()
                        if (now - lastLog > 15_000_000_000L) {
                            lastLog = now
                            val done = e.files.sumOf { it.downloaded_bytes }
                            val total = e.files.sumOf { it.total_bytes }
                            out.line("  下載中：${SysInfo.mib(done)} / ${SysInfo.mib(total)}")
                        }
                    }
                    is ModelManagerWrapper.PullEvent.Error -> error = "${e.code}：${e.message}"
                    is ModelManagerWrapper.PullEvent.Completed -> {}
                    else -> {}
                }
            }
            if (error != null) {
                out.line("下載失敗：$error（${NativeMm.lastError()}）")
                return@runBlocking
            }
            out.line("下載完成（%.0f 秒）".format((System.nanoTime() - t0) / 1e9))
            val paths = runCatching { ModelManagerWrapper.getPaths(pick.name) }.getOrElse {
                out.line("取得模型路徑失敗：$it")
                return@runBlocking
            } ?: run {
                out.line("取得模型路徑失敗：null（${NativeMm.lastError()}）")
                return@runBlocking
            }
            out.line("模型路徑：${paths.model_path}（資料夾 ${paths.model_dir}），tokenizer：${paths.tokenizer_path}，執行環境 ${paths.runtime_id}")
            result.putString(Jobs.R_MODEL, paths.model_path)
            result.putString(Jobs.R_MODEL_DIR, paths.model_dir)
            result.putString(Jobs.R_TOKENIZER, paths.tokenizer_path)
            result.putString(Jobs.R_NAME, pick.name)
        }
    }

    /**
     * 用 GenieX 跑 LLM 並計時。args：runtime（llama_cpp／qairt）、device（cpu／gpu／npu）、model、tokenizer、
     * threads、power（power_mode，null = 預設）、reps、maxTokens、minutes（> 0 時改成連續跑這麼多分鐘）。
     */
    fun llm(context: Context, args: Bundle, out: Out, result: Bundle) {
        if (!BuildConfig.WITH_GENIEX) {
            out.line("這個 APK 建置時關閉了 GenieX，略過")
            return
        }
        val runtime = args.getString("runtime")!!
        val device = args.getString("device")!!
        val model = args.getString("model")!!
        val tokenizer = args.getString("tokenizer")
        val threads = args.getInt("threads", 6)
        val power = args.getString("power")
        val reps = args.getInt("reps", 3)
        val maxTokens = args.getInt("maxTokens", 64)
        val minutes = args.getInt("minutes", 0)
        if (!initSdk(context, out)) return
        out.line("執行環境 $runtime，裝置 $device，模型 $model，CPU 執行緒 $threads，power_mode ${power ?: "（預設）"}")
        runBlocking {
            val llm = create(args, out) ?: return@runBlocking
            val prompt = if (runtime == "llama_cpp") qwenPrompt(INSTRUCTION + SOURCE_JA) else {
                runCatching {
                    llm.applyChatTemplate(arrayOf(ChatMessage(role = "user", content = INSTRUCTION + SOURCE_JA)), tools = "", enableThinking = false)
                        .getOrThrow().formattedText
                }.getOrElse {
                    out.line("applyChatTemplate 失敗（$it），改用原始文字")
                    INSTRUCTION + SOURCE_JA
                }
            }
            val gen = GenerationConfig().apply {
                this.maxTokens = maxTokens
                samplerConfig = SamplerConfig(0f, 1f, 1, 0f, 1f, 0f, 0f, 42, null, null, null)
            }

            suspend fun once(): Pair<ProfilingData?, String> {
                runCatching { llm.reset() }
                val text = StringBuilder()
                var profile: ProfilingData? = null
                var err: Throwable? = null
                llm.generateStreamFlow(prompt = prompt, config = gen).collect { r ->
                    when (r) {
                        is LlmStreamResult.Token -> text.append(r.text)
                        is LlmStreamResult.Completed -> profile = r.profile
                        is LlmStreamResult.Error -> err = r.throwable
                        else -> {}
                    }
                }
                if (err != null) throw err!!
                return profile to text.toString()
            }

            fun fmt(p: ProfilingData?) = if (p == null) "沒有效能資料" else
                "讀入提示 %.1f t/s（%d tokens，首字 %.0f ms）｜生成 %.1f t/s（%d tokens，停止原因 %s）".format(
                    p.prefillSpeed, p.promptTokens, p.ttftMs, p.decodingSpeed, p.generatedTokens, p.stopReason,
                )

            try {
                if (minutes <= 0) {
                    var best: ProfilingData? = null
                    for (i in 0..reps) {
                        val state = SysInfo.thermalLine(context) + "，" + SysInfo.clusterFreqLine()
                        val (p, text) = once()
                        out.line("第 ${i + 1} 次${if (i == 0) "（暖機）" else ""}：${fmt(p)}｜$state")
                        if (i == 0) out.line("  輸出：${text.replace("\n", " ").take(300)}")
                        if (i > 0 && p != null && (best == null || p.decodingSpeed > best.decodingSpeed)) best = p
                    }
                    if (best != null) {
                        result.putBoolean(Jobs.R_OK, true)
                        result.putDouble(Jobs.R_BEST_TG, best.decodingSpeed)
                        result.putDouble(Jobs.R_BEST_PP, best.prefillSpeed)
                    }
                } else {
                    out.line("連續 $minutes 分鐘，每一輪＝這段提示＋最多生成 $maxTokens tokens，中間不休息")
                    out.line("開始前：${SysInfo.thermalLine(context)}，${SysInfo.clusterFreqLine()}")
                    out.line("經過時間｜讀入提示 t/s｜生成 t/s｜目前頻率｜溫度｜耗電（沒充電時）")
                    val start = System.nanoTime()
                    val end = start + minutes * 60_000_000_000L
                    val samples = mutableListOf<Triple<Double, Double, Double>>()
                    while (System.nanoTime() < end) {
                        val (p, _) = once()
                        val sec = (System.nanoTime() - start) / 1e9
                        if (p == null) break
                        samples += Triple(sec, p.prefillSpeed, p.decodingSpeed)
                        out.line("%5.0f 秒｜%6.1f｜%5.1f｜%s｜%s%s".format(sec, p.prefillSpeed, p.decodingSpeed,
                            SysInfo.clusterFreqLine(), SysInfo.thermalLine(context),
                            Power.watts(context)?.takeUnless { Power.charging(context) }?.let { "｜%.2f W".format(it) } ?: ""))
                    }
                    Jobs.summarize(samples, out)
                }
            } catch (e: Throwable) {
                out.line("生成失敗：$e")
            }
            runCatching { llm.close() }
        }
        Jobs.appendLogcat(out, LOG_FILTER, maxLines = 80)
    }

    /**
     * 建立 LlmWrapper（失敗時把原因和 logcat 寫進結果，回傳 null）。
     * args：runtime、device、model、modelDir、tokenizer、threads、power、nCtx（llama_cpp 用，預設 2048）。
     */
    suspend fun create(args: Bundle, out: Out): LlmWrapper? {
        val runtime = args.getString("runtime")!!
        val device = args.getString("device")!!
        val model = args.getString("model")!!
        val tokenizer = args.getString("tokenizer")
        val threads = args.getInt("threads", 6)
        val power = args.getString("power")
        // qairt 外掛只要 n_ctx 或 n_gpu_layers 不是 0 就拒絕（「Parameter not supported by this plugin」；
        // 內容長度是 AI Hub 編譯時就固定的）。v3 以為 ModelConfig() 的預設是 0，其實是 n_ctx=2048、n_gpu_layers=-1，
        // 所以要明確給 0。
        val attempts: List<Triple<String, String, ModelConfig>> = if (runtime == "qairt") {
            val dir = args.getString("modelDir")
            fun cfg() = ModelConfig(nCtx = 0, nGpuLayers = 0, nThreads = threads, nThreadsBatch = threads, power_mode = power ?: "")
            listOfNotNull(
                Triple("n_ctx=0、n_gpu_layers=0", model, cfg()),
                dir?.let { Triple("同上、改給模型資料夾", it, cfg()) },
                Triple("所有數字都給 0", model, ModelConfig(nCtx = 0, nThreads = 0, nThreadsBatch = 0, nBatch = 0, nUBatch = 0,
                    nSeqMax = 0, nGpuLayers = 0)),
            )
        } else listOf(Triple("", model, ModelConfig(
            nCtx = args.getInt("nCtx", 2048), nThreads = threads, nThreadsBatch = threads, nBatch = 512, nUBatch = 512, nSeqMax = 1,
            nGpuLayers = if (device == "cpu") 0 else 999, power_mode = power ?: "",
        )))
        for ((what, path, config) in attempts) {
            val t0 = System.nanoTime()
            val built = LlmWrapper.builder()
                .llmCreateInput(LlmCreateInput(path, tokenizer, config, runtime, device))
                .dispatcher(Dispatchers.IO)
                .build()
            val label = if (what.isEmpty()) "" else "（$what）"
            val llm = built.getOrElse {
                out.line("建立失敗$label：${it.message ?: it}")
                null
            } ?: continue
            out.line("載入$label：%.1f 秒".format((System.nanoTime() - t0) / 1e9))
            return llm
        }
        Jobs.appendLogcat(out, LOG_FILTER, maxLines = 120)
        return null
    }

    /** jni.ModelManager 是 internal（Kotlin），用反射呼叫查詢可下載的精度與錯誤訊息。 */
    private object NativeMm {
        private val obj by lazy { runCatching { Class.forName("com.geniex.sdk.jni.ModelManager").getDeclaredConstructor().newInstance() }.getOrNull() }

        fun query(input: ModelPullInput): com.geniex.sdk.bean.ModelQuery? = runCatching {
            obj!!.javaClass.getMethod("query", ModelPullInput::class.java).invoke(obj, input) as com.geniex.sdk.bean.ModelQuery?
        }.getOrNull()

        fun lastError(): String? = runCatching { obj!!.javaClass.getMethod("lastErrorMessage").invoke(obj) as String? }.getOrNull()
    }

    val LOG_FILTER =
        Regex("geniex|qairt|qnn|hexagon|htp|ggml|llama|opencl|offload|backend|error|fail", RegexOption.IGNORE_CASE)
}
