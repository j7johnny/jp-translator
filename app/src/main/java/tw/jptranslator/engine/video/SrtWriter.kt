package tw.jptranslator.engine.video

import kotlinx.serialization.Serializable

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 字幕檔的輸出方式。 */
@Serializable
enum class SrtMode(val label: String, val description: String) {
    ZH_ONLY("只有中文", "一個字幕檔，只有中文譯文"),
    BILINGUAL("中日對照", "一個字幕檔，每句上面是中文、下面是原文"),
    TWO_FILES("中文、原文各一個檔", "兩個字幕檔：中文（.zh-TW.srt）與原文（.ja.srt），可在播放器裡切換"),
}

/** 一個字幕檔裡放的內容。 */
@Serializable
enum class SubtitleKind(val label: String) {
    ZH("中文"),
    BILINGUAL("中日對照"),
    SOURCE("原文"),
}

/** 產生好的一個字幕檔（還沒寫到磁碟）。 */
data class SrtFile(val kind: SubtitleKind, val fileName: String, val content: String)

/** 產生 SubRip（.srt）字幕檔的內容。 */
object SrtWriter {
    /** SubRip 原本是 Windows 的格式，換行用 CRLF 相容性最好。 */
    private const val EOL = "\r\n"

    /** 毫秒 → `HH:MM:SS,mmm`（負數當成 0；超過 99 小時就多一位數）。 */
    fun timestamp(ms: Long): String {
        val t = if (ms < 0) 0 else ms
        val h = t / 3_600_000
        val m = t / 60_000 % 60
        val s = t / 1000 % 60
        val milli = t % 1000
        return pad(h, 2) + ":" + pad(m, 2) + ":" + pad(s, 2) + "," + pad(milli, 3)
    }

    // 不用 String.format：有些語系會把數字印成非阿拉伯數字
    private fun pad(v: Long, width: Int): String = v.toString().padStart(width, '0')

    /**
     * 字幕檔的文字內容（UTF-8 字串，不含 BOM）。
     * 沒有文字的字幕會略過，序號一律從 1 重新連續編號。
     */
    fun render(cues: List<SubtitleCue>, kind: SubtitleKind): String {
        val sb = StringBuilder(cues.size * 64)
        var number = 0
        for (cue in cues) {
            val text = when (kind) {
                SubtitleKind.ZH -> oneBlock(cue.display)
                SubtitleKind.SOURCE -> oneBlock(cue.source)
                SubtitleKind.BILINGUAL -> {
                    val zh = oneBlock(cue.translation)
                    val src = oneBlock(cue.source)
                    // 原文本來就是中文、或沒有譯文時，不要同一句印兩次
                    if (zh.isEmpty() || zh == src) src else zh + EOL + src
                }
            }
            if (text.isEmpty()) continue
            number++
            val start = maxOf(0L, cue.startMs)
            val end = maxOf(cue.endMs, start + 1)
            sb.append(number).append(EOL)
            sb.append(timestamp(start)).append(" --> ").append(timestamp(end)).append(EOL)
            sb.append(text).append(EOL).append(EOL)
        }
        return sb.toString()
    }

    /** 字幕文字裡不能有空行（空行是字幕之間的分隔）。 */
    private fun oneBlock(text: String): String =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(EOL)

    /**
     * 依輸出方式產生要存的字幕檔。
     * @param baseName 影片檔名去掉副檔名（見 [SubtitlePaths.baseName]）
     * @param sourceLangCode 原文的語言代碼（Lang.code），兩個檔的模式用來命名原文字幕檔
     */
    fun files(baseName: String, cues: List<SubtitleCue>, mode: SrtMode, sourceLangCode: String = "ja"): List<SrtFile> =
        SubtitlePaths.fileNames(baseName, mode, sourceLangCode).map { (kind, name) ->
            SrtFile(kind, name, render(cues, kind))
        }
}

/**
 * 影片在共用儲存空間裡的位置。
 * @param volume `primary`（內部儲存空間）或記憶卡的代號（小寫，例如 `1234-abcd`）
 * @param relativeDir 相對於儲存空間根目錄的資料夾，結尾有 `/`（例如 `Movies/動畫/`）；在根目錄時是空字串
 */
data class VideoLocation(val volume: String, val relativeDir: String, val fileName: String) {
    val isPrimary: Boolean get() = volume == SubtitlePaths.PRIMARY
}

/** 字幕檔的檔名，以及從檔案選擇器的 Uri 推出影片所在資料夾。 */
object SubtitlePaths {
    const val PRIMARY = "primary"

    /** 沒辦法存在影片旁邊時改存這裡。 */
    const val FALLBACK_DIR = "Download/旅日翻譯字幕/"

    const val MIME_SRT = "application/x-subrip"

