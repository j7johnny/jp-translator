package tw.jptranslator.models

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/*
 * 下載失敗時要講清楚的兩件事（設計規格 S14「下載內容」那一列）：
 * - 畫面上那一句（簡易、專業都看得到）：發生什麼、現在可以做什麼。不能有檔名（檔名裡有模型名稱）。
 * - 專業模式的「詳細」：哪個檔案、伺服器回什麼、下載到哪裡斷掉、檔案檢查有沒有過。
 * 這個檔案不碰 Android，測試可以直接用。
 */

/** 模型的種類在介面上的名稱（簡易模式只說種類，不說是哪一個模型）。 */
fun kindLabel(kind: ModelKind): String = when (kind) {
    ModelKind.LLM -> "翻譯模型"
    ModelKind.ASR -> "語音辨識模型"
    ModelKind.OCR -> "文字辨識模型"
}

/**
 * 下載時我們自己判斷出來的失敗（訊息已經是給使用者看的那一句）。
 * [retry]：等一下自己再試有沒有用（伺服器暫時忙、檔案沒傳完是有用的；存不進手機、檔案不存在是沒用的）。
 */
class DownloadException(message: String, val retry: Boolean = false) : IOException(message)

/**
 * 下載中斷後自己接著下載的規則。網路斷一下、伺服器暫時沒回應是常有的事（幾 GB 的檔案要下載很久），
 * 不該每次都要人回來按「再試一次」。每次都從已經下載好的地方接著傳。
 */
object DownloadRetry {
    /** 連續幾次「完全沒有多下載到東西」就不再試，顯示失敗讓人決定。只要有進度就重新算。 */
    const val MAX_STALLED = 8

    private val WAIT_SEC = longArrayOf(2, 5, 10, 20, 30, 60)

    /** 第 [stalled] 次（從 0 算）沒有進度的失敗之後，等多久再試。越等越久，最長一分鐘。 */
    fun waitMs(stalled: Int): Long = WAIT_SEC[stalled.coerceIn(0, WAIT_SEC.lastIndex)] * 1000

    /** HTTP [code] 這種失敗等一下再試有沒有用：伺服器忙、限流、暫時壞掉是有用的；找不到檔案、沒有權限是沒用的。 */
    fun httpRetryable(code: Int): Boolean = code == 408 || code == 425 || code == 429 || code in 500..599

    /** 這個錯誤值不值得自己再試。手機空間滿了再試也沒用。 */
    fun retryable(e: Throwable): Boolean = when {
        e is DownloadException -> e.retry
        e !is IOException -> false
        generateSequence(e as Throwable) { it.cause }.any { c ->
            c.message.orEmpty().let { "ENOSPC" in it || "No space left" in it }
        } -> false
        else -> true
    }
}

/**
 * 一次下載進行到哪裡：[ModelManager] 一邊下載一邊更新，失敗時 [describe] 連同原因寫進紀錄檔。
 * 只有下載的那條執行緒會寫，別的執行緒只讀，所以欄位用 @Volatile 就夠了。
 */
class DownloadTrace(private val modelName: String, private val modelId: String, private val fileCount: Int) {
    @Volatile private var index = 0
    @Volatile private var file = ""
    @Volatile private var url = ""
    @Volatile private var size = 0L
    @Volatile private var resumedFrom = 0L
    @Volatile private var response = NOT_CONNECTED
    @Volatile private var have = 0L
    @Volatile private var check = NOT_CHECKED

    /** 開始下載第 [index] 個檔案（從 0 算）；[have] 是上次沒下載完、留在手機裡的大小。 */
    fun begin(index: Int, f: ModelFile, have: Long) {
        this.index = index
        file = f.path
        url = f.url
        size = f.size
        resumedFrom = have
        this.have = have
        response = NOT_CONNECTED
        check = NOT_CHECKED
    }

    /** 這個檔案手機裡本來就有完整的一份，不用再下載。 */
    fun alreadyThere() {
        response = "沒有連線（手機裡已經有完整的檔案）"
        have = size
        check = "通過"
    }

    /** 伺服器回應了。[partial]：伺服器同意從上次斷掉的地方接著傳（HTTP 206）。 */
    fun responded(code: Int, message: String, partial: Boolean) {
        response = "HTTP $code" + (if (message.isNotBlank()) " $message" else "") + when {
            partial -> "（從 ${ModelManager.formatBytes(resumedFrom)} 接著下載）"
            resumedFrom > 0 -> "（伺服器不接受續傳，從頭下載）"
            else -> ""
        }
        if (!partial) have = 0
    }

    /** 這個檔案已經收到多少。 */
    fun progress(have: Long) {
        this.have = have
    }

    /** 下載完之後比對檔案大小的結果。 */
    fun checked(ok: Boolean, actual: Long) {
        have = actual
        check = if (ok) "通過" else "沒過：收到 $actual 位元組，應該是 $size 位元組"
    }

    /** 清單上登記的 sha256 對不對得上。 */
    fun verified(ok: Boolean) {
        check = if (ok) "通過（大小、sha256）" else "沒過：大小對，sha256 和清單上的不一樣"
    }

    /** 給紀錄檔的完整經過，一行一件事。 */
    fun describe(): String = buildString {
        append("階段：下載\n")
        append("模型：").append(modelName).append("（").append(modelId).append("）\n")
        append("檔案：").append(file.ifEmpty { "還沒開始" }).append("（第 ").append(index + 1).append("／").append(fileCount).append(" 個）\n")
        if (url.isNotEmpty()) append("來源：").append(url).append('\n')
        append("伺服器回應：").append(response).append('\n')
        append("下載到：").append(ModelManager.formatBytes(have))
        if (size > 0) append("／").append(ModelManager.formatBytes(size)).append("（").append(have * 100 / size).append("%）")
        append('\n')
        append("檔案檢查：").append(check)
    }

    private companion object {
        const val NOT_CONNECTED = "還沒連上伺服器"
        const val NOT_CHECKED = "還沒做（下載沒有完成）"
    }
}

/**
 * 下載失敗時畫面上的那一句：發生什麼、現在可以做什麼。
 * 系統回報的原始訊息（多半是英文，而且看不出要怎麼辦）不直接給人看，完整的在紀錄檔。
 */
fun downloadFailureMessage(e: Throwable): String = when (e) {
    is DownloadException -> e.message ?: "下載失敗，請再試一次"
    is UnknownHostException, is ConnectException, is NoRouteToHostException -> "連不上下載的伺服器。請確認網路後再試一次"
    is SocketTimeoutException -> "伺服器太久沒有回應。請確認網路後再試一次"
    is SSLException -> "和伺服器的安全連線沒有成功。請確認網路後再試一次"
    is IOException -> "下載到一半斷線了，自動重試了幾次還是連不上。再試一次會從斷掉的地方接著下載"
    else -> "下載失敗，請再試一次"
}

/**
 * 紀錄檔裡用來找回這一次失敗的那句話（`AppLog.e(…, user = 這個)`）。
 * 前面加上模型名稱：兩個模型同時因為同一個原因失敗時，各自找得到自己的那一筆。
 * 專業模式的錯誤卡片顯示的就是這一句；簡易模式只顯示 [message]（沒有模型名稱）。
 */
fun downloadFailureKey(spec: ModelSpec, message: String): String = "${spec.shortName}：$message"
