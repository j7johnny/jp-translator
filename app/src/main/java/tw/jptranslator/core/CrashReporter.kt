package tw.jptranslator.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 當機紀錄：App 意外關閉時留下原因，下次打開時顯示，讓使用者可以複製給開發者。
 *
 * 來源有三種：
 * - Java/Kotlin 例外：攔截未處理的例外，寫出完整堆疊。
 * - llama.cpp 中止：JNI 在 ggml abort 時把訊息寫到 [nativeAbortFile]。
 * - 系統紀錄（ApplicationExitInfo）：原生程式當機（tombstone）、ANR、記憶體不足被系統關掉。
 * - [NativeGuard]：被關掉時正在執行的原生步驟（載入哪個模型、辨識還是翻譯）。
 */
object CrashReporter {
    private const val TAG = "CrashReporter"
    private const val PREFS = "crash"
    private const val KEY_SEEN = "seenUntil"
    private const val MAX_FILES = 10

    private var dir: File? = null

    /** [closed]：App 真的被關掉了（false 是 App 自己救回來的）。[harmless]：不是 App 的問題，不用主動跳出來。 */
    data class Report(val time: Long, val title: String, val text: String, val closed: Boolean = true, val harmless: Boolean = false)

    @Volatile
    private var installed = false

    /** 可以重複呼叫（[EarlyInitProvider] 先裝一次，App.onCreate 再叫一次也不會重複）。 */
    @Synchronized
    fun install(context: Context) {
        if (installed) return
        installed = true
        val d = File(context.filesDir, "crash").apply { mkdirs() }
        dir = d
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val now = System.currentTimeMillis()
                File(d, "java-$now.txt").writeText(
                    header(context, now) + "執行緒：${thread.name}\n\n" + e.stackTraceToString().take(60_000),
                )
                prune(d)
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** llama.cpp（ggml）中止時寫入的檔案；JNI 會在 abort 前寫進去。 */
    fun nativeAbortFile(context: Context): File = File(File(context.filesDir, "crash").apply { mkdirs() }, "native-abort.txt")

    /** App 自己救回來的狀況（沒有當掉，但值得回報給開發者）：和當機紀錄放在一起。 */
    fun note(title: String, text: String) {
        val d = dir ?: return
        runCatching {
            File(d, "note-${System.currentTimeMillis()}.txt").writeText("$title\n$text")
            prune(d)
        }
    }

    /** 還沒給使用者看過的當機紀錄（新的在前）。 */
    fun unseen(context: Context): List<Report> {
        val seen = prefs(context).getLong(KEY_SEEN, 0L)
        return all(context).filter { it.time > seen && !it.harmless }
    }

    fun markSeen(context: Context) {
        prefs(context).edit().putLong(KEY_SEEN, System.currentTimeMillis()).apply()
    }

    fun clear(context: Context) {
        File(context.filesDir, "crash").listFiles()?.forEach { if (it.isFile) it.delete() }
        markSeen(context)
    }

    /** 最近的當機紀錄（新的在前，最多 [MAX_FILES] 筆）。 */
    fun all(context: Context): List<Report> {
        val d = File(context.filesDir, "crash")
        val reports = mutableListOf<Report>()

        d.listFiles { f -> f.name.startsWith("java-") }?.forEach { f ->
            val t = f.name.removePrefix("java-").removeSuffix(".txt").toLongOrNull() ?: f.lastModified()
            reports += Report(t, "程式錯誤", runCatching { f.readText() }.getOrDefault(""))
        }
        d.listFiles { f -> f.name.startsWith("step-") }?.forEach { f ->
            val t = f.name.removePrefix("step-").removeSuffix(".txt").toLongOrNull() ?: f.lastModified()
            reports += Report(
                t,
                "App 被關閉時正在執行",
                header(context, t) + runCatching { f.readText() }.getOrDefault("") +
                    "\n\n（這次開啟時已暫停自動載入模型；等開始使用時才會載入）",
            )
        }
        d.listFiles { f -> f.name.startsWith("note-") }?.forEach { f ->
            val t = f.name.removePrefix("note-").removeSuffix(".txt").toLongOrNull() ?: f.lastModified()
            val text = runCatching { f.readText() }.getOrDefault("")
            reports += Report(t, text.substringBefore('\n'), header(context, t) + text.substringAfter('\n', ""), closed = false)
        }
        val abort = File(d, "native-abort.txt")
        if (abort.exists()) {
            reports += Report(
                abort.lastModified(),
                "本機翻譯模型中止",
                header(context, abort.lastModified()) + runCatching { abort.readText() }.getOrDefault(""),
            )
        }
        reports += systemExits(context, reports)
        return reports.sortedByDescending { it.time }.take(MAX_FILES)
    }

    /** 系統記錄的結束原因：原生當機、ANR、記憶體不足等（Java 例外已經有自己的紀錄，略過）。 */
    private fun systemExits(context: Context, known: List<Report>): List<Report> {
        val am = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        val exits = runCatching { am.getHistoricalProcessExitReasons(null, 0, 10) }.getOrElse {
            Log.w(TAG, "讀取結束原因失敗", it)
            return emptyList()
        }
        return exits.mapNotNull { info ->
            val idle = info.reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE && wasIdle(info.description)
            val title = if (idle) "在背景時被系統關閉（不是當機）" else when (info.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生程式當機"
                ApplicationExitInfo.REASON_ANR -> "App 沒有回應（ANR）"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "記憶體不足被系統關閉"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "耗用資源過多被系統關閉"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "初始化失敗"
                ApplicationExitInfo.REASON_CRASH -> {
                    // Java 例外：我們自己的紀錄比較完整
                    if (known.any { kotlin.math.abs(it.time - info.timestamp) < 15_000 }) return@mapNotNull null
                    "程式錯誤"
                }
                // 原生函式庫（例如 sherpa-onnx）遇到錯誤時可能直接呼叫 exit()
                ApplicationExitInfo.REASON_EXIT_SELF -> if (info.status == 0) return@mapNotNull null else "程式自行結束"
                ApplicationExitInfo.REASON_SIGNALED -> if (info.status == 9) return@mapNotNull null else "被系統訊號終止"
                else -> return@mapNotNull null
            }
            val sb = StringBuilder(header(context, info.timestamp))
            sb.append("原因：").append(title).append("（reason=").append(info.reason)
                .append(", status=").append(info.status).append("）\n")
            info.description?.let { sb.append("說明：").append(it).append('\n') }
            if (idle) sb.append("這段時間 App 幾乎沒有用到 CPU：是系統在清理背景的 App，不是 App 太耗資源\n")
            sb.append("記憶體：PSS ").append(info.pss / 1024).append(" MB，RSS ").append(info.rss / 1024).append(" MB\n")
            val trace = runCatching { info.traceInputStream?.use { it.readBytes(2_000_000) } }.getOrNull()
            if (trace != null) {
                sb.append('\n')
                if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                    // tombstone 是 protobuf，取出裡面的文字（中止訊息、函式名稱、函式庫路徑）
                    sb.append(readableStrings(trace).joinToString("\n"))
                } else {
                    sb.append(String(trace, Charsets.UTF_8).take(30_000))
                }
            }
            Report(info.timestamp, title, sb.toString(), harmless = idle)
        }
    }

