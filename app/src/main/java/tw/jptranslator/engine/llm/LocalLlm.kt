package tw.jptranslator.engine.llm

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.models.Sampling
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.LinkedBlockingDeque
import kotlin.concurrent.thread

/** 本地 LLM 的狀態，給 UI 顯示用。 */
sealed interface LlmStatus {
    data object Idle : LlmStatus

    /**
     * 正在載入 [name]。[previous] 是原本在記憶體裡的模型：
     * null = 原本沒有載入任何模型；和 [name] 相同 = 同一個模型因為設定改變而重新載入；
     * 其他 = 從 [previous] 切換過來。[since] 是開始的時間（毫秒）。
     */
    data class Loading(val name: String, val previous: String? = null, val since: Long = 0) : LlmStatus

    /** [loadMs] 是載入花的時間，[at] 是載入完成的時間（毫秒）。 */
    data class Ready(val name: String, val info: String, val loadMs: Long = 0, val at: Long = 0) : LlmStatus
    data class Error(val message: String) : LlmStatus
}

class LlmException(message: String) : Exception(message)

/** 要用的模型檔。 */
data class LlmModel(val file: File, val name: String)

/** 載入與執行的設定（由設定頁決定）。 */
data class LlmConfig(
    val nCtx: Int = 4096,
    /** 產生文字用的執行緒數。 */
    val threads: Int = 6,
    /** 同時最多翻幾句（1 = 一次一句）。 */
    val parallel: Int = 4,
    /** 放到 GPU 的層數；0 = 只用 CPU。 */
    val gpuLayers: Int = 0,
)

/** 一趟連續批次的速度（診斷、測速用）。 */
data class LlmPerf(
    val promptTokens: Int,
    val genTokens: Int,
    /** 花在模型運算上的時間。 */
    val decodeMs: Long,
    val wallMs: Long,
    val decodeCalls: Int,
    /** 這一趟同時最多跑幾個請求。 */
    val maxActive: Int,
    val requests: Int,
) {
    /** 每秒處理的 token（提示＋產生）。 */
    val tokensPerSec: Double get() = (promptTokens + genTokens) * 1000.0 / decodeMs.coerceAtLeast(1)

    /** 每秒產生的 token（所有同時進行的請求加起來）。 */
    val genPerSec: Double get() = genTokens * 1000.0 / wallMs.coerceAtLeast(1)
}

/** 組提示時用來套模型內建 chat template 的函式；模型沒有模板、或套不上時回傳 null。 */
typealias ChatTemplater = (system: String?, user: String) -> String?

/**
 * 包裝 llama.cpp：一次只載入一個模型，由一條專用的執行緒負責所有運算。
 *
 * 請求（對話、相機、螢幕、字幕要翻的每一句）都先排進佇列。執行緒用「連續批次」的方式處理：
 * 同時最多跑 [LlmConfig.parallel] 個請求，哪一個先翻完，就補下一個進來。
 * 手機上一次只算一句時，大部分時間花在讀記憶體；幾句一起算，總速度可以快好幾倍。
 */
