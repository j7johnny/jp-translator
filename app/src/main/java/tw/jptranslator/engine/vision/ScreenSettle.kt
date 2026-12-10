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
 * - 一直閃的小地方（游標、動畫的小圖示）：停下來觸發辨識、卻沒有任何新的字，
 *   那幾格之後要多等一陣子才能再觸發（越閃越久，最多 [maxNoiseHoldMs]），不會一直佔著處理器和翻譯模型搶。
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
    private val tolerance: Int = 10,
) {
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

    /** 第一張畫面的時間：那時「變動」的只是我們剛開始看，不是真的在動。 */
    private var startedAt = NEVER

    /** 上次辨識的那張畫面是什麼時候的。 */
    var lastOcrAt = NEVER
        private set
    private var forcedMisses = 0

    fun reset() {
        thumb = null
        width = 0
        height = 0
        cols = 0
        rows = 0
        lastOcrAt = NEVER
        forcedMisses = 0
        triggered = IntArray(0)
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
            for (t in lastChange.indices) markChanged(t, now, fresh = true)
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
        for (ty in 0 until rows) {
            for (tx in 0 until cols) {
                val t = ty * cols + tx
                if (tileChanged(prev, frame, skip, tx, ty)) {
                    markChanged(t, now)
                    changed += t
                }
            }
        }
        // 一大片一起變（捲動、翻頁、換場景）不是閃爍：之前沒看到新字而在等的格子，這次不用等
        if (changed.size >= bigTiles()) for (t in changed) clearNoise(t)
        thumb = frame
    }

    /** 我們知道這塊地方的字剛換了（貼上去的譯文底下變了、拿掉）：一直在動的地方也要早點重新辨識。 */
    fun touch(box: Box, now: Long) {
        forTiles(box) { markChanged(it, now) }
        forcedMisses = 0
    }

    /** 現在要不要辨識。要的話記下是哪幾格觸發的，辨識完呼叫 [onOcr]。 */
    fun decide(now: Long): Why {
        if (thumb == null) return Why.NONE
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
        // 一大片才剛開始動（捲動、翻頁、換畫面的動畫還沒結束）：等它停，不要辨識到一半的畫面
        if (justMoving >= bigTiles()) return Why.NONE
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
     * 辨識完成。[at] 是辨識的那張畫面的時間，[productive] 是有沒有看到新的字。
     * 沒看到新字的話，觸發這次辨識的那幾格之後要多等一陣子。
     */
    fun onOcr(at: Long, why: Why, productive: Boolean) {
        for (t in dirty.indices) if (lastChange[t] <= at) dirty[t] = false
        // 一大片停下來卻沒有字（捲到沒有日文的地方）不算閃爍，只有一小塊一直觸發才要等
        val flicker = !productive && triggered.size < bigTiles()
        for (t in triggered) {
            if (t !in noise.indices) continue
            if (flicker) {
                noise[t]++
                holdUntil[t] = at + noiseHold(noise[t])
            } else if (productive) {
                clearNoise(t)
            }
        }
        triggered = IntArray(0)
        forcedMisses = when {
            productive -> 0
            why == Why.FORCED -> forcedMisses + 1
            else -> forcedMisses
        }
        lastOcrAt = at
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

    private fun noiseHold(n: Int): Long = min(maxNoiseHoldMs, NOISE_HOLD_MS shl min(n - 1, 10))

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
    }

    private fun markChanged(t: Int, now: Long, fresh: Boolean = false) {
        // 停過一陣子之後又動了：新的一段變動
        if (fresh || now - lastChange[t] >= quietMs) movingSince[t] = now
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
    }
}
