package tw.jptranslator.engine.llm

import android.content.Context
import android.util.Log
import com.geniex.sdk.GenieXSdk
import com.geniex.sdk.LlmWrapper
import com.geniex.sdk.bean.ChatMessage
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.LlmCreateInput
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.ModelConfig
import com.geniex.sdk.bean.ProfilingData
import com.geniex.sdk.bean.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 在 Snapdragon 的 Hexagon NPU 上跑同一個 GGUF：Qualcomm GenieX（Maven：com.qualcomm.qti:geniex-android）
 * 內附預編譯的 llama.cpp（含 Hexagon 後端），用它的 llama_cpp 執行環境、裝置 npu。
 *
 * 和 CPU 版（[JniLlmBackend]）不同的地方：
 *  - 一次只翻一句（GenieX 一個模型只有一個序列）；[run] 照順序一句一句向 [LlamaNative.RunCallback] 要。
 *  - 執行緒數在載入時決定（NPU 上差別不大，實測 2 條和 6 條一樣快）。
 *
 * 失敗（不是 Snapdragon、GenieX 初始化不了、模型架構 GenieX 那份 llama.cpp 不認得…）一律回傳 0／錯誤碼，
 * 由 [RoutingLlmBackend] 決定要不要改用 CPU。
 */
class GenieXLlmBackend(private val context: Context) : NpuLlmBackend {

    private class Session(val llm: LlmWrapper, val path: String, val nCtx: Int) {
        /** 套 chat template 失敗過就不再試（直接回傳 null，讓呼叫端用自己的格式）。 */
        @Volatile
        var templateBroken = false
    }

    private val sessions = ConcurrentHashMap<Long, Session>()

    // 代號從很小的數字開始，不會和 CPU 版的原生指標撞在一起（見 RoutingLlmBackend）
    private val nextHandle = AtomicLong(1)

    @Volatile
    private var initError: String? = null

    @Volatile
    private var initialized = false

    @Volatile
    override var lastError: String? = null
        private set

    @Synchronized
    override fun init() {
        if (initialized || initError != null) return
        val latch = CountDownLatch(1)
        var err: String? = null
        try {
            GenieXSdk.getInstance().init(context, object : GenieXSdk.InitCallback {
                override fun onSuccess() = latch.countDown()
                override fun onFailure(reason: String) {
                    err = reason
                    latch.countDown()
                }
            })
            if (!latch.await(60, TimeUnit.SECONDS)) err = "初始化 60 秒沒有回應"
        } catch (t: Throwable) {
            // UnsatisfiedLinkError 等 Error 也要接住，不能讓 App 閃退
            err = t.message ?: t.toString()
        }
        if (err != null) {
            initError = "NPU（GenieX）無法初始化：$err"
            lastError = initError
            Log.w(TAG, initError!!)
        } else {
            initialized = true
            Log.i(TAG, "GenieX 初始化完成：SDK ${runCatching { GenieXSdk.getInstance().getSdkVersion() }.getOrNull()}")
        }
    }

    /** NPU 可以用（初始化成功）。 */
    val available: Boolean get() = initialized

