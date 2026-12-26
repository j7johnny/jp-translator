package tw.jptranslator.engine.llm

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tw.jptranslator.core.NpuGate
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 依「執行位置」（[LlmDevice]）把模型交給 CPU（[cpu]，正式版原本的 llama.cpp）或 NPU（[npu]，GenieX）。
 * 之後的呼叫照代號找回當初載入它的那一個。
 *
 *  - [LlmDevice.AUTO]：先試 NPU，載入失敗改用 CPU（原因記在 [npuError]）；翻到一半失敗的，之後也改用 CPU（[npuFailed]）。
 *  - [LlmDevice.NPU]：只用 NPU；失敗就是失敗（測試、比較用），原因同樣記在 [npuError]。
 *  - [LlmDevice.CPU]：只用 CPU。
 */
class RoutingLlmBackend(
    private val cpu: LlmBackend,
    private val npu: NpuLlmBackend?,
    /** 和文字辨識輪流用 NPU。等太久（不應該發生）就照樣進行。 */
    private val gate: NpuGate = NpuGate(),
    private val sizeOf: (String) -> Long = { File(it).length() },
) : LlmBackend {

    private val npuHandles: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** NPU 上的代號 → 模型檔（產生失敗時才知道是哪個模型）。 */
    private val npuPaths = ConcurrentHashMap<Long, String>()

    /** 這次開 App 以來在 NPU 上載入或產生失敗過的模型檔。 */
    private val failedPaths: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** [path] 在 NPU 上失敗過：照建議（自動）的改用 CPU，不要每一句都再失敗一次。重新開 App 會再試 NPU。 */
    fun npuFailed(path: String): Boolean = path in failedPaths || npuHung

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
        val stuck = stuckBytes + npuPaths.values.sumOf(sizeOf)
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
        if (device.wantsNpu) {
            if (npu == null) {
                _npuError.value = "這個版本沒有 NPU 執行環境"
                if (device == LlmDevice.NPU) return 0L
            } else {
                npuBusy = true
                val mine = gate.enter("載入翻譯模型", LOAD_WAIT_MS)
                val h = try {
                    npu.load(path, nCtx, threads, threadsBatch, slots, gpuLayers)
                } finally {
                    npuBusy = false
                    if (mine) gate.leave()
                }
                if (h != 0L) {
                    npuPaths[h] = path
                    npuHandles += h
                    _npuError.value = null
                    return h
                }
                failedPaths += path
                if (npu.hung) stuckBytes += sizeOf(path)
                _npuError.value = npu.lastError ?: "NPU 無法載入這個模型"
                if (device == LlmDevice.NPU) return 0L
                // 單元測試裡沒有 Android 的 Log
                runCatching { Log.i("RoutingLlm", "NPU 載入失敗${if (refusal(path) == null) "，改用 CPU" else ""}：${_npuError.value}") }
            }
        }
        if (refusal(path) != null) return 0L
        return cpu.load(path, nCtx, threads, threadsBatch, slots, gpuLayers)
    }

    override fun placement(handle: Long): LlmDevice = if (handle in npuHandles) LlmDevice.NPU else LlmDevice.CPU

    override fun free(handle: Long) {
        if (handle in npuHandles) {
            val mine = gate.enter("關閉翻譯模型", LOAD_WAIT_MS)
            try {
                of(handle).free(handle)
            } finally {
                if (mine) gate.leave()
            }
        } else {
            cpu.free(handle)
        }
        npuHandles -= handle
        // 先加再移除：中間查 refusal 時寧可多算
        val path = npuPaths[handle]
        if (path != null && npuHung) stuckBytes += sizeOf(path)
        npuPaths -= handle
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
