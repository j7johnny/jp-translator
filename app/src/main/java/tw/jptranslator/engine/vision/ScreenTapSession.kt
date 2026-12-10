package tw.jptranslator.engine.vision

/**
 * 「點一下翻譯」的一次：辨識點下去那一刻的畫面，字全部拿去翻，翻好一句貼一句；
 * 畫面動了（捲動、換頁、換 App）就全部清掉，等下一次點。純邏輯，不碰 Android 的類別。
 *
 * 之後每一張新畫面都呼叫 [onFrame]，判斷要不要清掉：
 * - 字所在的地方變了：兩塊以上、或一半以上的字都變了（捲動、換頁）→ 全部清掉；
 *   只有一塊變了（例如倒數的數字）→ 只拿掉那一塊。
 * - 一大片都變了（換 App、全螢幕的轉場）→ 全部清掉。
 * - 沒有字的地方在動（小動畫、廣告、游標）、浮動按鈕、狀態列：不算。
 *
 * 所有的框都用原畫面的座標；縮圖是原畫面的 1/[scale]。
 */
class ScreenTapSession(
    maxWanted: Int = 12,
    private val scale: Int = 4,
    private val tolerance: Int = 10,
) {
    val tracker = ScreenLiveTracker(maxWanted)

    /** 辨識那一刻的畫面（縮圖），還沒貼譯文的字拿它來比。 */
    private var base: IntArray? = null
    private var width = 0

    /** 這次要翻的字有幾種（算進度用）。 */
    var total = 0
        private set

    val active: Boolean get() = base != null

    enum class Change {
        /** 沒有變（或只是沒有字的地方在動）。 */
        NONE,

        /** 有一塊字變了，拿掉了那一塊。 */
        SOME,

        /** 畫面換了：全部清掉，這次結束。 */
        ALL,
    }

    /**
     * 辨識完成：[thumb] 是辨識的那張畫面的縮圖（寬 [thumbWidth]），[texts] 是辨識到要翻的字，
     * 和 [extra]（浮動按鈕）重疊的不要。
     */
    fun start(thumb: IntArray, thumbWidth: Int, texts: List<ScreenText>, extra: List<Box> = emptyList()) {
        tracker.reset()
        tracker.onOcr(texts, extra) { true }
        base = thumb
        width = thumbWidth
        total = tracker.candidates.map { it.text }.distinct().size
    }

    fun clear() {
        tracker.reset()
        base = null
        width = 0
        total = 0
    }

    /**
     * 新的一張畫面（縮圖 [thumb]，寬 [thumbWidth]）。[crop] 回傳原畫面某一塊的像素（檢查貼上去的譯文底下），
     * [ignore] 是怎麼變都不算的地方（浮動按鈕、狀態列）。回傳 [Change.ALL] 時已經清掉了。
     */
    fun onFrame(thumb: IntArray, thumbWidth: Int, ignore: List<Box>, now: Long, crop: (Box) -> IntArray): Change {
        val b = base ?: return Change.NONE
        if (thumbWidth != width || thumb.size != b.size) {
            clear()
            return Change.ALL
        }
        val before = tracker.shown.size + tracker.candidates.size
        // 剛貼上去的譯文：這一張是第一次看到它們蓋在畫面上，底下的樣子拿這一張當準（之後和它比）
        val fresh = tracker.shown.filter { it.ref == null }
        val removed = tracker.checkShown(now, crop)
        // 我們自己的東西（貼上去的譯文、浮動按鈕）和狀態列不比
        val skip = skipMask(ignore + tracker.masks() + removed.map { it.box.inflate(ScreenLiveTracker.MASK_MARGIN) })
        // 還沒貼上去的字：和辨識那一刻比
        val waiting = tracker.candidates.filter { changed(b, thumb, skip, it.box) }
        // 剛貼上去的譯文底下被蓋住了看不到，改看它外面一圈：捲動的話旁邊的字會移進來。
        // 不然貼上去之前剛好捲了一點，就會把捲過的畫面當成原本的樣子，譯文一直留在錯的位置
        val moved = fresh.filter { s ->
            s in tracker.shown && changed(b, thumb, skip, s.box.inflate(ScreenLiveTracker.MASK_MARGIN + BAND * scale))
        }
        if (moved.isNotEmpty()) tracker.drop(moved)
        val changedBlocks = removed.size + waiting.size + moved.size
        val bigChange = changedFraction(b, thumb, skip) >= ALL_FRACTION
        if (bigChange || changedBlocks >= 2 || (changedBlocks > 0 && changedBlocks * 2 >= before)) {
            clear()
            return Change.ALL
        }
        if (changedBlocks == 0) return Change.NONE
        if (waiting.isNotEmpty()) {
            val gone = waiting.map { it.box }.toHashSet()
            tracker.refresh(changed = { it in gone }, stable = { false }, quiet = { true })
        }
        return Change.SOME
    }

    /** 這一塊（原畫面座標）和辨識那一刻比起來變了。 */
    private fun changed(a: IntArray, b: IntArray, skip: BooleanArray, box: Box): Boolean {
        val height = a.size / width
        val c = box.shrink(scale).clip(width, height)
        if (c.isEmpty) return false
        var n = 0
        var diff = 0
        for (y in c.top until c.bottom) {
            val row = y * width
            for (x in c.left until c.right) {
                val i = row + x
                if (skip[i]) continue
                n++
                if (a[i] != b[i] && ScreenDiff.delta(a[i], b[i]) > tolerance) diff++
            }
        }
        return n > 0 && diff >= maxOf(2, (n * BLOCK_FRACTION).toInt())
    }

    /** 縮圖上哪些點不用比（[covered] 是原畫面座標）。 */
    private fun skipMask(covered: List<Box>): BooleanArray {
        val size = base?.size ?: 0
        val height = if (width > 0) size / width else 0
        val skip = BooleanArray(size)
        for (box in covered) {
            val c = box.shrink(scale).clip(width, height)
            for (y in c.top until c.bottom) {
                val row = y * width
                for (x in c.left until c.right) skip[row + x] = true
            }
        }
        return skip
    }

    /** 扣掉不用比的地方之後，有多少比例的地方變了。 */
    private fun changedFraction(a: IntArray, b: IntArray, skip: BooleanArray): Float {
        var n = 0
        var diff = 0
        for (i in a.indices) {
            if (skip[i]) continue
            n++
            if (a[i] != b[i] && ScreenDiff.delta(a[i], b[i]) > tolerance) diff++
        }
        return if (n == 0) 0f else diff.toFloat() / n
    }

    companion object {
        /** 一塊字裡面有這麼多比例的像素變了，就算那塊字變了。 */
        private const val BLOCK_FRACTION = 0.03f

        /** 整個畫面有這麼多比例變了，就算換了畫面。 */
        private const val ALL_FRACTION = 0.3f

        /** 剛貼上去的譯文外面看幾圈（縮圖的點）。 */
        private const val BAND = 2
    }
}
