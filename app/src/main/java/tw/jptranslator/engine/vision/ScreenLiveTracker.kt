package tw.jptranslator.engine.vision

/**
 * 畫面上辨識到的一塊文字；[ink] 是原本的底色和字色（譯文照這個顏色畫），不知道就是 null。
 * [note]：漫畫的狀聲詞，不用翻，直接在 [box] 放這幾個小字；原文在旁邊的 [source]，不蓋掉（見 [SoundNotes]）。
 */
data class ScreenText(val box: Box, val text: String, val ink: TextInk? = null, val note: String? = null, val source: Box = box) {
    /** 這塊字算不算數要看哪裡：小字連旁邊的原文一起看，不然換頁時小字的位置剛好一樣是白的，就會貼到新的一頁上。 */
    val watch: Box get() = if (note != null) box.union(source) else box
}

/**
 * 螢幕「即時翻譯」的狀態：哪些譯文已經貼在螢幕上、哪些文字在等翻譯。
 * 純邏輯，不碰 Android 的類別；實際的擷取、辨識、畫圖由 ScreenTranslateService 負責，
 * 畫面停下來了沒、什麼時候該重新辨識由 [ScreenSettle] 判斷。
 *
 * 每一輪的流程（由 [ScreenLive] 依序呼叫）：
 * 1. [checkShown]：檢查每塊譯文底下的畫面有沒有變，變了就拿掉。
 * 2. 要重新辨識的話，辨識完呼叫 [onOcr]；每一輪都呼叫 [refresh]（辨識之後底下又變了的字不要了、
 *    辨識時還在動但之後停下來的字可以翻了）。
 * 3. [place]：把已經翻好的文字貼上去。
 * 4. [wanted]：還在等翻譯的文字，交給翻譯佇列。
 */
