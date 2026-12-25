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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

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
class GenieXLlmBackend(
    private val context: Context,
    /** 等 NPU 回覆時要不要空轉（可能快一點，但每次翻譯都佔滿一顆核心）。 */
    private val busyWait: () -> Boolean = { false },
    /** NPU 沒有回應時呼叫一次，參數是給開發者看的經過。 */
    private val onHung: (String) -> Unit = {},
) : NpuLlmBackend {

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

    @Volatile
    override var hung = false
        private set

    /** 產生文字用的執行緒：和翻譯執行緒分開，NPU 沒有回應時翻譯執行緒才走得掉。 */
    private val generating = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * NPU 沒有回應：之後一律當作不能用。卡住的執行緒從外面停不掉，但至少讓它睡著等，不要空轉佔滿一顆核心。
     */
    private fun giveUp(what: String) {
        hung = true
        val polling = runCatching { LlamaNative.nativeNpuBusyWait(false) }.getOrDefault(-1)
        lastError = "NPU 沒有回應（$what），已改用 CPU；重新開啟 App 後會再試 NPU"
        Log.e(TAG, "$lastError；原本的等待方式 $polling")
        runCatching { onHung("$what\n原本的等待方式：$polling（1＝空轉、0＝睡著等、-1＝查不到）") }
    }

    @Synchronized
    override fun init() {
        if (initialized || initError != null) return
        // GenieX 預設（burst）等 NPU 時會空轉：每次翻譯都佔滿一顆核心，NPU 不回覆時就一直轉下去。
        // 改成睡著等，把那顆核心留給別的事（影片、遊戲、語音辨識）。要在它初始化之前設好
        runCatching { android.system.Os.setenv("GGML_HEXAGON_OPPOLL", "0", true) }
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
        if (hung) return 0L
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
            // 載入也可能沒有回應：放在另一條執行緒，最多等 [LOAD_MS]
            val result = runBlocking {
                withTimeoutOrNull(LOAD_MS) {
                    generating.async {
                        LlmWrapper.builder()
                            .llmCreateInput(LlmCreateInput(path, null, config, GenieXSdk.PLUGIN_ID_LLAMA_CPP, "npu"))
                            .dispatcher(Dispatchers.IO)
                            .build()
                    }.await()
                }
            }
            if (result == null) {
                giveUp("載入 ${path.substringAfterLast('/')} 等了 ${LOAD_MS / 1000} 秒")
                return 0L
            }
            result.getOrThrow()
        } catch (t: Throwable) {
            lastError = "無法載入 ${path.substringAfterLast('/')}：${t.message ?: t}"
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
        // 卡在裡面的執行緒還在用它：不能釋放（會當掉），等 App 重新啟動
        if (hung) return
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
        if (hung || s.templateBroken) return null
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
        if (!hung) runCatching { LlamaNative.nativeNpuBusyWait(busyWait()) }
        val start = System.nanoTime()
        var promptTokens = 0L
        var genTokens = 0L
        var decodeUs = 0L
        var requests = 0
        while (true) {
            val prompt = callback.next(0) ?: break
            if (hung) {
                // 排在後面的：馬上以失敗結束，呼叫端會改用 CPU 重翻
                callback.onDone(0, ERR_GENERIC)
                continue
            }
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
            val profileOf = AtomicReference<ProfilingData?>(null)
            var stopped = false
            val stream = WatchedStream()
            generating.launch {
                try {
                    runCatching { s.llm.reset() }
                    var failed: Throwable? = null
                    s.llm.generateStreamFlow(prompt = prompt.toString(Charsets.UTF_8), config = gen).collect { r ->
                        when (r) {
                            is LlmStreamResult.Token -> stream.token(r.text)
                            is LlmStreamResult.Completed -> profileOf.set(r.profile)
                            is LlmStreamResult.Error -> failed = r.throwable
                            else -> {}
                        }
                    }
                    stream.end(failed)
                } catch (t: Throwable) {
                    stream.end(t)
                }
            }
            val outcome = stream.collect(
                // 回傳 false：這一句到此為止（呼叫端取消、或偵測到已經翻完）
                onToken = { callback.onToken(0, it.toByteArray()) },
                stop = {
                    stopped = true
                    generating.launch { runCatching { s.llm.stopStream() } }
                },
            )
            val tokens = outcome.tokens
            if (outcome is WatchedStream.Outcome.Hung) {
                giveUp(
                    "${s.path.substringAfterLast('/')}，第 $requests 句，提示 ${prompt.size} 位元組，已經產生 $tokens 個 token，" +
                        "${if (stopped) "叫停之後 " else ""}等了 ${outcome.waitedMs / 1000} 秒",
                )
                callback.onDone(0, ERR_GENERIC)
                continue
            }
            val error = (outcome as? WatchedStream.Outcome.Failed)?.error
            val profile = profileOf.get()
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
        if (hung) lastError.orEmpty() else if (initialized) "GenieX ${runCatching { GenieXSdk.getInstance().getSdkVersion() }.getOrDefault("?")}（NPU）" else ""

    override fun devices(): String = ""

    companion object {
        private const val TAG = "GenieX"
        private const val ERR_GENERIC = -1

        /** 載入最久等多久（正常 2～10 秒；NPU 沒有回應時再等也不會好）。 */
        private const val LOAD_MS = 30_000L

        /** NPU 上的內容長度上限（設定頁可以選到 8192；NPU 上先限制在 4096，記憶體和速度比較穩）。 */
        const val MAX_CTX = 4096
    }
}
