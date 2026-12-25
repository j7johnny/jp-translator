package tw.jptranslator.engine.early

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.llm.EarlyTicket
import tw.jptranslator.engine.translate.Translation

/**
 * 提前翻譯：語音辨識猜「說完了」時（SpeechEvent.Early）先翻，真的說完再交出去；猜錯就丟掉。
 *
 * 丟掉時要丟得乾淨：翻到一半的馬上叫停（下一個 token 就停），結果不顯示、不存、不念出來。
 * 同一時間最多只有一個在翻。所有函式都在同一條執行緒（收語音事件的地方）上呼叫。
 */
class EarlyTranslator(
    private val scope: CoroutineScope,
    private val stats: EarlyStats,
    private val clock: () -> Long = System::nanoTime,
    private val translate: suspend (Request, EarlyTicket, onPartial: (String) -> Unit) -> Translation,
) {
    /** 要翻的內容。正式要翻的和這個完全一樣，提前翻好的才能用。 */
    data class Request(val text: String, val from: Lang, val context: List<ContextLine>)

    inner class Work internal constructor(val id: Long, val request: Request) {
        private val ticket = EarlyTicket { stats.stopped(it) }
        private val lock = Any()
        private var latest = ""
        private var sink: ((String) -> Unit)? = null
        private val startedAt = clock()

        @Volatile
        private var finishedAt = 0L

        private val job: Deferred<Result<Translation>> = scope.async {
            try {
                Result.success(translate(request, ticket, ::partial)).also { finishedAt = clock() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }

        private fun partial(text: String) = synchronized(lock) {
            latest = text
            sink?.invoke(text)
            Unit
        }

        fun cancel() = job.cancel()

        /**
         * 正式要用了：等它翻完。[onPartial] 會先收到目前翻到哪裡。失敗（或中途被別的翻譯擠掉）時回傳 null，照平常的方式重翻。
         * [endedAt]：正式判斷說完的時間；[asrMs]：語音辨識花的時間（沒有提前的話，兩件事都要從那時候才開始）。
         */
        suspend fun use(endedAt: Long, asrMs: Long, onPartial: (String) -> Unit): Translation? {
            ticket.adopt()
            synchronized(lock) {
                sink = onPartial
                if (latest.isNotEmpty()) onPartial(latest)
            }
            val out = job.await().getOrNull() ?: return null
            val normal = asrMs + (finishedAt - startedAt) / 1_000_000
            val waited = ((finishedAt - endedAt) / 1_000_000).coerceAtLeast(0)
            stats.translated(normal - waited)
            return out
        }
    }

    private var work: Work? = null
    private var droppedUpTo = 0L

    /** 開始翻第 [id] 個猜測。已經丟掉的（事件剛好晚到）不翻。 */
    fun begin(id: Long, request: Request) {
        if (id <= droppedUpTo) return
        cancel()
        work = Work(id, request)
    }

    /** 第 [id] 個（和更早的）猜測不要了。 */
    fun drop(id: Long) {
        droppedUpTo = maxOf(droppedUpTo, id)
        if (work?.let { it.id <= id } == true) cancel()
    }

    /**
     * 正式的句子來了：如果提前翻的就是第 [id] 個猜測，交給呼叫端（之後由它負責用掉或取消）；
     * 其他的都不要了。[id] 是 null 代表這一句沒有提前的。
     */
    fun take(id: Long?): Work? {
        val w = work
        work = null
        if (w == null) return null
        if (w.id == id) return w
        w.cancel()
        return null
    }

    fun cancel() {
        work?.cancel()
        work = null
    }
}
