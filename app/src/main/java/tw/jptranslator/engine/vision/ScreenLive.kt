package tw.jptranslator.engine.vision

/**
 * 即時螢幕翻譯每一輪「看畫面」的步驟：把 [ScreenLiveTracker]（貼上去的譯文、等著翻的字）
 * 和 [ScreenSettle]（畫面停下來了沒、該不該辨識）接起來。
 * ScreenTranslateService 和測試用同一份，測試測到的就是手機上跑的流程。純邏輯，不碰 Android 的類別。
 *
 * 每一輪：有新畫面就 [onFrame]；然後 [refresh]；[ScreenSettle.decide] 說要辨識的話，辨識完呼叫 [onOcr]（失敗呼叫 [onOcrFailed]）；
 * 最後 [ScreenLiveTracker.place] 把翻好的貼上去。
 * 被拿掉譯文的那一張畫面不辨識（上面還蓋著那些譯文），辨識花了一段時間、途中又有新畫面的話，先看過新畫面再貼。
 */
class ScreenLive(maxWanted: Int = 12, scale: Int = 4) {
    val tracker = ScreenLiveTracker(maxWanted)
    val settle = ScreenSettle(scale = scale)

    /** 上一張畫面不看的地方（浮動按鈕、狀態列）。 */
    private var lastIgnore: List<Box> = emptyList()

    fun reset() {
        tracker.reset()
        settle.reset()
        lastIgnore = emptyList()
    }

    /**
     * 新的一張畫面。[thumb] 是縮圖（寬 [thumbWidth]），[crop] 回傳原畫面某一塊的像素，
     * [ignore] 是譯文以外、怎麼變都不算的地方（浮動按鈕、狀態列）。
     * 回傳被拿掉的譯文：不是空的話，這張畫面上還蓋著它們，這次不要辨識。
     */
    fun onFrame(
        thumb: IntArray,
        thumbWidth: Int,
        ignore: List<Box>,
        now: Long,
        crop: (Box) -> IntArray,
    ): List<ScreenLiveTracker.Shown> {
        // 之前不看、現在要看的地方（狀態列藏起來了、浮動按鈕移走了）：那裡的字還沒辨識過，當作剛變過
        for (b in lastIgnore) if (b !in ignore) settle.touch(b, now, urgent = false)
        lastIgnore = ignore
        val removed = tracker.checkShown(now, crop)
        // 拿掉的譯文這張畫面上還在，那幾塊不比；其他地方照常比對，等著貼的字底下變了就不要了
        val gone = removed.map { it.box.inflate(ScreenLiveTracker.MASK_MARGIN) }
        settle.onFrame(thumb, thumbWidth, tracker.masks(ignore) + gone, now)
        // 譯文底下的字換了：早點重新辨識。一直動的背景上的字幕，譯文至少留了一陣子才拿掉（見 ScreenLiveTracker.Shown），
        // 拿掉之後馬上再看一次，同一句還在的話就貼回去，不會一直空在那裡
        for (s in removed) settle.touch(s.box, now)
        return removed
    }

    /** 每一輪看完畫面：辨識之後底下又變了的字不要了；那時還在動、之後停下來的字可以翻了。 */
    fun refresh(now: Long) {
        val at = settle.lastOcrAt
        tracker.refresh(
            changed = { settle.changedAfter(it, at) },
            stable = { settle.stableSince(it, at, now) },
            quiet = { settle.quietAt(it, now) },
        )
    }

    /** 辨識完成：[texts] 是 [at] 那張畫面上辨識到的字；和 [extra]（浮動按鈕）重疊的不要。 */
    fun onOcr(at: Long, why: ScreenSettle.Why, texts: List<ScreenText>, extra: List<Box> = emptyList()) {
        // 辨識的那一刻底下已經靜止一陣子的字：直接翻
        val found = tracker.onOcr(texts, extra) { settle.quietAt(it, at) }
        settle.onOcr(
            at,
            why,
            productive = found == ScreenLiveTracker.Found.NEW,
            changed = found != ScreenLiveTracker.Found.NOTHING_NEW,
        )
    }

    /** 辨識失敗：當作沒辨識，隔一下再試。 */
    fun onOcrFailed(at: Long) = settle.onOcrFailed(at)
}
