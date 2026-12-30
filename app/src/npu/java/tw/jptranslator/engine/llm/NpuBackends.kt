package tw.jptranslator.engine.llm

import android.content.Context

/** NPU 執行環境：Qualcomm GenieX（見 [GenieXLlmBackend]）。 */
object NpuBackends {
    /** [busyWait]：等 NPU 回覆時要不要空轉；[powerMode]：NPU 的供電模式（空字串是預設的全速）；[onHung]：NPU 沒有回應時呼叫。 */
    fun create(context: Context, busyWait: () -> Boolean, powerMode: () -> String, onHung: (String) -> Unit): NpuLlmBackend? =
        GenieXLlmBackend(context, busyWait, powerMode, onHung)
}
