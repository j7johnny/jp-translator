package tw.jptranslator.engine.video

import tw.jptranslator.core.AppLog
import java.util.Date

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 影片工作的紀錄：同一件事寫兩個地方——App 的紀錄檔（[AppLog]，功能叫「影片」），
 * 和工作自己的那一段（[VideoJob.log]：專業模式在工作卡片的「詳細」裡看得到、可以整段複製）。
 *
 * 只記發生了什麼（開始、每個步驟開始和結束、放慢、暫停、失敗），不記原文和譯文。
 */
class VideoLog(private val store: VideoJobStore, private val now: () -> Long = System::currentTimeMillis) {

    fun i(id: String, text: String) {
        AppLog.i(TAG, "${mark(id)}$text")
        keep(id, text)
    }

    fun w(id: String, text: String) {
        AppLog.w(TAG, "${mark(id)}$text")
        keep(id, "⚠ $text")
    }

    /**
     * 失敗。[user]：畫面上顯示的那一句（失敗卡片用它找回完整原因）；[where]：做到哪一步、哪一段、用哪個模型。
     */
    fun e(id: String, text: String, error: Throwable? = null, user: String? = null, where: String? = null) {
        AppLog.e(TAG, "${mark(id)}$text", error, user = user, where = where)
        keep(id, "✕ $text")
        where?.lines()?.filter { it.isNotBlank() }?.forEach { keep(id, "　　$it", stamp = false) }
        if (error != null) keep(id, "　　原因：${AppLog.cause(error)}", stamp = false)
    }

    private fun keep(id: String, text: String, stamp: Boolean = true) {
        val line = if (stamp) "%tT %s".format(Date(now()), text) else text
        store.update(id) { it.logged(line) }
    }

    companion object {
        const val TAG = "影片"

        /** 紀錄檔裡用來分辨是哪一個工作（檔名是使用者的東西，不寫進紀錄檔）。 */
        fun mark(id: String): String = "〔${id.take(8)}〕"
    }
}

/** 失敗時的完整位置（紀錄檔的詳細資訊、工作的「詳細」用）：哪一步、哪一段、各用哪個模型在哪裡算。 */
fun VideoJob.failureWhere(failure: VideoFailure? = this.failure): String = buildString {
    if (failure != null) {
        append("階段：").append(failure.step.label)
        failure.atMs?.let { append("（停在 ${VideoSubtitleTimes.label(it)}／全長 ${VideoSubtitleTimes.label(durationMs)}）") }
        failure.cue?.let { append("（第 $it 句／目前共 $totalCues 句）") }
        append('\n')
    }
    append("語音辨識：").append(asrWhere() ?: "還沒開始").append('\n')
    append("翻譯：").append(translatorName ?: "還沒開始")
}

/** 「Haas v1.5・CPU」；還沒開始辨識是 null。 */
fun VideoJob.asrWhere(): String? = when {
    asrModelName == null && asrDevice == null -> null
    asrModelName == null -> asrDevice
    asrDevice == null -> asrModelName
    else -> "$asrModelName・$asrDevice"
}

/** 影片裡的時間：83000 → 「1:23」。 */
object VideoSubtitleTimes {
    fun label(ms: Long): String {
        val s = maxOf(0L, ms) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
