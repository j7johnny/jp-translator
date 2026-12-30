package tw.jptranslator.engine.video

import kotlinx.serialization.Serializable
import kotlin.math.max

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 為什麼停在「已暫停」（畫面要寫明原因和下一步）。null 是舊版留下來的、或換回以前那份還沒翻完的譯文。 */
@Serializable
enum class PauseReason {
    /** 使用者自己按的 */
    USER,

    /** 電量太低而且沒在充電 */
    BATTERY,

    /** NPU 沒有回應，要重新開啟 App 才能接著翻 */
    RESTART,
}

/**
 * 一個工作的統計（專業模式的「詳細」用）：因為溫度放慢、暫停了幾次多久，辨識和翻譯各有多快。
 * 中斷後繼續會累加；換模型全部重翻時，翻譯和溫度的部分從頭算（[retranslated]）。
 */
@Serializable
data class VideoStats(
    /** 因為手機變熱而放慢了幾次（從全速變成放慢才算一次）、放慢時一共休息多久 */
    val slowCount: Int = 0,
    val slowMs: Long = 0,
    /** 太熱而整個停下來降溫幾次、一共停多久 */
    val stopCount: Int = 0,
    val stopMs: Long = 0,
    /** 辨識過的影片長度、辨識花的時間（含降溫休息）、其中降溫休息多久 */
    val audioMs: Long = 0,
    val recognizeMs: Long = 0,
    val recognizeRestMs: Long = 0,
    /** 翻了幾句、花在翻譯上的時間（不含降溫休息） */
    val lines: Int = 0,
    val translateMs: Long = 0,
) {
    /** 辨識是影片長度的幾倍速（不含降溫休息的時間）；還不夠算是 null。 */
    val recognizeSpeed: Float?
        get() {
            val work = recognizeMs - recognizeRestMs
            return if (audioMs < MIN_SAMPLE_MS || work < MIN_SAMPLE_MS) null else audioMs.toFloat() / work
        }

    /** 翻譯每秒幾句；還不夠算是 null。 */
    val linesPerSecond: Float?
        get() = if (lines <= 0 || translateMs < MIN_SAMPLE_MS) null else lines * 1000f / translateMs

    /** 溫度等級從 [from] 變成 [to]：全速變放慢算一次放慢，變成停下來算一次暫停。 */
    fun entered(from: HeatLevel, to: HeatLevel): VideoStats = when {
        to == HeatLevel.STOP && from != HeatLevel.STOP -> copy(stopCount = stopCount + 1)
        to.slow && from == HeatLevel.COOL -> copy(slowCount = slowCount + 1)
        else -> this
    }

    /** 為了降溫休息了 [ms]。[stopped]：整個停下來等降溫，不是放慢。 */
    fun rested(ms: Long, stopped: Boolean): VideoStats =
        if (ms <= 0) this else if (stopped) copy(stopMs = stopMs + ms) else copy(slowMs = slowMs + ms)

    /** 又辨識了 [audio] 毫秒的影片，花了 [wall] 毫秒。 */
    fun recognized(audio: Long, wall: Long): VideoStats =
        copy(audioMs = audioMs + max(0L, audio), recognizeMs = recognizeMs + max(0L, wall))

    /** 又翻了 [count] 句，花了 [ms] 毫秒。 */
    fun translated(count: Int, ms: Long): VideoStats =
        copy(lines = lines + max(0, count), translateMs = translateMs + max(0L, ms))

    /** 換模型全部重翻：辨識的數字留著，其他從頭算。 */
    fun retranslated(): VideoStats = VideoStats(audioMs = audioMs, recognizeMs = recognizeMs, recognizeRestMs = recognizeRestMs)

    companion object {
        /** 少於這麼久的還看不出速度。 */
        private const val MIN_SAMPLE_MS = 1_000L
    }
}

/** 放慢中（還在做，只是做一段休息一段）。 */
val HeatLevel.slow: Boolean get() = this == HeatLevel.WARM || this == HeatLevel.HOT

/** 失敗的時候做到哪裡。 */
@Serializable
data class VideoFailure(
    /** 停在哪一步：辨識、翻譯、儲存；還沒開始是排隊中 */
    val step: VideoJobPhase,
    /** 辨識到影片的哪裡（毫秒）；不是停在辨識、或不知道影片多長時是 null */
    val atMs: Long? = null,
    /** 翻到第幾句（從 1 開始）；不是停在翻譯時是 null */
    val cue: Int? = null,
)

/**
 * 現在失敗的話，是停在哪裡。
 * [translating]：出錯的是翻譯（邊辨識邊翻時，工作還在辨識階段，但錯在翻譯那一邊）。
 */
fun VideoJob.failureNow(translating: Boolean = false): VideoFailure = when {
    phase == VideoJobPhase.TRANSLATING || (translating && phase == VideoJobPhase.RECOGNIZING) ->
        VideoFailure(VideoJobPhase.TRANSLATING, cue = (translatedCues + 1).coerceAtMost(max(1, totalCues)))
    phase == VideoJobPhase.RECOGNIZING ->
        VideoFailure(phase, atMs = if (durationMs > 0) (recognitionProgress.coerceIn(0f, 1f) * durationMs).toLong() else null)
    else -> VideoFailure(phase)
}

/** 溫度狀況變了：記到工作上（量表、放慢和暫停的次數）。[text] 是卡片和通知上的那一句。 */
fun VideoJob.heated(state: HeatState, text: String?): VideoJob = copy(
    heat = text,
    heatLevel = state.level,
    batteryC = state.batteryC ?: batteryC,
    maxBatteryC = listOfNotNull(maxBatteryC, state.batteryC).maxOrNull(),
    // 停下來降溫時估不出還要多久
    etaMs = if (state.level == HeatLevel.STOP) null else etaMs,
    stats = stats.entered(heatLevel ?: HeatLevel.COOL, state.level),
)

/** 在工作自己的紀錄加一行；只留最近 [VideoJob.MAX_LOG] 行。 */
fun VideoJob.logged(line: String): VideoJob = copy(log = (log + line).takeLast(VideoJob.MAX_LOG))
