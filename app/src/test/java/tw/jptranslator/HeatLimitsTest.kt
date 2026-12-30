package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.HeatLimits
import tw.jptranslator.core.HeatLimits.Item

/** 溫度界線：怎麼調都不會超過上限、順序不會顛倒。存檔見 VisualSettingsTest。 */
class HeatLimitsTest {
    private fun check(h: HeatLimits, why: String) {
        for (i in Item.entries) assertTrue("$why：$i 超出範圍 $h", h[i] in i.range)
        assertTrue("$why：$h", h.slow <= h.half - 1 && h.half <= h.stop - 1 && h.resume <= h.stop - 1.5f && h.liveSlow <= h.livePause - 1)
        assertTrue("$why：$h", h.stop <= 45f && h.livePause <= 45f)
    }

    @Test
    fun anySequenceOfDragsStaysSafe() {
        check(HeatLimits.STANDARD, "標準")
        check(HeatLimits.RELAXED, "放寬")
        val random = java.util.Random(7)
        var h = HeatLimits.STANDARD
        repeat(5_000) {
            val item = Item.entries[random.nextInt(Item.entries.size)]
            val want = 30f + random.nextFloat() * 25f
            h = h.with(item, want)
            check(h, "$item → $want")
            assertEquals("手上這一項要停在手指的地方", want.coerceIn(item.range), h[item], 0.26f)
        }
    }

    @Test
    fun brokenNumbersAreRepaired() {
        check(HeatLimits(99f, Float.NaN, 80f, -5f, Float.POSITIVE_INFINITY, 0f).tidy(), "壞掉的存檔")
        assertEquals(HeatLimits.STANDARD, HeatLimits.STANDARD.tidy())
        assertEquals(HeatLimits.RELAXED, HeatLimits.RELAXED.tidy())
    }
}