class LocalLlm(
    private val context: Context,
    private val config: () -> LlmConfig = { LlmConfig() },
) {
    private sealed interface Task

    /** 載入、卸載、測速等需要獨佔模型的工作。 */
    private class Control(val block: () -> Any?) : Task {
        val done = CompletableDeferred<Any?>()
    }

    private class Gen(
        val model: LlmModel,
        val sampling: Sampling,
        val maxTokens: Int,
        val onText: (String) -> Unit,
        val stop: (String) -> Boolean,
        val prompt: (ChatTemplater) -> String,
    ) : Task {
        val result = CompletableDeferred<String>()

        /** 呼叫端不要這個結果了（換頁、畫面變了）。 */
        @Volatile
        var cancelled = false

        /** 失敗的原因（測速時用來回報）。 */
        @Volatile
        var failure: Throwable? = null

        fun fail(t: Throwable) {
            failure = t
            result.completeExceptionally(t)
        }
    }

    /** 正在某一格裡跑的請求。 */
    private class Running(val job: Gen) {
        val bytes = ByteArrayOutputStream()
        var error: Throwable? = null
    }

    private val queue = LinkedBlockingDeque<Task>()

    // ── 以下只在 worker 執行緒上讀寫 ──
    private var handle = 0L
    private var loadedKey: String? = null
    private var loadedModel: LlmModel? = null
    private var loadedGpu = false
    private var appliedThreads = 0

    private val _status = MutableStateFlow<LlmStatus>(LlmStatus.Idle)
    val status: StateFlow<LlmStatus> = _status.asStateFlow()

    private val _perf = MutableStateFlow<LlmPerf?>(null)

    /** 最近一趟翻譯的速度。 */
    val perf: StateFlow<LlmPerf?> = _perf.asStateFlow()

    init {
        // 不用最高優先權：llama.cpp 的工作執行緒會繼承，並在 token 之間忙等，會搶走畫面與收音的 CPU
        thread(name = "local-llm", isDaemon = true) { loop() }
    }

    private fun loop() {
        while (true) {
            val task = try {
                queue.take()
            } catch (e: InterruptedException) {
                return
            }
            when (task) {
                is Control -> try {
                    task.done.complete(task.block())
                } catch (t: Throwable) {
                    task.done.completeExceptionally(t)
                }
                is Gen -> {
                    // 放回最前面，由 pump() 連同後面排隊的請求一起處理
                    queue.addFirst(task)
                    try {
                        pump()
                    } catch (t: Throwable) {
                        Log.e(TAG, "翻譯執行緒發生錯誤", t)
                        (queue.peekFirst() as? Gen)?.takeIf { it === task }?.let {
                            queue.pollFirst()
                            it.fail(LlmException(t.message ?: "本地模型發生錯誤"))
                        }
                    }
                }
            }
        }
    }

    private suspend fun <T> control(block: () -> T): T {
        val task = Control(block)
        queue.put(task)
        @Suppress("UNCHECKED_CAST")
        return task.done.await() as T
    }

    private fun ensureNative() {
        LlamaNative.init(
            context.applicationInfo.nativeLibraryDir,
            CrashReporter.nativeAbortFile(context).path,
            File(context.cacheDir, "cl-cache").apply { mkdirs() }.path,
        )
    }

    /** 預先載入指定的模型；換模型或改了設定時會先卸載舊的。已經載入就什麼都不做。 */
    suspend fun ensureLoaded(model: LlmModel) = control { loadLocked(model) }

    suspend fun unload() = control { unloadLocked() }

    private fun unloadLocked() {
        if (handle != 0L) {
            LlamaNative.nativeFree(handle)
            handle = 0L
            loadedKey = null
            loadedModel = null
            _status.value = LlmStatus.Idle
        }
    }

    private fun loadLocked(model: LlmModel) {
        val cfg = config()
        val key = "${model.file.path}|${cfg.nCtx}|${cfg.gpuLayers}"
        if (handle != 0L && loadedKey == key) {
            applyThreads(cfg)
            return
        }
        ensureNative()
        // 先公布「載入中／切換中」再卸載舊模型：釋放幾 GB 的記憶體也要時間，這段期間畫面上就要看得到
        val t0 = System.currentTimeMillis()
        _status.value = LlmStatus.Loading(model.name, loadedModel?.name.takeIf { handle != 0L }, t0)
        if (handle != 0L) {
            LlamaNative.nativeFree(handle)
            handle = 0L
            loadedKey = null
            loadedModel = null
        }
        if (!model.file.exists()) {
            _status.value = LlmStatus.Error("找不到模型檔：${model.file.name}")
            throw LlmException("找不到模型檔：${model.file.name}")
        }
        val gpu = cfg.gpuLayers > 0
        val threads = cfg.threads.coerceIn(1, 16)
        val h = NativeGuard.step("llm", "載入翻譯模型 ${model.name}${if (gpu) GPU_MARK else ""}") {
            LlamaNative.nativeLoad(model.file.path, cfg.nCtx, threads, threads, LlamaNative.MAX_SLOTS, cfg.gpuLayers)
        }
        if (h == 0L) {
            _status.value = LlmStatus.Error("無法載入 ${model.name}")
            throw LlmException("無法載入模型 ${model.name}（檔案可能損毀，或格式不支援）")
        }
        handle = h
        loadedKey = key
        loadedModel = model
        loadedGpu = gpu
        appliedThreads = threads
        val info = LlamaNative.nativeModelInfo(h)?.toString(Charsets.UTF_8).orEmpty()
        val now = System.currentTimeMillis()
        Log.i(TAG, "載入 ${model.name} 花了 ${now - t0} ms：$info")
        _status.value = LlmStatus.Ready(model.name, info, now - t0, now)
    }

    /** 執行緒數改了不用重新載入，直接套用。 */
    private fun applyThreads(cfg: LlmConfig) {
        val threads = cfg.threads.coerceIn(1, 16)
        if (handle != 0L && threads != appliedThreads) {
            LlamaNative.nativeSetThreads(handle, threads, threads)
            appliedThreads = threads
        }
    }

    private fun templater(h: Long): ChatTemplater = { system, user ->
        if (!LlamaNative.nativeHasChatTemplate(h)) null
        else LlamaNative.nativeApplyTemplate(h, system?.toByteArray(), user.toByteArray(), false)?.toString(Charsets.UTF_8)
    }

    /**
     * 用 [model] 產生文字（還沒載入會先載入）。
     *
     * [prompt] 在翻譯執行緒上、輪到這個請求時才呼叫，用來組出完整的提示；
     * [onText] 會收到目前為止的完整輸出（不是增量），也在翻譯執行緒上呼叫。
     * [stop] 回傳 true 時提早結束（例如偵測到模型開始輸出多餘的說明）。
     */
    suspend fun generate(
        model: LlmModel,
        sampling: Sampling,
        maxTokens: Int,
        onText: (String) -> Unit = {},
        stop: (String) -> Boolean = { false },
        prompt: (ChatTemplater) -> String,
    ): String {
        val job = Gen(model, sampling, maxTokens, onText, stop, prompt)
        queue.put(job)
        try {
            return job.result.await()
        } finally {
            // 協程被取消（使用者換頁、畫面變了）：還在排隊就跳過，已經在跑就在下一個 token 停下來
            if (!job.result.isCompleted) job.cancelled = true
        }
    }

    /** 把排在最前面、同一個模型的請求一起用連續批次跑完。 */
    private fun pump() {
        val head = queue.peekFirst() as? Gen ?: return
        if (head.cancelled) {
            queue.pollFirst()
            head.fail(LlmException("已取消"))
            return
        }
        try {
            loadLocked(head.model)
        } catch (t: Throwable) {
            queue.pollFirst()
            head.fail(t)
            return
        }
        val model = head.model
        val cfg = config()
        val result = run(handle, cfg.parallel) { queue.peekFirst().let { it is Gen && it.model == model } }
        if (result != null) _perf.value = result
        // 原生程式一個請求都沒拿就回來了（不該發生）：這個請求要以錯誤結束，不然會一直重試、空轉
        if (queue.peekFirst() === head) {
            queue.pollFirst()
            head.fail(LlmException("本地模型無法執行"))
        }
    }

    /**
     * 跑一趟連續批次。[hasNext] 回傳 true 時從佇列最前面拿下一個請求
     * （佇列最前面是別的模型的請求、或載入／卸載的工作時回傳 false，等手上的跑完再處理）。
     */
    private fun run(h: Long, parallel: Int, hasNext: () -> Boolean): LlmPerf? {
        val slots = parallel.coerceIn(1, LlamaNative.MAX_SLOTS)
        val running = arrayOfNulls<Running>(LlamaNative.MAX_SLOTS)
        val params = FloatArray(LlamaNative.MAX_SLOTS * LlamaNative.PARAMS_PER_SLOT)
        val stats = LongArray(LlamaNative.STATS_SIZE)
        val template = templater(h)
        var requests = 0

        val callback = object : LlamaNative.RunCallback {
            override fun next(slot: Int): ByteArray? {
                while (hasNext()) {
                    val job = queue.pollFirst() as? Gen ?: return null
                    if (job.cancelled) {
                        job.fail(LlmException("已取消"))
                        continue
                    }
                    val text = try {
                        job.prompt(template)
                    } catch (t: Throwable) {
                        job.fail(t)
                        continue
                    }
                    running[slot] = Running(job)
                    val o = slot * LlamaNative.PARAMS_PER_SLOT
                    params[o] = job.maxTokens.toFloat()
                    params[o + 1] = job.sampling.temperature
                    params[o + 2] = job.sampling.topK.toFloat()
                    params[o + 3] = job.sampling.topP
                    params[o + 4] = job.sampling.minP
                    params[o + 5] = job.sampling.repeatPenalty
                    requests++
                    return text.toByteArray()
                }
                return null
            }

            override fun onToken(slot: Int, bytes: ByteArray): Boolean {
                val r = running[slot] ?: return false
                return try {
                    r.bytes.write(bytes)
                    val text = decodeComplete(r.bytes.toByteArray())
                    r.job.onText(text)
                    !r.job.cancelled && !r.job.stop(text)
                } catch (t: Throwable) {
                    // 例外不能丟進原生程式：記下來，讓這個請求以錯誤結束
                    r.error = t
                    false
                }
            }

            override fun onDone(slot: Int, status: Int) {
                val r = running[slot] ?: return
                running[slot] = null
                val error = r.error
                when {
                    error != null -> r.job.fail(error)
                    status == LlamaNative.ERR_CANCELLED -> r.job.fail(LlmException("已取消"))
                    status == LlamaNative.ERR_PROMPT_TOO_LONG ->
                        r.job.fail(LlmException("內容太長，請分段翻譯"))
                    status < 0 -> r.job.fail(LlmException("本地模型產生失敗（錯誤碼 $status）"))
                    else -> r.job.result.complete(r.bytes.toByteArray().toString(Charsets.UTF_8))
                }
            }
        }

        val label = "用 ${loadedModel?.name.orEmpty()} 翻譯${if (loadedGpu) GPU_MARK else ""}"
        val rc = NativeGuard.step("llm", label) { LlamaNative.nativeRun(h, slots, params, stats, callback) }
        // 正常情況下每一格都已經回報結束；保險起見，還留著的一律以錯誤結束，呼叫端才不會一直等
        for (r in running) r?.job?.fail(LlmException("本地模型產生失敗（錯誤碼 $rc）"))
        if (requests == 0) return null
        val perf = LlmPerf(
            promptTokens = stats[0].toInt(),
            genTokens = stats[1].toInt(),
            decodeMs = stats[3] / 1000,
            wallMs = stats[4] / 1000,
            decodeCalls = stats[2].toInt(),
            maxActive = stats[5].toInt(),
            requests = requests,
        )
        Log.d(TAG, "翻了 $requests 句：產生 ${perf.genTokens} tokens，${perf.wallMs} ms（${"%.1f".format(perf.genPerSec)} tok/s，同時最多 ${perf.maxActive} 句）")
        return perf
    }

    /**
     * 測速：用 [threads] 條執行緒、同時 [parallel] 句，把 [prompts] 全部跑一遍（每句最多 [maxTokens] 個 token）。
     * 會排在目前的翻譯後面獨佔模型；測完恢復原本的執行緒設定。
     */
    suspend fun benchmark(
        model: LlmModel,
        sampling: Sampling,
        threads: Int,
        parallel: Int,
        maxTokens: Int,
        prompts: List<(ChatTemplater) -> String>,
    ): LlmPerf = control {
        loadLocked(model)
        val h = handle
        val jobs = prompts.map { Gen(model, sampling, maxTokens, {}, { false }, it) }
        LlamaNative.nativeSetThreads(h, threads, threads)
        try {
            // 測速的請求不走共用的佇列：暫時放到最前面，跑完才輪到別人
            for (job in jobs.asReversed()) queue.addFirst(job)
            var left = jobs.size
            val perf = run(h, parallel) { left-- > 0 }
            jobs.firstNotNullOfOrNull { it.failure }?.let { throw it }
            perf ?: throw LlmException("測速沒有產生任何文字")
        } finally {
            // 萬一中途失敗，還沒跑到的測速請求要從佇列拿掉
            queue.removeAll(jobs.toSet())
            LlamaNative.nativeSetThreads(h, appliedThreads, appliedThreads)
        }
    }

    fun systemInfo(): String = runCatching {
        ensureNative()
        LlamaNative.nativeSystemInfo().toString(Charsets.UTF_8)
    }.getOrDefault("")

    /** 這支手機上 llama.cpp 可以用的 GPU（名稱與說明）；沒有就是空的。 */
    fun gpuDevices(): List<String> = runCatching {
        ensureNative()
        LlamaNative.nativeDevices().toString(Charsets.UTF_8).lines()
            .filter { it.isNotBlank() }
            .map { it.replace('\t', '・') }
    }.getOrDefault(emptyList())

    companion object {
        private const val TAG = "LocalLlm"

        /** 寫在「正在執行的步驟」紀錄裡：上次是在用 GPU 時閃退的話，下次啟動會自動關掉 GPU。 */
        const val GPU_MARK = "（GPU）"

        /** 只解碼完整的 UTF-8 字元，最後半個字元留到下一次。 */
        internal fun decodeComplete(bytes: ByteArray): String {
            var end = bytes.size
            // 從尾端往回找最後一個字元的起點，檢查它是否完整
            var i = end - 1
            var back = 0
            while (i >= 0 && back < 4 && (bytes[i].toInt() and 0xC0) == 0x80) {
                i--
                back++
            }
            if (i >= 0) {
                val lead = bytes[i].toInt() and 0xFF
                val need = when {
                    lead < 0x80 -> 1
                    lead shr 5 == 0x6 -> 2
                    lead shr 4 == 0xE -> 3
                    lead shr 3 == 0x1E -> 4
                    else -> 1
                }
                if (end - i < need) end = i
            }
            return String(bytes, 0, end, Charsets.UTF_8)
        }
    }
}
