package tw.jptranslator.ui.translate

import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.translate.Translation

/** 草稿卡現在在做什麼。 */
enum class DraftPhase {
    /** 又在輸入了：等停下來 0.5 秒再翻。 */
    WAITING,
    TRANSLATING,
    DONE,

    /** 太長（超過 300 字或 5 行）：不自動翻，按送出才翻。 */
    TOO_LONG,
    FAILED,
}

/**
 * 草稿卡（還沒送出的那一張，虛線框）。
 * [translation]：最近一次翻出來的；[stale] 是 true 代表它是之前的文字翻的（之後又改了字），畫面上變淡。
 */
data class Draft(
    val text: String,
    val from: Lang,
    val phase: DraftPhase,
    val translation: String = "",
    val stale: Boolean = false,
) {
    val to: Lang get() = from.other
}

/**
 * 草稿的狀態轉換（設計規格 S2「互動：草稿」），不碰 Android、不碰協程，時間由呼叫端給（測試用假時鐘）：
 *
 * - 輸入框有字、停止輸入 [pauseMs] → 出現草稿卡並開始翻譯。
 * - 繼續輸入 → 取消進行中的翻譯；舊譯文留著但變淡，再停 [pauseMs] 重翻。
 * - 清空輸入框 → 草稿卡消失。
 * - 超過 [maxChars] 字或 [maxLines] 行：不自動翻（每停一下就重翻一大段太浪費），卡片寫「按送出開始翻譯」。
 * - 送出（[submit]）：文字沒變而且草稿已經翻完，把那份譯文交出去直接用；草稿收掉。
 *
 * 每個函式回傳一個 [Step]，說呼叫端接下來要做什麼（取消翻譯、過多久再叫 [onTick]、開始翻哪一段）。
 * 這個類別自己不上鎖：呼叫端要保證一次只有一個函式在跑。
 */
