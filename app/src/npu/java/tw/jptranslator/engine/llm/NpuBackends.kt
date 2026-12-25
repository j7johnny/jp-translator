package tw.jptranslator.engine.llm

import android.content.Context

/** NPU 執行環境：Qualcomm GenieX（見 [GenieXLlmBackend]）。 */
object NpuBackends {
    /** [busyWait]：等 NPU 回覆時要不要空轉；[onHung]：NPU 沒有回應時呼叫。 */
    fun create(context: Context, busyWait: () -> Boolean, onHung: (String) -> Unit): NpuLlmBackend? = GenieXLlmBackend(context, busyWait, onHung)
}
