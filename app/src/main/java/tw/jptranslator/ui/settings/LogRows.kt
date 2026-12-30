package tw.jptranslator.ui.settings

import tw.jptranslator.core.AppLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 紀錄檔頁畫的「一行」，以及篩選。和畫面分開放：不碰 Compose、不碰 Android，測試可以直接用。
 */

/**
 * 紀錄檔頁的一行。這一次的來自 [AppLog.Line]；上一次開 App 留下的只剩文字，由 [previousRows] 拆回來。
 * [id]：這一次的是 [AppLog.Line.id]；上一次的是負數（不會和這一次的撞在一起，也不會被「看紀錄檔」跳到）。
 */
internal data class LogRow(
    val id: Long,
    val time: String,
    val tag: String,
    val level: AppLog.Level,
    val text: String,
    val detail: String? = null,
) {
    /** 複製這一行時的文字（和 [AppLog.Line.format] 同一個樣子）。 */
    fun format(): String = buildString {
        append(time).append(' ').append(tag).append(' ').append(mark(level)).append(text)
        detail?.lines()?.forEach { append("\n    ").append(it) }
    }
}

/** 等級的符號：錯誤和警告不能只靠顏色分（設計規格 §7）。和 [AppLog.Line.format] 寫進檔案的一樣。 */
internal fun mark(level: AppLog.Level): String = when (level) {
    AppLog.Level.INFO -> ""
    AppLog.Level.WARN -> "⚠ "
    AppLog.Level.ERROR -> "✕ "
}

/** 這一次的紀錄轉成畫面的一行。一次轉幾千行，時間格式共用一個（[SimpleDateFormat] 不能跨執行緒，所以每次呼叫自己建）。 */
internal fun currentRows(lines: List<AppLog.Line>): List<LogRow> {
    val time = SimpleDateFormat("HH:mm:ss", Locale.US)
    val date = Date()
    return lines.map { l ->
        date.time = l.at
        LogRow(l.id, time.format(date), l.tag, l.level, l.text, l.detail)
    }
}

/**
 * 上一次開 App 留下的文字拆回一行一行。檔案裡的樣子是 [AppLog.Line.format] 寫的：
 * 「時間 功能 ⚠ 發生什麼」，詳細資訊接在下面、每行前面四個空白。拆不開的（格式對不上）整行當成內容留著，不丟掉。
 */
internal fun previousRows(lines: List<String>): List<LogRow> {
    val out = ArrayList<LogRow>()
    for (raw in lines) {
        if (raw.startsWith("    ") && out.isNotEmpty()) {
            val last = out.removeAt(out.lastIndex)
            out += last.copy(detail = listOfNotNull(last.detail, raw.removePrefix("    ")).joinToString("\n"))
            continue
        }
        if (raw.isBlank()) continue
        val parts = raw.split(' ', limit = 3)
        val id = -(out.size + 1L)
        if (parts.size < 3 || !TIME.matches(parts[0])) {
            out += LogRow(id, "", "", AppLog.Level.INFO, raw)
            continue
        }
        val rest = parts[2]
        val level = when {
            rest.startsWith("✕ ") -> AppLog.Level.ERROR
            rest.startsWith("⚠ ") -> AppLog.Level.WARN
            else -> AppLog.Level.INFO
        }
        out += LogRow(id, parts[0], parts[1], level, if (level == AppLog.Level.INFO) rest else rest.drop(2))
    }
    return out
}

private val TIME = Regex("""\d{2}:\d{2}:\d{2}""")

/** 出現過的功能（篩選的晶片），照第一次出現的順序。 */
internal fun tagsOf(rows: List<LogRow>): List<String> = rows.asSequence().map { it.tag }.filter { it.isNotEmpty() }.distinct().toList()

/**
 * 篩選：[tag] 是 null 看全部功能；[errorsOnly] 只留錯誤。
 * [keepId]：要跳過去的那一行（錯誤卡片的「看紀錄檔」）就算不符合篩選也留著，不然跳過去什麼都沒有。
 */
internal fun filterRows(rows: List<LogRow>, tag: String?, errorsOnly: Boolean, keepId: Long? = null): List<LogRow> =
    if (tag == null && !errorsOnly) rows else rows.filter {
        it.id == keepId || ((tag == null || it.tag == tag) && (!errorsOnly || it.level == AppLog.Level.ERROR))
    }

/** 「312 行・2 個錯誤」：診斷與實驗那一列、紀錄檔頁上方的小字。 */
internal fun logSummary(lines: Int, errors: Int): String = when {
    lines == 0 -> "還沒有紀錄"
    errors > 0 -> "$lines 行・$errors 個錯誤"
    else -> "$lines 行"
}
