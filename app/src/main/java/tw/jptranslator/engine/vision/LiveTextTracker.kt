package tw.jptranslator.engine.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 相機「即時翻譯」的狀態：把前後幾張畫面辨識到的文字對起來。純邏輯，不碰 Android 的類別。
 *
 * 手拿著手機，每一張畫面辨識出來的字都會有一點不一樣（多一個「…」、某個字認成別的字），位置也會飄。
 * 以前要求「連續兩張一字不差」才翻譯、譯文也要一字不差才貼得上去，結果大的對話框一直沒有譯文。
 * 這裡改成：位置差不多、文字大部分相同，就當作同一塊字——
 * - 連續看到兩次就送去翻譯（不用一字不差）；
 * - 已經有譯文的，辨識結果稍微變了也繼續用原本的譯文，不重翻；
 * - 偶爾有一張沒看到（晃了一下），譯文多留一輪，不會閃一下不見。
 *
 * 要小心的是把「旁邊另一行很像的字」當成同一塊（菜單上只差價錢的兩行），那樣會貼錯譯文。所以：
 * 位置要很接近（以字的高度為準，不是整行的長度）、數字不同就不算同一塊；
 * 而且如果後來一直看到的是另一種寫法（一開始那張是糊的），會改翻後來的寫法。
 */