    private val CPU_USE = Regex("""excessive cpu (\d+) during (\d+)""")

    /**
     * 系統說「excessive cpu 90 during 300024 dur=… limit=0」：300 秒裡用了 90 毫秒，上限卻是 0，等於只要在背景就會被關。
     * 用不到 1% 的算是系統在清理背景，不是 App 耗資源。
     */
    internal fun wasIdle(description: String?): Boolean {
        val (used, during) = CPU_USE.find(description.orEmpty())?.destructured ?: return false
        return used.toLong() * 100 < during.toLong()
    }

    private fun java.io.InputStream.readBytes(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < limit) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** 從二進位資料中取出可讀的 ASCII 字串（像 `strings` 指令），去除重複，最多 200 行。 */
    fun readableStrings(bytes: ByteArray, minLength: Int = 6): List<String> {
        val result = LinkedHashSet<String>()
        val sb = StringBuilder()
        fun flush() {
            if (sb.length >= minLength) result += sb.toString()
            sb.setLength(0)
        }
        for (b in bytes) {
            val c = b.toInt() and 0xff
            if (c in 0x20..0x7e) sb.append(c.toChar()) else flush()
            if (result.size >= 200) break
        }
        flush()
        return result.toList()
    }

    private fun header(context: Context, time: Long): String {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        // 更新之後，以前的紀錄還在：不要寫成是這一版發生的
        val version = (info?.versionName ?: "?").let { if (info != null && time < info.lastUpdateTime) "（安裝 $it 之前的紀錄）" else it }
        val soc = if (Build.VERSION.SDK_INT >= 31) " ${Build.SOC_MODEL}" else ""
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(time))
        return "翻譯飯糰 $version｜${Build.MANUFACTURER} ${Build.MODEL}$soc｜Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）\n時間：$date\n"
    }

    private fun prune(d: File) {
        for (prefix in listOf("java-", "step-", "note-")) {
            val files = d.listFiles { f -> f.name.startsWith(prefix) }?.sortedByDescending { it.lastModified() } ?: continue
            files.drop(MAX_FILES).forEach { it.delete() }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
