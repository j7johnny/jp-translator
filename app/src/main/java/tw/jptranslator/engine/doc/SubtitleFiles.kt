package tw.jptranslator.engine.doc

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 讀別人做好的字幕檔（.srt、.vtt、.ass、.ssa），以及猜文字檔的編碼。 */
object SubtitleFiles {
    class Line(val startMs: Long, val endMs: Long, val text: String)

    private val EXTENSIONS = setOf("srt", "vtt", "ass", "ssa")

    /** 認得的副檔名：srt、vtt、ass、ssa。 */
    fun supports(fileName: String): Boolean = extension(fileName) in EXTENSIONS

    private fun extension(fileName: String): String {
        val name = fileName.substringAfterLast('/').trim().lowercase()
        return if ('.' in name) name.substringAfterLast('.') else ""
    }

    // ---------- 編碼 ----------

    /**
     * 位元組轉文字：看 BOM（UTF-8／UTF-16），不然先試 UTF-8，不合法再猜 Shift_JIS／Big5／GBK（日文、中文字幕和小說常見）。txt 也用這個。
     * 猜不出來也不會丟例外：照 UTF-8 讀，讀不懂的位元組變成「�」。
     */
    fun decode(bytes: ByteArray): String {
        val n = bytes.size
        fun at(i: Int) = bytes[i].toInt() and 0xFF
        if (n >= 3 && at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF) return String(bytes, 3, n - 3, Charsets.UTF_8)
        if (n >= 2 && at(0) == 0xFF && at(1) == 0xFE) return String(bytes, 2, n - 2, Charsets.UTF_16LE)
        if (n >= 2 && at(0) == 0xFE && at(1) == 0xFF) return String(bytes, 2, n - 2, Charsets.UTF_16BE)
        utf16WithoutBom(bytes)?.let { return String(bytes, it) }
        strict(bytes, Charsets.UTF_8)?.let { return it }
        // 幾乎都是合法的 UTF-8、只壞了一兩個位元組（檔案被截斷、接錯）：還是當 UTF-8
        if (mostlyUtf8(bytes)) return String(bytes, Charsets.UTF_8)
        val candidates = guessLegacy(bytes).mapNotNull { charsetOrNull(it) }
        for (charset in candidates) strict(bytes, charset)?.let { return it }
        // 都解不乾淨：高位元組很少的多半是西歐語系的文字，不然就用最像的那一種硬讀（讀不懂的變成「�」）
        val high = bytes.count { it < 0 }
        if (high * 20 < n) charsetOrNull("windows-1252")?.let { return String(bytes, it) }
        return String(bytes, candidates.firstOrNull() ?: Charsets.UTF_8)
    }

    private fun charsetOrNull(name: String): Charset? = try {
        Charset.forName(name)
    } catch (e: Exception) {
        null
    }

    private fun strict(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        null
    }

    /** 沒有 BOM 的 UTF-16：英數字、換行的高位元組是 0，所以 0 會整齊地落在單數或雙數的位置。 */
    private fun utf16WithoutBom(bytes: ByteArray): Charset? {
        val n = minOf(bytes.size, 4096) and 1.inv()
        if (n < 8) return null
        var even = 0
        var odd = 0
        for (i in 0 until n) if (bytes[i].toInt() == 0) { if (i % 2 == 0) even++ else odd++ }
        val pairs = n / 2
        return when {
            odd * 10 >= pairs && even * 20 <= odd -> Charsets.UTF_16LE
            even * 10 >= pairs && odd * 20 <= even -> Charsets.UTF_16BE
            else -> null
        }
    }

    private fun mostlyUtf8(bytes: ByteArray): Boolean {
        var good = 0
        var bad = 0
        var i = 0
        val n = bytes.size
        while (i < n) {
            val b = bytes[i].toInt() and 0xFF
            val len = when {
                b < 0x80 -> { i++; continue }
                b in 0xC2..0xDF -> 2
                b in 0xE0..0xEF -> 3
                b in 0xF0..0xF4 -> 4
                else -> 0
            }
            var ok = len > 0 && i + len <= n
            if (ok) for (k in 1 until len) if ((bytes[i + k].toInt() and 0xC0) != 0x80) ok = false
            if (ok) { good++; i += len } else { bad++; i++ }
        }
        return good >= 20 && (bad <= 4 || bad * 50 <= good)
    }