    override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int): Long {
        init()
        initError?.let {
            lastError = it
            return 0L
        }
        val ctx = nCtx.coerceIn(512, MAX_CTX)
        val config = ModelConfig(
            nCtx = ctx, nThreads = threads, nThreadsBatch = threadsBatch, nBatch = 512, nUBatch = 512, nSeqMax = 1,
            nGpuLayers = 999, power_mode = "",
        )
        val t0 = System.nanoTime()
        val llm = try {
            runBlocking {
                LlmWrapper.builder()
                    .llmCreateInput(LlmCreateInput(path, null, config, GenieXSdk.PLUGIN_ID_LLAMA_CPP, "npu"))
                    .dispatcher(Dispatchers.IO)
                    .build()
            }.getOrThrow()
        } catch (t: Throwable) {
            lastError = "NPU 無法載入 ${path.substringAfterLast('/')}：${t.message ?: t}"
            Log.w(TAG, lastError!!, t)
            return 0L
        }
        Log.i(TAG, "NPU 載入 ${path.substringAfterLast('/')} 花了 ${(System.nanoTime() - t0) / 1_000_000} ms")
        lastError = null
        val h = nextHandle.getAndIncrement()
        sessions[h] = Session(llm, path, ctx)
        return h
    }

    override fun free(handle: Long) {
        val s = sessions.remove(handle) ?: return
        runCatching { s.llm.close() }.onFailure { Log.w(TAG, "釋放 NPU 模型失敗", it) }
    }

    // 執行緒數在載入時就決定了；NPU 上影響很小，不重新載入
    override fun setThreads(handle: Long, threads: Int, threadsBatch: Int) {}

    override fun modelInfo(handle: Long): String {
        val s = sessions[handle] ?: return ""
        return "NPU（Hexagon，GenieX llama.cpp）・內容長度 ${s.nCtx}・一次一句"
    }

    // GenieX 沒有「有沒有內建 template」的查詢：一律當作有，套不上時 applyTemplate 回傳 null
    override fun hasChatTemplate(handle: Long): Boolean = sessions[handle]?.templateBroken == false

    override fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray? {
        val s = sessions[handle] ?: return null
        if (s.templateBroken) return null
        val messages = buildList {
            if (system != null) add(ChatMessage(role = "system", content = system.toString(Charsets.UTF_8)))
            add(ChatMessage(role = "user", content = user.toString(Charsets.UTF_8)))
        }.toTypedArray()
        return try {
            runBlocking { s.llm.applyChatTemplate(messages, tools = "", enableThinking = enableThinking) }
                .getOrThrow().formattedText.toByteArray()
        } catch (t: Throwable) {
            Log.w(TAG, "NPU 套用 chat template 失敗，改用內建格式", t)
            s.templateBroken = true
            null
        }
    }

    override fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback): Int {
        val s = sessions[handle] ?: return ERR_GENERIC
        val start = System.nanoTime()
        var promptTokens = 0L
        var genTokens = 0L
        var decodeUs = 0L
        var requests = 0
        while (true) {
            val prompt = callback.next(0) ?: break
            requests++
            val gen = GenerationConfig().apply {
                maxTokens = params[0].toInt().coerceAtLeast(1)
                samplerConfig = SamplerConfig(
                    params[1], // temperature
                    params[3], // top-p
                    params[2].toInt(), // top-k
                    params[4], // min-p
                    params[5], // repeat penalty
                    0f, 0f, 42, null, null, null,
                )
            }
            var tokens = 0
            var stopped = false
            var error: Throwable? = null
            var profile: ProfilingData? = null
            try {
                runBlocking {
                    runCatching { s.llm.reset() }
                    s.llm.generateStreamFlow(prompt = prompt.toString(Charsets.UTF_8), config = gen).collect { r ->
                        when (r) {
                            is LlmStreamResult.Token -> if (!stopped) {
                                tokens++
                                // onToken 回傳 false：這一句到此為止（呼叫端取消、或偵測到已經翻完）
                                if (!callback.onToken(0, r.text.toByteArray())) {
                                    stopped = true
                                    runCatching { s.llm.stopStream() }
                                }
                            }
                            is LlmStreamResult.Completed -> profile = r.profile
                            is LlmStreamResult.Error -> error = r.throwable
                            else -> {}
                        }
                    }
                }
            } catch (t: Throwable) {
                error = t
            }
            profile?.let {
                promptTokens += it.promptTokens
                genTokens += it.generatedTokens
                decodeUs += ((it.promptTimeMs + it.decodeTimeMs) * 1000).toLong()
            }
            val err = error
            val status = when {
                err == null || stopped || tokens > 0 -> tokens
                tooLong(err) -> LlamaNative.ERR_PROMPT_TOO_LONG
                else -> {
                    lastError = "NPU 產生失敗：${err.message ?: err}"
                    Log.w(TAG, lastError!!, err)
                    ERR_GENERIC
                }
            }
            callback.onDone(0, status)
        }
        if (stats != null && stats.size >= LlamaNative.STATS_SIZE) {
            stats[0] = promptTokens
            stats[1] = genTokens
            stats[2] = genTokens
            stats[3] = decodeUs
            stats[4] = (System.nanoTime() - start) / 1000
            stats[5] = if (requests > 0) 1 else 0
        }
        return 0
    }

    private fun tooLong(t: Throwable): Boolean {
        val m = (t.message ?: "").lowercase()
        return "context" in m || "n_ctx" in m || "too long" in m || "exceed" in m
    }

    override fun systemInfo(): String =
        if (initialized) "GenieX ${runCatching { GenieXSdk.getInstance().getSdkVersion() }.getOrDefault("?")}（NPU）" else ""

    override fun devices(): String = ""

    companion object {
        private const val TAG = "GenieX"
        private const val ERR_GENERIC = -1

        /** NPU 上的內容長度上限（設定頁可以選到 8192；NPU 上先限制在 4096，記憶體和速度比較穩）。 */
        const val MAX_CTX = 4096
    }
}
