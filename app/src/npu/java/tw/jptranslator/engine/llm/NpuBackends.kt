package tw.jptranslator.engine.llm

import android.content.Context

/** NPU 執行環境：Qualcomm GenieX（見 [GenieXLlmBackend]）。 */
object NpuBackends {
    fun create(context: Context): NpuLlmBackend? = GenieXLlmBackend(context)
}