class ScreenLiveTracker(
    /** 一次最多排幾塊去翻譯。 */
    private val maxWanted: Int = 12,
) {
    /**
     * 一塊已經貼在螢幕上的譯文。[ref] 是貼上去之後那塊區域的像素，用來發現底下的畫面變了。
     * [moving]：原文在一直動的背景上（影片字幕、動態背景上的對話），透出來的背景本來就一直在變，
     * 所以貼上去之後至少留 [MOVING_MIN_SHOW_MS]，不然會一貼上就被拿掉、一直閃。
     */
    class Shown(
        val box: Box,
        val text: String,
        val translation: String,
        val moving: Boolean = false,
        val placedAt: Long = 0,
        val ink: TextInk? = null,
        /** 原文的範圍（要用霧蓋住的）；譯文比較長時 [box] 會比它寬，見 [OverlayGeometry.textArea]。 */
        val source: Box = box,
        /** 狀聲詞旁邊的小字：[source] 的原文還看得到。 */
        val note: Boolean = false,
    ) {
        var ref: IntArray? = null

        /** 看哪裡有沒有變，見 [ScreenText.watch]。 */
        val watch: Box = if (note) box.union(source) else box

        /** 畫到的範圍，連淡出的邊緣。 */
        val drawn: Box get() = box.inflate(edge(ink))
    }

    private val _shown = ArrayList<Shown>()
    val shown: List<Shown> get() = _shown

    /** 確定是畫面上最後的樣子、等著翻譯（或等著貼上去）的文字。 */
    var candidates: List<ScreenText> = emptyList()
        private set

    /** 上次辨識到的文字（不管穩不穩定）。 */
    private var lastBlocks: List<ScreenText> = emptyList()

    /** 在一直動的地方、靠「連續兩次都看到」確認的文字：底下的畫面本來就一直在動，不能因為又動了就不要。 */
    private var seenTwice: Set<ScreenText> = emptySet()

    /** 最近幾次辨識看過的字：又看到一樣的字不算「有新的字」（一直閃的標題、翻回看過的頁）。 */
    private val recentTexts = LinkedHashSet<String>()

    /** 全部重來（暫停、換方向、螢幕旋轉）。 */
    fun reset() {
        _shown.clear()
        candidates = emptyList()
        lastBlocks = emptyList()
        seenTwice = emptySet()
        recentTexts.clear()
    }

    /**
     * 檢查每塊譯文底下的畫面。[crop] 回傳目前畫面上某一塊區域的像素。
     * 回傳被拿掉的譯文：不是空的話，這張畫面上還蓋著它們，不能拿來辨識，等下一張。
     */
    fun checkShown(now: Long, crop: (Box) -> IntArray): List<Shown> {
        val removed = ArrayList<Shown>()
        val it = _shown.iterator()
        while (it.hasNext()) {
            val s = it.next()
            val cur = crop(s.watch)
            val ref = s.ref
            if (ref == null) {
                s.ref = cur
            } else if (s.moving && now - s.placedAt < MOVING_MIN_SHOW_MS) {
                // 一直動的背景上的譯文：先留著
            } else if (ScreenDiff.regionChanged(ref, cur)) {
                it.remove()
                removed += s
            }
        }
        forget(removed)
        return removed
    }

    /** 拿掉這幾塊譯文（呼叫端另外確認了底下的字換了）。 */
    fun drop(items: Collection<Shown>) {
        val gone = items.filter { _shown.remove(it) }
        forget(gone)
    }

    private fun forget(removed: List<Shown>) {
        if (removed.isEmpty()) return
        // 那些地方的字換了：之前在那裡看到的文字都不算了。
        // 一直動的背景上的字幕例外：下次辨識在同一個地方又看到一樣的字，就馬上貼回去（譯文已經有了），不用再等第二次
        candidates = candidates.filter { c -> removed.none { it.box.intersects(c.box) } }
        lastBlocks = lastBlocks.filter { c -> removed.none { it.box.intersects(c.box) } } +
            removed.filter { it.moving }.map { if (it.note) ScreenText(it.box, it.text, it.ink, it.translation, it.source) else ScreenText(it.box, it.text, it.ink) }
    }

    /** 我們自己蓋住、辨識時要遮掉的區域（譯文＋呼叫端給的 [extra]，例如浮動按鈕）。 */
    fun masks(extra: List<Box> = emptyList()): List<Box> = _shown.map { it.box.inflate(MASK_MARGIN) } + extra

    /** 比對前後兩張畫面時不看的區域：比 [masks] 大一圈，譯文淡出的邊緣才不會被當成畫面變了。 */
    fun drawn(extra: List<Box> = emptyList()): List<Box> = _shown.map { it.drawn } + extra

    /**
     * 辨識完成。[blocks] 是遮掉 [masks] 之後辨識到、需要翻譯的文字。
     * [settled] 判斷一塊文字辨識的時候底下是不是已經靜止了一陣子：是的話馬上可以翻；
     * 還在動的（影片、動態背景、一個字一個字跑出來的對話），要上次辨識也在差不多的位置看到差不多的字才翻，
     * 或是等之後停下來（[refresh]）。
     * 回傳這次看到的字和之前比起來有什麼不一樣（[Found]）。
     */
    fun onOcr(blocks: List<ScreenText>, extra: List<Box> = emptyList(), settled: (Box) -> Boolean): Found {
        val covered = masks(extra)
        val fresh = blocks.filter { b -> !b.box.isEmpty && covered.none { it.intersects(b.box) } }
            // 旁邊已經有小字的狀聲詞：原文沒有蓋住，每次都會再讀到
            .filter { b -> _shown.none { it.note && it.source.intersects(b.source) } }
        val prev = lastBlocks
        val quiet = fresh.filter { settled(it.watch) }.toHashSet()
        val twice = fresh.filter { b -> b !in quiet && prev.any { seenAgain(it, b) } }.toHashSet()
        candidates = fresh.filter { it in quiet || it in twice }
        seenTwice = twice
        lastBlocks = fresh
        val changed = fresh.filter { b -> prev.none { it.source.intersects(b.source) && similar(it.text, b.text) } }
        val found = when {
            changed.isEmpty() -> Found.NOTHING_NEW
            changed.all { it.text in recentTexts } -> Found.SEEN_BEFORE
            else -> Found.NEW
        }
        for (b in fresh) {
            recentTexts.remove(b.text)
            recentTexts.add(b.text)
        }
        while (recentTexts.size > MAX_RECENT) recentTexts.remove(recentTexts.first())
        return found
    }

    /** 一次辨識看到的字，和之前比起來。 */
    enum class Found {
        /** 和上次辨識一樣（或只是少了一些字）。 */
        NOTHING_NEW,

        /** 和上次不一樣，但都是最近看過的字（切回看過的分頁、翻回上一頁、一閃一閃的字）。 */
        SEEN_BEFORE,

        /** 有最近沒看過的字。 */
        NEW,
    }

    /**
     * 每一輪：[changed] 說辨識之後底下的畫面又變了的地方（那裡的字不算了，等停下來重新辨識）；
     * [stable] 說辨識時還在動、但之後就停下來沒再變的地方（那時辨識到的字可以翻了）；
     * [quiet] 說現在靜止的地方。靠「看到兩次」確認的字，背景本來就一直在動，所以變了也先留著，
     * 但那裡停下來了而且和辨識時不一樣（換成別的字了），就不要了。
     */
    fun refresh(changed: (Box) -> Boolean, stable: (Box) -> Boolean, quiet: (Box) -> Boolean) {
        if (candidates.isNotEmpty()) {
            candidates = candidates.filter { c ->
                !changed(c.watch) || (c in seenTwice && !quiet(c.watch))
            }
        }
        if (lastBlocks.isEmpty()) return
        val more = lastBlocks.filter { b ->
            b !in candidates && stable(b.watch) && _shown.none { it.box.intersects(b.box) }
        }
        if (more.isNotEmpty()) candidates = candidates + more
    }

    /** 把已經有譯文的文字貼到螢幕上（[now] 是現在的時間）。回傳 true 代表螢幕上的譯文有變、需要重畫。 */
    fun place(translations: Map<String, String>, now: Long = 0): Boolean {
        var changed = false
        val waiting = ArrayList<ScreenText>()
        for (c in candidates) {
            val t = c.note ?: translations[c.text]
            when {
                _shown.any { it.box.intersects(c.box) } -> {} // 已經被別塊譯文蓋住
                t == null -> waiting += c
                // 譯文和原文一樣（例如手機介面本來就是中文）：不用蓋一塊一樣的字上去
                t.trim() == c.text.trim() -> {}
                c.note != null -> {
                    add(Shown(c.box, c.text, t, moving = c in seenTwice, placedAt = now, ink = c.ink, source = c.source, note = true))
                    changed = true
                }
                else -> {
                    val area = OverlayGeometry.textArea(c.box, t, c.ink)
                    // 借來的地方剛好有別塊譯文：不借了，畫的時候也不能借
                    val free = area == c.box || _shown.none { it.box.intersects(area) }
                    val ink = if (free) c.ink else c.ink?.copy(freeLeft = 0, freeRight = 0)
                    add(Shown(if (free) area else c.box, c.text, t, moving = c in seenTwice, placedAt = now, ink = ink, source = c.box))
                    changed = true
                }
            }
        }
        candidates = waiting
        return changed
    }

    /** 貼上去的東西蓋到小字看著的地方：那裡的樣子要重新記，不然會被當成畫面變了。 */
    private fun add(s: Shown) {
        for (n in _shown) if (n.note && n.watch.intersects(s.drawn)) n.ref = null
        _shown += s
    }

    /**
     * 要排隊翻譯的文字：大的（通常是標題、對話）先翻。
     * [skip] 是剛剛翻譯失敗的文字：先讓給其他文字，不要一直佔著名額。
     */
    fun wanted(translations: Map<String, String>, skip: Set<String> = emptySet()): List<String> =
        candidates.asSequence()
            .filter { it.note == null && it.text !in translations && it.text !in skip }
            .sortedByDescending { it.box.area }
            .map { it.text }
            .distinct()
            .take(maxWanted)
            .toList()

    companion object {
        /** 譯文的框畫出來會比文字的範圍大一點（邊框、圓角），遮的時候多留幾個像素。 */
        const val MASK_MARGIN = 3

        /**
         * 譯文的背景往外淡出，畫到框外面幾個像素（不含）：跟著字的大小。淡出的地方沒有字，辨識時不用遮（遮了反而會切到旁邊的字），
         * 只有比對畫面時要避開。不能太寬：剛貼上去就捲了一點的話，要靠框旁邊的樣子才看得出來。
         */
        fun edge(ink: TextInk?): Int = MASK_MARGIN + ((ink?.size ?: 0) / 4 - 3).coerceIn(4, 8)

        /** 一直動的背景上的譯文，貼上去之後至少留多久。 */
        const val MOVING_MIN_SHOW_MS = 2500L

        private const val MAX_RECENT = 64

        /** 兩次辨識之間，畫面在動的地方文字辨識結果會有一兩個字不同，差不多就算同一句。 */
        private const val SIMILAR = 0.8f

        private fun similar(a: String, b: String): Boolean = a == b || LiveTextTracker.similarity(a, b) >= SIMILAR

        /** 上次也看到了：一樣的字（位置可以稍微移動），或差不多的位置差不多的字。 */
        private fun seenAgain(prev: ScreenText, cur: ScreenText): Boolean =
            prev.text == cur.text || (prev.source.intersects(cur.source) && similar(prev.text, cur.text))
    }
}
