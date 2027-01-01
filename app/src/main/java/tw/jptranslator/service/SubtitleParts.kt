package tw.jptranslator.service

import tw.jptranslator.core.Settings
import tw.jptranslator.engine.translate.TranslationInfo

/*
 * 即時字幕裡不依賴 Android 的部分（單元測試直接測）：
 * 「收不到聲音」的判斷、每一句字幕的除錯資訊、浮動字幕的樣子要看哪些設定。
 */

/**
 * 「連續一段時間收不到任何聲音」（設計規格 S5）。
 *
 * Netflix、Disney+ 這類有版權保護的 App 不讓別的 App 擷取聲音：系統不會報錯，只會一直給靜音。
 * 所以選「手機播放的聲音」時看音量：連續 [afterMs] 都是靜音，就在浮動字幕上提醒可以改用麥克風；一有聲音就收起來。
 *
 * 時間由呼叫端給（毫秒，哪一種時鐘都可以，只要一直用同一種）。
 * 聲音的事件和定時檢查都在同一條執行緒上呼叫（服務的主執行緒）。
 */
class SilenceWatch(
    private val afterMs: Long = AFTER_MS,
    /** 音量（RMS，0～1）不超過這個就算沒有聲音。被擋下來的擷取是完全的 0；留一點餘裕給換算取樣率的誤差。 */
    private val floor: Float = FLOOR,
) {
    /** 從什麼時候開始沒有聲音；-1 是還沒開始聽。 */
    private var quietSince = -1L

    /** 開始聽（或換了聲音來源）：從現在重新算。 */
    fun start(now: Long) {
        quietSince = now
    }

    /** 不聽了（停止，或改用麥克風之後不用再看）。 */
    fun stop() {
        quietSince = -1
    }

    /** 收到一小段聲音的音量。回傳現在是不是「收不到聲音」。 */
    fun onLevel(rms: Float, now: Long): Boolean {
        // 還沒 start 就收到聲音：當作從這裡開始
        if (quietSince < 0 || rms > floor) quietSince = now
        return silent(now)
    }

    /** 已經連續 [afterMs] 沒有聲音。聲音的事件整個沒來時（擷取卡住）也靠定時呼叫這個發現。 */
    fun silent(now: Long): Boolean = quietSince >= 0 && now - quietSince >= afterMs

    /** 已經安靜多久（毫秒）；還沒開始聽是 0。 */
    fun quietMs(now: Long): Long = if (quietSince < 0) 0 else (now - quietSince).coerceAtLeast(0)

    companion object {
        const val AFTER_MS = 10_000L
        const val FLOOR = 0.0005f
    }
}

/**
 * 一句字幕的除錯資訊（設計規格 S14）：語音模型・運算位置、辨識時間；翻譯模型・運算位置、翻譯時間、新翻還是拿紀錄；
 * 從說完到字幕出來的延遲。專業模式才顯示（字幕頁每一句下面一行、浮動字幕選單打開的那一行），紀錄檔每一句也記同一行。
 */
@kotlinx.serialization.Serializable
data class SubtitleTrace(
    /** 「Haas-ja v1.5・CPU」；雲端辨識是「雲端・模型」。 */
    val asr: String = "",
    val asrMs: Long = 0,
    /** 翻譯的資訊；不用翻（本來就是中文）或沒翻成是 null。 */
    val info: TranslationInfo? = null,
    /** 從判斷說完到這一句字幕出來（毫秒）。 */
    val delayMs: Long = 0,
    /** 翻譯跟不上時，幾句合併成一次翻。 */
    val merged: Int = 1,
    /** 沒翻成。 */
    val failed: Boolean = false,
    /** 沒翻成時，紀錄檔裡那一筆錯誤的編號（專業模式點那一行直接看原因）。 */
    val errorId: Long? = null,
) {
    /** 一行小字：「Haas-ja v1.5・CPU｜辨識 0.47s｜PLaMo 3 Translate 0.8B・CPU｜翻譯 0.14s｜新翻｜延遲 0.92s」。 */
    fun line(): String = buildList {
        if (asr.isNotBlank()) add(asr)
        if (asrMs > 0) add("辨識 ${TranslationInfo.seconds(asrMs)}")
        add(
            when {
                failed -> "沒翻成" + if (errorId != null) "（點這裡看原因）" else ""
                info != null -> info.line()
                else -> "不用翻譯"
            },
        )
        if (merged > 1) add("合併 $merged 句")
        add("延遲 ${TranslationInfo.seconds(delayMs.coerceAtLeast(0))}")
    }.joinToString("｜")
}

/**
 * 浮動字幕的樣子要看的設定。只挑這幾項出來比對：別的設定變了（例如翻譯次數的計數）不用重畫。
 */
data class SubtitleLook(
    val fontSp: Int,
    val opacity: Float,
    val showOriginal: Boolean,
    /** 浮動字幕上有選單、選單裡有「除錯資訊」（專業模式而且沒關「在各頁顯示除錯資訊」）。簡易模式沒有。 */
    val debugMenu: Boolean,
    /** 字幕下面多一行除錯資訊。 */
    val debugLine: Boolean,
) {
    companion object {
        fun of(s: Settings) = SubtitleLook(
            fontSp = s.subtitleFontSp,
            opacity = s.subtitleOpacity,
            showOriginal = s.subtitleShowOriginal,
            debugMenu = s.showDebug,
            // 簡易模式（或關掉除錯資訊）時，就算之前打開過這一行也不顯示
            debugLine = s.showDebug && s.subtitleDebugLine,
        )
    }
}
