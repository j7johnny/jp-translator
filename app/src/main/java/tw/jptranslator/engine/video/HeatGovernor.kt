package tw.jptranslator.engine.video

import kotlinx.serialization.Serializable
import tw.jptranslator.core.HeatLimits

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 手機有多熱，要休息多少。 */
@Serializable
enum class HeatLevel(
    /** 每工作 1 毫秒要休息幾毫秒。 */
    val rest: Float,
) {
    COOL(0f),

    /** 開始變熱：約四分之一的時間在休息。 */
    WARM(0.35f),

    /** 熱：一半的時間在休息。 */
    HOT(1f),

    /** 太熱：完全停下來，降溫後自動繼續。 */
    STOP(0f),
}

/** 一次溫度讀數。讀不到的是 null。 */
data class HeatReading(
    /** 電池溫度（攝氏）。 */
    val batteryC: Float?,
    /** 系統的溫度狀態（PowerManager.THERMAL_STATUS_*，0 = 正常，3 = 嚴重）。 */
    val status: Int = 0,
    /** 系統估計的發熱程度，1 = 即將嚴重降速。 */
    val headroom: Float? = null,
)

/**
 * 溫度換成等級。實測過：CPU 滿載 3 分鐘電池就到 42°C，NPU 滿載 10 分鐘到 52.5°C，
 * 而系統的「嚴重」狀態來得很晚，所以主要看電池溫度，早一點就開始放慢。
 *
 * 界線照設定（[HeatLimits]）。標準的目標是電池不超過 43°C：停下來之前手上那一段還要做完，停了之後熱也還會再傳到電池一下子，所以提早停
 * （照量過的升溫速度模擬，一段 27 秒的工作會多衝一度左右）。
 */
object HeatRule {
    /** 降回上一級要多低 1 度，免得在交界忽快忽慢。 */
    private const val MARGIN_C = 1f

    fun level(r: HeatReading, previous: HeatLevel, limits: HeatLimits = HeatLimits.STANDARD): HeatLevel {
        fun at(limit: Float, level: HeatLevel): Boolean {
            val t = r.batteryC ?: return false
            return t >= if (previous >= level) limit - MARGIN_C else limit
        }
        val head = r.headroom ?: 0f
        if (previous == HeatLevel.STOP && !cooled(r, limits)) return HeatLevel.STOP
        return when {
            r.status >= 3 || head >= 1.1f || (r.batteryC ?: 0f) >= limits.stop -> HeatLevel.STOP
            r.status >= 2 || head >= 0.95f || at(limits.half, HeatLevel.HOT) -> HeatLevel.HOT
            r.status >= 1 || head >= 0.85f || at(limits.slow, HeatLevel.WARM) -> HeatLevel.WARM
            else -> HeatLevel.COOL
        }
    }

    private fun cooled(r: HeatReading, limits: HeatLimits): Boolean =
        r.status < 2 && (r.headroom ?: 0f) < 0.95f && (r.batteryC ?: 0f) <= limits.resume
}

/** 現在的溫度狀況（顯示用）。 */
data class HeatState(val level: HeatLevel, val batteryC: Float?)

/** 一次休息：休息了多久、是不是因為太熱整個停下來等降溫（不是只有放慢）。 */
data class HeatRest(val ms: Long, val stopped: Boolean = false)

/**
 * 邊工作邊控制溫度：每做完一小段就呼叫 [pace]，手機越熱休息越久，太熱就在裡面停到降溫。
 * 辨識和翻譯同時跑時共用一個，但各自欠的休息分開算（[Lane]）。
 */
class HeatGovernor(
    private val read: () -> HeatReading,
    private val now: () -> Long,
    private val sleep: suspend (Long) -> Unit,
    /** 狀況改變（或降溫中每次重新量）時通知。 */
    private val onState: (HeatState) -> Unit = {},
    /** 現在的溫度界線（設定隨時可能改）。 */
    private val limits: () -> HeatLimits = { HeatLimits.STANDARD },
) {
    /** 一條工作線還欠多少休息。 */
    class Lane {
        internal var owedMs = 0f
    }

    @Volatile
    var state = HeatState(HeatLevel.COOL, null)
        private set

    private var readAt = Long.MIN_VALUE / 2

    /** 上次用的界線：改了就重新判斷，不照舊的界線繼續停著。 */
    private var used = limits()

    /**
     * 剛做完 [workMs] 毫秒的工作。[keepAlive]：休息中每隔一陣子呼叫（告訴服務不是卡住了）。
     * @return 這次休息了多久
     */
    suspend fun pace(lane: Lane, workMs: Long, keepAlive: () -> Unit = {}): Long = rest(lane, workMs, keepAlive).ms

    /** 和 [pace] 一樣，另外回報這次是放慢還是整個停下來（工作的統計要分開算）。 */
    suspend fun rest(lane: Lane, workMs: Long, keepAlive: () -> Unit = {}): HeatRest {
        val started = now()
        var current = check()
        if (current.level == HeatLevel.STOP) {
            while (current.level == HeatLevel.STOP) {
                keepAlive()
                sleep(STOP_WAIT_MS)
                current = check()
                // 天氣熱或邊充電時，電池可能一直降不到 [HeatLimits.resume]：停夠久而且已經不燙了，就用一半的速度繼續
                if (current.level == HeatLevel.STOP && now() - started >= STOP_MAX_MS) current = giveUpWaiting(current)
            }
            lane.owedMs = 0f
            keepAlive()
            return HeatRest(now() - started, stopped = true)
        }
        lane.owedMs += workMs.coerceIn(0, MAX_WORK_MS) * current.level.rest
        if (current.level == HeatLevel.COOL) lane.owedMs = 0f
        if (lane.owedMs < MIN_REST_MS) return HeatRest(0)
        val rest = lane.owedMs.toLong()
        lane.owedMs = 0f
        sleep(rest)
        keepAlive()
        return HeatRest(now() - started)
    }

    @Synchronized
    private fun check(): HeatState {
        val t = now()
        val every = if (state.level == HeatLevel.STOP) STOP_WAIT_MS / 2 else READ_EVERY_MS
        if (t - readAt < every) return state
        readAt = t
        val r = read()
        val lines = limits()
        // 只看背景工作的界線：調即時翻譯的溫度時，正在降溫的工作不能因此提早繼續
        val same = lines.slow == used.slow && lines.half == used.half && lines.stop == used.stop && lines.resume == used.resume
        val previous = if (same) state.level else HeatLevel.COOL
        used = lines
        return publish(HeatState(HeatRule.level(r, previous, lines), r.batteryC))
    }

    @Synchronized
    private fun giveUpWaiting(s: HeatState): HeatState {
        val r = read()
        val stillTooHot = r.status >= 3 || (r.headroom ?: 0f) >= 1.1f || (r.batteryC ?: 0f) >= limits().stop - 1f
        return if (stillTooHot) s else publish(HeatState(HeatLevel.HOT, r.batteryC))
    }

    private fun publish(s: HeatState): HeatState {
        if (s != state) {
            state = s
            onState(s)
        }
        return s
    }

    companion object {
        const val READ_EVERY_MS = 10_000L
        const val STOP_WAIT_MS = 20_000L
        const val STOP_MAX_MS = 10 * 60_000L

        /** 欠的休息累積到這麼久才休息一次（太零碎的休息，晶片來不及降下來）。 */
        const val MIN_REST_MS = 2_000f

        /** 一小段工作最多算這麼久（例如第一次載入模型）。 */
        private const val MAX_WORK_MS = 20_000L
    }
}
