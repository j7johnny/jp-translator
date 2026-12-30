package tw.jptranslator.engine.translate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.jptranslator.core.Lang
import java.util.concurrent.ConcurrentHashMap

/**
 * 畫面上一塊一塊的文字（相機、螢幕）排隊翻譯：同時翻 [parallel] 塊，哪一塊翻完就補下一塊。
 * 本機模型幾句一起算，總速度比一句一句算快得多；字多的畫面（漫畫、文章）差別最明顯。
 *
 * 呼叫端只要一直用 [want] 告訴它「現在畫面上想翻的文字」（依重要程度排序），
 * 再從 [translations] 拿已經翻好的結果。
 */
class BlockTranslator(
    scope: CoroutineScope,
    source: Lang = Lang.JA,
    /** 同時翻幾塊（每次要拿下一塊時都會問一次，改了設定馬上生效）。 */
    private val parallel: () -> Int = { 1 },
    private val onError: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * 「記住翻過的句子」設成不紀錄時是 true：畫面上已經沒有的字，過了 [FORGET_MS] 就把譯文丟掉，再出現要重翻。
     * （還在畫面上的不算紀錄，不會每一格都重翻；留一小段時間是因為文字辨識的結果會在兩種寫法之間跳動。）
     */
    private val forget: () -> Boolean = { false },
    private val translate: suspend (text: String, from: Lang) -> String,
) {
    /** 一輪翻譯：翻了 [count] 塊，第一塊花 [firstMs]，全部花 [totalMs]。 */
    data class Round(val count: Int, val firstMs: Long, val totalMs: Long)

    private val _translations = MutableStateFlow<Map<String, String>>(emptyMap())

    /** 原文 → 譯文。 */
    val translations: StateFlow<Map<String, String>> = _translations.asStateFlow()

    /**
     * 目前想翻的文字。[epoch] 只是用來叫醒翻譯工作：StateFlow 遇到相同的內容不會通知，
     * 「重試」「換方向」時文字清單可能和之前一樣，所以另外加一個每次都會變的數字。
     */
    private data class Request(val texts: List<String> = emptyList(), val epoch: Int = 0)

    private val wanted = MutableStateFlow(Request())
    private val failed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 翻譯失敗、暫時不會再試的文字；呼叫 [retryFailed] 之後才會再試。 */
    val failedTexts: Set<String> get() = failed

    /** 文字的語言。 */
    @Volatile
    var source: Lang = source
        private set

    /** 換方向、名詞表改了就加一：在那之前開始翻的結果不要了。 */
    @Volatile
    private var generation = 0

    /** 正在翻的文字：每一塊只會有一個工作在翻。 */
    private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 正在翻的文字 → 它的工作（要讓位時用來單獨取消）。 */
    private val running = ConcurrentHashMap<String, Job>()

    // ── 計時：一輪 = 從開始有東西要翻，到全部翻完 ──
    private val roundLock = Any()
    private var roundActive = 0
    private var roundCount = 0
    private var roundStart = 0L
    private var roundFirst = 0L
    private val _lastRound = MutableStateFlow<Round?>(null)

    /** 最近一輪翻譯花的時間（給使用者看慢在哪裡）。 */
    val lastRound: StateFlow<Round?> = _lastRound.asStateFlow()

    private fun roundBegin() = synchronized(roundLock) {
        if (roundActive++ == 0 && roundCount == 0) roundStart = clock()
    }

    private fun roundEnd(ok: Boolean) = synchronized(roundLock) {
        roundActive--
        if (ok && roundCount++ == 0) roundFirst = clock() - roundStart
    }

    private fun needsTranslation(text: String) = text !in _translations.value && text !in failed

    private fun available(text: String) = needsTranslation(text) && text !in inFlight

    private fun hasRoom() = inFlight.size < parallel().coerceIn(1, MAX_PARALLEL)

    /** 「看還有沒有名額」和「佔一個名額」要一起做：好幾個工作同時來拿時，才不會一起擠過上限。 */
    private val slotLock = Any()

    /** 拿下一塊還沒翻、也沒有別人在翻的文字；翻完的那個工作會自己回來拿下一塊，所以名額滿了不用另外叫醒誰。 */
    private fun claim(): String? = synchronized(slotLock) {
        if (!hasRoom()) {
            null
        } else {
            // 拿到的同時就算進這一輪：不然別的工作剛好在這時發現「沒東西可拿」，會以為整輪翻完了
            // 先佔位再確認還需不需要翻：反過來做的話，剛好在兩步之間翻完的那一塊會被再翻一次
            wanted.value.texts.firstOrNull { text ->
                when {
                    !inFlight.add(text) -> false
                    needsTranslation(text) -> true
                    else -> {
                        inFlight.remove(text)
                        false
                    }
                }
            }?.also { roundBegin() }
        }
    }

    /**
     * 拿不到東西翻：沒有人還在翻、也沒有還在等的，這一輪就結束。
     * 拿不到也可能只是剛才名額滿了，而那一塊正好在這時翻完，所以要再看一次有沒有還在等的；
     * 和 [claim] 用同一個鎖，才不會看到「剛被拿走、還沒算進這一輪」的中間狀態。
     */
    private fun roundIdle() = synchronized(slotLock) {
        if (wanted.value.texts.any(::available)) return@synchronized
        synchronized(roundLock) {
            if (roundActive == 0 && roundCount > 0) {
                _lastRound.value = Round(roundCount, roundFirst, clock() - roundStart)
                roundCount = 0
            }
        }
    }

    /** 長時間開著（螢幕翻譯）時不要無限累積：太多就丟掉最舊、目前畫面上也沒有的。 */
    private fun trim(old: Map<String, String>): Map<String, String> {
        if (old.size < MAX_ENTRIES) return old
        val keep = wanted.value.texts.toSet()
        var drop = old.size - MAX_ENTRIES * 3 / 4
        return old.filter { (k, _) -> k in keep || drop-- <= 0 }
    }

    /** 原文 → 那一句的除錯資訊（誰翻的、在哪裡算、花多久、新翻還是拿紀錄）。只給專業模式顯示用。 */
    private val infos = ConcurrentHashMap<String, TranslationInfo>()

    /** 呼叫端在翻完一塊時記下那一句的除錯資訊（在建構時給的 translate 裡呼叫）。 */
    fun note(text: String, info: TranslationInfo?) {
        if (info == null) return
        // 只是顯示用的：太多就整個清掉，還在畫面上的下一輪會再記
        if (infos.size > MAX_ENTRIES * 2) infos.clear()
        infos[text] = info
    }

    /** [text] 這一塊的除錯資訊；還沒翻好、或呼叫端沒有記就是 null。 */
    fun info(text: String): TranslationInfo? = infos[text]

    /** 每一塊文字最後一次出現在畫面上的時間（[forget] 時用）。 */
    private val lastWanted = ConcurrentHashMap<String, Long>()

    /** 目前畫面上想翻譯的文字（排在前面的先翻）。 */
    fun want(texts: List<String>) {
        wanted.update { it.copy(texts = texts) }
        if (forget()) forgetGone(texts) else if (lastWanted.isNotEmpty()) lastWanted.clear()
        makeRoom()
    }

    /** 不紀錄：離開畫面超過 [FORGET_MS] 的譯文丟掉。 */
    private fun forgetGone(texts: List<String>) {
        val now = clock()
        for (t in texts) lastWanted[t] = now
        val gone = lastWanted.filter { (t, at) -> now - at > FORGET_MS && t !in inFlight }.keys
        if (gone.isEmpty()) return
        lastWanted.keys.removeAll(gone)
        failed.removeAll(gone)
        _translations.update { old -> if (gone.none { it in old }) old else old - gone }
    }

    /** 這一次使用結束（離開相機分頁）：譯文、想翻的文字全部清掉，正在翻的停掉。 */
    fun forgetAll() {
        generation++
        failed.clear()
        lastWanted.clear()
        _translations.value = emptyMap()
        synchronized(slotLock) { running.values.forEach { it.cancel() } }
        wanted.update { Request(emptyList(), it.epoch + 1) }
    }

    /**
     * 名額滿了、畫面上又有新的文字在等：把「畫面上已經沒有」的那幾塊停掉，讓位給看得到的。
     * 名額還夠的時候不停：讓它翻完記起來，文字辨識的結果在兩種寫法之間跳動時才不會一直重來。
     */
    private fun makeRoom() {
        synchronized(slotLock) {
            if (running.isEmpty()) return
            val texts = wanted.value.texts
            val waiting = texts.count(::available)
            if (waiting == 0) return
            val keep = texts.toHashSet()
            // 已經叫停、還沒收尾的也算空出來的名額，不然會多停幾塊
            var free = parallel().coerceIn(1, MAX_PARALLEL) - inFlight.size + running.values.count { it.isCancelled }
            for ((text, job) in running) {
                if (free >= waiting) break
                if (text !in keep && !job.isCancelled) {
                    job.cancel()
                    free++
                }
            }
        }
    }

    /** 換翻譯方向：之前的結果都不適用了。 */
    fun setSource(lang: Lang) {
        if (lang == source) return
        source = lang
        generation++
        failed.clear()
        _translations.value = emptyMap()
        wanted.update { Request(emptyList(), it.epoch + 1) }
    }

    /**
     * 名詞表改了：之前的譯文都重翻。正在翻的停掉（翻完也不要了）；想翻的文字留著，
     * 不然只要過一次的地方（相機拍下來的照片）就不會再翻。
     */
    fun reset() {
        generation++
        failed.clear()
        _translations.value = emptyMap()
        synchronized(slotLock) { running.values.forEach { it.cancel() } }
        wanted.update { it.copy(epoch = it.epoch + 1) }
    }

    /** 失敗過的文字再試一次。 */
    fun retryFailed() {
        failed.clear()
        wanted.update { it.copy(epoch = it.epoch + 1) }
    }

    // 放在所有屬性的後面：viewModelScope 會馬上開始執行這些工作，那時上面的屬性都要已經初始化好
    init {
        repeat(MAX_PARALLEL) {
            scope.launch {
                while (true) {
                    val next = claim() ?: run {
                        roundIdle()
                        wanted.first { request -> hasRoom() && request.texts.any(::available) }
                        null
                    } ?: continue
                    val src = this@BlockTranslator.source
                    val gen = generation
                    var ok = false
                    try {
                        // 包成一個可以單獨取消的工作：畫面捲走時 makeRoom() 只停這一塊，不影響其他塊
                        val text = coroutineScope {
                            // 先登記再開始翻：一開始翻就一定找得到它、停得掉它
                            val work = async(start = CoroutineStart.LAZY) { translate(next, src) }
                            running[next] = work
                            // 拿到名額到登記好的這一小段時間裡畫面剛好換了：這裡補做一次讓位
                            makeRoom()
                            work.await()
                        }
                        // 翻到一半換了方向（日→中 改成 中→日）：這筆結果不要了。
                        // 要在寫入的同時檢查：先檢查再寫的話，剛好這時換方向，舊方向的譯文會混進新的結果裡
                        _translations.update { old ->
                            ok = src == this@BlockTranslator.source && gen == generation
                            if (ok) trim(old) + (next to text) else old
                        }
                    } catch (e: CancellationException) {
                        // 整個翻譯器被關掉就結束；只是這一塊被讓位的話，回去拿下一塊
                        if (!currentCoroutineContext().isActive) throw e
                    } catch (e: Throwable) {
                        failed += next
                        e.message?.let(onError)
                    } finally {
                        running -= next
                        inFlight -= next
                        roundEnd(ok)
                    }
                }
            }
        }
    }

    companion object {
        const val MAX_ENTRIES = 400

        /** 不紀錄時，字離開畫面多久就把譯文丟掉。 */
        const val FORGET_MS = 2_000L

        /** 最多同時翻幾塊（和本機模型的上限一致）。 */
        const val MAX_PARALLEL = 8
    }
}