    /**
     * 不是 UTF-8 時依可能性排出要試的編碼。
     * 這幾種編碼的位元組範圍大多互相重疊，「能不能解開」分不出來，要看解出來像不像話：
     * - Shift_JIS：日文一定有假名；Big5／GBK 的字拿 Shift_JIS 去解會變成一堆半形片假名。
     * - Big5 的第二個位元組有一半落在 0x40–0x7E，GBK（GB2312 的字）和 EUC-JP 的一律 ≥ 0xA1。
     * - GB2312 和 EUC-JP 的結構一樣，但中文裡幾乎沒有假名。
     */
    private fun guessLegacy(bytes: ByteArray): List<String> {
        val sjis = charsetOrNull("windows-31j") ?: charsetOrNull("Shift_JIS")
        if (sjis != null) {
            val text = strict(bytes, sjis)
            if (text != null) {
                var kana = 0
                var halfKana = 0
                var wide = 0
                for (c in text) {
                    if (c.code < 0x80) continue
                    wide++
                    if (c in '\u3041'..'\u30FF') kana++ else if (c in '\uFF61'..'\uFF9F') halfKana++
                }
                if (wide > 0 && halfKana * 4 < wide && (kana * 20 >= wide || halfKana == 0)) return listOf(sjis.name())
            }
        }
        // 雙位元組一組一組掃（Big5、GBK、EUC-JP 都是「高位元組＋一個位元組」）
        var pairs = 0
        var lowTrail = 0
        var kana = 0
        var i = 0
        val n = bytes.size
        while (i < n) {
            val b = bytes[i].toInt() and 0xFF
            if (b < 0x80 || i + 1 >= n) { i++; continue }
            val t = bytes[i + 1].toInt() and 0xFF
            pairs++
            if (t < 0xA1) lowTrail++ else if (b == 0xA4 || b == 0xA5) kana++
            i += 2
        }
        return when {
            lowTrail * 10 >= pairs -> listOf("Big5", "GBK")
            kana * 12 >= pairs -> listOf("EUC-JP", "GBK")
            else -> listOf("GBK", "Big5")
        }
    }

    // ---------- 解析 ----------

    /**
     * 解析字幕檔，依開始時間排序。一筆字幕有好幾行就用 "\n" 接起來（去掉 <i>、{\an8} 這類標記和 ASS 的 \N → 換行）。
     * 格式看不懂、一句都沒有 → 丟 [DocException]。
     */
    fun parse(fileName: String, text: String): List<Line> = guarded("這個字幕檔的格式看不懂。") {
        val body = text.removePrefix("\uFEFF")
        val lines = body.split("\r\n", "\n", "\r")
        // 副檔名有時候是亂取的（.srt 裡面其實是 ASS），所以內容明顯是另一種格式時以內容為準
        val looksAss = lines.any { it.trimStart().startsWith("Dialogue:", ignoreCase = true) } &&
            lines.any { it.trim().equals("[Events]", ignoreCase = true) }
        val parsed = when {
            looksAss -> parseAss(lines)
            extension(fileName) in setOf("ass", "ssa") -> parseAss(lines)
            else -> parseCues(lines)
        }
        if (parsed.isEmpty()) {
            throw DocException(if (body.isBlank()) "這個字幕檔是空的。" else "這個字幕檔裡找不到字幕，可能不是支援的格式（SRT、VTT、ASS）。")
        }
        // 檔案裡的順序不一定照時間（ASS 尤其常見）；開始時間一樣的維持原本的先後
        parsed.sortedBy { it.startMs }
    }

    /** `00:01:02,345`、`00:01:02.345`、`01:02.345`（VTT 可以省略小時）。 */
    private const val TIME = """(?:(\d+):)?(\d{1,2}):(\d{1,2})[,.](\d{1,3})"""
    private val TIMING = Regex("""^\s*$TIME\s*-+>\s*$TIME.*$""")
    private val NUMBER_ONLY = Regex("""\d+""")

    private fun millis(h: String, m: String, s: String, fraction: String): Long {
        val ms = fraction.padEnd(3, '0').take(3).toLong()
        return ((h.toLongOrNull() ?: 0) * 3600 + m.toLong() * 60 + s.toLong()) * 1000 + ms
    }

    /** VTT 裡不是字幕的區塊（註解、樣式），到下一個空行為止。 */
    private val VTT_BLOCK = Regex("""^(NOTE|STYLE|REGION)(\s.*)?$""")

    /** SRT 和 VTT：一行時間、後面幾行文字、空行隔開。序號、VTT 的檔頭都不是時間行，自然會被略過。 */
    private fun parseCues(lines: List<String>): List<Line> {
        val out = ArrayList<Line>()
        var start = 0L
        var end = 0L
        var open = false
        var skipping = false
        val text = ArrayList<String>()
        fun flush(beforeTiming: Boolean) {
            if (!open) return
            // 兩句之間漏了空行：前一句最後那行數字其實是下一句的序號
            if (beforeTiming && text.size >= 2 && NUMBER_ONLY.matches(text.last().trim())) text.removeAt(text.size - 1)
            val joined = cleanLines(text.joinToString("\n") { cleanMarkup(it) })
            if (joined.isNotEmpty()) out += Line(start, maxOf(end, start + 1), joined)
            text.clear()
            open = false
        }
        for (raw in lines) {
            if (skipping) {
                if (raw.isBlank()) skipping = false
                continue
            }
            if (!open && VTT_BLOCK.matches(raw.trimEnd())) {
                skipping = true
                continue
            }
            val m = TIMING.matchEntire(raw)
            if (m != null) {
                flush(beforeTiming = true)
                val g = m.groupValues
                start = millis(g[1], g[2], g[3], g[4])
                end = millis(g[5], g[6], g[7], g[8])
                open = true
            } else if (raw.isBlank()) {
                flush(beforeTiming = false)
            } else if (open) {
                text += raw
            }
        }
        flush(beforeTiming = false)
        return out
    }

