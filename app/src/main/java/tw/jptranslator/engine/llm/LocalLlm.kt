package tw.jptranslator.engine.llm

import kotlinx.coroutines.delay
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.models.Sampling
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** 本機 LLM 的狀態，給 UI 顯示用。 */
sealed interface LlmStatus {
    data object Idle : LlmStatus

    /**
     * 正在載入 [name]。[previous] 是原本在記憶體裡的模型：
     * null = 原本沒有載入任何模型；和 [name] 相同 = 同一個模型因為設定改變而重新載入；
     * 其他 = 從 [previous] 切換過來。[since] 是開始的時間（毫秒）。
     * [background]：在背景載入，這段時間其他已經載入的模型照常翻譯（不用等）。
     */
    data class Loading(val name: String, val previous: String? = null, val since: Long = 0, val background: Boolean = false) : LlmStatus

    /** [loadMs] 是載入花的時間，[at] 是載入完成的時間（毫秒）。 */
    data class Ready(val name: String, val info: String, val loadMs: Long = 0, val at: Long = 0) : LlmStatus
    /** [name]：是哪個模型出錯（知道的話）；別的用法的模型出錯時不用在這一頁提醒。 */
    data class Error(val message: String, val name: String? = null) : LlmStatus
}

class LlmException(message: String) : Exception(message)

/**
 * 要用的模型檔。[device]：在哪裡算（null＝照 [LlmConfig.device]）。同一個檔案在 CPU、NPU 上各算一份
 * （例如對話用 NPU、相機用 CPU 同時翻好幾句）。
 */
data class LlmModel(val file: File, val name: String, val device: LlmDevice? = null)

/** 載入與執行的設定（由設定頁決定）。 */
data class LlmConfig(
    val nCtx: Int = 4096,
    /** 產生文字用的執行緒數。 */
    val threads: Int = 6,
    /** 同時最多翻幾句（1 = 一次一句）。 */
    val parallel: Int = 4,
    /** 放到 GPU 的層數；0 = 只用 CPU。 */
    val gpuLayers: Int = 0,
    /** 在 CPU 還是 NPU 上算（見 [LlmDevice]；後端不支援 NPU 時一律是 CPU）。 */
    val device: LlmDevice = LlmDevice.CPU,
    /** CPU 上用效能提示（ADPF）和固定的執行緒池，見 llama_jni.cpp。 */
    val perfHint: Boolean = false,
)

/**
 * 提前翻譯（說話停頓時先猜「說完了」就開始翻）的憑證。真的說完時呼叫 [adopt]，之後就和一般的翻譯一樣重要；
 * 在那之前只要有別的翻譯進來，它就會被停掉、讓位（見 [LocalLlm.generate]）。
 */
class EarlyTicket(
    /** 叫停之後真的停下來時呼叫（在翻譯執行緒上），參數是花了幾毫秒。 */
    internal val onStopped: (Long) -> Unit = {},
) {
    @Volatile
    var adopted = false
        private set

    fun adopt() {
        adopted = true
    }
}

/**
 * 記憶體裡最多同時留幾個翻譯模型、加起來最大多少（位元組，照模型檔的大小算）。
 * 一個模型自己就超過 [maxBytes] 時還是可以載入，只是會先把其他的都卸掉。
 */
data class LlmBudget(val maxModels: Int, val maxBytes: Long) {
    companion object {
        /**
         * 依手機的記憶體決定：16 GB 左右以上留 3 個、12 GB 左右留 2 個，其他 1 個；
         * 加起來不超過記憶體的 35%（模型檔是用 mmap 讀的，記憶體吃緊時系統可以先丟掉，不會直接把 App 關掉）。
         * [override]：使用者在設定裡指定的個數（0 = 自動）。
         */
        fun forDevice(totalMemBytes: Long, override: Int = 0): LlmBudget {
            val gb = totalMemBytes / (1L shl 30).toDouble()
            val auto = when {
                gb >= 14.5 -> 3
                gb >= 9.5 -> 2
                else -> 1
            }
            val count = if (override in 1..4) override else auto
            val fraction = if (override in 1..4) 0.5 else 0.35
            return LlmBudget(count, (totalMemBytes * fraction).toLong())
        }
    }
}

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
    /** 從開始到第一個請求翻完（整頁翻譯時，第一句多久貼上去）。 */
    val firstDoneMs: Long = 0,
    /** 實際在哪裡算（要求 NPU 但載入失敗、改用 CPU 時是 CPU）。 */
    val device: LlmDevice = LlmDevice.CPU,
    /** 測速時每一句的輸出（只有 [LocalLlm.benchmark] 會填）。 */
    val texts: List<String> = emptyList(),
) {
    /** 每秒處理的 token（提示＋產生）。 */
    val tokensPerSec: Double get() = (promptTokens + genTokens) * 1000.0 / decodeMs.coerceAtLeast(1)

    /** 每秒產生的 token（所有同時進行的請求加起來）。 */
    val genPerSec: Double get() = genTokens * 1000.0 / wallMs.coerceAtLeast(1)
}

/** CPU 和 NPU 一起翻的結果，見 [LocalLlm.benchmarkTogether]。 */
data class TogetherPerf(val wallMs: Long, val firstDoneMs: Long, val onCpu: Int, val onNpu: Int)

