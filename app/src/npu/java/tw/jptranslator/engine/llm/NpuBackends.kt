package tw.jptranslator.engine.llm

import android.content.Context

/** NPU 執行環境：Qualcomm GenieX（見 [GenieXLlmBackend]）。 */
object NpuBackends {
    /** [onHung]：NPU 沒有回應時呼叫。 */
    fun create(context: Context, onHung: (String) -> Unit): NpuLlmBackend? = GenieXLlmBackend(context, onHung)
}
