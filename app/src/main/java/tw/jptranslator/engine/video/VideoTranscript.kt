package tw.jptranslator.engine.video

import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 一個工作到目前為止的所有字幕（翻好的、還沒翻的），給「看全部內容」用；處理中、暫停、失敗、完成都讀得到。
 *
 * 處理中會一直重讀，所以記住讀到哪裡，每次只讀新加的幾行：長片有上千句，每秒整個重讀一次只會讓手機更熱。
 * 不是執行緒安全的，同一個物件不要同時呼叫。
 */
class VideoTranscript(private val dir: File, private val verbatim: () -> Boolean = { false }) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private inner class Tail(name: String, val onLine: (String) -> Boolean, val onReset: () -> Unit) {
        private val file = File(dir, name)
        private var offset = 0L

        /** 讀新的幾行；有變化時回傳 true。 */
        fun read(): Boolean {
            val length = file.length()
            var changed = false
            if (length < offset) {
                // 檔案被清掉重來了（重新辨識）
                offset = 0
                onReset()
                changed = true
            }
            if (length == offset) return changed
            val bytes = RandomAccessFile(file, "r").use { f ->
                f.seek(offset)
                ByteArray((length - offset).toInt()).also { f.readFully(it) }
            }
            // 每筆前面有換行、後面沒有：最後一筆可能還沒寫完，讀不懂就留到下次
            var start = 0
            while (start < bytes.size) {
                var end = start
                while (end < bytes.size && bytes[end] != NEWLINE) end++
                val line = String(bytes, start, end - start, Charsets.UTF_8)
                val ok = line.isBlank() || onLine(line)
                if (!ok && end == bytes.size) break
                if (ok && line.isNotBlank()) changed = true
                start = minOf(end + 1, bytes.size)
            }
            offset += start
            return changed
        }
    }

    private val segments = ArrayList<RecognizedSegment>()
    private val lines = HashMap<Int, TranslatedLine>()

    private val segmentTail = Tail(
        "segments.jsonl",
        { l -> runCatching { json.decodeFromString<RecognizedSegment>(l) }.onSuccess { segments += it }.isSuccess },
        { segments.clear() },
    )
    private val lineTail = Tail(
        "translations.jsonl",
        { l -> runCatching { json.decodeFromString<TranslatedLine>(l) }.onSuccess { lines[it.index] = it }.isSuccess },
        { lines.clear() },
    )

    private var cues: List<SubtitleCue> = emptyList()

    /** 到目前為止的所有字幕。 */
    fun read(): List<SubtitleCue> {
        val a = runCatching { segmentTail.read() }.getOrDefault(false)
        val b = runCatching { lineTail.read() }.getOrDefault(false)
        if (a || b) {
            cues = CueBuilder.build(segments, verbatim()).map { cue ->
                val line = lines[cue.index]?.takeIf { it.source == cue.source } ?: return@map cue
                if (line.ok && line.translation.isNotBlank()) cue.copy(translation = line.translation) else cue.copy(failed = true)
            }
        }
        return cues
    }

    companion object {
        private const val NEWLINE = '\n'.code.toByte()

        /**
         * 自動跟著看時，要讓哪一句在畫面最下面：通常是最新辨識到的；
         * 但翻譯落後很多時（例如辨識完才開始翻）跟著翻譯走，下面多露出幾句還沒翻的。
         */
        fun followIndex(cues: List<SubtitleCue>): Int {
            val done = cues.indexOfLast { it.translation.isNotBlank() || it.failed }
            return if (cues.size - 1 - done <= MAX_BEHIND || done < 0) cues.lastIndex else done + SHOW_AHEAD
        }

        private const val MAX_BEHIND = 12
        private const val SHOW_AHEAD = 3
    }
}
