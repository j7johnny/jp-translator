package tw.jptranslator.engine.llm

/** NPU 上的翻譯後端（實作在 src/npu：GenieX）。 */
interface NpuLlmBackend : LlmBackend {
    /** 最近一次失敗的原因（顯示在設定頁）；成功載入後清掉。 */
    val lastError: String?

    /**
     * NPU 沒有回應過（見 [WatchedStream]）：卡住的那條執行緒收不回來，這次開 App 不再用 NPU，要重新啟動 App 才會好。
     */
    val hung: Boolean get() = false

    /** NPU 的工作區現在用的供電模式（GenieX 的 power_mode）；沒有開著是 null。工作區全部關掉再開才會換。 */
    val openPower: String? get() = null
}
