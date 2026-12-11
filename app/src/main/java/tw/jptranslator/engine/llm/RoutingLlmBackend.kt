package tw.jptranslator.engine.llm

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * 依「執行位置」（[LlmDevice]）把模型交給 CPU（[cpu]，正式版原本的 llama.cpp）或 NPU（[npu]，GenieX）。
 * 之後的呼叫照代號找回當初載入它的那一個。
 *
 *  - [LlmDevice.AUTO]：先試 NPU，載入失敗改用 CPU（原因記在 [npuError]）。
 *  - [LlmDevice.NPU]：只用 NPU；失敗就是失敗（測試、比較用），原因同樣記在 [npuError]。
 *  - [LlmDevice.CPU]：只用 CPU。
 */
class RoutingLlmBackend(private val cpu: LlmBackend, private val npu: NpuLlmBackend?) : LlmBackend {

    private val npuHandles: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    private val _npuError = MutableStateFlow<String?>(null)

    /** NPU 最近一次載入或產生失敗的原因；成功載入後清掉。 */
    val npuError: StateFlow<String?> = _npuError.asStateFlow()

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
                val h = npu.load(path, nCtx, threads, threadsBatch, slots, gpuLayers)
                if (h != 0L) {
                    npuHandles += h
                    _npuError.value = null
                    return h
                }
                _npuError.value = npu.lastError ?: "NPU 無法載入這個模型"
                if (device == LlmDevice.NPU) return 0L
                Log.i("RoutingLlm", "NPU 載入失敗，改用 CPU：${_npuError.value}")
            }
        }
        return cpu.load(path, nCtx, threads, threadsBatch, slots, gpuLayers)
    }

    override fun placement(handle: Long): LlmDevice = if (handle in npuHandles) LlmDevice.NPU else LlmDevice.CPU

    override fun free(handle: Long) {
        of(handle).free(handle)
        npuHandles -= handle
    }

    override fun setThreads(handle: Long, threads: Int, threadsBatch: Int) = of(handle).setThreads(handle, threads, threadsBatch)
    override fun modelInfo(handle: Long): String = of(handle).modelInfo(handle)
    override fun hasChatTemplate(handle: Long): Boolean = of(handle).hasChatTemplate(handle)

    override fun applyTemplate(handle: Long, system: ByteArray?, user: ByteArray, enableThinking: Boolean): ByteArray? =
        of(handle).applyTemplate(handle, system, user, enableThinking)

    override fun run(handle: Long, maxSlots: Int, params: FloatArray, stats: LongArray?, callback: LlamaNative.RunCallback): Int {
        val rc = of(handle).run(handle, maxSlots, params, stats, callback)
        if (handle in npuHandles) npu?.lastError?.let { _npuError.value = it }
        return rc
    }

    override fun systemInfo(): String {
        val c = cpu.systemInfo()
        val n = npu?.systemInfo().orEmpty()
        return if (n.isEmpty()) c else "$c\n$n"
    }

    override fun devices(): String = cpu.devices()
}
