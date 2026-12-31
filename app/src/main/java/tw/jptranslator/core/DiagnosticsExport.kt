package tw.jptranslator.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「匯出診斷資料」（專業模式，設計規格 S14）：把找問題需要的東西組成一個文字檔的內容。
 * 手機型號、晶片、記憶體、Android 版本；App 版本；所有設定；已下載的模型和現在的組合；NPU 檢測結果；
 * 最近一次測速和自我測試；當機紀錄；紀錄檔。
 *
 * 兩件一定要守住的事：
 * - **不含 API 金鑰**。設定裡像金鑰的欄位只寫「有沒有填」；最後整份文字再掃一次（[scrub]），
 *   因為金鑰也可能出現在別的地方：雲端服務回的錯誤訊息常常把金鑰原樣帶回來，而那句話會進紀錄檔和當機紀錄。
 * - **不另外放原文和譯文**。紀錄檔本身預設只記長度（[AppLog.text]）；這裡組合時不加進名詞表的內容、記住的句子，
 *   只寫幾份、幾句。
 *
 * 純 Kotlin，不碰 Android：手機和模型的資料由畫面那一層收集好放進 [Input]（測試可以直接組）。
 */
object DiagnosticsExport {

    /** 一筆當機紀錄。 */
    data class Crash(val title: String, val text: String)

    /**
     * [device]、[app]：「項目 → 內容」一列一項（型號、晶片、記憶體、Android 版本；版本、推論函式庫）。
     * [installed]、[inUse]：已下載的模型、各功能現在用的模型，一行一個。
     * [extra]：設定以外、和設定放在一起的狀態（名詞表幾份、記住了幾句）；只放數量，不放內容。
     * [speedTest]、[selfTest]：最近一次的結果；沒有測過是 null。
     * [log]：[AppLog.dump] 的結果。
     */
    data class Input(
        val appName: String,
        val at: Long,
        val device: List<Pair<String, String>>,
        val app: List<Pair<String, String>>,
        val settings: Settings,
        val extra: List<Pair<String, String>> = emptyList(),
        val installed: List<String> = emptyList(),
        val inUse: List<String> = emptyList(),
        val npuNotes: List<String> = emptyList(),
        val speedTest: String? = null,
        val selfTest: String? = null,
        val crashes: List<Crash> = emptyList(),
        val log: String = "",
    )

    const val MASK = "〈已遮掉〉"

    /** 一筆當機紀錄最多放這麼長（系統的當機紀錄可以到幾 MB，分享不出去）。 */
    const val CRASH_MAX_CHARS = 20_000

    /** 最多放幾筆當機紀錄（新的在前）。 */
    const val CRASH_MAX = 10

    /** 短於這個長度的金鑰不逐字遮：「1」「ab」這種值會把整份文字遮得亂七八糟，也不是真的金鑰。 */
    private const val SECRET_MIN = 4

    /** 整份診斷資料的文字。 */
    fun build(input: Input): String {
        val s = input.settings
        val text = buildString {
            append(input.appName).append(" 診斷資料\n")
            append("匯出時間：").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(input.at))).append('\n')
            append("專業模式：").append(yesNo(s.proMode)).append('\n')
            append("紀錄檔包含原文和譯文：")
                .append(if (s.proMode && s.logText) "是（下面的紀錄檔裡有看過、聽過的內容）" else "否（只記長度）").append('\n')
            append("這份資料不含 API 金鑰。\n")

            section("手機")
            input.device.forEach { (k, v) -> append(k).append("：").append(v).append('\n') }

            section("App")
            input.app.forEach { (k, v) -> append(k).append("：").append(v).append('\n') }

            section("設定")
            settingsLines(s).forEach { append(it).append('\n') }
            input.extra.forEach { (k, v) -> append(k).append("：").append(v).append('\n') }

            section("模型")
            append("組合：").append(s.pack.label).append('\n')
            append("已下載：").append(if (input.installed.isEmpty()) "沒有\n" else "\n")
            input.installed.forEach { append("  ").append(it).append('\n') }
            if (input.inUse.isNotEmpty()) {
                append("各功能現在用的：\n")
                input.inUse.forEach { append("  ").append(it).append('\n') }
            }

            section("NPU 檢測")
            append("結果：").append(s.npuCheck.label).append('\n')
            append("開關：").append(if (s.npuEnabled) "開" else "關").append('\n')
            append("供電：影片 ").append(s.npuPower(video = true, warm = false).label).append("・即時翻譯 ").append((if (s.npuPowerAuto) "自動" else s.npuPower(video = false, warm = false).label)).append('\n')
            if (s.npuCheck != NpuCheckState.NONE) {
                append("看圖（相機、螢幕）：").append(if (s.npuVisionOk) "可以用 NPU" else "沒過，用 CPU").append('\n')
                append("聽聲音（翻譯頁、字幕、影片）：").append(if (s.npuSpeechOk) "可以用 NPU" else "沒過，用 CPU").append('\n')
            }
            input.npuNotes.forEach { append(it).append('\n') }
            if (s.npuCheckReport.isNotBlank()) {
                // 存的是 JSON；讀得出來就換成給人看的全文
                val report = tw.jptranslator.engine.npu.NpuCheckReport.decode(s.npuCheckReport)?.text(input.appName) ?: s.npuCheckReport
                append("檢測的原始結果：\n").append(report.trim()).append('\n')
            }

            section("最近一次測速")
            append(input.speedTest?.trim()?.ifBlank { null } ?: "這次開 App 還沒有測過").append('\n')

            section("最近一次自我測試")
            append(input.selfTest?.trim()?.ifBlank { null } ?: "還沒有測過").append('\n')

