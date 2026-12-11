package tw.jptranslator.probe

import android.content.Context
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * v5：GitHub 通道（手機在外面也能讓 Claude 看進度、改測試計畫、下指令）。
 *
 * - 測試計畫：讀 repo 分支上的 [PLAN_PATH]（JSON），開始時套用參數，每一項開始前重讀（只／略過／個別參數）。
 * - 回報：每一項做完把狀態和結果的重點貼到「結果 issue」；重要事件（失敗、閃退、逾時、異常、等使用者、跑完）
 *   在「即時通知 Claude」開著時另外貼到草稿 PR（PR 的留言會叫醒有訂閱的 Claude 對話）。
 * - 指令：每 30 秒讀 issue 和 PR 的新留言，只接受 [OWNER] 帳號、以「/probe」開頭的留言。
 *
 * repo 是公開的：貼上去的內容只有測試項目、速度數字、錯誤摘要；路徑只留檔名。權杖只存在手機上。
 * 所有網路錯誤都只記下來，不影響測試。
 */
object Remote {
    const val REPO = "j7johnny/jp-translator"
    const val BRANCH = "claude/zealous-johnson-negk4u"
    const val PLAN_PATH = "probe-plan/plan.json"
    const val OWNER = "j7johnny"
    const val DEFAULT_ISSUE = 1
    const val DEFAULT_PR = 2
    private const val PREFS = "remote"
    private const val POLL_MS = 30_000L

    data class Settings(
        val token: String = "",
        val issue: Int = DEFAULT_ISSUE,
        val pr: Int = DEFAULT_PR,
        val live: Boolean = false,
        val usePlan: Boolean = true,
        val remoteStart: Boolean = false,
    ) {
        val ok get() = token.isNotBlank()
    }

    @Volatile var settings = Settings()
        private set
    @Volatile var lastStatus = "未設定"
        private set
    /** 收到指令時呼叫（在背景執行緒）；回傳要回覆的文字。 */
    @Volatile var onCommand: ((String, List<String>) -> String)? = null
    /** 通道狀態有變化時呼叫（在背景執行緒）。 */
    @Volatile var onStatus: ((String) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private data class Post(val number: Int, val body: String)
    private val posts = Channel<Post>(Channel.UNLIMITED)
    private var started = false
    private val seen = HashSet<Long>()
    private var since: String = iso(System.currentTimeMillis() - 10 * 60_000)
    private var primed = false

    fun load(context: Context): Settings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        settings = Settings(
            token = p.getString("token", "").orEmpty(),
            issue = p.getInt("issue", DEFAULT_ISSUE),
            pr = p.getInt("pr", DEFAULT_PR),
            live = p.getBoolean("live", false),
            usePlan = p.getBoolean("usePlan", true),
            remoteStart = p.getBoolean("remoteStart", false),
        )
        return settings
    }

    fun save(context: Context, s: Settings) {
        settings = s
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("token", s.token.trim()).putInt("issue", s.issue).putInt("pr", s.pr)
            .putBoolean("live", s.live).putBoolean("usePlan", s.usePlan).putBoolean("remoteStart", s.remoteStart)
            .apply()
    }

    fun setLive(context: Context, on: Boolean) = save(context, settings.copy(live = on))

    /** App 開著就一直跑：送出排隊的留言、每 30 秒讀指令。 */
    fun start(context: Context) {
        load(context)
        synchronized(this) { if (started) return; started = true }
        scope.launch {
            for (p in posts) {
                if (!settings.ok || p.number <= 0) continue
                var tries = 0
                while (tries++ < 3) {
                    val (code, text) = http("POST", "repos/$REPO/issues/${p.number}/comments", JSONObject().put("body", p.body).toString())
                    if (code in 200..299) { status("正常（最後送出 ${clock()}）"); break }
                    status("送出留言失敗：HTTP $code ${text.take(120)}")
                    if (code in 400..499 && code != 429) break
                    delay(10_000L * tries)
                }
            }
        }
        scope.launch {
            while (true) {
                runCatching { if (settings.ok) poll() }.onFailure { status("讀指令失敗：$it") }
                delay(POLL_MS)
            }
        }
    }

    private fun status(s: String) {
        lastStatus = s
        onStatus?.invoke(s)
    }

    // ── 回報 ──

    /** 例行回報：只貼到結果 issue。 */
    fun routine(text: String) {
        if (settings.ok) posts.trySend(Post(settings.issue, format(text)))
    }

