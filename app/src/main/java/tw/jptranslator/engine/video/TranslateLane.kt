package tw.jptranslator.engine.video

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.translate.Translation
import java.util.concurrent.ConcurrentHashMap

/** 字幕怎麼翻（實際上是 TranslationService；測試時換成假的）。 */
interface CueTranslator {
    /** 幾句一起翻；不能一起翻或句數對不上時是 null。 */
    suspend fun lines(texts: List<String>, context: List<ContextLine>): List<Translation>?

    suspend fun one(text: String, from: Lang, context: List<ContextLine>): Translation

    /** 剛才那次翻譯是不是不佔 CPU（在 NPU 或雲端），可以和辨識同時進行。 */
    fun offCpu(t: Translation): Boolean
}

/**
 * 一個工作的翻譯。辨識時（[run] 的 complete = false）翻已經湊滿一組的，辨識完再翻剩下的。
 * [run] 同一時間只會有一個在跑；[show]、[publish] 可以從辨識那邊呼叫。
 */
class TranslateLane(
    private val id: String,
    private val store: VideoJobStore,
    saved: Map<Int, TranslatedLine>,
    private val translator: CueTranslator,
    private val alive: () -> Unit = {},
    /** 每翻完一組就呼叫，參數是花了幾毫秒；在裡面等多久，翻譯就停多久（降溫用）。 */
    private val pace: suspend (workMs: Long) -> Unit = {},
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    /** 翻成什麼語言；本來就是這個語言的句子不用翻。 */
    private val to: Lang = Lang.ZH,
    /** 自己挑的那一份：每一句要記是誰翻的（見 [TranslatedLine.by]）；其他的是 null。 */
    private val by: () -> String? = { null },
) {
    private val lines = ConcurrentHashMap(saved)

    /** 到目前為止的字幕，翻好的已經填上譯文。 */
    @Volatile
    var cues: List<SubtitleCue> = emptyList()
        private set

    private var consecutiveFailures = 0
    private var lastError = "翻譯失敗"

    /** 辨識時發現翻譯改用 CPU 了：不要再和辨識搶，剩下的等辨識完再翻。 */
    private var stepAside = false

    @Synchronized
    fun show(latest: List<SubtitleCue>) {
        cues = latest.map(::filled)
    }

    /** 翻好了幾句：重新填一次。要在鎖裡面讀 [cues]，不然會蓋掉同時剛辨識出來的新句子。 */
    @Synchronized
    private fun refill() {
        cues = cues.map(::filled)
    }

    /** 填上存好的譯文；原文對不上的（重新辨識過）不算。 */
    private fun filled(cue: SubtitleCue): SubtitleCue {
        val line = lines[cue.index]?.takeIf { it.source == cue.source } ?: return cue.copy(translation = "", failed = false)
        return if (line.ok && line.translation.isNotBlank()) {
            cue.copy(translation = line.translation, failed = false)
        } else {
            cue.copy(translation = "", failed = true)
        }
    }

    fun retryFailed() {
        lines.values.removeAll { !it.ok || it.translation.isBlank() }
        refill()
    }

    /** 把進度寫回工作（畫面、通知從那裡讀）。 */
    fun publish() {
        val all = cues
        val done = all.count { it.translation.isNotBlank() || it.failed }
        val failed = all.count { it.failed }
        val preview = previewOf(all)
        store.update(id) {
            val share = if (all.isEmpty()) 0f else done.toFloat() / all.size
            it.copy(
                totalCues = all.size,
                translatedCues = done,
                failedCues = failed,
                // 還在辨識時不知道整部有幾句：以「辨識到的部分翻了多少」來算
                translationProgress = if (it.phase == VideoJobPhase.RECOGNIZING) share * it.recognitionProgress else share,
                preview = preview,
            )
        }
    }

    /**
     * 翻譯這一邊出過錯（不是被取消）。邊辨識邊翻時工作還在「辨識語音」階段，
     * 失敗的紀錄要靠這個才知道錯在翻譯，不是辨識。
     */
    @Volatile
    var failed = false
        private set

    /** 翻 [cues] 裡還沒翻的。[complete] 是 false（還在辨識）時，只翻已經湊滿一組的（第一組只要幾句）。 */
    suspend fun run(complete: Boolean) {
        try {
            while (complete || !stepAside) {
                // 辨識時清單會一直變長：每一組都看最新的
                val all = cues
                val group = SubtitleBatch.next(
                    all, complete, { it.translation.isBlank() && !it.failed },
                    ready = if (lines.isEmpty()) SubtitleBatch.FIRST_LINES else SubtitleBatch.MAX_LINES,
                )
                if (group.isEmpty()) return
                translateGroup(all, group)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            throw e
        }
    }

    /**
     * [recognize] 一邊辨識一邊翻，直到辨識做完、已經湊滿一組的也翻完。
     * [recognize] 裡每辨識出一段就呼叫給它的函式。[recognized] 在辨識做完的當下呼叫，這時翻譯多半還落後很多：
     * 要在這裡就把工作換到下一個階段，不然畫面會一直停在「辨識 99%」等翻譯追上。
     */
    suspend fun <T> alongside(recognized: suspend (T) -> Unit, recognize: suspend (onCues: () -> Unit) -> T): T = coroutineScope {
        // 有新的句子就叫翻譯看一下；翻譯比較慢時，好幾次通知併成一次
        val heard = Channel<Unit>(Channel.CONFLATED)
        launch { for (x in heard) run(complete = false) }
        try {
            recognize { heard.trySend(Unit) }.also { recognized(it) }
        } finally {
            heard.close()
        }
    }

    private suspend fun translateGroup(all: List<SubtitleCue>, group: IntRange) {
        alive()
        val batch = all.slice(group)
        val started = now()
        if (batch.size > 1) {
            val out = translator.lines(batch.map { it.source }, contextFor(all, group.first))
            if (out != null) {
                noteDevice(out.first())
                batch.forEachIndexed { i, cue -> done(cue, out[i].text) }
                publish()
                finished(started, batch.size)
                return
            }
        }
        // 只有一句、模型不適合，或句數對不上：一句一句翻
        var current = all
        for (i in group) {
            alive()
            val cue = current[i]
            val from = Lang.fromCode(cue.lang) ?: to.other
            val t0 = if (batch.size > 1 && i == group.first) started else now()
            // 本來就是要翻成的語言（例如自動判斷時的中文，辨識時已轉成台灣正體）的不用翻
            val text = if (from == to) cue.source else translateWithRetry(cue.source, from, contextFor(current, i))
            done(cue, text)
            current = current.toMutableList().also { it[i] = filled(cue) }
            publish()
            if (from != to) finished(t0, 1)
        }
    }

    private fun done(cue: SubtitleCue, text: String?) {
        val line = TranslatedLine(cue.index, cue.source, text.orEmpty(), ok = text != null, by = by())
        store.appendTranslation(id, line)
        lines[cue.index] = line
        refill()
        consecutiveFailures = if (text != null) 0 else consecutiveFailures + 1
        // 連續這麼多句都失敗就不是個別句子的問題（模型被刪了、記憶體不足…），繼續下去只會得到一份沒翻的字幕
        if (consecutiveFailures >= MAX_CONSECUTIVE_TRANSLATION_FAILURES) {
            throw VideoJobException(
                "連續 $consecutiveFailures 句翻譯失敗（$lastError）。已經翻好的部分有保留，排除問題後按「重試」會接著翻",
            )
        }
    }

    private suspend fun finished(started: Long, count: Int) {
        val took = now() - started
        // 翻譯有多快（「詳細」裡的每秒幾句）：只算翻譯本身，不含下面的降溫休息
        store.update(id) { it.copy(stats = it.stats.translated(count, took)) }
        pace(took)
        val each = (now() - started).toDouble() / count
        msPerCue = msPerCue * 0.9 + each * 0.1
    }

    private fun noteDevice(t: Translation) {
        if (!translator.offCpu(t)) stepAside = true
    }

    /** 失敗就再試一次；兩次都不行回傳 null。 */
    private suspend fun translateWithRetry(text: String, from: Lang, context: List<ContextLine>): String? {
        repeat(2) {
            try {
                val t = translator.one(text, from, context)
                noteDevice(t)
                val out = t.text.trim()
                if (out.isNotEmpty()) return out
                lastError = "沒有產生譯文"
            } catch (e: CancellationException) {
                throw e
            } catch (e: VideoJobException) {
                // 再試也沒有用的（例如 NPU 卡住、模型載不回來）：整個工作停下來，不要每句都失敗一次
                throw e
            } catch (e: Exception) {
                lastError = e.message ?: "翻譯失敗"
            }
        }
        return null
    }

    /** 前面最多 3 句已翻好、而且時間上夠近的字幕，當作翻譯的上下文。 */
    private fun contextFor(cues: List<SubtitleCue>, index: Int): List<ContextLine> {
        val current = cues[index]
        val lines = ArrayList<ContextLine>(CONTEXT_LINES)
        var i = index - 1
        while (i >= 0 && lines.size < CONTEXT_LINES) {
            val c = cues[i]
            if (current.startMs - c.endMs > CONTEXT_WINDOW_MS) break
            val from = Lang.fromCode(c.lang) ?: to.other
            if (from != to && !c.failed && c.translation.isNotBlank()) {
                lines += ContextLine(from, c.source, c.translation)
            }
            i--
        }
        return lines.asReversed()
    }

    /** 卡片上的兩句：最近翻好的一句和最近辨識到的一句。 */
    private fun previewOf(cues: List<SubtitleCue>): List<PreviewLine> {
        val translated = cues.indexOfLast { it.translation.isNotBlank() }
        return listOf(translated, cues.lastIndex).filter { it >= 0 }.distinct()
            .map { PreviewLine(cues[it].startMs, cues[it].source, cues[it].translation) }
    }

    companion object {
        private const val CONTEXT_LINES = 3
        private const val CONTEXT_WINDOW_MS = 30_000L
        private const val MAX_CONSECUTIVE_TRANSLATION_FAILURES = 10

        /** 翻一句大約要多久（毫秒，含降溫休息），邊翻邊修正；用來估計剩餘時間。 */
        @Volatile
        var msPerCue = 1500.0
            private set
    }
}