    private val EXTENSION = Regex("""\.[A-Za-z0-9]{1,5}$""")
    private val ILLEGAL = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F]""")
    private val SD_CARD = Regex("""[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}""")

    /** 檔名（含副檔名）最長 255 位元組；留位置給最長的字尾 `.zh-TW.srt`。 */
    private const val MAX_BASE_BYTES = 240

    /**
     * 影片檔名去掉副檔名，並換掉檔名不能用的字元。
     * 播放器是靠「和影片同名的 .srt」自動載入字幕，所以除了非法字元以外盡量不改。
     */
    fun baseName(displayName: String): String {
        val name = displayName.substringAfterLast('/').trim()
        val stem = if (name.length > 1 && name.indexOf('.', 1) > 0) EXTENSION.replace(name, "") else name
        return sanitize(stem)
    }

    internal fun sanitize(name: String): String {
        var s = ILLEGAL.replace(name, "_").trim().trimEnd('.').trim()
        if (s.isEmpty()) return "字幕"
        // 太長的檔名從後面截短（以 UTF-8 位元組計，不切斷一個字）
        if (s.toByteArray(Charsets.UTF_8).size > MAX_BASE_BYTES) {
            val sb = StringBuilder()
            var bytes = 0
            var i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                val size = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
                if (bytes + size > MAX_BASE_BYTES) break
                sb.appendCodePoint(cp)
                bytes += size
                i += Character.charCount(cp)
            }
            s = sb.toString().trim()
        }
        return s
    }

    /**
     * 各種輸出方式的檔名：
     * - 只有中文、中日對照：`<影片檔名>.srt`（播放器會自動載入）
     * - 兩個檔：`<影片檔名>.zh-TW.srt` 與 `<影片檔名>.<原文語言>.srt`
     */
    fun fileNames(baseName: String, mode: SrtMode, sourceLangCode: String = "ja"): List<Pair<SubtitleKind, String>> =
        when (mode) {
            SrtMode.ZH_ONLY -> listOf(SubtitleKind.ZH to "$baseName.srt")
            SrtMode.BILINGUAL -> listOf(SubtitleKind.BILINGUAL to "$baseName.srt")
            SrtMode.TWO_FILES -> listOf(
                SubtitleKind.ZH to "$baseName.zh-TW.srt",
                SubtitleKind.SOURCE to "$baseName.${sourceLangCode.ifBlank { "ja" }}.srt",
            )
        }

    /**
     * 「檔案」App（com.android.externalstorage.documents）的文件代號，
     * 例如 `primary:Movies/動畫/第1話.mp4`、`1234-ABCD:Movies/a.mkv`、`home:a.mp4`（文件資料夾）。
     */
    fun fromExternalStorageDocumentId(documentId: String): VideoLocation? {
        val colon = documentId.indexOf(':')
        if (colon <= 0) return null
        val root = documentId.substring(0, colon)
        val path = documentId.substring(colon + 1).trim('/')
        if (path.isEmpty() || path.split('/').any { it == ".." }) return null
        val name = path.substringAfterLast('/')
        val dir = if ('/' in path) path.substringBeforeLast('/') + "/" else ""
        return when {
            root.equals(PRIMARY, ignoreCase = true) -> VideoLocation(PRIMARY, dir, name)
            root.equals("home", ignoreCase = true) -> VideoLocation(PRIMARY, "Documents/$dir", name)
            SD_CARD.matches(root) -> VideoLocation(root.lowercase(), dir, name)
            else -> null
        }
    }

    /** 檔案的完整路徑，例如 `/storage/emulated/0/Movies/a.mp4`、`/storage/1234-ABCD/Movies/a.mp4`。 */
    fun fromFilePath(filePath: String): VideoLocation? {
        val parts = filePath.split('/').filter { it.isNotEmpty() }
        if (parts.any { it == ".." }) return null
        val (volume, rest) = when {
            parts.size >= 3 && parts[0] == "storage" && parts[1] == "emulated" && parts[2].all(Char::isDigit) ->
                PRIMARY to parts.drop(3)
            parts.size >= 3 && parts[0] == "storage" && parts[1] == "self" && parts[2] == "primary" ->
                PRIMARY to parts.drop(3)
            parts.isNotEmpty() && parts[0] == "sdcard" -> PRIMARY to parts.drop(1)
            parts.size >= 2 && parts[0] == "mnt" && parts[1] == "sdcard" -> PRIMARY to parts.drop(2)
            parts.size >= 2 && parts[0] == "storage" && SD_CARD.matches(parts[1]) ->
                parts[1].lowercase() to parts.drop(2)
            else -> return null
        }
        if (rest.isEmpty()) return null
        val dir = if (rest.size > 1) rest.dropLast(1).joinToString("/") + "/" else ""
        return VideoLocation(volume, dir, rest.last())
    }

    /** 「下載」文件供應者的代號：`raw:/storage/emulated/0/Download/a.mp4` 才看得出路徑。 */
    fun fromDownloadsDocumentId(documentId: String): VideoLocation? =
        if (documentId.startsWith("raw:")) fromFilePath(documentId.removePrefix("raw:")) else null

    /** MediaStore 的 RELATIVE_PATH 一律以 `/` 結尾、開頭沒有 `/`。 */
    fun normalizeDir(relativeDir: String): String {
        val trimmed = relativeDir.trim().trim('/')
        return if (trimmed.isEmpty()) "" else "$trimmed/"
    }

    /** 給使用者看的位置，例如「內部儲存空間/Movies/動畫/第1話.srt」。 */
    fun describe(volume: String, relativeDir: String, fileName: String): String {
        val root = if (volume == PRIMARY) "內部儲存空間" else "記憶卡（${volume.uppercase()}）"
        return "$root/${normalizeDir(relativeDir)}$fileName"
    }
}