class LiveTextTracker(
    /** 一次最多排幾塊去翻譯（大的先翻）。 */
    private val maxWanted: Int = 16,
    /** 沒看到之後還保留幾輪。 */
    private val keepMissed: Int = 1,
) {
    /** 畫面上的一塊字。[texts] 是它被辨識成的幾種寫法，最常出現的排最前面（拿來翻譯的就是第一個）。 */
    data class Item(val box: Box, val texts: List<String>, val stable: Boolean) {
        /** 這塊字的譯文：先找主要的寫法，沒有的話其他寫法的也可以。 */
        fun translation(translations: Map<String, String>): String? =
            texts.firstNotNullOfOrNull { translations[it] }
    }

    private class Track(var box: Box, text: String) {
        /** 各種寫法被看到幾次；保留插入的順序，次數一樣時先出現的優先。 */
        val votes = LinkedHashMap<String, Int>().apply { put(text, 1) }
        var seen = 1
        var missed = 0

        val key: String get() = votes.maxByOrNull { it.value }!!.key
        val ordered: List<String> get() = votes.entries.sortedByDescending { it.value }.map { it.key }

        /**
         * 要不要送去翻譯：最常看到的寫法還沒有譯文，而且——
         * 別的寫法也都沒有譯文，或者這個寫法已經明顯比有譯文的那個常見（一開始翻到的是糊掉的那張）。
         */
        fun needsTranslation(translations: Map<String, String>): Boolean {
            val top = votes.maxByOrNull { it.value }!!
            if (top.key in translations) return false
            val translated = votes.filterKeys { it in translations }.maxOfOrNull { it.value } ?: return true
            return top.value >= RETRANSLATE_MIN_VOTES && top.value >= translated * 2
        }
    }

    private val tracks = ArrayList<Track>()

    @Synchronized
    fun reset() = tracks.clear()

    /** 新的一張畫面辨識到的文字（只給需要翻譯的）。 */
    @Synchronized
    fun update(blocks: List<ScreenText>) {
        val live = tracks.toList()
        // 先用「文字幾乎一樣、而且只出現一次」的配對，估計整個畫面移動了多少（手在平移）
        val (shiftX, shiftY) = estimateShift(blocks, live)

        class Pair(val block: Int, val track: Int, val score: Float)

        val pairs = ArrayList<Pair>()
        for ((bi, b) in blocks.withIndex()) {
            for ((ti, t) in live.withIndex()) {
                // 先比位置（便宜）。基準是字的高度（兩塊裡比較短的那一邊），不是整行的長度：
                // 用長度當基準的話，上下相鄰的兩行會被當成同一個位置
                val reach = max(MIN_REACH, min(min(b.box.width, b.box.height), min(t.box.width, t.box.height))).toFloat()
                val dx = centerX(b.box) - (centerX(t.box) + shiftX)
                val dy = centerY(b.box) - (centerY(t.box) + shiftY)
                val off = hypot(dx, dy) / reach
                if (off > MAX_OFFSET) continue
                val sim = t.votes.keys.maxOf { similarity(b.text, it) }
                if (sim < MIN_SIMILARITY) continue
                pairs += Pair(bi, ti, sim - 0.3f * off)
            }
        }
        val blockUsed = BooleanArray(blocks.size)
        val trackUsed = BooleanArray(live.size)
        for (p in pairs.sortedByDescending { it.score }) {
            if (blockUsed[p.block] || trackUsed[p.track]) continue
            blockUsed[p.block] = true
            trackUsed[p.track] = true
            val t = live[p.track]
            val b = blocks[p.block]
            t.box = b.box
            t.votes[b.text] = (t.votes[b.text] ?: 0) + 1
            // 寫法太多種（一直辨識成不同的字）：只留最常見的幾種
            if (t.votes.size > MAX_READINGS) t.votes.remove(t.votes.minByOrNull { it.value }!!.key)
            t.seen++
            t.missed = 0
        }
        // 這一張沒看到的：跟著畫面一起移，多留幾輪
        for ((ti, t) in live.withIndex()) {
            if (trackUsed[ti]) continue
            t.missed++
            if (t.missed > keepMissed) {
                tracks.remove(t)
            } else {
                t.box = Box(
                    t.box.left + shiftX.toInt(), t.box.top + shiftY.toInt(),
                    t.box.right + shiftX.toInt(), t.box.bottom + shiftY.toInt(),
                )
            }
        }
        for ((bi, b) in blocks.withIndex()) {
            if (!blockUsed[bi]) tracks += Track(b.box, b.text)
        }
    }

    /** 目前畫面上的每一塊字。 */
    @Synchronized
    fun items(): List<Item> = tracks.map { Item(it.box, it.ordered, it.seen >= 2) }

    /**
     * 要排隊翻譯的文字：連續看到兩次以上、還沒有譯文的，大的先翻。
     * [skip] 是剛剛翻譯失敗的文字：先讓給其他文字。
     */
    @Synchronized
    fun wanted(translations: Map<String, String>, skip: Set<String> = emptySet()): List<String> =
        tracks.asSequence()
            .filter { it.seen >= 2 && it.missed == 0 && it.needsTranslation(translations) }
            .sortedByDescending { it.box.area }
            .map { it.key }
            .filter { it !in skip }
            .distinct()
            .take(maxWanted)
            .toList()

    /**
     * 整個畫面移動了多少（手在平移或晃動）：找出「文字很像、而且彼此都只有對方這一個像的」幾組，取位移的中間值。
     * 找不到就當作沒有移動。
     */
    private fun estimateShift(blocks: List<ScreenText>, live: List<Track>): kotlin.Pair<Float, Float> {
        if (blocks.isEmpty() || live.isEmpty()) return 0f to 0f
        // alike[b] = 和第 b 塊很像的 track
        val alike = blocks.map { b ->
            if (b.text.length < 2) emptyList() else live.indices.filter { ti -> live[ti].votes.keys.any { similarity(b.text, it) >= SHIFT_SIMILARITY } }
        }
        val trackHits = IntArray(live.size)
        for (list in alike) for (ti in list) trackHits[ti]++
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        for ((bi, list) in alike.withIndex()) {
            val ti = list.singleOrNull() ?: continue
            if (trackHits[ti] != 1) continue
            xs += centerX(blocks[bi].box) - centerX(live[ti].box)
            ys += centerY(blocks[bi].box) - centerY(live[ti].box)
        }
        if (xs.isEmpty()) return 0f to 0f
        xs.sort()
        ys.sort()
        return xs[xs.size / 2] to ys[ys.size / 2]
    }

    private fun centerX(b: Box) = (b.left + b.right) / 2f
    private fun centerY(b: Box) = (b.top + b.bottom) / 2f

    companion object {
        /** 文字至少要這麼像才算同一塊。 */
        const val MIN_SIMILARITY = 0.65f

        /** 位置最多可以差多遠（以這塊字比較短的那一邊，也就是大約一個字的高度為單位；已經扣掉整個畫面的移動）。 */
        private const val MAX_OFFSET = 0.75f

        /** 很小的字塊位置比較的基準不要太小，不然稍微晃一下就對不上。 */
        private const val MIN_REACH = 48

        /** 另一種寫法至少要看到幾次，才會取代已經翻好的那一種。 */
        private const val RETRANSLATE_MIN_VOTES = 3

        private val DIGITS = Regex("[0-9０-９]+")

        /** 估計畫面位移時，文字要這麼像才拿來當參考。 */
        private const val SHIFT_SIMILARITY = 0.8f

        /** 同一塊字最多記幾種寫法。 */
        private const val MAX_READINGS = 5

        /**
         * 隔多久（毫秒）再辨識下一張畫面。辨識和翻譯搶同一顆 CPU，所以看情況放慢：
         * - 還沒看到字、或有剛出現還沒確認的字：最快，才能儘早開始翻；
         * - 字都確認了、正在翻：放慢，把 CPU 讓給翻譯；
         * - 全部翻好了：再慢一點，只是留意畫面有沒有換。
         */
        fun nextIntervalMs(items: List<Item>, translations: Map<String, String>): Long = when {
            items.isEmpty() || items.any { !it.stable } -> 450L
            items.any { it.translation(translations) == null } -> 900L
            else -> 1200L
        }

        /**
         * 兩段文字有多像：1 是完全相同，0 是完全不同（1 − 編輯距離 ÷ 較長的長度）。
         * 很短的字（三個字以內）只差一個字意思就可能完全不同，所以要完全相同才算像。
         */
        fun similarity(a: String, b: String): Float {
            if (a == b) return 1f
            val longer = max(a.length, b.length)
            if (longer <= 3 || min(a.length, b.length) == 0) return 0f
            // 數字不一樣就是不同的東西（550円 和 750円、3番線 和 8番線），就算其他字都相同
            if (DIGITS.findAll(a).map { it.value }.toList() != DIGITS.findAll(b).map { it.value }.toList()) return 0f
            // 長度差太多不用算
            if (abs(a.length - b.length) > longer * (1 - MIN_SIMILARITY)) return 0f
            var prev = IntArray(b.length + 1) { it }
            var cur = IntArray(b.length + 1)
            for (i in 1..a.length) {
                cur[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                }
                val t = prev
                prev = cur
                cur = t
            }
            return 1f - prev[b.length].toFloat() / longer
        }
    }
}