    private val RUBY_READING = Regex("""<rt\b[^>]*>.*?</rt>|<rp\b[^>]*>.*?</rp>""", RegexOption.IGNORE_CASE)

    /** `<i>`、`</font>`、`<v 說話的人>`、`<c.yellow>`、VTT 逐字時間 `<00:00:01.000>`；「1 < 2」這種不是標記的不動。 */
    private val TAG = Regex("""</?[A-Za-z][^<>]*>|<\d+:\d[\d:.]*>""")

    /** SRT 裡借用 ASS 的寫法：`{\an8}`、`{\pos(10,20)}`。 */
    private val BRACE_OVERRIDE = Regex("""\{\\[^{}]*\}""")
    private val ENTITY = Regex("""&(amp|lt|gt|nbsp|quot|apos|lrm|rlm|#\d{1,7}|#[xX][0-9A-Fa-f]{1,6});""")

    private fun cleanMarkup(line: String): String {
        var t = RUBY_READING.replace(line, "")
        t = TAG.replace(t, "")
        t = BRACE_OVERRIDE.replace(t, "")
        if ('&' in t) {
            t = ENTITY.replace(t) { m ->
                when (val name = m.groupValues[1]) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "nbsp" -> " "
                    "quot" -> "\""
                    "apos" -> "'"
                    "lrm", "rlm" -> ""
                    else -> {
                        val code = if (name[1] == 'x' || name[1] == 'X') name.substring(2).toIntOrNull(16) else name.substring(1).toIntOrNull()
                        if (code != null && Character.isValidCodePoint(code) && code >= 0x20) String(Character.toChars(code)) else ""
                    }
                }
            }
        }
        return t
    }

    /** 每行去頭尾空白、拿掉空行。 */
    private fun cleanLines(text: String): String =
        text.split('\n').map { it.replace('\u00A0', ' ').trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    // ---------- ASS／SSA ----------

    private val ASS_TIME = Regex("""\s*(\d+):(\d{1,2}):(\d{1,2})[.:,](\d{1,3})\s*""")
    private val ASS_BLOCK = Regex("""\{[^{}]*\}""")

    /** `{\p1}` 之後到 `{\p0}` 是向量繪圖的指令（畫框、畫底色），不是台詞。 */
    private val ASS_DRAWING_ON = Regex("""\\p[1-9]""")
    private val ASS_DRAWING_OFF = Regex("""\\p0""")

    private fun parseAss(lines: List<String>): List<Line> {
        val out = ArrayList<Line>()
        // 沒寫 Format 時用標準的欄位順序（ASS 和 SSA 的 Start、End、Text 位置一樣）
        var fields = 10
        var startAt = 1
        var endAt = 2
        var textAt = 9
        var inEvents = true // 有些檔案沒有 [Events]，直接就是 Dialogue
        val seen = HashSet<String>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                inEvents = line.equals("[Events]", ignoreCase = true)
                continue
            }
            if (!inEvents) continue
            if (line.startsWith("Format:", ignoreCase = true)) {
                val names = line.substringAfter(':').split(',').map { it.trim().lowercase() }
                val s = names.indexOf("start")
                val e = names.indexOf("end")
                val t = names.indexOf("text")
                // Text 一定要是最後一欄，台詞裡的逗號才不會被切開
                if (s >= 0 && e >= 0 && t == names.size - 1) {
                    fields = names.size
                    startAt = s
                    endAt = e
                    textAt = t
                }
                continue
            }
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val parts = line.substringAfter(':').split(",", limit = fields)
            if (parts.size < fields) continue
            val start = assMillis(parts[startAt]) ?: continue
            val end = assMillis(parts[endAt]) ?: continue
            val text = cleanAss(parts[textAt])
            if (text.isEmpty()) continue
            // 同一句疊好幾層做描邊、陰影的特效字幕，只留一筆
            if (!seen.add("$start|$end|$text")) continue
            out += Line(start, maxOf(end, start + 1), text)
        }
        return out
    }

    private fun assMillis(field: String): Long? {
        val g = ASS_TIME.matchEntire(field)?.groupValues ?: return null
        return millis(g[1], g[2], g[3], g[4])
    }

    private fun cleanAss(raw: String): String {
        val sb = StringBuilder(raw.length)
        var drawing = false
        var from = 0
        for (m in ASS_BLOCK.findAll(raw)) {
            if (!drawing) sb.append(raw, from, m.range.first)
            // 同一個 {} 裡先開後關、先關後開都有可能，以最後出現的為準
            val on = ASS_DRAWING_ON.findAll(m.value).lastOrNull()?.range?.first ?: -1
            val off = ASS_DRAWING_OFF.findAll(m.value).lastOrNull()?.range?.first ?: -1
            if (on >= 0 || off >= 0) drawing = on > off
            from = m.range.last + 1
        }
        if (!drawing) sb.append(raw, from, raw.length)
        val text = sb.toString().replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
        return cleanLines(text)
    }
}