/** 組提示時用來套模型內建 chat template 的函式；模型沒有模板、或套不上時回傳 null。 */
typealias ChatTemplater = (system: String?, user: String) -> String?

/**
 * 包裝 llama.cpp。
 *
 * 運算由一條專用的執行緒負責。請求（對話、相機、螢幕、字幕要翻的每一句）都先排進佇列，用「連續批次」處理：
 * 同時最多跑 [LlmConfig.parallel] 個請求，哪一個先翻完，就補下一個進來。
 * 手機上一次只算一句時，大部分時間花在讀記憶體；幾句一起算，總速度可以快好幾倍。
 *
 * 各種用法（對話、相機、螢幕、字幕）可能用不同的模型，所以記憶體裡可以同時留好幾個（上限見 [LlmBudget]），
 * 換用法時不用重新載入。要換成還沒載入的模型時可以「背景載入」（[prefetch]）：
 * 另一條執行緒在載入的同時，已經載入的模型照常翻譯；要用新模型的請求先排在旁邊，載好了馬上接著跑。
 */
class LocalLlm(
    private val backend: LlmBackend,
    private val config: () -> LlmConfig = { LlmConfig() },
    private val budget: () -> LlmBudget = { LlmBudget(1, Long.MAX_VALUE) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private sealed interface Task

    /** 只是用來叫醒翻譯執行緒（[inbox] 有東西了）。 */
    private object Wake : Task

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
        val early: EarlyTicket? = null,
        val prompt: (ChatTemplater) -> String,
    ) : Task {
        val result = CompletableDeferred<String>()

        /** 已經跑完的輸出（還沒跑完、失敗時是空的）。 */
        @OptIn(ExperimentalCoroutinesApi::class)
        fun output(): String = if (result.isCompleted && result.getCompletionExceptionOrNull() == null) result.getCompleted() else ""

        /** 呼叫端不要這個結果了（換頁、畫面變了）。 */
        @Volatile
        var cancelled = false
            private set
        private var cancelledAt = 0L

        fun cancel() {
            if (cancelled) return
            cancelledAt = System.nanoTime()
            cancelled = true
        }

        /** 叫停之後真的停下來了。 */
        fun stopped() {
            early?.onStopped?.invoke((System.nanoTime() - cancelledAt) / 1_000_000)
            fail(LlmException("已取消"))
        }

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

    /** 一個載入好的模型。 */
    private class Session(val key: String, val model: LlmModel, val handle: Long, val gpu: Boolean, val bytes: Long) {
        var threads = 0
        var perfHint = false

        /** 最近一次用它翻譯的時間（[clock]）。 */
        var lastUsed = 0L

        /** 載入之後翻到第幾次。 */
        var runs = 0
    }

    /**
     * 排隊的工作。其他執行緒只能從尾端放（[LinkedBlockingDeque.put]）；
     * 只有翻譯執行緒自己會從最前面放回或拿走，所以翻譯執行緒看到的「最前面」不會被別人換掉。
     */
    private val queue = LinkedBlockingDeque<Task>()

    /**
     * 其他執行緒要翻譯執行緒「儘快」做的小事（開始背景載入、背景載入完成、記憶體不夠時卸載）。
     * 不放進 [queue] 的最前面：那樣會和翻譯執行緒正在拿的請求互相搶。翻譯執行緒每拿一個工作之前先做完這裡的。
     */
    private val inbox = ConcurrentLinkedQueue<() -> Unit>()

    // ── 以下只在 worker 執行緒上讀寫 ──
    /** 載入好的模型，最近用過的排在最後。 */
    private val sessions = LinkedHashMap<String, Session>(8, 0.75f, true)

    /** 正在背景載入的模型（key → 開始的時間）。 */
    private val pending = HashMap<String, Long>()

    /** 背景載入中的模型多大（算預算用）。 */
    private val pendingBytes = HashMap<String, Long>()

    /** 等背景載入完成的請求（記住當時要的是哪一個 key：設定在載入途中改了也找得回來）。 */
    private val parked = ArrayList<Pair<String, Gen>>()

    /** 背景載入中途被取消（模型被刪掉、全部卸載）：載好了也不要。 */
    private val cancelledPending = HashSet<String>()

    /** 背景載入失敗的時間：一段時間內不要每一句都重試。 */
    private val failedAt = HashMap<String, Long>()

    /** 載入用的執行緒：背景載入時，翻譯執行緒照常用其他模型翻譯。 */
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "llm-loader").apply { isDaemon = true } }

    /** 給其他執行緒查詢的快照：哪些模型已經可以用、哪些正在背景載入（key）。 */
    @Volatile
    private var readyKeys: Set<String> = emptySet()

    @Volatile
    private var loadingKeys: Set<String> = emptySet()

    /** 每個已載入的模型最近一次用來翻譯的時間（key → [clock]）。 */
    @Volatile
    private var usedAt: Map<String, Long> = emptyMap()

    /** 每個已載入的模型多大（key → 位元組）。 */
    @Volatile
    private var loadedBytes: Map<String, Long> = emptyMap()

    private val _status = MutableStateFlow<LlmStatus>(LlmStatus.Idle)
    val status: StateFlow<LlmStatus> = _status.asStateFlow()

    private val _loaded = MutableStateFlow<List<String>>(emptyList())

    /** 記憶體裡的模型名稱（最近用過的排在前面）。 */
    val loaded: StateFlow<List<String>> = _loaded.asStateFlow()

    private val _placements = MutableStateFlow<Map<String, Set<LlmDevice>>>(emptyMap())

    /** 記憶體裡的模型各在哪裡算（模型名稱 → CPU／NPU；自動模式下 NPU 失敗改用 CPU 的會寫 CPU）。 */
    val placements: StateFlow<Map<String, Set<LlmDevice>>> = _placements.asStateFlow()

    /** 呼叫端還在等的翻譯有幾句（包含排隊中的）。 */
    private val waiting = AtomicInteger(0)

    /** 正在跑、還沒確定要用的提前翻譯。 */
    private val earlyJobs: MutableSet<Gen> = ConcurrentHashMap.newKeySet()

    /** 沒有任何翻譯在跑或排隊：提前翻譯只在這種時候開始，不和真的要用的搶。 */
    val idle: Boolean get() = waiting.get() == 0

    /** 最近一次在 CPU 上翻譯時，效能提示的狀態。 */
    @Volatile
    var perfHintInfo: String = ""
        private set

    private val _perf = MutableStateFlow<LlmPerf?>(null)

    /** 最近一趟翻譯的速度。 */
    val perf: StateFlow<LlmPerf?> = _perf.asStateFlow()

    init {
        // 放在所有屬性的後面：翻譯執行緒一開始就會用到上面這些
        // 不用最高優先權：llama.cpp 的工作執行緒會繼承，並在 token 之間忙等，會搶走畫面與收音的 CPU
        thread(name = "local-llm", isDaemon = true) { loop() }
    }

    private fun loop() {
        while (true) {
            drainInbox()
            val task = try {
                queue.take()
            } catch (e: InterruptedException) {
                return
            }
            drainInbox()
            when (task) {
                Wake -> Unit
                is Control -> try {
                    task.done.complete(task.block())
                } catch (t: Throwable) {
                    task.done.completeExceptionally(t)
                }
                is Gen -> {
                    // 要用的模型正在背景載入：先排在旁邊，讓後面用其他模型的請求先跑
                    val key = keyOf(task.model)
                    if (sessions[key] == null && pending.containsKey(key)) {
                        parked += key to task
                        continue
                    }
                    // 放回最前面，由 pump() 連同後面排隊的請求一起處理
                    queue.addFirst(task)
                    try {
                        pump()
                    } catch (t: Throwable) {
                        logE("翻譯執行緒發生錯誤", t)
                        if (queue.remove(task)) task.fail(LlmException(t.message ?: "本機模型發生錯誤"))
                    }
                }
            }
        }
    }

    private fun drainInbox() {
        while (true) {
            val block = inbox.poll() ?: return
            try {
                block()
            } catch (t: Throwable) {
                logE("背景工作失敗", t)
            }
        }
    }

    private suspend fun <T> control(block: () -> T): T {
        val task = Control(block)
        waiting.incrementAndGet()
        try {
            queue.put(task)
            @Suppress("UNCHECKED_CAST")
            return task.done.await() as T
        } finally {
            waiting.decrementAndGet()
        }
    }

    /** 不等結果的小事（見 [inbox]）：正在跑的這一趟一結束就處理。 */
    private fun post(block: () -> Unit) {
        inbox.add(block)
        queue.offer(Wake)
    }

    private fun keyOf(model: LlmModel, cfg: LlmConfig = config()): String =
        "${model.file.path}|${cfg.nCtx}|${cfg.gpuLayers}|${deviceOf(model, cfg)}"

    private fun deviceOf(model: LlmModel, cfg: LlmConfig): LlmDevice = model.device ?: cfg.device

    private fun sizeOf(model: LlmModel): Long = runCatching { QairtBundle.bytes(model.file.path) }.getOrDefault(0L)

    /** 這個模型已經載入、可以馬上用（任何執行緒都可以呼叫）。 */
    fun isReady(model: LlmModel): Boolean = keyOf(model) in readyKeys

    /** [model] 已經載入的話，實際在哪裡算（自動模式下 NPU 失敗會是 CPU）；還沒載入是 null。 */
    fun placementOf(model: LlmModel): LlmDevice? = placementKeys[keyOf(model)]

    @Volatile
    private var placementKeys: Map<String, LlmDevice> = emptyMap()

    /** 這個模型正在背景載入。 */
    fun isLoading(model: LlmModel): Boolean = keyOf(model) in loadingKeys

    /** 這個模型已經載入，而且最近 [BUSY_MS] 內翻譯過（例如背景的影片轉字幕、螢幕翻譯正在用它）。 */
    fun isBusy(model: LlmModel): Boolean = usedAt[keyOf(model)]?.let { clock() - it < BUSY_MS } ?: false

    /** 最近 [ms] 內有沒有翻譯過（任何一個模型）。 */
    fun usedWithin(ms: Long): Boolean = !idle || usedAt.values.any { clock() - it < ms }

    /** 可以背景載入（同時用另一個模型翻譯）。用 GPU 時不行：兩條執行緒會搶同一組 GPU 資源。 */
    fun backgroundLoadSupported(): Boolean = config().gpuLayers <= 0

    /**
     * [a] 和 [b] 能不能同時留在記憶體裡（不能的話，背景載入 [b] 會先把 [a] 卸掉，
     * 這時就不應該一邊載入一邊用 [a] 翻譯）。
     */
    fun canKeepTogether(a: LlmModel, b: LlmModel): Boolean = fits(b, listOf(a))

    /** 載入 [model] 時，[others]（都已經載入的）能不能全部留著。 */
    fun fits(model: LlmModel, others: List<LlmModel>): Boolean {
        val bgt = budget()
        val key = keyOf(model)
        val rest = others.associateBy { keyOf(it) }.filterKeys { it != key }
        val bytes = sizeOf(model) + rest.entries.sumOf { (k, m) -> loadedBytes[k] ?: sizeOf(m) }
        return rest.size + 1 <= bgt.maxModels.coerceAtLeast(1) && bytes <= bgt.maxBytes
    }

    /** 預先載入指定的模型（等它載完）。已經載入就什麼都不做。 */
    suspend fun ensureLoaded(model: LlmModel) {
        control { sessionFor(model) }
    }

    /**
     * 在背景載入 [model]，不用等：載入的這段時間，已經載入的其他模型照常翻譯。
     * 已經載入或正在載入就什麼都不做。
     * 不會為了騰位置卸掉最近 [BUSY_MS] 內用過的模型、也不會卸掉 [keep]（等一下要拿來頂替的）：
     * 放不下就先不載（之後真的要用時才載）。
     */
    fun prefetch(model: LlmModel, keep: LlmModel? = null) {
        val keepKey = keep?.let { keyOf(it) }
        post { startBackgroundLoad(model, keepKey) }
    }

    /** 全部卸載（正在背景載入的，載好了也不要）。 */
    suspend fun unload() = control {
        cancelledPending += pending.keys
        while (sessions.isNotEmpty()) freeSession(sessions.keys.first())
        backend.trim()
    }

    /**
     * 卸載 NPU 上的全部模型，下次載入時 NPU 的工作區會重開（換供電模式）；CPU 上的留著。
     * 正在背景載入的先等它載完：半路取消的話，等著用它的請求會失敗。
     * [needed]：輪到的時候再問一次還要不要。@return 卸了哪些（最近用過的在最後）
     */
    suspend fun reopenNpu(needed: () -> Boolean): List<LlmModel> {
        repeat(REOPEN_TRIES) {
            val done = control<List<LlmModel>?> {
                if (pending.isNotEmpty()) return@control null
                if (!needed()) return@control emptyList()
                val onNpu = sessions.filterValues { backend.placement(it.handle) == LlmDevice.NPU }
                onNpu.keys.toList().forEach(::freeSession)
                onNpu.values.map { it.model }
            }
            if (done != null) return done
            delay(REOPEN_WAIT_MS)
        }
        return emptyList()
    }

    /** 除了 [file] 以外的都卸載（要載很大的模型之前，先把記憶體讓出來）。 */
    suspend fun keepOnly(file: File) = control {
        cancelledPending += pending.keys.filterNot { it.startsWith("${file.path}|") }
        sessions.keys.filterNot { it.startsWith("${file.path}|") }.forEach(::freeSession)
    }

    /** 卸載某個模型檔（刪除模型時）；正在背景載入的，載好了也不要。 */
    suspend fun unload(file: File) = control {
        cancelledPending += pending.keys.filter { it.startsWith("${file.path}|") }
        sessions.keys.filter { it.startsWith("${file.path}|") }.forEach(::freeSession)
    }

    /** 只留最近用過的 [keep] 個（記憶體吃緊時）；正在背景載入的也不要了。 */
    fun trimTo(keep: Int) = post {
        cancelledPending += pending.keys
        while (sessions.size > keep.coerceAtLeast(0)) freeSession(sessions.keys.first())
        backend.trim()
    }

    private fun publish() {
        readyKeys = sessions.keys.toSet()
        loadingKeys = (pending.keys - cancelledPending).toSet()
        usedAt = sessions.mapValues { it.value.lastUsed }
        loadedBytes = sessions.mapValues { it.value.bytes }
        _loaded.value = sessions.values.map { it.model.name }.distinct().asReversed()
        placementKeys = sessions.mapValues { backend.placement(it.value.handle) }
        _placements.value = sessions.values.groupBy({ it.model.name }, { backend.placement(it.handle) }).mapValues { it.value.toSet() }
    }

    private fun freeSession(key: String) {
        val s = sessions.remove(key) ?: return
        backend.free(s.handle)
        logI("卸載 ${s.model.name}")
        publish()
        if (sessions.isEmpty() && pending.isEmpty()) _status.value = LlmStatus.Idle
    }

    private fun overBudget(extraCount: Int, extraBytes: Long): Boolean {
        val bgt = budget()
        val used = sessions.values.sumOf { it.bytes } + pending.keys.sumOf { k -> pendingBytes[k] ?: 0L }
        return sessions.size + pending.size + extraCount > bgt.maxModels.coerceAtLeast(1) || used + extraBytes > bgt.maxBytes
    }

    /**
     * 要放進 [bytes] 大小的新模型：先卸掉同一個檔案但設定不同的（改了 context 長度、GPU），
     * 再從最久沒用的開始卸，直到個數和大小都在預算內（正在背景載入的也算在內，它們載好之後會佔位置）。
     * [protect] 裡的不卸；只卸 [protect] 以外的也騰不出位置時回傳 false（什麼都不卸）。
     */
    private fun makeRoom(model: LlmModel, key: String, bytes: Long, protect: Set<String> = emptySet()): Boolean {
        // 同一個模型、同一個硬體上的舊的那一份（內容長度不同、或 NPU 失敗而退到 CPU 的）卸掉；另一個硬體上的留著
        val device = key.substringAfterLast('|')
        val onNpu = device != LlmDevice.CPU.name
        sessions.filter { (k, s) ->
            k != key && k !in protect && k.startsWith("${model.file.path}|") &&
                (k.endsWith("|$device") || (backend.placement(s.handle) == LlmDevice.NPU) == onNpu)
        }.keys.forEach(::freeSession)
        if (protect.isNotEmpty()) {
            // 先算算看：卸掉所有沒保護的，夠不夠
            val bgt = budget()
            val kept = sessions.filterKeys { it in protect }.values
            val pendingBytesSum = pending.keys.sumOf { k -> pendingBytes[k] ?: 0L }
            val count = kept.size + pending.size + 1
            val total = kept.sumOf { it.bytes } + pendingBytesSum + bytes
            if (count > bgt.maxModels.coerceAtLeast(1) || total > bgt.maxBytes) return false
        }
        while (overBudget(1, bytes)) {
            val victim = sessions.keys.firstOrNull { it !in protect } ?: break
            freeSession(victim)
        }
        return true
    }

    /** 新的模型載好之後：還超過預算的話，從最久沒用的開始卸（不卸 [keepKey]）。 */
    private fun trimToBudget(keepKey: String) {
        while (overBudget(0, 0)) {
            val victim = sessions.keys.firstOrNull { it != keepKey } ?: break
            freeSession(victim)
        }
    }

    private fun loadArgs(cfg: LlmConfig) = cfg.threads.coerceIn(1, 16)

    /** 最近一趟翻譯在哪裡算（顯示在譯文下方：自動模式下 NPU 失敗會改用 CPU）。 */
    @Volatile
    var lastDevice: LlmDevice = LlmDevice.CPU
        private set

    /** 記錄、狀態上標示這個模型在哪裡算。 */
    private fun mark(s: Session): String = when {
        backend.placement(s.handle) == LlmDevice.NPU -> NPU_MARK
        s.gpu -> GPU_MARK
        else -> ""
    }

    /** 載入（在翻譯執行緒上，等它載完）。已經載入就直接回傳。 */
    private fun sessionFor(model: LlmModel): Session {
        val cfg = config()
        val key = keyOf(model, cfg)
        sessions[key]?.let {
            applyThreads(it, cfg)
            return it
        }
        backend.init()
        if (!model.file.exists()) {
            _status.value = LlmStatus.Error("找不到模型檔：${model.file.name}", model.name)
            throw LlmException("找不到模型檔：${model.file.name}")
        }
        val bytes = sizeOf(model)
        // 先公布「載入中／切換中」再卸載舊模型：釋放幾 GB 的記憶體也要時間，這段期間畫面上就要看得到
        val t0 = clock()
        val previous = sessions.values.lastOrNull()?.model?.name
        _status.value = LlmStatus.Loading(model.name, previous, t0)
        makeRoom(model, key, bytes)
        val gpu = cfg.gpuLayers > 0
        val threads = loadArgs(cfg)
        val dev = deviceOf(model, cfg)
        val where = if (dev.wantsNpu) NPU_MARK else if (gpu) GPU_MARK else ""
        val h = NativeGuard.step("llm", "載入翻譯模型 ${model.name}$where") {
            backend.load(model.file.path, cfg.nCtx, threads, threads, LlamaNative.MAX_SLOTS, cfg.gpuLayers, dev)
        }
        if (h == 0L) {
            _status.value = LlmStatus.Error("無法載入 ${model.name}", model.name)
            throw LlmException(
                // 說清楚是 NPU 的問題，不是檔案壞了
                backend.refusal(model.file.path) ?: backend.npuLoadError?.takeIf { dev == LlmDevice.NPU }?.let { "${model.name} 不能放上 NPU：$it" }
                    ?: "無法載入模型 ${model.name}（檔案可能損毀，或格式不支援）",
            )
        }
        return register(key, model, h, gpu, threads, bytes, t0).also { trimToBudget(key) }
    }

    private fun register(key: String, model: LlmModel, h: Long, gpu: Boolean, threads: Int, bytes: Long, t0: Long): Session {
        // 背景載入的途中又被要求「現在就要」而另外載了一份（例如測速）：留先載好的那一份
        sessions[key]?.let { existing ->
            backend.free(h)
            publish()
            return existing
        }
        val s = Session(key, model, h, gpu, bytes).also { it.threads = threads }
        if (config().perfHint) {
            backend.setPerfHint(h, true)
            s.perfHint = true
        }
        sessions[key] = s
        publish()
        val info = runCatching { backend.modelInfo(h) }.getOrDefault("")
        val now = clock()
        logI("載入 ${model.name} 花了 ${now - t0} ms：$info")
        _status.value = LlmStatus.Ready(model.name, info, now - t0, now)
        return s
    }

    /**
     * 在翻譯執行緒上呼叫：決定要不要背景載入、騰出位置，然後交給載入用的執行緒。
     * 不卸最近用過的模型和 [keepKey]；騰不出位置、用 GPU、或剛剛才失敗過，就先不載。
     */
    private fun startBackgroundLoad(model: LlmModel, keepKey: String?) {
        val cfg = config()
        val key = keyOf(model, cfg)
        if (sessions.containsKey(key) || pending.containsKey(key)) return
        if (!model.file.exists() || !backgroundLoadSupported()) return
        failedAt[key]?.let { if (clock() - it < RETRY_FAILED_MS) return }
        val now = clock()
        val protect = sessions.filterValues { now - it.lastUsed < BUSY_MS && it.lastUsed > 0 }.keys + listOfNotNull(keepKey)
        backend.init()
        val bytes = sizeOf(model)
        val previous = sessions.values.lastOrNull()?.model?.name
        // 載它就得卸掉別人正在用的：先不載，等真的要用時再說（那時會先借用已經載入的模型）
        if (!makeRoom(model, key, bytes, protect)) return
        // 騰位置時把唯一的一個也卸掉了：這次其實不能邊載邊翻
        val background = sessions.isNotEmpty()
        pending[key] = now
        pendingBytes[key] = bytes
        cancelledPending.remove(key)
        // 先公布狀態：isLoading 變成 true 時，畫面上就要已經是「背景載入中」
        _status.value = LlmStatus.Loading(model.name, previous, now, background)
        publish()
        val gpu = cfg.gpuLayers > 0
        val threads = loadArgs(cfg)
        loader.execute {
            val h = try {
                NativeGuard.step("llm-load", "背景載入翻譯模型 ${model.name}${if (deviceOf(model, cfg).wantsNpu) NPU_MARK else ""}") {
                    backend.load(model.file.path, cfg.nCtx, threads, threads, LlamaNative.MAX_SLOTS, cfg.gpuLayers, deviceOf(model, cfg))
                }
            } catch (t: Throwable) {
                logE("背景載入 ${model.name} 失敗", t)
                0L
            }
            post { finishBackgroundLoad(key, model, h, gpu, threads, bytes, now) }
        }
    }

    private fun finishBackgroundLoad(key: String, model: LlmModel, h: Long, gpu: Boolean, threads: Int, bytes: Long, t0: Long) {
        pending.remove(key)
        pendingBytes.remove(key)
        val cancelled = cancelledPending.remove(key)
        // 不管結果如何，「正在載入」都要先拿掉（下面 register 遇到已經有一份時不會再公布）
        publish()
        val waiting = parked.filter { it.first == key }.map { it.second }
        parked.removeAll { it.first == key }
        fun failAll(message: String) = waiting.forEach { it.fail(LlmException(message)) }
        when {
            cancelled -> {
                if (h != 0L) backend.free(h)
                if (sessions.isEmpty() && pending.isEmpty()) _status.value = LlmStatus.Idle
                failAll("模型已卸載")
            }
            h == 0L -> {
                failedAt[key] = clock()
                _status.value = LlmStatus.Error("無法載入 ${model.name}", model.name)
                failAll(backend.refusal(model.file.path) ?: "無法載入模型 ${model.name}（檔案可能損毀，或格式不支援）")
            }
            else -> {
                try {
                    register(key, model, h, gpu, threads, bytes, t0)
                    trimToBudget(key)
                } catch (t: Throwable) {
                    failAll(t.message ?: "無法載入模型 ${model.name}")
                    return
                }
                // 等它的請求放回最前面，照原本的順序
                for (job in waiting.asReversed()) queue.addFirst(job)
            }
        }
    }

    /** 執行緒數改了不用重新載入，直接套用。 */
    private fun applyThreads(s: Session, cfg: LlmConfig) {
        val threads = cfg.threads.coerceIn(1, 16)
        if (threads != s.threads) {
            backend.setThreads(s.handle, threads, threads)
            s.threads = threads
        }
        if (cfg.perfHint != s.perfHint) {
            backend.setPerfHint(s.handle, cfg.perfHint)
            s.perfHint = cfg.perfHint
        }
    }

    private fun templater(h: Long): ChatTemplater = { system, user ->
        if (!backend.hasChatTemplate(h)) null
        else backend.applyTemplate(h, system?.toByteArray(), user.toByteArray(), false)?.toString(Charsets.UTF_8)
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
        /** 提前翻譯的憑證；null 是一般的翻譯。 */
        early: EarlyTicket? = null,
        prompt: (ChatTemplater) -> String,
    ): String {
        val job = Gen(model, sampling, maxTokens, onText, stop, early, prompt)
        waiting.incrementAndGet()
        if (early != null) {
            earlyJobs += job
        } else {
            // 真的要用的來了：還沒確定要用的提前翻譯馬上讓位
            for (e in earlyJobs) if (e.early?.adopted != true) e.cancel()
        }
        try {
            queue.put(job)
            return job.result.await()
        } finally {
            earlyJobs -= job
            waiting.decrementAndGet()
            // 協程被取消（使用者換頁、畫面變了）：還在排隊就跳過，已經在跑就在下一個 token 停下來
            if (!job.result.isCompleted) job.cancel()
        }
    }

    /** 把排在最前面、同一個模型的請求一起用連續批次跑完。 */
    private fun pump() {
        val head = queue.peekFirst() as? Gen ?: return
        if (head.cancelled) {
            queue.pollFirst()
            head.stopped()
            return
        }
        val session = try {
            sessionFor(head.model)
        } catch (t: Throwable) {
            queue.remove(head)
            head.fail(t)
            return
        }
        val model = head.model
        val cfg = config()
        // 其他執行緒有事（例如背景載入好了）就先停下來處理，不要一直接新的請求
        val result = run(session, cfg.parallel) {
            while (queue.peekFirst() === Wake) queue.pollFirst()
            inbox.isEmpty() && queue.peekFirst().let { it is Gen && it.model == model }
        }
        if (result != null) _perf.value = result
        // 原生程式一個請求都沒拿就回來了（不該發生）：這個請求要以錯誤結束，不然會一直重試、空轉
        if (queue.peekFirst() === head) {
            queue.remove(head)
            head.fail(LlmException("本機模型無法執行"))
        }
    }

    /**
     * 跑一趟連續批次。[hasNext] 回傳 true 時從佇列最前面拿下一個請求
     * （佇列最前面是別的模型的請求、或載入／卸載的工作時回傳 false，等手上的跑完再處理）。
     */
    private fun run(session: Session, parallel: Int, hasNext: () -> Boolean): LlmPerf? {
        val h = session.handle
        session.lastUsed = clock()
        val slots = parallel.coerceIn(1, LlamaNative.MAX_SLOTS)
        val running = arrayOfNulls<Running>(LlamaNative.MAX_SLOTS)
        val params = FloatArray(LlamaNative.MAX_SLOTS * LlamaNative.PARAMS_PER_SLOT)
        val stats = LongArray(LlamaNative.STATS_SIZE)
        val template = templater(h)
        var requests = 0
        val startedAt = System.nanoTime()
        var firstDoneMs = 0L

        val callback = object : LlamaNative.RunCallback {
            override fun next(slot: Int): ByteArray? {
                while (hasNext()) {
                    val job = queue.pollFirst() as? Gen ?: return null
                    if (job.cancelled) {
                        job.stopped()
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
                if (firstDoneMs == 0L) firstDoneMs = ((System.nanoTime() - startedAt) / 1_000_000).coerceAtLeast(1)
                val error = r.error
                when {
                    error != null -> r.job.fail(error)
                    // 被叫停的只翻了一半：不能當成翻好了交出去
                    r.job.cancelled -> r.job.stopped()
                    status == LlamaNative.ERR_CANCELLED -> r.job.fail(LlmException("已取消"))
                    status == LlamaNative.ERR_PROMPT_TOO_LONG ->
                        r.job.fail(LlmException("內容太長，請分段翻譯"))
                    status < 0 -> r.job.fail(LlmException("本機模型產生失敗（錯誤碼 $status）"))
                    else -> r.job.result.complete(r.bytes.toByteArray().toString(Charsets.UTF_8))
                }
            }
        }

        lastDevice = backend.placement(h)
        val label = "用 ${session.model.name} 翻譯${mark(session)}${NpuPlan.runLabel(++session.runs)}"
        val rc = NativeGuard.step("llm", label) { backend.run(h, slots, params, stats, callback) }
        // 正常情況下每一格都已經回報結束；保險起見，還留著的一律以錯誤結束，呼叫端才不會一直等
        for (r in running) r?.job?.fail(LlmException("本機模型產生失敗（錯誤碼 $rc）"))
        if (lastDevice != LlmDevice.NPU) perfHintInfo = backend.perfHintInfo(h)
        session.lastUsed = clock()
        usedAt = sessions.mapValues { it.value.lastUsed }
        if (requests == 0) return null
        val perf = LlmPerf(
            promptTokens = stats[0].toInt(),
            genTokens = stats[1].toInt(),
            decodeMs = stats[3] / 1000,
            wallMs = stats[4] / 1000,
            decodeCalls = stats[2].toInt(),
            maxActive = stats[5].toInt(),
            requests = requests,
            firstDoneMs = firstDoneMs,
            device = backend.placement(h),
        )
        logI("翻了 $requests 句：產生 ${perf.genTokens} tokens，${perf.wallMs} ms（${"%.1f".format(perf.genPerSec)} tok/s，同時最多 ${perf.maxActive} 句）")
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
        /** 用不用效能提示；null 是照設定。 */
        perfHint: Boolean? = null,
    ): LlmPerf = control {
        val session = sessionFor(model)
        val h = session.handle
        val jobs = prompts.map { Gen(model, sampling, maxTokens, {}, { false }, prompt = it) }
        backend.setThreads(h, threads, threads)
        if (perfHint != null) backend.setPerfHint(h, perfHint)
        try {
            // 測速的請求不走共用的佇列：暫時放到最前面，跑完才輪到別人
            for (job in jobs.asReversed()) queue.addFirst(job)
            var left = jobs.size
            val perf = run(session, parallel) { left-- > 0 }
            jobs.firstNotNullOfOrNull { it.failure }?.let { throw it }
            perf?.copy(texts = jobs.map { it.output().trim() }) ?: throw LlmException("測速沒有產生任何文字")
        } finally {
            // 萬一中途失敗，還沒跑到的測速請求要從佇列拿掉
            queue.removeAll(jobs.toSet())
            backend.setThreads(h, session.threads, session.threads)
            if (perfHint != null) backend.setPerfHint(h, session.perfHint)
        }
    }

    /**
     * 實驗：同一個模型在 CPU 和 NPU 上各載一份，兩邊一起翻 [prompts]——誰有空誰就拿下一句。
     * 記憶體放不下兩份、或 NPU 不能用時丟例外。回傳全部翻完、第一句翻好各幾毫秒，和兩邊各翻了幾句。
     */
    suspend fun benchmarkTogether(
        cpu: LlmModel,
        npu: LlmModel,
        sampling: Sampling,
        threads: Int,
        parallel: Int,
        maxTokens: Int,
        prompts: List<(ChatTemplater) -> String>,
        /** 變成 true 之後不再拿新的，手上的翻完就結束。 */
        stop: () -> Boolean = { false },
    ): TogetherPerf = control {
        val c = sessionFor(cpu)
        val n = sessionFor(npu)
        if (backend.placement(n.handle) != LlmDevice.NPU) throw LlmException("這個模型不能在 NPU 上跑")
        if (sessions[c.key] !== c) throw LlmException("記憶體放不下兩份模型（CPU 和 NPU 各一份）")
        val left = ConcurrentLinkedQueue(prompts)
        val taken = AtomicInteger(0)
        val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = AtomicInteger(0)
        val firstMs = AtomicLong(0)
        val failure = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val start = System.nanoTime()

        /** 在目前的執行緒上跑 [s]，直到沒有句子了；回傳翻了幾句。 */
        fun work(s: Session, slots: Int): Int {
            val params = FloatArray(LlamaNative.MAX_SLOTS * LlamaNative.PARAMS_PER_SLOT)
            val template = templater(s.handle)
            var count = 0
            val rc = backend.run(s.handle, slots, params, null, object : LlamaNative.RunCallback {
                override fun next(slot: Int): ByteArray? {
                    if (stopped.get() || stop()) {
                        stopped.set(true)
                        return null
                    }
                    val p = left.poll() ?: return null
                    taken.incrementAndGet()
                    val v = floatArrayOf(maxTokens.toFloat(), sampling.temperature, sampling.topK.toFloat(), sampling.topP, sampling.minP, sampling.repeatPenalty)
                    v.copyInto(params, slot * LlamaNative.PARAMS_PER_SLOT)
                    return p(template).toByteArray()
                }

                override fun onToken(slot: Int, bytes: ByteArray) = true

                override fun onDone(slot: Int, status: Int) {
                    if (status < 0) failure.compareAndSet(null, "錯誤碼 $status（${backend.placement(s.handle).label}）")
                    firstMs.compareAndSet(0, ((System.nanoTime() - start) / 1_000_000).coerceAtLeast(1))
                    count++
                    done.incrementAndGet()
                }
            })
            if (rc < 0) failure.compareAndSet(null, "錯誤碼 $rc（${backend.placement(s.handle).label}）")
            return count
        }

        backend.setThreads(c.handle, threads, threads)
        try {
            NativeGuard.step("llm", "實驗：用 ${cpu.name} 在 CPU 和 NPU 上一起翻譯$NPU_MARK") {
                var onNpu = 0
                val other = thread(name = "llm-npu-test") {
                    try {
                        onNpu = work(n, 1)
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t.message ?: t.javaClass.simpleName)
                    }
                }
                val onCpu = try {
                    work(c, parallel.coerceIn(1, LlamaNative.MAX_SLOTS))
                } finally {
                    other.join()
                }
                val wall = (System.nanoTime() - start) / 1_000_000
                failure.get()?.let { throw LlmException(it) }
                val want = if (stopped.get()) taken.get() else prompts.size
                if (done.get() != want) throw LlmException("只翻了 ${done.get()}／$want 句")
                TogetherPerf(wall, firstMs.get(), onCpu, onNpu)
            }
        } finally {
            backend.setThreads(c.handle, c.threads, c.threads)
            val now = clock()
            c.lastUsed = now
            n.lastUsed = now
        }
    }

    fun systemInfo(): String = runCatching {
        backend.init()
        backend.systemInfo()
    }.getOrDefault("")

    /** 這支手機上 llama.cpp 可以用的 GPU（名稱與說明）；沒有就是空的。 */
    fun gpuDevices(): List<String> = runCatching {
        backend.init()
        backend.devices().lines()
            .filter { it.isNotBlank() }
            .map { it.replace('\t', '・') }
    }.getOrDefault(emptyList())

    // 單元測試裡沒有 Android 的 Log（呼叫會丟例外）：記錄失敗就算了
    private fun logI(msg: String) = runCatching { Log.i(TAG, msg) }
    private fun logE(msg: String, t: Throwable) = runCatching { Log.e(TAG, msg, t) }

    companion object {
        private const val TAG = "LocalLlm"

        /** 寫在「正在執行的步驟」紀錄裡：上次是在用 GPU 時閃退的話，下次啟動會自動關掉 GPU。 */
        const val GPU_MARK = "（GPU）"
        const val NPU_MARK = "（NPU）"

        /** 這麼久之內翻譯過的模型算「有人正在用」：背景載入別的模型時不會為了騰位置卸掉它。 */
        const val BUSY_MS = 20_000L

        /** 背景載入失敗後，這麼久之內不再自動重試（不然每一句都會重試一次）。 */
        const val RETRY_FAILED_MS = 60_000L

        /** 只解碼完整的 UTF-8 字元，最後半個字元留到下一次。 */
        /** 等背景載入最多等多久（大模型放上 NPU 要一陣子）；等不到就先不換。 */
        private const val REOPEN_TRIES = 120
        private const val REOPEN_WAIT_MS = 500L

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
