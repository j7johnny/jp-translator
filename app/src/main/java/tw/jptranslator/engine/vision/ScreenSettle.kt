package tw.jptranslator.engine.vision

import kotlin.math.max
import kotlin.math.min

/**
 * 螢幕即時翻譯：畫面「停下來了沒」、什麼時候該重新辨識。純邏輯，不碰 Android 的類別。
 *
 * 畫面（縮圖）切成一格一格，每一格記下最後一次變動的時間：
 * - 有格子在上次辨識之後變過、而且已經停了 [quietMs]：馬上辨識（[Why.SETTLED]）。
 *   辨識到的字只要底下一直是靜止的，就可以直接翻（見 [quietAt]），不必等第二次辨識結果相同。
 * - 一直在動、超過 [forceAfterMs] 還沒停（影片、動態背景）：不等了，照樣辨識（[Why.FORCED]），
 *   但這種地方要連續兩次看到差不多的字才翻；什麼新字都沒看到的話，下次隔久一點（最多 [maxForceGapMs]）。
 * - 一直閃的地方（游標、動畫的小圖示、「タップしてスタート」）：停下來觸發辨識、卻沒有任何新的字，
 *   那幾格之後要多等一陣子才能再觸發（越閃越久；小地方最多 [maxNoiseHoldMs]，一大片最多 [maxBigHoldMs]），
 *   不會一直佔著處理器和翻譯模型搶。一大片變成「之前沒看過的樣子」（捲動、翻頁）就不用等。
 *
 * 會一直變、但不用翻的地方（我們自己的譯文、浮動按鈕、狀態列的時間和網速）由呼叫端從 [onFrame] 的 ignore 排除。
 * 所有的框都用原畫面的座標；縮圖是原畫面的 1/[scale]。
 */