class DraftMachine(
    private val pauseMs: Long = PAUSE_MS,
    private val maxChars: Int = MAX_CHARS,
    private val maxLines: Int = MAX_LINES,
) {
    /** 要開始翻的一段；結果用同一個 [ticket] 回報，過期的（之後又改了字）會被忽略。 */
    data class Job(val ticket: Long, val text: String, val from: Lang)

    /**
     * 呼叫端接下來要做的事。[cancel]：把進行中的翻譯停掉。[wakeAt]：到這個時間叫 [onTick]（取代之前排的）；
     * [sleep] 是 true 代表之前排的不用了。[translate]：開始翻這一段。
     */
    data class Step(val cancel: Boolean = false, val wakeAt: Long? = null, val sleep: Boolean = false, val translate: Job? = null)

    /** 翻完的草稿：哪一段文字、參考了哪些上下文、翻出來的結果。送出時內容和上下文都一樣才能直接用。 */
    data class Done(val text: String, val from: Lang, val context: List<ContextLine>, val result: Translation)

    /** 畫面上的草稿卡；null 是沒有。 */
    var draft: Draft? = null
        private set

    /** 輸入框現在的內容（去掉頭尾空白）和它的語言；空的是 null。 */
    private var target: Pair<String, Lang>? = null
    private var deadline: Long? = null
    private var ticket = 0L
    private var running = false
    private var done: Done? = null

    fun tooLong(text: String): Boolean = text.length > maxChars || text.lines().size > maxLines

    /**
     * 輸入框的內容或方向變了（打字、貼上、刪字、換方向）。
     * [composing]：輸入法還在選字（注音還沒選字的那一段不算在 [text] 裡，見 draftText）——
     * 要翻的內容沒變，但人還在打，所以還沒到的時間要往後延。
     */
    fun onInput(text: String, from: Lang, now: Long, composing: Boolean = false): Step {
        val clean = text.trim()
        if (clean.isEmpty()) return clear()
        val next = clean to from
        // 只是多打了空白、移動游標：不算改了字
        if (next == target) return if (composing && deadline != null) wake(now, cancel = false) else Step()
        target = next
        val cancel = stopRunning()
        val shown = draft
        val kept = done?.takeIf { it.text == clean && it.from == from }
        return when {
            // 還沒出現過草稿卡：停下來 pauseMs 才出現
            shown == null -> wake(now, cancel)
            // 改回剛才翻過的那一段（多打一個字又刪掉）：譯文還能用，不用重翻
            kept != null -> {
                draft = Draft(clean, from, DraftPhase.DONE, kept.result.text)
                deadline = null
                Step(cancel = cancel, sleep = true)
            }
            tooLong(clean) -> {
                draft = shown.copy(text = clean, from = from, phase = DraftPhase.TOO_LONG, stale = shown.translation.isNotEmpty())
                deadline = null
                Step(cancel = cancel, sleep = true)
            }
            else -> {
                draft = shown.copy(text = clean, from = from, phase = DraftPhase.WAITING, stale = shown.translation.isNotEmpty())
                wake(now, cancel)
            }
        }
    }

    /** 時間到了（[Step.wakeAt]）。太早叫（之後又改了字，時間往後延了）會回傳新的時間。 */
    fun onTick(now: Long): Step {
        val due = deadline ?: return Step()
        if (now < due) return Step(wakeAt = due)
        deadline = null
        val (text, from) = target ?: return Step()
        val old = draft
        val translation = old?.translation.orEmpty()
        if (tooLong(text)) {
            draft = Draft(text, from, DraftPhase.TOO_LONG, translation, stale = translation.isNotEmpty())
            return Step()
        }
        running = true
        draft = Draft(text, from, DraftPhase.TRANSLATING, translation, stale = translation.isNotEmpty())
        return Step(translate = Job(++ticket, text, from))
    }

    /** 譯文一段一段出來。 */
    fun onPartial(ticket: Long, partial: String) {
        if (!current(ticket) || partial.isEmpty()) return
        draft = draft?.copy(translation = partial, stale = false)
    }

    /** 翻完了。[context]：這次參考的上下文（送出時要一樣才直接用）。 */
    fun onTranslated(ticket: Long, result: Translation, context: List<ContextLine>) {
        if (!current(ticket)) return
        running = false
        val d = draft ?: return
        done = Done(d.text, d.from, context, result)
        draft = d.copy(phase = DraftPhase.DONE, translation = result.text, stale = false)
    }

    /** 這次沒翻出來：草稿留著（舊譯文也留著），按送出會再翻一次，到時候正式的卡片會寫原因。 */
    fun onFailed(ticket: Long) {
        if (!current(ticket)) return
        running = false
        draft = draft?.copy(phase = DraftPhase.FAILED, stale = draft?.translation?.isNotEmpty() == true)
    }

    /**
     * 按了送出：草稿收掉（輸入框由呼叫端清空）。
     * 回傳的 [Done] 不是 null 時，[text] 就是草稿剛翻完的那一段，可以直接拿它的譯文（呼叫端還要比對上下文有沒有變）。
     */
    fun submit(text: String, from: Lang): Pair<Done?, Step> {
        val clean = text.trim()
        val kept = done?.takeIf { draft?.phase == DraftPhase.DONE && it.text == clean && it.from == from }
        return kept to clear()
    }

    /** 清空輸入框：草稿卡消失。 */
    fun clear(): Step {
        val cancel = stopRunning()
        val had = deadline != null
        target = null
        deadline = null
        draft = null
        done = null
        return Step(cancel = cancel, sleep = had)
    }

    private fun wake(now: Long, cancel: Boolean): Step {
        deadline = now + pauseMs
        return Step(cancel = cancel, wakeAt = deadline)
    }

    /** 進行中的翻譯不要了；回傳本來有沒有在翻。 */
    private fun stopRunning(): Boolean {
        val was = running
        running = false
        // 之後才回來的結果、片段都對不上這個號碼，會被忽略
        ticket++
        return was
    }

    private fun current(t: Long) = running && t == ticket

    companion object {
        const val PAUSE_MS = 500L
        const val MAX_CHARS = 300
        const val MAX_LINES = 5
    }
}

/** 草稿卡最下面那一行小字。 */
fun draftNote(draft: Draft): String = when (draft.phase) {
    DraftPhase.WAITING -> "還沒送出・停止輸入 0.5 秒後自動翻"
    DraftPhase.TRANSLATING -> "還沒送出・翻譯中…"
    DraftPhase.DONE -> "暫時的譯文・按送出確定"
    DraftPhase.TOO_LONG -> "還沒送出・按送出開始翻譯"
    DraftPhase.FAILED -> "還沒送出・這次沒翻出來，按送出再試一次"
}