    /** 重要事件：結果 issue 一定貼；「即時通知 Claude」開著時也貼到草稿 PR（會叫醒 Claude）。 */
    fun important(text: String) {
        if (!settings.ok) return
        val body = format("🔔 $text")
        posts.trySend(Post(settings.issue, body))
        if (settings.live && settings.pr > 0) posts.trySend(Post(settings.pr, body))
    }

    private fun reply(number: Int, text: String) {
        if (settings.ok) posts.trySend(Post(number, format(text)))
    }

    private fun format(text: String): String {
        val t = redact(text)
        // 留言開頭不能是「/probe」（App 自己的留言也是同一個帳號，會被當成指令）
        return "📱 " + if (t.length > 60_000) t.take(60_000) + "\n…（太長，截斷）" else t
    }

    private val PATHS = Regex("(/storage/emulated/\\d+|/sdcard|/data/user/\\d+|/data/data|/data/app|/data/local|/mnt)(/[^\\s/：，）)\\]]+)*/")

    /** 公開 repo：路徑只留檔名。 */
    fun redact(s: String) = s.replace(PATHS, "…/")

    /** 一項的結果檔：太長時留開頭和結尾。 */
    fun excerpt(text: String, head: Int = 15, tail: Int = 70, maxChars: Int = 14_000): String {
        val lines = text.trimEnd().lines()
        val picked = if (lines.size <= head + tail) lines
        else lines.take(head) + "…（中間略過 ${lines.size - head - tail} 行，完整內容在手機的結果檔）" + lines.takeLast(tail)
        var s = picked.joinToString("\n") { if (it.length > 300) it.take(300) + "…" else it }
        if (s.length > maxChars) s = "…" + s.takeLast(maxChars)
        return "```\n" + s.replace("```", "ʼʼʼ") + "\n```"
    }

    // ── 測試計畫 ──

    class Plan(val json: JSONObject) {
        val note: String = json.optString("note")
        val options: JSONObject? = json.optJSONObject("options")
        private val only = strings(json.optJSONArray("only"))
        private val skip = strings(json.optJSONArray("skip"))
        private val params = json.optJSONObject("params")

        fun allowed(id: String): Boolean {
            val base = id.substringBefore('#')
            if (skip.any { match(it, base) }) return false
            return only.isEmpty() || only.any { match(it, base) }
        }

        fun params(id: String): JSONObject? {
            val p = params ?: return null
            val base = id.substringBefore('#')
            return p.keys().asSequence().filter { match(it, base) }.map { p.getJSONObject(it) }
                .fold(null as JSONObject?) { acc, o -> (acc ?: JSONObject()).also { a -> o.keys().forEach { k -> a.put(k, o.get(k)) } } }
        }

        fun describe() = buildString {
            if (note.isNotBlank()) append("說明：$note；")
            if (only.isNotEmpty()) append("只跑：${only.joinToString()}；")
            if (skip.isNotEmpty()) append("略過：${skip.joinToString()}；")
            params?.let { if (it.length() > 0) append("個別參數：$it；") }
            options?.let { if (it.length() > 0) append("參數：$it") }
        }.ifEmpty { "（沒有任何覆寫）" }

