package tw.jptranslator.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * App 自己的紀錄檔：最近發生的事，一行一件（開始和停止、載入模型、每一輪辨識／翻譯／疊圖花多久、
 * 退回 CPU、溫度造成的放慢、每一個錯誤的完整原因）。專業模式的「紀錄檔」頁、錯誤卡片的「詳細」和「匯出診斷資料」都從這裡拿。
 *
 * - 記憶體裡留最近 [MAX] 行。簡易模式也照樣記（之後打開專業模式可以回頭看），但沒有任何地方看得到。
 * - 寫進檔案只在專業模式做（[open] 的 persist）；下次開 App 時把上一次的最後 [KEEP_PREVIOUS] 行留下來。
 * - 預設不記原文和譯文，只記長度：要記文字的地方一律經過 [text]。
 *
 * 純 Kotlin，不碰 Android（測試可以直接用）。
 */
object AppLog {
    enum class Level { INFO, WARN, ERROR }

    /**
     * [tag]：哪個功能或哪一步（螢幕、相機、字幕、翻譯、辨識、模型…）。
     * [detail]：錯誤的完整原因（好幾行）。[user]：這個錯誤在畫面上顯示的那一句話（錯誤卡片用它找回 [detail]）。
     */
    data class Line(
        val id: Long,
        val at: Long,
        val tag: String,
        val level: Level,
        val text: String,
        val detail: String? = null,
        val user: String? = null,
    ) {
        fun format(): String = buildString {
            append(TIME.get()!!.format(Date(at))).append(' ').append(tag).append(' ')
            if (level == Level.WARN) append("⚠ ") else if (level == Level.ERROR) append("✕ ")
            append(text)
            detail?.lines()?.forEach { append("\n    ").append(it) }
        }
    }

    const val MAX = 2000
    const val KEEP_PREVIOUS = 500

