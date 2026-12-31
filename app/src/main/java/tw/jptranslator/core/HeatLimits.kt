package tw.jptranslator.core

import kotlin.math.roundToInt

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 手機多熱才放慢、停下來（「設定 → 效能 → 發熱」）。 */
enum class HeatMode(val label: String) {
    STANDARD("標準"),

    /** 自負風險，稍微拉高。簡易模式的開關就是這個。 */
    RELAXED("放寬"),

    /** 自己調每一個溫度；只有專業模式能用，簡易模式時照 [STANDARD]。 */
    CUSTOM("自訂"),
}

/**
 * 各個電池溫度的界線（攝氏）。前四個是影片轉字幕這類在背景跑很久的工作，後兩個是螢幕、相機的即時翻譯。
 * 系統自己回報過熱時照樣放慢、停下來，和這裡的數字無關，也不開放調整。
 */
data class HeatLimits(
    /** 背景工作：開始放慢。 */
    val slow: Float = 37f,
    /** 背景工作：做一半休息一半。 */
    val half: Float = 40f,
    /** 背景工作：完全停下來。 */
    val stop: Float = 41.5f,
    /** 背景工作：停下來之後，降到這個溫度才繼續。 */
    val resume: Float = 39f,
    /** 即時翻譯：放慢。 */
    val liveSlow: Float = 40f,
    /** 即時翻譯：暫停。 */
    val livePause: Float = 42f,
) {
    /** 即時翻譯暫停之後，降到這個溫度才繼續。 */
    val liveResume: Float get() = livePause - 1.5f

    /** 即時翻譯的 NPU 供電「自動」：到這個溫度改用省一點的，在開始放慢之前。 */
    val npuSaveAt: Float get() = liveSlow - 2f

    /** 降到這個溫度才換回全速。差兩度：換一次要重新載入模型，不能換來換去。 */
    val npuFullAt: Float get() = liveSlow - 4f

    /** 可以調的一項；[range] 是它自己的範圍，停下來的溫度最高就是 [MAX_C]。 */
    enum class Item(val title: String, val body: String?, val range: ClosedFloatingPointRange<Float>) {
        SLOW("開始放慢", "約四分之一的時間在休息", 34f..43f),
        HALF("放得更慢", "做一半休息一半", 36f..44f),
        STOP("停下來降溫", null, 38f..MAX_C),
        RESUME("降到幾度繼續", null, 34f..MAX_C - RESUME_GAP),
        LIVE_SLOW("放慢", "隔久一點才看一次畫面", 36f..44f),
        LIVE_PAUSE("暫停", "降低 1.5 度後自動繼續", 38f..MAX_C),
    }

    operator fun get(item: Item): Float = when (item) {
        Item.SLOW -> slow
        Item.HALF -> half
        Item.STOP -> stop
        Item.RESUME -> resume
        Item.LIVE_SLOW -> liveSlow
        Item.LIVE_PAUSE -> livePause
    }

    private fun put(item: Item, value: Float): HeatLimits {
        val v = ((value * 2).roundToInt() / 2f).coerceIn(item.range)
        return when (item) {
            Item.SLOW -> copy(slow = v)
            Item.HALF -> copy(half = v)
            Item.STOP -> copy(stop = v)
            Item.RESUME -> copy(resume = v)
            Item.LIVE_SLOW -> copy(liveSlow = v)
            Item.LIVE_PAUSE -> copy(livePause = v)
        }
    }

    /**
     * 把 [item] 調成 [value]（半度一格，不超出範圍）。前後順序不能顛倒（放慢 < 更慢 < 停），
     * 所以太靠近的鄰居會被一起推開。
     */
    fun with(item: Item, value: Float): HeatLimits {
        val x = put(item, value)
        return when (item) {
            Item.SLOW -> maxOf(x.half, x.slow + 1).let { x.copy(half = it, stop = maxOf(x.stop, it + 1)) }
            Item.HALF -> x.copy(slow = minOf(x.slow, x.half - 1), stop = maxOf(x.stop, x.half + 1))
            Item.STOP -> minOf(x.half, x.stop - 1).let { x.copy(half = it, slow = minOf(x.slow, it - 1), resume = minOf(x.resume, x.stop - RESUME_GAP)) }
            Item.RESUME -> x.copy(stop = maxOf(x.stop, x.resume + RESUME_GAP))
            Item.LIVE_SLOW -> x.copy(livePause = maxOf(x.livePause, x.liveSlow + 1))
            Item.LIVE_PAUSE -> x.copy(liveSlow = minOf(x.liveSlow, x.livePause - 1))
        }
    }

    /** 存檔讀回來的數字：壞掉的、超出範圍的、順序顛倒的都修好，往安全（低）的那邊修。 */
    fun tidy(): HeatLimits =
        Item.entries.fold(this) { x, i -> x.put(i, x[i].takeIf { it.isFinite() } ?: STANDARD[i]) }
            .let { it.with(Item.STOP, it.stop) }
            .let { it.with(Item.LIVE_PAUSE, it.livePause) }

    companion object {
        /** 不管怎麼調，電池到這個溫度一定停。再高電池老化得很快，機身也會燙手。 */
        const val MAX_C = 45f
        private const val RESUME_GAP = 1.5f

        /** 目標是電池不超過 43°C。 */
        val STANDARD = HeatLimits()

        /** 全部高 2 度：目標是電池不超過 45°C。 */
        val RELAXED = HeatLimits(slow = 39f, half = 42f, stop = 43.5f, resume = 41f, liveSlow = 42f, livePause = 44f)
    }
}
