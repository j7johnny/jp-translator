package tw.jptranslator.engine.llm

import android.app.ActivityManager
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
import tw.jptranslator.core.CrashReporter
import java.io.File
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
    /**
     * NPU 的供電模式：「burst」（空字串也是，時脈鎖在最高）到「low_power_saver」，見 GenieX 的 power_mode。
     * 只對載入時新開的工作區有效：NPU 上還有別的翻譯模型時改了不會生效。
     */
    private val powerMode: () -> String = { "" },
    /** NPU 沒有回應時呼叫一次，參數是給開發者看的經過。 */
    private val onHung: (String) -> Unit = {},
) : NpuLlmBackend {

    private class Session(val llm: LlmWrapper, val path: String, val nCtx: Int, val bytes: Long, val loaded: String, val qairt: Boolean = false) {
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

    /** 工作區是用哪個供電模式開的。之後再載入的模型共用同一個工作區，給別的模式也不會換。 */
    @Volatile
    private var opened: String? = null

    override val openPower: String? get() = opened.takeIf { sessions.isNotEmpty() }

    /** 產生文字用的執行緒：和翻譯執行緒分開，NPU 沒有回應時翻譯執行緒才走得掉。 */
    private val generating = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * NPU 沒有回應：之後一律當作不能用。卡住的執行緒從外面停不掉，但至少讓它睡著等，不要空轉佔滿一顆核心。
     */
    private fun giveUp(what: String) {
        hung = true
        val polling = runCatching { LlamaNative.nativeNpuBusyWait(false) }.getOrDefault(-1)
        lastError = "NPU 沒有回應（$what）；重新開啟 App 後會再試 NPU"
        Log.e(TAG, "$lastError；原本的等待方式 $polling")
        runCatching { onHung("$what\n原本的等待方式：$polling（1＝空轉、0＝睡著等、-1＝查不到）") }
    }

    @Synchronized
    override fun init() {
        if (initialized || initError != null) return
        // GenieX 預設（burst）等 NPU 時會空轉：每次翻譯都佔滿一顆核心，NPU 不回覆時就一直轉下去。
        // 改成睡著等，把那顆核心留給別的事（影片、遊戲、語音辨識）。要在它初始化之前設好
        runCatching { android.system.Os.setenv("GGML_HEXAGON_OPPOLL", "0", true) }
        // 多登記幾個工作區給大模型分著放（見 NpuPlan）；用到才會真的開
        runCatching { android.system.Os.setenv("GGML_HEXAGON_DEVICES", "${NpuPlan.MAX_SESSIONS}", true) }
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
            val watching = runCatching { LlamaNative.nativeNpuWatchAbort(CrashReporter.nativeAbortFile(context).path) }.getOrDefault(false)
            if (!watching) Log.w(TAG, "接不到 NPU 中止的原因")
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
        if (QairtBundle.isBundle(path)) return loadBundle(path, threads)
        val file = path.substringAfterLast('/')
        val bytes = File(path).length()
        val trouble = NpuPlan.unsupportedFormat(file)?.let { "$file 的壓縮格式（$it）NPU 不支援，要用 Q4_K_M 這類的檔案" }
            ?: NpuPlan.memoryTrouble(bytes, availableBytes())
        if (trouble != null) {
            lastError = trouble
            Log.w(TAG, trouble)
            return 0L
        }
        val ctx = nCtx.coerceIn(512, MAX_CTX)
        val batch = NpuPlan.microBatch(bytes)
        val power = powerMode()
        val config = ModelConfig(
            nCtx = ctx, nThreads = threads, nThreadsBatch = threadsBatch, nBatch = 512, nUBatch = batch, nSeqMax = 1,
            nGpuLayers = 999, power_mode = power,
        )
        val t0 = System.nanoTime()
        val errors = ArrayList<String>()
        for (device in NpuPlan.devices(bytes)) {
            // 前面的試了很久才失敗：不要再讓人等下去
            if (errors.isNotEmpty() && (System.nanoTime() - t0) / 1_000_000 > RETRY_WITHIN_MS) break
            val t1 = System.nanoTime()
            val llm = loadOn(device, path, config, NpuPlan.loadMs(bytes)) { errors += if (NpuPlan.isBig(bytes)) "分 ${NpuPlan.sessions(device)} 區：$it" else it }
            if (hung) return 0L
            if (llm == null) continue
            val n = NpuPlan.sessions(device)
            val loaded = (if (NpuPlan.isBig(bytes)) "分成 $n 區放，" else "") + "載入 ${"%.1f".format((System.nanoTime() - t1) / 1e9)} 秒" +
                if (errors.isEmpty()) "" else "（之前失敗：${errors.joinToString("；")}）"
            Log.i(TAG, "NPU $file：$loaded")
            lastError = null
            val h = nextHandle.getAndIncrement()
            if (sessions.isEmpty()) opened = power.ifEmpty { "burst" }
            sessions[h] = Session(llm, path, ctx, bytes, loaded)
            return h
        }
        lastError = "無法載入 $file：${errors.joinToString("；")}"
        return 0L
    }

    /**
     * 編譯版模型（見 [QairtBundle]）：交給 GenieX 的 qairt 外掛。內容長度、放幾層在編譯時就決定了，
     * 這兩個給 0 以外的數字外掛會直接拒絕；供電模式和 llama.cpp 用同一套名稱。
     */
    private fun loadBundle(path: String, threads: Int): Long {
        val name = QairtBundle.label(path)
        val bytes = QairtBundle.bytes(path)
        val info = try {
            // 舊版 App 匯入的還沒有補過對話格式
            QairtBundle.read(File(path).parentFile!!).also { QairtBundle.ensureTemplate(File(path).parentFile!!) }
        } catch (t: Throwable) {
            lastError = "$name：${t.message ?: t}"
            return 0L
        }
        NpuPlan.memoryTrouble(bytes, availableBytes())?.let {
            lastError = it
            return 0L
        }
        val power = powerMode()
        val config = ModelConfig(nCtx = 0, nThreads = threads, nThreadsBatch = threads, nGpuLayers = 0, power_mode = power)
        val t0 = System.nanoTime()
        var error: String? = null
        val llm = loadOn(NPU, path, config, QAIRT_LOAD_MS, GenieXSdk.PLUGIN_ID_QAIRT) { error = it }
        if (hung) return 0L
        if (llm == null) {
            lastError = "無法載入 $name：$error"
            return 0L
        }
        val loaded = "載入 ${"%.1f".format((System.nanoTime() - t0) / 1e9)} 秒"
        Log.i(TAG, "NPU $name（QAIRT ${info.qairt}）：$loaded")
        lastError = null
        val h = nextHandle.getAndIncrement()
        if (sessions.isEmpty()) opened = power.ifEmpty { "burst" }
        sessions[h] = Session(llm, path, info.nCtx, bytes, loaded, qairt = true)
        return h
    }

    private fun availableBytes(): Long = runCatching {
        ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.availMem
    }.getOrDefault(Long.MAX_VALUE / 2)

    /** 在 [device] 上載入；失敗呼叫 [failed] 並回傳 null，沒有回應時 [hung] 會變成 true。 */
    private fun loadOn(device: String, path: String, config: ModelConfig, limitMs: Long, plugin: String = GenieXSdk.PLUGIN_ID_LLAMA_CPP, failed: (String) -> Unit): LlmWrapper? =
        try {
            // 載入也可能沒有回應：放在另一條執行緒，最多等 [limitMs]
            val result = runBlocking {
                withTimeoutOrNull(limitMs) {
                    generating.async {
                        LlmWrapper.builder()
                            .llmCreateInput(LlmCreateInput(path, null, config, plugin, device))
                            .dispatcher(Dispatchers.IO)
                            .build()
                    }.await()
                }
            }
            if (result == null) {
                giveUp("載入 ${QairtBundle.label(path)} 等了 ${limitMs / 1000} 秒")
                null
            } else {
                result.getOrThrow()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "在 $device 上載入 ${QairtBundle.label(path)} 失敗", t)
            failed(t.message ?: t.toString())
            null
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
        return "NPU（Hexagon，GenieX ${if (s.qairt) "QAIRT 編譯版" else "llama.cpp"}）・${s.loaded}・內容長度 ${s.nCtx}・一次一句"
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
            val stream = WatchedStream(firstMs = NpuPlan.firstMs(s.bytes), nextMs = NpuPlan.nextMs(s.bytes))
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
                    "${QairtBundle.label(s.path)}，第 $requests 句，提示 ${prompt.size} 位元組，已經產生 $tokens 個 token，" +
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
            val status = WatchedStream.status(err, stopped, tokens)
            if (err != null && status == WatchedStream.FAILED) {
                lastError = "NPU 產生失敗${if (tokens > 0) "（翻到第 $tokens 個 token 時）" else ""}：${err.message ?: err}"
                Log.w(TAG, lastError!!, err)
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

    override fun systemInfo(): String =
        if (hung) lastError.orEmpty() else if (initialized) "GenieX ${runCatching { GenieXSdk.getInstance().getSdkVersion() }.getOrDefault("?")}（NPU）" else ""

    override fun devices(): String = ""

    companion object {
        private const val TAG = "GenieX"
        private const val ERR_GENERIC = -1

        private const val NPU = "npu"

        /** 編譯版第一次載入要把 3～5 GB 讀進來，多等一下再當作沒有回應。 */
        private const val QAIRT_LOAD_MS = 150_000L

        /** 分區載入失敗時，前面總共花不到這麼久才換一種分法再試。 */
        private const val RETRY_WITHIN_MS = 90_000L

        /** NPU 上的內容長度上限（設定頁可以選到 8192；NPU 上先限制在 4096，記憶體和速度比較穩）。 */
        const val MAX_CTX = 4096
    }
}
