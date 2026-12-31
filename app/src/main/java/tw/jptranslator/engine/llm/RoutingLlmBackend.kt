package tw.jptranslator.engine.llm

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.jptranslator.core.NpuGate
import java.util.concurrent.ConcurrentHashMap

/**
 * 依「執行位置」（[LlmDevice]）把模型交給 CPU（[cpu]，正式版原本的 llama.cpp）或 NPU（[npu]，GenieX）。
 * 之後的呼叫照代號找回當初載入它的那一個。
 *
 *  - [LlmDevice.AUTO]：先試 NPU，載入失敗改用 CPU（原因記在 [npuError]）；翻到一半失敗的，之後也改用 CPU（[npuFailed]）。
 *  - [LlmDevice.NPU]：只用 NPU；失敗就是失敗（測試、比較用），原因同樣記在 [npuError]。
 *  - [LlmDevice.CPU]：只用 CPU。
 *
 * NPU 上的翻譯模型全部關掉時，GenieX 會連 NPU 的工作區一起收掉，下次載入再重開。文字辨識（QNN）也開著的話，
 * NPU 那端的程式不會跟著結束，重開的工作區接不起來：載入一直等不到回覆（1.9.0-beta9 的 14B、1.9.2 的 PLaMo 0.8B，
 * 紀錄裡都是「文字辨識開著 → 關閉翻譯模型 → 載入翻譯模型」；文字辨識沒開時同樣的順序沒事）。
 * 所以這種時候最後一個先不關（[parked]），等下一個載好再關：工作區就一直開著。
 */