            val crashes = input.crashes.take(CRASH_MAX)
            section(if (input.crashes.isEmpty()) "當機紀錄" else "當機紀錄（${input.crashes.size} 筆" + (if (input.crashes.size > crashes.size) "，列出最近 ${crashes.size} 筆" else "") + "）")
            if (crashes.isEmpty()) append("沒有\n")
            crashes.forEach { c ->
                append("【").append(c.title).append("】\n")
                append(if (c.text.length > CRASH_MAX_CHARS) c.text.take(CRASH_MAX_CHARS) + "\n…（太長，以下省略）" else c.text.trimEnd()).append("\n\n")
            }

            section("紀錄檔")
            append(input.log.ifBlank { "沒有紀錄\n" })
        }
        return scrub(text, secretsOf(s))
    }

    private fun StringBuilder.section(title: String) {
        append("\n── ").append(title).append(" ──\n")
    }

    private fun yesNo(b: Boolean) = if (b) "是" else "否"

    /**
     * 所有設定，一行一項「名稱=值」（名稱是程式裡的欄位名，給開發者對照用）。
     * 欄位直接從 [Settings] 取，之後加了新的設定會自動出現；名稱像金鑰的欄位只寫有沒有填。
     */
    fun settingsLines(s: Settings): List<String> {
        // 金鑰先整個拿掉再轉成文字：就算下面認欄位名稱的規則漏了，值也已經不在裡面
        val safe = s.copy(cloudKeys = emptyMap(), cloudAsrApiKey = "", npuCheckReport = "")
        return fields(safe.toString()).map { (name, value) ->
            val shown = when {
                name == "cloudKeys" -> s.cloudKeys.filterValues { it.isNotBlank() }.keys
                    .joinToString("、") { it.shortName }.let { if (it.isEmpty()) "沒填" else "已填：$it（內容不匯出）" }
                name == "cloudAsrApiKey" -> if (s.cloudAsrApiKey.isBlank()) "沒填" else "已填（內容不匯出）"
                looksSecret(name) -> "（不匯出）"
                name == "npuCheckReport" -> if (s.npuCheckReport.isBlank()) "（沒有）" else "（見下面「NPU 檢測」）"
                else -> value
            }
            "$name=$shown"
        }
    }

    /** 欄位名稱看起來像金鑰、密碼。 */
    fun looksSecret(name: String): Boolean = SECRET_NAME.containsMatchIn(name)

    /** 設定裡所有的金鑰（要從整份文字裡遮掉的值）。 */
    fun secretsOf(s: Settings): List<String> =
        (s.cloudKeys.values + s.cloudAsrApiKey + s.cloudAsrKey).map { it.trim() }.filter { it.length >= SECRET_MIN }.distinct()

    /**
     * 把 [text] 裡的金鑰遮掉：[secrets] 逐字比對，再加上幾種常見的金鑰樣子
     * （`sk-…`、`AIza…`、`Bearer …`、`api_key=…`、網址裡的 `?key=…`），不在設定裡的金鑰（例如換掉之前的那一把）也遮得到。
     */
    fun scrub(text: String, secrets: List<String>): String {
        var out = text
        // 長的先換：一把金鑰是另一把的開頭時，才不會只遮掉前半段
        for (secret in secrets.sortedByDescending { it.length }) {
            if (secret.length >= SECRET_MIN) out = out.replace(secret, MASK)
        }
        out = NAMED_VALUE.replace(out) { m -> m.groupValues[1] + MASK }
        out = BEARER.replace(out) { m -> m.groupValues[1] + MASK }
        out = KEY_SHAPED.replace(out, MASK)
        return out
    }

    /**
     * 把 data class 的 toString（`Settings(a=1, b={X=1, Y=2}, c=)`）拆成一個一個欄位。
     * 欄位之間是「, 名稱=」；值裡面的括號（Map、Set、List）裡的逗號不算。
     */
    internal fun fields(text: String): List<Pair<String, String>> {
        val body = text.substringAfter('(', "").removeSuffix(")")
        if (body.isEmpty()) return emptyList()
        val starts = ArrayList<Int>()
        starts += 0
        var depth = 0
        var i = 0
        while (i < body.length) {
            when (body[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth > 0) depth--
                ',' -> if (depth == 0 && FIELD_START.matchesAt(body, i)) starts += i + 2
            }
            i++
        }
        return starts.mapIndexed { n, start ->
            val end = if (n + 1 < starts.size) starts[n + 1] - 2 else body.length
            val part = body.substring(start, end)
            part.substringBefore('=') to part.substringAfter('=', "")
        }
    }

    private val FIELD_START = Regex(", [A-Za-z_][A-Za-z0-9_]*=")
    private val SECRET_NAME = Regex("key|token|secret|passw|credential", RegexOption.IGNORE_CASE)

    /**
     * `api_key=…`、`"apiKey": "…"`、`x-api-key: …`、`?key=…`：留名稱，遮掉值。
     * 後面是「已填」「沒填」的不動：那是 [settingsLines] 自己寫的，不是金鑰。
     */
    private val NAMED_VALUE = Regex(
        """((?:api[_-]?key|x-api-key|x-goog-api-key|access[_-]?token|client[_-]?secret|password|[?&]key)["']?\s*[=:]\s*["']?)(?!已填|沒填)[^\s"',&)\]}]+""",
        RegexOption.IGNORE_CASE,
    )
    private val BEARER = Regex("""(Bearer\s+)[A-Za-z0-9._~+/=-]{8,}""", RegexOption.IGNORE_CASE)

    /** 各家金鑰固定的開頭：OpenAI／Anthropic／OpenRouter 的 sk-、Google 的 AIza、Groq 的 gsk_、xAI 的 xai-。 */
    private val KEY_SHAPED = Regex("""\b(?:sk-|gsk_|xai-|AIza)[A-Za-z0-9_-]{12,}""")
}
