package tw.jptranslator.ui.translate

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tw.jptranslator.App
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.LeftPage
import tw.jptranslator.core.TextDirection
import tw.jptranslator.engine.audio.AudioSources
import tw.jptranslator.engine.audio.SpeechEvent
import tw.jptranslator.engine.audio.VadTuning
import tw.jptranslator.engine.early.EarlyTranslator
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.translate.Translation
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.common.EngineInfo

/**
 * 「翻譯」頁（設計規格 S2）：打字、貼上、用說的、其他 App 送進來的文字，都進同一串卡片。
 * 用的是「對話」這個功能的模型（兩個方向都要會、要快）。卡片只留在記憶體裡，從最近使用的 App 滑掉就沒有了；
 * App 放著不用、自己收掉的話（見 LeaveWatch）回來時還在。
 */
class TranslateViewModel(app: Application) : AndroidViewModel(app) {
    private val g = App.graph

    /** 輸入框的內容（放在這裡，切到別的分頁再回來還在）。 */
    var input by mutableStateOf(TextFieldValue())
        private set

    private val _cards = MutableStateFlow<List<TranslateCard>>(emptyList())

    /** 正式的卡片，舊的在前、最新的在最後。 */
    val cards: StateFlow<List<TranslateCard>> = _cards.asStateFlow()

    private val _draft = MutableStateFlow<Draft?>(null)

    /** 草稿卡（輸入框裡還沒送出的字）；沒有是 null。 */
    val draft: StateFlow<Draft?> = _draft.asStateFlow()

    private val _listening = MutableStateFlow<Listening?>(null)

    /** 正在收音的狀態；沒有在收音是 null。 */
    val listening: StateFlow<Listening?> = _listening.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val machine = DraftMachine()
    private var draftJob: Job? = null
    private var tickJob: Job? = null

    /** 每張卡片正在翻（或正在念）的工作：重翻、停止、刪除時要先停掉。只在主執行緒上動。 */
    private val jobs = HashMap<Long, Job>()
    private var nextId = 1L

    /** 翻譯依序進行，前一句翻完才翻下一句（上下文才正確，也不互搶運算）。草稿也排在同一條隊伍裡。 */
    private val translateLock = Mutex()

    private var listenJob: Job? = null

    @Volatile
    private var stopRequested = false

    /** 說話停頓時先翻：猜對就直接用，猜錯就丟掉（見 [EarlyTranslator]）。 */
    private val early = EarlyTranslator(viewModelScope, g.earlyStats) { r, ticket, onPartial ->
        g.translator.translate(r.text, r.from, r.from.other, r.context, Purpose.CONVERSATION, UseCase.CONVERSATION, early = ticket, onPartial = onPartial)
    }

    private val direction: TextDirection get() = g.settings.current.textDirection

    /** 收掉 App 之前要留下來的內容。 */
    private val keep: () -> LeftPage = { LeftPage(_cards.value, input.text) }

