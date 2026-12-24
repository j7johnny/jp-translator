package tw.jptranslator.engine.llm

/** NPU 上的翻譯後端（實作在 src/npu：GenieX）。 */
interface NpuLlmBackend : LlmBackend {
    /** 最近一次失敗的原因（顯示在設定頁）；成功載入後清掉。 */
    val lastError: String?
}