class RoutingLlmBackend(
    private val cpu: LlmBackend,
    private val npu: NpuLlmBackend?,
    /** 和文字辨識輪流用 NPU。等太久（不應該發生）就照樣進行。 */
    private val gate: NpuGate = NpuGate(),
    private val sizeOf: (String) -> Long = QairtBundle::bytes,
    /** NPU 上還有別的程式（文字辨識、語音辨識的 QNN）開著。 */
    private val shared: () -> Boolean = { gate.usedByOcr },
) : LlmBackend {

    private val npuHandles: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** NPU 上的代號 → 模型檔（產生失敗時才知道是哪個模型）。 */
    private val npuPaths = ConcurrentHashMap<Long, String>()

    private class Parked(val path: String, val nCtx: Int)

    /** 已經沒有人用、但先留在 NPU 上的模型（見這個類別的說明）。改 [npuHandles]、[parked] 時鎖住 [npuHandles]。 */
    private val parked = ConcurrentHashMap<Long, Parked>()
    private val contexts = ConcurrentHashMap<Long, Int>()

    /** 別的程式還開著時，NPU 上的翻譯模型全部關掉了。 */
    @Volatile
    private var closedAll = false

    /**
     * 這次開 App 載入過編譯版模型（[QairtBundle]，只有測試會用）。它走 QNN，和文字辨識一樣會讓 NPU 那端的程式一直開著，
     * 之後 GGUF 的工作區不能重開；所以測過之後 GGUF 都先用 CPU，重新開啟 App 才恢復。編譯版自己可以一直換。
     */
    @Volatile
    private var qairtUsed = false

    /** 工作區已經收掉、又不能重開：再載入會卡住，要重新開啟 App 才能再用 NPU。 */
    val npuStale: Boolean get() = qairtUsed || (closedAll && npuHandles.isEmpty() && parked.isEmpty())

    /** 這次開 App 都不能再用 NPU 翻譯了（沒有回應過，或 [npuStale]）。 */
    val npuNeedsRestart: Boolean get() = npuHung || npuStale

    /** NPU 的工作區現在用的供電模式；沒有開著是 null。 */
    val npuPower: String? get() = npu?.openPower

    /** 工作區現在可以收掉重開（換供電模式）：別的程式也開著、或有模型先留著時不行，見這個類別的說明。 */
    val npuCanReopen: Boolean get() = !npuNeedsRestart && !shared() && parked.isEmpty()

    /** 這次開 App 以來在 NPU 上載入或產生失敗過的模型檔。 */
    private val failedPaths: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** [path] 在 NPU 上失敗過：照建議（自動）的改用 CPU，不要每一句都再失敗一次。重新開 App 會再試 NPU。 */
    fun npuFailed(path: String): Boolean = path in failedPaths || npuNeedsRestart

    /** NPU 沒有回應過：這次開 App 都不能再用（指定要用 NPU 的也一樣）。 */
    val npuHung: Boolean get() = npu?.hung == true

    /** 卡在 NPU 上、釋放不掉的模型有多大：載入到一半的，和卡住之後才要關的。 */
    @Volatile
    private var stuckBytes = 0L

    /**
     * NPU 沒有回應之後，卡住的那份大模型還佔著記憶體（重新開 App 才收得回來）。
     * 這時再用 CPU 載一份大模型，記憶體會不夠，整個 App 會被系統關閉（1.9.0-beta9 發生過）。
     */
    override fun refusal(path: String): String? {
        if (!npuHung || !NpuPlan.isBig(sizeOf(path))) return null
        val stuck = stuckBytes + npuPaths.values.sumOf(sizeOf) + parkedBytes()
        return if (NpuPlan.isBig(stuck)) STUCK else null
    }

    /** NPU 正在翻一句，或正在載入翻譯模型（文字辨識要不要讓開，見 NpuOcr）。 */
    @Volatile
    var npuBusy = false
        private set

    private val _npuError = MutableStateFlow<String?>(null)

    /** NPU 最近一次載入或產生失敗的原因；成功載入後清掉。 */
    val npuError: StateFlow<String?> = _npuError.asStateFlow()

    override val npuLoadError: String? get() = _npuError.value

    /** 這個版本有打包 NPU（GenieX）。 */
    val npuBundled: Boolean get() = npu != null

    private fun of(handle: Long): LlmBackend = if (handle in npuHandles && npu != null) npu else cpu

    override fun init() = cpu.init()

    override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int): Long =
        cpu.load(path, nCtx, threads, threadsBatch, slots, gpuLayers)

    override fun load(path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int, device: LlmDevice): Long {
        val qairt = QairtBundle.isBundle(path)
        if (qairt) {
            // 編譯版只能在 NPU 上跑，沒有 CPU 可以退
            if (device != LlmDevice.NPU) return 0L
            qairtUsed = true
        }
        if (device.wantsNpu) {
            if (npu == null) {
                _npuError.value = "這個版本沒有 NPU 執行環境"
                if (device == LlmDevice.NPU) return 0L
            } else {
                takeParked(path, nCtx)?.let {
                    _npuError.value = null
                    return it
                }
                val h = if (npuStale && !qairt) 0L else loadOnNpu(npu, path, nCtx, threads, threadsBatch, slots, gpuLayers)
                if (h != 0L) {
                    val old = synchronized(npuHandles) {
                        npuPaths[h] = path
                        contexts[h] = nCtx
                        npuHandles += h
                        closedAll = false
                        parked.keys.toList().also { parked.clear() }
                    }
                    _npuError.value = null
                    old.forEach(::closeOnNpu)
                    return h
                }
                if (npuStale && !qairt) {
                    _npuError.value = STALE
                } else {
                    failedPaths += path
                    if (npu.hung) stuckBytes += sizeOf(path)
                    _npuError.value = (npu.lastError ?: "NPU 無法載入這個模型") +
                        if (!npu.hung && NpuPlan.isBig(parkedBytes())) "（之前的大模型還留在 NPU 上，重新開啟 App 再試）" else ""
                }
                if (device == LlmDevice.NPU) return 0L
                // 單元測試裡沒有 Android 的 Log
                runCatching { Log.i("RoutingLlm", "NPU 載入失敗${if (refusal(path) == null) "，改用 CPU" else ""}：${_npuError.value}") }
            }
        }
        if (refusal(path) != null) return 0L
        // 大模型改在 CPU 上算：先留著的那一份也很大的話，兩份放不下
        if (NpuPlan.isBig(sizeOf(path))) trim()
        return cpu.load(path, nCtx, threads, threadsBatch, slots, gpuLayers)
    }

    override fun placement(handle: Long): LlmDevice = if (handle in npuHandles) LlmDevice.NPU else LlmDevice.CPU

    override fun free(handle: Long) {
        if (handle !in npuHandles) {
            cpu.free(handle)
            return
        }
        val path = npuPaths[handle]
        val keep = path != null && !npuHung && !QairtBundle.isBundle(path) && shared() && synchronized(npuHandles) {
            (npuHandles.size == 1).also {
                if (!it) return@also
                parked[handle] = Parked(path, contexts[handle] ?: 0)
                npuHandles -= handle
            }
        }
        if (keep) {
            gate.note("翻譯模型先留在 NPU 上，下一個載好再關")
        } else {
            closeOnNpu(handle)
            npuHandles -= handle
            // 先加再移除：中間查 refusal 時寧可多算
            if (path != null && npuHung) stuckBytes += sizeOf(path)
        }
        npuPaths -= handle
        contexts -= handle
    }

    private fun loadOnNpu(npu: NpuLlmBackend, path: String, nCtx: Int, threads: Int, threadsBatch: Int, slots: Int, gpuLayers: Int): Long {
        npuBusy = true
        val mine = gate.enter("載入翻譯模型", LOAD_WAIT_MS)
        try {
            return npu.load(path, nCtx, threads, threadsBatch, slots, gpuLayers)
        } finally {
            npuBusy = false
            if (mine) gate.leave()
        }
    }

    private fun closeOnNpu(handle: Long) {
        val mine = gate.enter("關閉翻譯模型", LOAD_WAIT_MS)
        try {
            npu?.free(handle)
        } finally {
            if (mine) gate.leave()
        }
    }

    /** 要載入的剛好就是先留著的那一個：直接拿回來用。在 NPU 上翻譯失敗過的不拿，重新載一份。 */
    private fun takeParked(path: String, nCtx: Int): Long? = synchronized(npuHandles) {
        if (npuHung || path in failedPaths) return null
        val h = parked.entries.firstOrNull { it.value.path == path && it.value.nCtx == nCtx }?.key ?: return null
        parked -= h
        npuPaths[h] = path
        contexts[h] = nCtx
        npuHandles += h
        h
    }

    private fun parkedBytes(): Long = parked.values.sumOf { sizeOf(it.path) }

    /** 先留著的模型很大時真的關掉；之後要重新開啟 App 才能再用 NPU（[npuStale]）。小的留著：關了省不了多少，NPU 卻不能用了。 */
    override fun trim() {
        if (npuHung || !NpuPlan.isBig(parkedBytes())) return
        val old = synchronized(npuHandles) {
            closedAll = true
            parked.keys.toList().also { parked.clear() }
        }
        old.forEach(::closeOnNpu)
    }

    override fun setThreads(handle: Long, threads: Int, threadsBatch: Int) = of(handle).setThreads(handle, threads, threadsBatch)
    override fun setPerfHint(handle: Long, on: Boolean) = of(handle).setPerfHint(handle, on)
    override fun perfHintInfo(handle: Long): String = of(handle).perfHintInfo(handle)
    override fun modelInfo(handle: Long): String = of(handle).modelInfo(handle)
    override fun hasChatTemplate(handle: Long): Boolean = of(handle).hasChatTemplate(handle)

    override fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray? =
        of(handle).applyTemplate(handle, system, user, enableThinking)

    override fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback): Int {
        if (handle !in npuHandles || npu == null) return cpu.run(handle, maxSlots, params, stats, callback)
        var mine = false
        fun done() {
            npuBusy = false
            if (mine) gate.leave()
            mine = false
        }
        val watched = object : LlamaNative.RunCallback by callback {
            override fun next(slot: Int): ByteArray? = callback.next(slot).also {
                npuBusy = it != null
                if (it != null) mine = gate.enter("翻譯", RUN_WAIT_MS)
            }

            override fun onDone(slot: Int, status: Int) {
                done()
                // 先記下來再回報：呼叫端收到失敗時就知道可以改用 CPU 重翻（見 TranslationService.translateLocal）。
                // 內容太長、被取消不是 NPU 的問題
                if (status < 0 && status != LlamaNative.ERR_PROMPT_TOO_LONG && status != LlamaNative.ERR_CANCELLED) {
                    npuPaths[handle]?.let { failedPaths += it }
                    _npuError.value = npu.lastError ?: "NPU 產生失敗"
                }
                callback.onDone(slot, status)
            }
        }
        return try {
            npu.run(handle, maxSlots, params, stats, watched)
        } finally {
            done()
        }
    }

    private companion object {
        private const val STUCK = "NPU 沒有回應，剛才的大模型還佔著記憶體，再載一份會不夠用。重新開啟 App 就會恢復"

        private const val STALE = "NPU 的工作區已經關閉，重新開啟 App 後會再用 NPU"

        /** 文字辨識的一種大小最久編譯約 6 秒。 */
        const val LOAD_WAIT_MS = 20_000L
        const val RUN_WAIT_MS = 8_000L
    }

    override fun systemInfo(): String {
        val c = cpu.systemInfo()
        val n = npu?.systemInfo().orEmpty()
        return if (n.isEmpty()) c else "$c\n$n"
    }

    override fun devices(): String = cpu.devices()
}