    init {
        g.translatePage = keep
        // 開始處理影片：收音停掉（這一頁會換成「先停用」的說明）
        viewModelScope.launch {
            VideoSubtitleBus.running.collect { if (it && _listening.value != null) cancelListening() }
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    /** 收掉之後又打開：放回當時的卡片和輸入框；當時還沒翻完的重新翻。 */
    fun putBack(page: LeftPage) {
        if (_cards.value.isNotEmpty()) return
        nextId = maxOf(nextId, (page.cards.maxOfOrNull { it.id } ?: 0) + 1)
        restore(page.cards)
        if (input.text.isEmpty() && page.input.isNotEmpty()) onInput(TextFieldValue(page.input, TextRange(page.input.length)))
    }

    // ── 輸入框和草稿 ──

    /** 輸入框的內容變了（打字、刪字、移動游標）。 */
    fun onInput(value: TextFieldValue) {
        input = if (value.text.length > INPUT_MAX) TextFieldValue(value.text.take(INPUT_MAX), TextRange(INPUT_MAX)) else value
        inputChanged()
    }

    /** 「貼上」：只把剪貼簿的內容放進輸入框（游標的位置），不送出；停 0.5 秒後照樣出草稿。 */
    fun paste(text: String) {
        val (merged, cursor) = insertAt(input.text, input.selection.start, input.selection.end, text, INPUT_MAX)
        input = TextFieldValue(merged, TextRange(cursor))
        inputChanged()
    }

    /** 固定方向或改回自動判斷。草稿的語言可能跟著變，所以當成輸入變了。 */
    fun setDirection(d: TextDirection) {
        if (d == direction) return
        g.settings.update { it.copy(textDirection = d) }
        inputChanged()
    }

    private fun inputChanged() {
        // 注音還沒選字的那一段先不算（見 draftText）；送出時才用輸入框裡完整的字
        val text = draftText(input.text, input.composition?.start ?: -1, input.composition?.end ?: -1)
        apply(draftOp { onInput(text, direction.sourceFor(text), now(), composing = text.length != input.text.length) })
    }

    /** 草稿的狀態只從這裡動：片段是從翻譯的執行緒回來的，所以上鎖，改完順便更新畫面。 */
    private fun <T> draftOp(block: DraftMachine.() -> T): T = synchronized(machine) {
        machine.block().also { _draft.value = machine.draft }
    }

    private fun apply(step: DraftMachine.Step) {
        if (step.cancel) draftJob?.cancel()
        if (step.sleep || step.wakeAt != null) tickJob?.cancel()
        step.wakeAt?.let { at ->
            tickJob = viewModelScope.launch {
                delay((at - now()).coerceAtLeast(0))
                apply(draftOp { onTick(now()) })
            }
        }
        step.translate?.let(::translateDraft)
    }

    private fun translateDraft(job: DraftMachine.Job) {
        draftJob = viewModelScope.launch {
            // 前面的句子還在翻就排在它們後面：上下文才完整，也不和正式的句子搶運算
            translateLock.withLock {
                val context = contextOf(_cards.value, Long.MAX_VALUE)
                try {
                    val t = translateText(job.text, job.from, context) { partial -> draftOp { onPartial(job.ticket, partial) } }
                    draftOp { onTranslated(job.ticket, t, context) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 草稿沒翻出來不算錯誤（按送出會再翻一次，到時候才寫原因）
                    AppLog.w("翻譯", "草稿沒翻出來（${AppLog.text(job.text)}）", e.message)
                    draftOp { onFailed(job.ticket) }
                }
            }
        }
    }

    /** 送出：草稿變成正式卡片，輸入框清空。文字沒變而且草稿已經翻完，就直接用那份譯文。 */
    fun send() {
        val text = input.text.trim()
        if (text.isEmpty()) return
        val from = direction.sourceFor(text)
        val (kept, step) = draftOp { submit(text, from) }
        apply(step)
        input = TextFieldValue()
        // 打字的句子只有在「正在用說的對話」時才自動念給對方聽（上一張卡片是用說的）：
        // 自己安靜地貼字、打字來翻的時候，手機不要突然出聲
        val talking = _cards.value.lastOrNull()?.speech != null
        addCard(text, from, speak = talking, kept = kept)
    }

    /** 其他 App 分享或選取送進來的文字：直接變成正式卡片並翻譯（不自動念出來）。 */
    fun submitIncoming(text: String) {
        val clean = text.trim().take(INPUT_MAX)
        if (clean.isEmpty()) return
        addCard(clean, direction.sourceFor(clean), speak = false)
    }

    // ── 正式卡片 ──

    private fun addCard(
        text: String,
        from: Lang,
        speak: Boolean,
        kept: DraftMachine.Done? = null,
        speech: SpeechInfo? = null,
        /** 提前翻好（或正在翻）的這一句，和聽到它的事件。 */
        ahead: EarlyTranslator.Work? = null,
        heard: SpeechEvent.Final? = null,
    ) {
        val id = nextId++
        // 草稿已經有譯文就先擺著（確認上下文沒變之後才算數）
        _cards.update { it + TranslateCard(id, from, text, translation = kept?.result?.text.orEmpty(), speech = speech) }
        translateCard(id, speak, kept, ahead, heard)
    }

    /** 翻第 [id] 張卡片（新的、重翻、復原回來的）。翻好之後，我這一方說的話會自動念給對方聽。 */
    private fun translateCard(
        id: Long,
        speak: Boolean,
        kept: DraftMachine.Done? = null,
        ahead: EarlyTranslator.Work? = null,
        heard: SpeechEvent.Final? = null,
    ) {
        jobs.remove(id)?.cancel()
        // 先登記再開始：這個工作可能一開始就做完（草稿的譯文直接用），做完時要能把自己從表裡拿掉
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val say: Pair<String, Lang>? = translateLock.withLock {
                    val card = _cards.value.firstOrNull { it.id == id } ?: return@withLock null
                    val context = contextOf(_cards.value, id)
                    val show = { partial: String -> update(id) { it.copy(translation = partial) } }
                    try {
                        // 內容和上下文完全一樣才用草稿的、或提前翻的，不然照平常的方式翻
                        val ready: Translation? = when {
                            kept != null && kept.context == context -> kept.result
                            ahead != null && heard != null && ahead.request == EarlyTranslator.Request(card.source, card.from, context) ->
                                ahead.use(heard.endedAt, heard.result.decodeMs, show)
                            else -> null
                        }
                        if (ready == null) ahead?.cancel()
                        val t = ready ?: translateText(card.source, card.from, context, show)
                        update(id) { it.copy(translation = t.text, info = t.info, pending = false, error = null) }
                        heard?.let { g.asr.times.translated(it.result.modelId, UseCase.CONVERSATION, it.endedAt) }
                        AppLog.i(
                            "翻譯",
                            "${card.from.short}→${card.to.short} ${AppLog.text(card.source)} → ${AppLog.text(t.text)}｜" +
                                listOfNotNull(t.info?.line() ?: t.engineLabel, card.speech?.line(), "草稿的譯文".takeIf { ready != null && kept != null }).joinToString("｜"),
                        )
                        // 我這一方的一句話才念；貼進來的一大段不念
                        val sentence = '\n' !in card.source && card.source.length <= CONTEXT_MAX_CHARS
                        (t.text to card.to).takeIf { speak && sentence && card.from == MY_LANG && g.settings.current.autoSpeak }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        val message = e.message ?: "翻譯失敗"
                        AppLog.e("翻譯", "翻譯失敗（${AppLog.text(card.source)}）", e, user = message, where = failureWhere(card))
                        update(id) { it.copy(pending = false, error = message) }
                        null
                    }
                }
                // 提前翻的用完了（或用不上：卡片在排隊時被刪掉、停掉）就收掉，不要留著佔運算
                ahead?.cancel()
                if (say != null) g.speaker.speak(say.first, say.second)
            } finally {
                ahead?.cancel()
                if (jobs[id] === coroutineContext[Job]) jobs.remove(id)
            }
        }
        jobs[id] = job
        job.start()
    }

    /** 錯誤的詳細資訊最前面那一段：出錯時在做什麼、哪個模型在哪裡算。 */
    private fun failureWhere(card: TranslateCard): String = buildString {
        append("階段：翻譯（翻譯頁").append(if (card.speech != null) "・用說的" else "").append("）")
        append("\n方向：").append(card.from.label).append(" → ").append(card.to.label)
        append("\n長度：").append(card.source.length).append(" 字")
        val spec = runCatching { g.translator.localModel(UseCase.CONVERSATION, card.from) }.getOrNull()
        append("\n模型：")
        if (spec == null) append("沒有會這個方向的本機翻譯模型") else {
            append(spec.shortName).append("・").append(runCatching { EngineInfo.hardwareLabel(spec, UseCase.CONVERSATION) }.getOrDefault("?"))
        }
        card.speech?.let { append("\n語音：").append(it.line()) }
    }

    /**
     * 翻一段文字。只有一行就整句翻；好幾行（貼進來的一段）一行一行翻，每行參考前幾行，譯文邊翻邊出現。
     */
    private suspend fun translateText(text: String, from: Lang, context: List<ContextLine>, onPartial: (String) -> Unit): Translation {
        val lines = text.lines()
        if (lines.size == 1) {
            return g.translator.translate(text, from, from.other, context, Purpose.CONVERSATION, UseCase.CONVERSATION, onPartial = onPartial)
        }
        val done = ArrayList<String>()
        val own = ArrayList<ContextLine>()
        val parts = ArrayList<Translation>()
        for (line in lines) {
            if (line.isBlank()) {
                done += ""
                continue
            }
            val t = g.translator.translate(
                line, from, from.other, (context + own).takeLast(CONTEXT_CARDS), Purpose.CONVERSATION, UseCase.CONVERSATION,
                onPartial = { partial -> onPartial((done + partial).joinToString("\n")) },
            )
            done += t.text
            parts += t
            own += ContextLine(from, line.trim(), t.text)
            onPartial(done.joinToString("\n"))
        }
        val last = parts.last()
        return Translation(done.joinToString("\n").trim(), last.engineLabel, last.local, mergeInfo(parts.mapNotNull { it.info }))
    }

    /** 重翻這一張；[swap] 是 true 就把方向對調再翻（自動判斷猜錯語言時用）。卡片留在原來的位置。 */
    fun retranslate(id: Long, swap: Boolean = false) {
        if (_cards.value.none { it.id == id }) return
        jobs.remove(id)?.cancel()
        update(id) { it.copy(from = if (swap) it.from.other else it.from, translation = "", pending = true, error = null, info = null) }
        translateCard(id, speak = false)
    }

    /** 停止還在翻的這一張（已經翻出來的留著）。 */
    fun stop(id: Long) {
        jobs.remove(id)?.cancel()
        update(id) { it.copy(pending = false) }
    }

    /** 刪掉這一張；回傳被刪的（給「復原」用）。 */
    fun delete(id: Long): TranslateCard? {
        val card = _cards.value.firstOrNull { it.id == id } ?: return null
        jobs.remove(id)?.cancel()
        _cards.update { list -> list.filterNot { it.id == id } }
        return card
    }

    /** 清除全部卡片；回傳被清掉的（給「復原」用）。輸入框裡還沒送出的字不動。 */
    fun clear(): List<TranslateCard> {
        val old = _cards.value
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
        _cards.value = emptyList()
        g.speaker.stop()
        AppLog.i("翻譯", "清除全部（${old.size} 張）")
        return old
    }

    /** 復原剛才刪掉、清掉的卡片（放回原來的順序）；當時還沒翻完的重新翻。 */
    fun restore(removed: List<TranslateCard>) {
        if (removed.isEmpty()) return
        _cards.update { now -> (now + removed.filter { r -> now.none { it.id == r.id } }).sortedBy { it.id } }
        removed.filter { it.pending }.forEach { translateCard(it.id, speak = false) }
    }

    /** 把這一張的原文放回輸入框修改（改完送出是一張新的卡片）。 */
    fun edit(card: TranslateCard) {
        input = TextFieldValue(card.source, TextRange(card.source.length))
        inputChanged()
    }

    fun speak(text: String, lang: Lang) {
        viewModelScope.launch {
            // 只有真的沒有語音資料時才提示；念到一半被打斷不算
            if (!g.speaker.isAvailable(lang)) {
                _message.value = "手機沒有${lang.label}的語音，請到系統設定的「文字轉語音」下載語音資料"
                return@launch
            }
            g.speaker.speak(text, lang)
        }
    }

    /** 自動朗讀的開關（我說的話翻好後自動念給對方聽）。 */
    fun setAutoSpeak(on: Boolean) {
        g.settings.update { it.copy(autoSpeak = on) }
        if (!on) g.speaker.stop()
    }

    private fun update(id: Long, transform: (TranslateCard) -> TranslateCard) {
        _cards.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    // ── 用說的 ──

    /** 有沒有可以聽 [lang] 的語音辨識（null：要能自己判斷兩種語言）。本機模型或雲端語音辨識都算。 */
    fun speechReady(lang: Lang?): Boolean = g.asr.hasLocalModel(lang, UseCase.CONVERSATION) || g.settings.current.cloudAsrUsable

    /**
     * 開始收音。[lang]：說的是哪一種語言，null 是自己判斷；[continuous]：連續對話，一句說完繼續聽，不用每句按。
     */
    fun startListening(lang: Lang?, continuous: Boolean) {
        cancelListening()
        g.speaker.stop()
        if (!speechReady(lang)) {
            _message.value = "還缺語音辨識模型，下載後才能用說的"
            return
        }
        stopRequested = false
        _listening.value = Listening(lang, continuous)
        AppLog.i("翻譯", "開始收音：${lang?.label ?: "自己判斷語言"}${if (continuous) "・連續對話" else ""}")
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val audio = AudioSources.microphone()
                    .takeWhile { !stopRequested }
                    // 手機自己在念譯文的時候不要收音，避免把譯文又翻一次
                    .map { chunk -> if (g.speaker.speaking.value) FloatArray(chunk.size) else chunk }
                g.speech.run(audio, VadTuning.CONVERSATION, UseCase.CONVERSATION) { lang }.collect { ev ->
                    when (ev) {
                        is SpeechEvent.Level -> _listening.update { it?.copy(level = ev.rms) }
                        SpeechEvent.SpeechStarted -> _listening.update { it?.copy(speaking = true) }
                        is SpeechEvent.Partial -> _listening.update { it?.copy(partial = ev.text) }
                        is SpeechEvent.Early -> {
                            // 整句已經辨識好了，先顯示出來；譯文等真的說完才顯示
                            _listening.update { it?.copy(partial = ev.result.text) }
                            // 前面還有句子沒翻完時不提前翻（上下文還不完整，也會搶資源）
                            val text = ev.result.text.trim()
                            if (text.isNotEmpty() && _cards.value.none { it.pending } && g.translator.canTranslateEarly(UseCase.CONVERSATION, ev.result.lang)) {
                                early.begin(ev.id, EarlyTranslator.Request(text, ev.result.lang, contextOf(_cards.value, nextId)))
                            }
                        }
                        is SpeechEvent.EarlyDropped -> early.drop(ev.id)
                        is SpeechEvent.Final -> {
                            _listening.update { it?.copy(partial = "", speaking = false) }
                            val ahead = early.take(ev.earlyId)
                            val text = ev.result.text.trim()
                            if (text.isEmpty()) ahead?.cancel() else addCard(text, ev.result.lang, speak = true, speech = speechInfo(ev), ahead = ahead, heard = ev)
                            if (!continuous) stopRequested = true
                        }
                        SpeechEvent.Discarded -> _listening.update { it?.copy(partial = "", speaking = false) }
                        is SpeechEvent.Error -> {
                            AppLog.w("翻譯", "語音辨識沒成功", ev.message)
                            _message.value = ev.message
                            if (!continuous) stopRequested = true
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val message = e.message ?: "無法收音"
                AppLog.e("翻譯", "收音失敗", e, user = message, where = "階段：收音（翻譯頁・用說的）")
                _message.value = message
            } finally {
                // 停止收音：還沒確定的不要了（已經變成卡片的不受影響）
                early.cancel()
                if (listenJob === coroutineContext[Job]) {
                    listenJob = null
                    _listening.value = null
                }
            }
        }
        listenJob = job
        job.start()
    }

    /** 這一句語音辨識的除錯資訊：模型、運算位置（查得到才寫）、辨識花的時間。 */
    private fun speechInfo(ev: SpeechEvent.Final): SpeechInfo {
        val r = ev.result
        val spec = g.models.spec(r.modelId.takeIf { it.isNotEmpty() })
        val device = spec?.let { runCatching { EngineInfo.hardwareLabel(it, UseCase.CONVERSATION) }.getOrNull() }
        return SpeechInfo(spec?.shortName ?: r.engineLabel.removePrefix("本機・").ifBlank { "語音辨識" }, device, r.decodeMs, ev.audioMs)
    }

    /** 說完了：把目前這段聲音送去辨識，然後停止收音。 */
    fun finishListening() {
        stopRequested = true
        _listening.update { it?.copy(recognizing = true) }
    }

    /** 不要了：馬上停止收音，還沒辨識完的這一段丟掉。 */
    fun cancelListening() {
        listenJob?.cancel()
        listenJob = null
        _listening.value = null
    }

    /** 離開翻譯頁：停止收音。已經按了「說完了」的那一句照樣辨識完（這時早就沒在收音了）。 */
    fun leave() {
        if (_listening.value?.recognizing != true) cancelListening()
    }

    private fun now(): Long = SystemClock.elapsedRealtime()

    override fun onCleared() {
        cancelListening()
        if (g.translatePage === keep) g.translatePage = null
        super.onCleared()
    }

    companion object {
        /** 輸入框最多幾個字（貼進一整篇文章時截掉後面的）。 */
        const val INPUT_MAX = 5000
    }
}
