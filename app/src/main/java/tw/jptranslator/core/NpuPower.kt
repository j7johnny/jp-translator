package tw.jptranslator.core

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * NPU 的供電模式（「設定 → 效能 → NPU 供電」）。[mode] 是 GenieX 的 power_mode。
 * 數字是 GalTransl v4 4B 在 ROG Phone 9 上各翻 3 分鐘量的（見 docs/手機推論實測報告.md §2.4），和「全速」比：
 * 高效能慢 7%、一句少用 18% 的電；平衡慢 13%、少用 25%。
 * 省電只用 Sakura 14B 量過：和平衡差不多快，一句再少用約 6% 的電（差距比單次的誤差小）。
 */
enum class NpuPower(val label: String, val mode: String) {
    FULL("全速", "burst"),
    HIGH("高效能", "high_performance"),
    BALANCED("平衡", "balanced"),
    SAVER("省電", "power_saver"),
    ;

    companion object {
        /** 影片要連續翻很久，快慢看的是手機能散多少熱：一句用的電越少，整部越快翻完。 */
        val VIDEO = BALANCED

        /**
         * 即時翻譯（相機、螢幕、對話、字幕）：平常反應快比較重要；手機已經熱了就省一點，晚一點才會熱到要放慢。
         * [warm] 見 [ThermalWatch.npuWarm]。
         */
        fun live(warm: Boolean): NpuPower = if (warm) HIGH else FULL

        fun of(mode: String?): NpuPower? = entries.firstOrNull { it.mode == mode }
    }
}
