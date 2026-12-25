package tw.jptranslator.engine.llm

/**
 * 本地翻譯模型在哪裡算（每一種用法各自選，預設照建議組合）。模型檔（GGUF）都一樣，不用另外下載。
 *
 * ROG Phone 9 實測（16 句旅遊對話，Hy-MT3 1.8B，一句的中位數）：CPU 0.54 秒、NPU 0.37 秒；
 * 第一個字 NPU 0.04 秒、CPU 0.23 秒（NPU 讀入提示快 6～8 倍）；耗電 CPU 約 10 W、NPU 約 13 W（每句的能量差不多）；
 * 兩邊譯文幾乎一樣。NPU 一次只能翻一句，CPU 可以同時翻好幾句（整頁很多句時平常比 NPU 快一點）。詳見 docs/手機推論實測報告.md。
 */
enum class LlmDevice(val label: String, val blurb: String) {
    AUTO("自動", "先用 NPU，載入失敗自動改用 CPU"),
    NPU("NPU", "Snapdragon 的 Hexagon NPU（Qualcomm GenieX）。一句快 1.3～2 倍、第一個字快約 6 倍；一次只翻一句"),
    CPU("CPU", "所有手機都能用；畫面上很多句時可以同時翻好幾句"),
    ;

    /** 會先試 NPU。 */
    val wantsNpu: Boolean get() = this != CPU
}