        private companion object {
            fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }
            fun match(pattern: String, id: String) =
                if (pattern.endsWith("*")) id.startsWith(pattern.dropLast(1)) else pattern == id
        }
    }

    /** 讀 repo 上的測試計畫。回傳（計畫, 錯誤）。 */
    fun fetchPlan(): Pair<Plan?, String?> {
        if (!settings.ok) return null to "沒有設定 GitHub 權杖"
        val ref = URLEncoder.encode(BRANCH, "UTF-8")
        val (code, text) = http("GET", "repos/$REPO/contents/$PLAN_PATH?ref=$ref", accept = "application/vnd.github.raw+json")
        if (code == 404) return null to "repo 上沒有測試計畫（$PLAN_PATH）"
        if (code !in 200..299) return null to "讀測試計畫失敗：HTTP $code ${text.take(120)}"
        return runCatching { Plan(JSONObject(text)) to null }.getOrElse { null to "測試計畫不是正確的 JSON：$it" }
    }

    /** 設定畫面的「測試連線」。 */
    fun check(): String {
        if (!settings.ok) return "沒有設定權杖"
        val sb = StringBuilder()
        val (c1, t1) = http("GET", "repos/$REPO")
        sb.append("repo：${if (c1 == 200) "可讀" else "HTTP $c1 ${t1.take(80)}"}\n")
        for ((label, n) in listOf("結果 issue" to settings.issue, "草稿 PR" to settings.pr)) {
            if (n <= 0) { sb.append("$label：沒有填編號\n"); continue }
            val (c, t) = http("GET", "repos/$REPO/issues/$n")
            sb.append("$label #$n：${if (c == 200) runCatching { JSONObject(t).getString("title") }.getOrDefault("可讀") else "HTTP $c"}\n")
        }
        val (plan, err) = fetchPlan()
        sb.append("測試計畫：${err ?: plan!!.describe()}")
        return sb.toString()
    }

    // ── 指令 ──

    private fun poll() {
        val now = System.currentTimeMillis()
        val numbers = listOf(settings.issue, settings.pr).filter { it > 0 }.distinct()
        val found = mutableListOf<Triple<Long, Int, String>>()
        for (n in numbers) {
            val (code, text) = http("GET", "repos/$REPO/issues/$n/comments?per_page=100&since=$since")
            if (code !in 200..299) { status("讀留言失敗：HTTP $code"); return }
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                val id = c.getLong("id")
                val login = c.optJSONObject("user")?.optString("login")
                val body = c.optString("body").trim()
                if (id in seen) continue
                seen += id
                if (login == OWNER && body.startsWith("/probe")) found += Triple(id, n, body)
            }
        }
        since = iso(now - 60_000) // 留一分鐘重疊，避免手機和 GitHub 時鐘不同步漏掉；重複的用 id 排除
        if (!primed) { primed = true; return } // App 開啟前的舊指令不執行
        for ((id, n, body) in found) {
            val words = body.lines().first().split(Regex("\\s+")).drop(1)
            val cmd = words.firstOrNull()?.lowercase() ?: "help"
            val handler = onCommand
            val answer = runCatching { handler?.invoke(cmd, words.drop(1)) ?: "App 目前沒有在處理指令" }
                .getOrElse { "處理指令時發生例外：$it" }
            http("POST", "repos/$REPO/issues/comments/$id/reactions", JSONObject().put("content", "+1").toString())
            reply(n, "收到 `${body.lines().first().take(100)}`：$answer")
        }
    }

    private fun http(method: String, path: String, body: String? = null, accept: String = "application/vnd.github+json"): Pair<Int, String> =
        runCatching {
            val c = URL("https://api.github.com/$path").openConnection() as HttpURLConnection
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Authorization", "Bearer ${settings.token.trim()}")
            c.setRequestProperty("Accept", accept)
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            c.setRequestProperty("User-Agent", "jp-translator-probe")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            c.disconnect()
            code to text
        }.getOrElse { -1 to it.toString() }

    private fun iso(ms: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    private fun clock() = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    /** 計畫裡的個別參數放進子行程的參數。型別照 JSON：整數、小數、布林、字串、整數陣列。 */
    fun applyParams(b: Bundle, p: JSONObject) {
        for (k in p.keys()) when (val v = p.get(k)) {
            is Int -> b.putInt(k, v)
            is Long -> b.putInt(k, v.toInt())
            is Double -> b.putDouble(k, v)
            is Boolean -> b.putBoolean(k, v)
            is String -> b.putString(k, v)
            is JSONArray -> b.putIntArray(k, IntArray(v.length()) { v.getInt(it) })
        }
    }

    /** 計畫裡的 options 覆寫畫面上的設定。 */
    fun applyOptions(o: Options, j: JSONObject): Options {
        fun b(k: String, d: Boolean) = j.optBoolean(k, d)
        fun i(k: String, d: Int) = j.optInt(k, d)
        return o.copy(
            sys = b("sys", o.sys), diag = b("diag", o.diag), gpuInfo = b("gpuInfo", o.gpuInfo),
            cpuBench = b("cpuBench", o.cpuBench), kleidi = b("kleidi", o.kleidi), gpuBench = b("gpuBench", o.gpuBench),
            geniex = b("geniex", o.geniex), big = b("big", o.big), geniexHub = b("geniexHub", o.geniexHub),
            asr = b("asr", o.asr), asrFix = b("asrFix", o.asrFix), systemAi = b("systemAi", o.systemAi),
            translate = b("translate", o.translate), translateLarge = b("translateLarge", o.translateLarge),
            subMinutes = i("subMinutes", o.subMinutes), subInterval = i("subInterval", o.subInterval), qnn = b("qnn", o.qnn), sustained = b("sustained", o.sustained), top = b("top", o.top),
            quick = b("quick", o.quick),
            pp = i("pp", o.pp), tg = i("tg", o.tg), reps = i("reps", o.reps), cooldown = i("cooldown", o.cooldown),
            maxThreads = i("maxThreads", o.maxThreads), minutes = i("minutes", o.minutes),
            npuMinutes = i("npuMinutes", o.npuMinutes), rest = i("rest", o.rest),
        )
    }
}
