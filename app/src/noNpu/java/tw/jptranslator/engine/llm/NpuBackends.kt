package tw.jptranslator.engine.llm

import android.content.Context

/** 這個版本沒有打包 NPU 執行環境（-Pnpu=false）。 */
object NpuBackends {
    fun create(context: Context, busyWait: () -> Boolean, powerMode: () -> String, onHung: (String) -> Unit): NpuLlmBackend? = null
}