    private val TIME = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm:ss", Locale.US)
    }

    private val lines = ArrayDeque<Line>()
    private var nextId = 1L
    private var writtenId = 0L
    private var previous: List<String> = emptyList()
    private var file: File? = null
    private var persist: () -> Boolean = { false }
    private var io: ExecutorService? = null

    private val _version = MutableStateFlow(0L)

    /** 每多一行就加一（畫面用它知道要重畫）。 */
    val version: StateFlow<Long> = _version.asStateFlow()

    /** 紀錄檔要不要連原文和譯文一起記（設定「紀錄檔包含原文和譯文」）。 */
    @Volatile
    var withText: () -> Boolean = { false }

    /** 出錯當時的狀況（溫度、可用記憶體），寫進錯誤的詳細資訊；由 AppGraph 接上。 */
    @Volatile
    var ambient: () -> String = { "" }

    @Volatile
    var clock: () -> Long = System::currentTimeMillis

    /**
     * 接上檔案：把上一次留下的最後 [KEEP_PREVIOUS] 行讀進來，之後 [persist] 是 true 時（專業模式）才寫檔。
     * 要在別的東西開始記之前呼叫一次。
     */
    @Synchronized
    fun open(dir: File, persist: () -> Boolean) {
        val current = File(dir, "current.log")
        val prev = File(dir, "previous.log")
        runCatching {
            dir.mkdirs()
            if (current.isFile) {
                val tail = current.readLines().takeLast(KEEP_PREVIOUS)
                prev.writeText(tail.joinToString("\n", postfix = if (tail.isEmpty()) "" else "\n"))
                current.delete()
            }
            previous = if (prev.isFile) prev.readLines() else emptyList()
        }
        file = current
        this.persist = persist
        io = io ?: Executors.newSingleThreadExecutor { r -> Thread(r, "app-log").apply { isDaemon = true } }
    }

    fun i(tag: String, text: String) = add(tag, Level.INFO, text)

    fun w(tag: String, text: String, detail: String? = null) = add(tag, Level.WARN, text, detail)

    /**
     * 記一個錯誤。[error] 會展開成完整的原因（一層一層的 cause）；[user] 是畫面上顯示給使用者的那一句話；
     * [where] 是出錯時在做什麼（哪一步、哪個模型在哪裡算），放在詳細資訊最前面。
     */
    fun e(tag: String, text: String, error: Throwable? = null, user: String? = null, where: String? = null): Line {
        val detail = buildString {
            if (!where.isNullOrBlank()) append(where.trim()).append('\n')
            if (error != null) append("原因：").append(cause(error)).append('\n')
            val now = runCatching { ambient() }.getOrDefault("")
            if (now.isNotBlank()) append("當時：").append(now)
        }.trim()
        return add(tag, Level.ERROR, text, detail.ifBlank { null }, user)
    }

    /** 要寫進紀錄的原文或譯文：預設只留長度。 */
    fun text(s: String): String = if (withText()) "「${s.replace('\n', '⏎')}」" else "${s.length} 字"

    /** 例外完整的原因：每一層的型別和訊息，一層一行。 */
    fun cause(t: Throwable): String = buildString {
        var e: Throwable? = t
        var depth = 0
        val seen = HashSet<Throwable>()
        while (e != null && depth < 6 && seen.add(e)) {
            if (depth > 0) append("\n　　← ")
            append(e.javaClass.simpleName.ifBlank { e.javaClass.name })
            e.message?.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
            e = e.cause
            depth++
        }
    }

    @Synchronized
    private fun add(tag: String, level: Level, text: String, detail: String? = null, user: String? = null): Line {
        val line = Line(nextId++, clock(), tag, level, text, detail, user)
        lines.addLast(line)
        while (lines.size > MAX) lines.removeFirst()
        _version.value = line.id
        flush()
        return line
    }

    /** 專業模式時把還沒寫的行寫進檔案（剛打開專業模式時，會把這次開 App 以來的都補寫進去）。 */
    @Synchronized
    fun flush() {
        val f = file ?: return
        if (!runCatching { persist() }.getOrDefault(false)) return
        val pending = lines.filter { it.id > writtenId }
        if (pending.isEmpty()) return
        writtenId = pending.last().id
        val out = pending.joinToString("") { it.format() + "\n" }
        io?.execute { runCatching { f.appendText(out) } }
    }

    /** 等檔案寫完（要結束 App 之前）。 */
    fun drain() {
        flush()
        runCatching { io?.submit {}?.get() }
    }

    /** 這一次開 App 以來的紀錄（舊的在前）。 */
    @Synchronized
    fun snapshot(): List<Line> = lines.toList()

    /** 上一次開 App 留下的最後幾行。 */
    @Synchronized
    fun previousLines(): List<String> = previous

    /** 畫面上顯示 [user] 這句話的那個錯誤（最近的一筆）；錯誤卡片的「詳細」用。 */
    @Synchronized
    fun findError(user: String?): Line? {
        if (user.isNullOrBlank()) return null
        val it = lines.descendingIterator()
        while (it.hasNext()) {
            val l = it.next()
            if (l.level == Level.ERROR && (l.user == user || (l.user != null && user.contains(l.user)))) return l
        }
        return null
    }

    @Synchronized
    fun clear() {
        lines.clear()
        previous = emptyList()
        writtenId = nextId - 1
        _version.value = -nextId
        val f = file ?: return
        io?.execute {
            runCatching { f.delete() }
            runCatching { File(f.parentFile, "previous.log").delete() }
        }
    }

    /** 整份紀錄的文字（複製、匯出用）：先是上一次的最後幾行，再是這一次的。 */
    @Synchronized
    fun dump(): String = buildString {
        if (previous.isNotEmpty()) {
            append("── 上一次開 App 的最後 ").append(previous.size).append(" 行 ──\n")
            previous.forEach { append(it).append('\n') }
            append("── 這一次 ──\n")
        }
        lines.forEach { append(it.format()).append('\n') }
    }

    /** 測試用：回到剛開始的樣子。 */
    @Synchronized
    fun resetForTest() {
        lines.clear()
        previous = emptyList()
        nextId = 1
        writtenId = 0
        file = null
        persist = { false }
        withText = { false }
        ambient = { "" }
        clock = System::currentTimeMillis
    }
}