class ScreenSettle(
    private val scale: Int = 4,
    /** 一格是縮圖上幾個像素見方。 */
    private val tile: Int = 8,
    private val quietMs: Long = 250,
    private val forceAfterMs: Long = 1500,
    private val forceGapMs: Long = 1000,
    private val maxForceGapMs: Long = 6000,
    private val maxNoiseHoldMs: Long = 30_000,
    private val maxBigHoldMs: Long = 2000,
    private val tolerance: Int = 10,
) {
    /** 兩次變動隔這麼久以上，才算新的一段變動（太短的話，每秒閃三四次的動畫會一直被當成剛開始動）。 */
    private val motionGapMs = quietMs * 2
    enum class Why { NONE, SETTLED, FORCED }

    private var thumb: IntArray? = null
    private var width = 0
    private var height = 0
    private var cols = 0
    private var rows = 0

    /** 每一格：最後一次變動、這一段連續變動從什麼時候開始、上次辨識之後有沒有變過。 */
    private var lastChange = LongArray(0)
    private var movingSince = LongArray(0)
    private var dirty = BooleanArray(0)

    /** 每一格：觸發辨識卻沒看到新字的次數，和在那之前不能再觸發的時間。 */
    private var noise = IntArray(0)
    private var holdUntil = LongArray(0)

    /** 這次辨識是哪幾格觸發的（[decide] 記下，[onOcr] 用）。 */
    private var triggered = IntArray(0)

    /** 每一格最近出現過的幾種樣子（雜湊）：一直在兩三種樣子之間閃的，不算「新的畫面」。 */
    private var states = IntArray(0)
    private var stateNext = IntArray(0)
    private var stateFill = IntArray(0)

    /** 一大片剛開始動、在等它停下來，從什麼時候開始等的（最多等 [forceAfterMs]）。 */
    private var blockedSince = NEVER

    /** 第一張畫面的時間：那時「變動」的只是我們剛開始看，不是真的在動。 */
    private var startedAt = NEVER

    /** 上次辨識的那張畫面是什麼時候的。 */
    var lastOcrAt = NEVER
        private set
    private var forcedMisses = 0

    /** 連續辨識失敗幾次，和在那之前不再試的時間。 */
    private var failures = 0
    private var retryAt = NEVER

    fun reset() {
        thumb = null
        width = 0
        height = 0
        cols = 0
        rows = 0
        lastOcrAt = NEVER
        forcedMisses = 0
        triggered = IntArray(0)
        blockedSince = NEVER
        failures = 0
        retryAt = NEVER
    }

    /**
     * 新的一張畫面：[frame] 是縮圖的像素（寬 [frameWidth]），[ignore] 裡的地方不管怎麼變都不算。
     * 第一張畫面（或大小變了）整個算剛變過。
     */
    fun onFrame(frame: IntArray, frameWidth: Int, ignore: List<Box>, now: Long) {
        val prev = thumb
        if (prev == null || frameWidth != width || frame.size != prev.size || frameWidth <= 0) {
            setUp(frameWidth, frame.size / max(1, frameWidth))
            startedAt = now
            for (t in lastChange.indices) {
                markChanged(t, now, fresh = true)
                remember(t, tileHash(frame, t))
            }
            thumb = frame
            return
        }
        val skip = BooleanArray(frame.size)
        for (b in ignore) {
            val c = b.shrink(scale).clip(width, height)
            for (y in c.top until c.bottom) {
                val row = y * width
                for (x in c.left until c.right) skip[row + x] = true
            }
        }
        val changed = ArrayList<Int>()
        val novel = ArrayList<Int>()
        for (ty in 0 until rows) {
            for (tx in 0 until cols) {
                val t = ty * cols + tx
                if (tileChanged(prev, frame, skip, tx, ty)) {
                    markChanged(t, now)
                    changed += t
                    if (remember(t, tileHash(frame, t))) novel += t
                }
            }
        }
        // 一大片一起變成沒看過的樣子（捲動、翻頁、換場景）不是閃爍：之前沒看到新字而在等的格子，這次不用等。
        // 在幾種樣子之間來回閃的一大片（「タップしてスタート」）不算
        if (changed.size >= bigTiles()) for (t in novel) clearNoise(t)
        thumb = frame
    }

    /**
     * 我們知道這塊地方剛變了（貼上去的譯文底下變了、拿掉）。
     * [urgent]：原本是靜止的字換了，一直在動的地方也要早點重新辨識。
     */
    fun touch(box: Box, now: Long, urgent: Boolean = true) {
        forTiles(box) { markChanged(it, now) }
        if (urgent) forcedMisses = 0
    }

    /** 現在要不要辨識。要的話記下是哪幾格觸發的，辨識完呼叫 [onOcr]。 */
    fun decide(now: Long): Why {
        if (thumb == null || now < retryAt) return Why.NONE
        val settled = ArrayList<Int>()
        var forced = false
        var justMoving = 0
        for (t in lastChange.indices) {
            val young = now - movingSince[t] < forceAfterMs
            if (now - lastChange[t] < quietMs && young && movingSince[t] != startedAt) justMoving++
            if (!dirty[t]) continue
            if (now - lastChange[t] >= quietMs) {
                if (now >= holdUntil[t]) settled += t
            } else if (!young) {
                forced = true
            }
        }
        // 一大片才剛開始動（捲動、翻頁、換畫面的動畫還沒結束）：等它停，不要辨識到一半的畫面。
        // 最多等 [forceAfterMs]，免得一直有一大片在動的畫面永遠不辨識
        if (justMoving >= bigTiles()) {
            if (blockedSince == NEVER) blockedSince = now
            if (now - blockedSince < forceAfterMs) return Why.NONE
        } else {
            blockedSince = NEVER
        }
        if (settled.isNotEmpty()) {
            triggered = settled.toIntArray()
            return Why.SETTLED
        }
        if (forced && now - lastOcrAt >= forceGap()) {
            triggered = IntArray(0)
            return Why.FORCED
        }
        return Why.NONE
    }

    /**
     * 辨識完成。[at] 是辨識的那張畫面的時間；[productive]：看到最近沒看過的字；
     * [changed]：看到的字和上次辨識不一樣（可能是最近看過的，例如切回看過的分頁）。
     * 沒什麼用的辨識，觸發的那幾格之後要多等一陣子。
     */
    fun onOcr(at: Long, why: Why, productive: Boolean, changed: Boolean = productive) {
        for (t in dirty.indices) if (lastChange[t] <= at) dirty[t] = false
        // 一大片：辨識到的字和上次不一樣就算有用（切回看過的分頁、翻回上一頁，要馬上把譯文貼回去）；
        // 什麼字都沒變的話等一下下（最多 [maxBigHoldMs]；變成沒看過的樣子時就不用等，見 onFrame）。
        // 小地方（游標、一閃一閃的字）：要看到最近沒看過的字才算，不然越等越久
        val big = triggered.size >= bigTiles()
        val useful = if (big) changed else productive
        for (t in triggered) {
            if (t !in noise.indices) continue
            if (useful) {
                clearNoise(t)
            } else {
                noise[t]++
                holdUntil[t] = at + noiseHold(noise[t], big)
            }
        }
        triggered = IntArray(0)
        failures = 0
        retryAt = NEVER
        forcedMisses = when {
            changed -> 0
            why == Why.FORCED -> forcedMisses + 1
            else -> forcedMisses
        }
        lastOcrAt = at
    }

    /**
     * 辨識失敗（[at] 是那張畫面的時間）：就當這次沒辨識，畫面上的變動都還在等辨識，
     * 但隔一下再試（連續失敗的話越隔越久，最多 [MAX_RETRY_MS]），不要一直重來。
     */
    fun onOcrFailed(at: Long) {
        triggered = IntArray(0)
        failures++
        retryAt = at + min(MAX_RETRY_MS, RETRY_MS shl min(failures - 1, 4))
    }

    /** 這一塊（原畫面座標）最後一次變動的時間；還沒有畫面時當作一直在變。 */
    fun lastChangeIn(box: Box): Long {
        if (thumb == null) return Long.MAX_VALUE
        var latest = NEVER
        forTiles(box) { latest = max(latest, lastChange[it]) }
        return latest
    }

    /** 這一塊在 [at] 那時已經靜止了一陣子：那時辨識到的字就是最後的樣子，可以直接翻。 */
    fun quietAt(box: Box, at: Long): Boolean {
        val c = lastChangeIn(box)
        return c <= at && at - c >= quietMs
    }

    /** [at] 那時辨識到的字，之後底下的畫面又變了。 */
    fun changedAfter(box: Box, at: Long): Boolean = lastChangeIn(box) > at

    /** [at] 那時還在動、但之後就沒再變過，到 [now] 已經停了一陣子：那時辨識到的字也可以翻了。 */
    fun stableSince(box: Box, at: Long, now: Long): Boolean {
        val c = lastChangeIn(box)
        return c <= at && now - c >= quietMs
    }

    /**
     * 多久之後再看一次畫面（毫秒）：有地方剛動過、可能快停了的時候常常看（[fastMs]），
     * 只剩一直在動的地方時慢一點（[slowMs]），什麼都沒動就用 [idleMs]。
     */
    fun nextLookIn(now: Long, fastMs: Long, slowMs: Long, idleMs: Long): Long {
        if (thumb == null) return fastMs
        var best = idleMs
        for (t in lastChange.indices) {
            val recent = now - lastChange[t] < quietMs + fastMs
            // 上次辨識之後沒變過、最近也沒動：不用管
            if (!dirty[t] && !recent) continue
            // 一直閃、正在等的格子：等它的時間到了再說（一直在動的話 recent 會是 true）
            if (!recent && now < holdUntil[t]) continue
            best = min(best, if (now - movingSince[t] < forceAfterMs) fastMs else slowMs)
            if (best == fastMs) break
        }
        return best
    }

    private fun clearNoise(t: Int) {
        noise[t] = 0
        holdUntil[t] = 0
    }

    /** 幾格以上算「一大片」：畫面的 2%，至少 16 格。 */
    private fun bigTiles(): Int = max(16, lastChange.size / 50)

    private fun forceGap(): Long = min(maxForceGapMs, forceGapMs shl min(forcedMisses, 4))

    private fun noiseHold(n: Int, big: Boolean): Long =
        min(if (big) maxBigHoldMs else maxNoiseHoldMs, NOISE_HOLD_MS shl min(n - 1, 10))

    /** 記下這一格現在的樣子；回傳是不是最近沒出現過的樣子。 */
    private fun remember(t: Int, hash: Int): Boolean {
        val base = t * STATES
        for (i in 0 until stateFill[t]) if (states[base + i] == hash) return false
        states[base + stateNext[t]] = hash
        stateNext[t] = (stateNext[t] + 1) % STATES
        if (stateFill[t] < STATES) stateFill[t]++
        return true
    }

    private fun tileHash(frame: IntArray, t: Int): Int {
        val tx = t % cols
        val ty = t / cols
        val x0 = tx * tile
        val x1 = min(width, x0 + tile)
        val y1 = min(height, (ty + 1) * tile)
        var h = 17
        for (y in ty * tile until y1) {
            val row = y * width
            // 只看每個顏色的高位元：差一兩級的雜訊不算不同的樣子
            for (x in x0 until x1) h = h * 31 + (frame[row + x] and 0xF0F0F0)
        }
        return h
    }

    private fun setUp(w: Int, h: Int) {
        width = w
        height = h
        cols = (w + tile - 1) / tile
        rows = (h + tile - 1) / tile
        val n = cols * rows
        lastChange = LongArray(n) { NEVER }
        movingSince = LongArray(n) { NEVER }
        dirty = BooleanArray(n)
        noise = IntArray(n)
        holdUntil = LongArray(n)
        triggered = IntArray(0)
        states = IntArray(n * STATES)
        stateNext = IntArray(n)
        stateFill = IntArray(n)
        blockedSince = NEVER
    }

    private fun markChanged(t: Int, now: Long, fresh: Boolean = false) {
        // 停過一陣子之後又動了：新的一段變動
        if (fresh || now - lastChange[t] >= motionGapMs) movingSince[t] = now
        lastChange[t] = now
        dirty[t] = true
    }

    private fun tileChanged(a: IntArray, b: IntArray, skip: BooleanArray, tx: Int, ty: Int): Boolean {
        val x0 = tx * tile
        val x1 = min(width, x0 + tile)
        val y1 = min(height, (ty + 1) * tile)
        for (y in ty * tile until y1) {
            val row = y * width
            for (x in x0 until x1) {
                val i = row + x
                if (!skip[i] && a[i] != b[i] && ScreenDiff.delta(a[i], b[i]) > tolerance) return true
            }
        }
        return false
    }

    private inline fun forTiles(box: Box, action: (Int) -> Unit) {
        if (cols == 0) return
        val c = box.shrink(scale).clip(width, height)
        if (c.isEmpty) return
        for (ty in c.top / tile..(c.bottom - 1) / tile) {
            for (tx in c.left / tile..(c.right - 1) / tile) action(ty * cols + tx)
        }
    }

    companion object {
        const val NEVER = Long.MIN_VALUE / 4
        private const val NOISE_HOLD_MS = 500L
        private const val RETRY_MS = 1000L
        private const val MAX_RETRY_MS = 8000L

        /** 每一格記住最近幾種樣子。 */
        private const val STATES = 4
    }
}
