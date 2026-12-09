package tw.jptranslator.engine.vision

/** 畫面上辨識到的一塊文字。 */
data class ScreenText(val box: Box, val text: String)

/**
 * 螢幕「即時翻譯」的狀態：哪些譯文已經貼在螢幕上、哪些文字在等翻譯。
 * 純邏輯，不碰 Android 的類別；實際的擷取、辨識、畫圖由 ScreenTranslateService 負責。
 *
 * 每一輪的流程（由呼叫端依序呼叫）：
 * 1. [checkShown]：檢查每塊譯文底下的畫面有沒有變，變了就拿掉（下一輪重新辨識）。
 * 2. [needsOcr]：畫面除了我們自己的譯文以外有沒有變；有變才需要重新辨識。
 *    - 要辨識：辨識完呼叫 [onOcr]；
 *    - 不用辨識（或根本沒有新畫面）：呼叫 [onUnchanged]。
 * 3. [place]：把已經翻好的文字貼上去。
 * 4. [wanted]：還在等翻譯的文字，交給翻譯佇列。
 */
class ScreenLiveTracker(
    /** 縮圖的縮小倍率（[needsOcr] 用的縮圖是原畫面的 1/factor）。 */
    private val thumbFactor: Int = 4,
    /** 一次最多排幾塊去翻譯。 */
    private val maxWanted: Int = 12,
) {
    /** 一塊已經貼在螢幕上的譯文。[ref] 是貼上去之後那塊區域的像素，用來發現底下的畫面變了。 */
    class Shown(val box: Box, val text: String, val translation: String) {
        var ref: IntArray? = null
    }

    private val _shown = ArrayList<Shown>()
    val shown: List<Shown> get() = _shown

    /** 連續兩次都看到、等著翻譯（或等著貼上去）的文字。 */
    var candidates: List<ScreenText> = emptyList()
        private set

    private var lastBlocks: List<ScreenText> = emptyList()
    private var lastTexts: Set<String> = emptySet()
    private var lastThumb: IntArray? = null
    private var lastThumbWidth = 0

    /** 全部重來（暫停、換方向、螢幕旋轉）。 */
    fun reset() {
        _shown.clear()
        candidates = emptyList()
        lastBlocks = emptyList()
        lastTexts = emptySet()
        lastThumb = null
    }

    /**
     * 檢查每塊譯文底下的畫面。[crop] 回傳目前畫面上某一塊區域的像素。
     * 回傳 true 代表有譯文被拿掉了：這張畫面上還蓋著它，不能拿來辨識，等下一輪。
     */
    fun checkShown(crop: (Box) -> IntArray): Boolean {
        var removed = false
        val it = _shown.iterator()
        while (it.hasNext()) {
            val s = it.next()
            val cur = crop(s.box)
            val ref = s.ref
            if (ref == null) {
                s.ref = cur
            } else if (ScreenDiff.regionChanged(ref, cur)) {
                it.remove()
                removed = true
            }
        }
        if (removed) {
            // 畫面正在變：之前看到的文字都要重新確認
            candidates = emptyList()
            lastBlocks = emptyList()
            lastTexts = emptySet()
            lastThumb = null
        }
        return removed
    }

    /** 我們自己蓋住、辨識時要遮掉的區域（譯文＋呼叫端給的 [extra]，例如浮動按鈕）。 */
    fun masks(extra: List<Box> = emptyList()): List<Box> = _shown.map { it.box.inflate(MASK_MARGIN) } + extra

    /**
     * [thumb] 是目前畫面縮小 [thumbFactor] 倍的像素（寬 [thumbWidth]）。
     * 和上次辨識時的畫面比，除了我們自己蓋住的地方以外都一樣的話，就不用再辨識。
     */
    fun needsOcr(thumb: IntArray, thumbWidth: Int, extra: List<Box> = emptyList()): Boolean {
        val last = lastThumb ?: return true
        if (thumbWidth != lastThumbWidth) return true
        val ignore = masks(extra).map { it.shrink(thumbFactor) }
        return ScreenDiff.changedOutside(last, thumb, thumbWidth, ignore)
    }

    /** 辨識完成。[blocks] 是遮掉 [masks] 之後辨識到、需要翻譯的文字。 */
    fun onOcr(blocks: List<ScreenText>, thumb: IntArray, thumbWidth: Int, extra: List<Box> = emptyList()) {
        val covered = masks(extra)
        val fresh = blocks.filter { b -> !b.box.isEmpty && covered.none { it.intersects(b.box) } }
        // 連續兩次都看到一樣的文字才算數，避免捲動途中、文字一個一個出現時翻到一半的句子
        candidates = fresh.filter { it.text in lastTexts }
        lastTexts = fresh.map { it.text }.toSet()
        lastBlocks = fresh
        lastThumb = thumb
        lastThumbWidth = thumbWidth
    }

    /** 畫面沒有變：上次辨識到的文字都算穩定了。 */
    fun onUnchanged() {
        candidates = lastBlocks.filter { b -> _shown.none { it.box.intersects(b.box) } }
    }

    /** 把已經有譯文的文字貼到螢幕上。回傳 true 代表螢幕上的譯文有變、需要重畫。 */
    fun place(translations: Map<String, String>): Boolean {
        var changed = false
        val waiting = ArrayList<ScreenText>()
        for (c in candidates) {
            val t = translations[c.text]
            when {
                _shown.any { it.box.intersects(c.box) } -> {} // 已經被別塊譯文蓋住
                t == null -> waiting += c
                // 譯文和原文一樣（例如手機介面本來就是中文）：不用蓋一塊一樣的字上去
                t.trim() == c.text.trim() -> {}
                else -> {
                    _shown += Shown(c.box, c.text, t)
                    changed = true
                }
            }
        }
        candidates = waiting
        return changed
    }

    /**
     * 要排隊翻譯的文字：大的（通常是標題、對話）先翻。
     * [skip] 是剛剛翻譯失敗的文字：先讓給其他文字，不要一直佔著名額。
     */
    fun wanted(translations: Map<String, String>, skip: Set<String> = emptySet()): List<String> =
        candidates.asSequence()
            .filter { it.text !in translations && it.text !in skip }
            .sortedByDescending { it.box.area }
            .map { it.text }
            .distinct()
            .take(maxWanted)
            .toList()

    companion object {
        /** 譯文的框畫出來會比文字的範圍大一點（邊框、圓角），遮的時候多留幾個像素。 */
        const val MASK_MARGIN = 3
    }
}
