package tw.jptranslator.engine.selftest

import tw.jptranslator.engine.vision.Box
import java.text.Normalizer

/**
 * 自我測試的評分（純邏輯）：測試畫面上每一塊字原本寫什麼（[Expected]），文字辨識讀成什麼（[Found]），
 * 算出每一塊讀對了多少。用位置配對，不怕辨識把一塊拆成好幾行、或順序不一樣。
 */
object SelfTestScore {

    /** 測試畫面上的一塊字：位置、內容、是不是直排。 */
    data class Expected(val box: Box, val text: String, val vertical: Boolean = false)

    /** 文字辨識讀到的一塊字。 */
    data class Found(val box: Box, val text: String)

    /** 一塊字的結果：原本寫的、讀成的、正確率（0～1）。 */
    data class Match(val expected: String, val read: String, val accuracy: Float)

    /**
     * 每一塊預期的字，找出位置和它重疊的辨識結果（依閱讀順序接起來：直排由右往左、橫排由上往下），算正確率。
     * 一塊都沒讀到的正確率是 0。
     */
    fun match(expected: List<Expected>, found: List<Found>, slack: Int = 8): List<Match> = expected.map { e ->
        val area = e.box.inflate(slack)
        val hits = found.filter { it.box.intersects(area) && overlapRatio(it.box, area) >= 0.3f }
        val ordered = if (e.vertical) {
            hits.sortedWith(compareBy({ -it.box.right }, { it.box.top }))
        } else {
            hits.sortedWith(compareBy({ it.box.top }, { it.box.left }))
        }
        val read = ordered.joinToString("") { it.text }
        Match(e.text, read, accuracy(read, e.text))
    }

    /** 整體正確率：每一塊照字數加權。 */
    fun overall(matches: List<Match>): Float {
        val total = matches.sumOf { normalize(it.expected).length }
        if (total == 0) return 0f
        return matches.sumOf { (it.accuracy * normalize(it.expected).length).toDouble() }.toFloat() / total
    }

    /**
     * 讀對了多少：1 − 編輯距離 ÷ 原本的字數（最少 0）。編輯距離是和讀到的字裡「最像的那一段」比：
     * 辨識把兩行字併成一塊時（字幕的上下兩行），兩行都算讀對；旁邊多讀到的字不扣分。
     */
    fun accuracy(read: String, expected: String): Float {
        val e = normalize(expected)
        if (e.isEmpty()) return if (normalize(read).isEmpty()) 1f else 0f
        val d = substringDistance(normalize(read), e)
        return (1f - d.toFloat() / e.codePointCount(0, e.length)).coerceAtLeast(0f)
    }

    /** [pattern] 和 [text] 裡最像的一段之間的編輯距離（在 [text] 裡從哪裡開始、到哪裡結束都可以）。 */
    fun substringDistance(text: String, pattern: String): Int {
        val p = pattern.codePoints().toArray()
        val t = text.codePoints().toArray()
        if (p.isEmpty()) return 0
        if (t.isEmpty()) return p.size
        // 列是 text 的位置：第一列全部是 0（從哪裡開始都可以）
        var prev = IntArray(t.size + 1)
        var cur = IntArray(t.size + 1)
        for (i in 1..p.size) {
            cur[0] = i
            for (j in 1..t.size) {
                val cost = if (p[i - 1] == t[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val x = prev
            prev = cur
            cur = x
        }
        return prev.min()
    }

    /** 比對前的整理：全形半形統一、拿掉空白和換行。 */
    fun normalize(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).filterNot { it.isWhitespace() }

    /** 編輯距離（一個字一個字比）。 */
    fun distance(a: String, b: String): Int {
        val x = a.codePoints().toArray()
        val y = b.codePoints().toArray()
        if (x.isEmpty()) return y.size
        if (y.isEmpty()) return x.size
        var prev = IntArray(y.size + 1) { it }
        var cur = IntArray(y.size + 1)
        for (i in 1..x.size) {
            cur[0] = i
            for (j in 1..y.size) {
                val cost = if (x[i - 1] == y[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[y.size]
    }

    /** [a] 有多少比例落在 [b] 裡面。 */
    private fun overlapRatio(a: Box, b: Box): Float {
        val w = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (w <= 0 || h <= 0 || a.area <= 0) return 0f
        return (w.toLong() * h).toFloat() / a.area
    }
}
