package tw.jptranslator.engine.llm

/**
 * 本地翻譯模型在哪裡算（設定頁「執行位置」）。模型檔（GGUF）都一樣，不用另外下載。
 *
 * ROG Phone 9 實測（16 句旅遊對話，Hy-MT3 1.8B，一句的中位數）：CPU 0.54～0.62 秒、NPU 0.37～0.43 秒；
 * 第一個字 CPU 0.04 秒、NPU 0.23～0.27 秒；耗電 CPU 約 10 W、NPU 約 13 W；兩邊譯文幾乎一樣。
 * 詳見 docs/手機推論實測報告.md。
 */
enum class LlmDevice(val label: String, val blurb: String) {
    AUTO("自動", "有 NPU 就用 NPU，載入失敗自動改用 CPU"),
    NPU("NPU", "Snapdragon 的 Hexagon NPU（Qualcomm GenieX）。一句比 CPU 快 1.3～2 倍；一次只翻一句"),
    CPU("CPU", "所有手機都能用；畫面上很多句時可以同時翻好幾句"),
    ;

    /** 會先試 NPU。 */
    val wantsNpu: Boolean get() = this != CPU
}
