package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Test
import tw.jptranslator.engine.selftest.SelfTest
import tw.jptranslator.engine.selftest.SelfTestBlock
import tw.jptranslator.engine.selftest.SelfTestCase
import tw.jptranslator.engine.selftest.SelfTestLine
import tw.jptranslator.engine.selftest.SelfTestRun
import tw.jptranslator.engine.selftest.SelfTestScore
import tw.jptranslator.engine.selftest.SelfTestScore.Expected
import tw.jptranslator.engine.selftest.SelfTestScore.Found
import tw.jptranslator.engine.vision.Box

/** 自我測試的評分：讀對了多少、怎麼配對、結果怎麼整理。 */
class SelfTestScoreTest {

    @Test
    fun distanceAndAccuracy() {
        assertEquals(0, SelfTestScore.distance("本日休業", "本日休業"))
        assertEquals(1, SelfTestScore.distance("本日休業", "本日体業"))
        assertEquals(2, SelfTestScore.distance("非常口", "非"))
        assertEquals(1f, SelfTestScore.accuracy("本 日 休 業", "本日休業"), 0.001f) // 空白不算
        assertEquals(1f, SelfTestScore.accuracy("ＡＢＣ１２", "ABC12"), 0.001f) // 全形半形一樣
        assertEquals(0.75f, SelfTestScore.accuracy("本日体業", "本日休業"), 0.001f)
        assertEquals(0f, SelfTestScore.accuracy("", "本日休業"), 0.001f)
        // 讀出很多多餘的字：最低 0
        assertEquals(0f, SelfTestScore.accuracy("ああああああああ", "本日"), 0.001f)
    }

    @Test
    fun matchUsesPositionsNotOrder() {
        val expected = listOf(
            Expected(Box(0, 0, 400, 60), "おすすめの観光地"),
            Expected(Box(0, 100, 400, 160), "今すぐ予約する"),
            Expected(Box(500, 0, 600, 300), "明日の朝駅で待ち", vertical = true),
        )
        val found = listOf(
            // 順序亂掉也沒關係
            Found(Box(2, 102, 398, 158), "今すぐ予約する"),
            Found(Box(2, 2, 398, 58), "おすすめの観光池"),
            // 直排被拆成兩欄：由右往左接起來
            Found(Box(500, 0, 548, 300), "駅で待ち"),
            Found(Box(552, 0, 600, 300), "明日の朝"),
        )
        val m = SelfTestScore.match(expected, found)
        assertEquals("おすすめの観光池", m[0].read)
        assertEquals(7f / 8f, m[0].accuracy, 0.001f)
        assertEquals(1f, m[1].accuracy, 0.001f)
        assertEquals("明日の朝駅で待ち", m[2].read)
        assertEquals(1f, m[2].accuracy, 0.001f)
        // 照字數加權：(7 + 7 + 8) / (8 + 7 + 8)
        assertEquals(22f / 23f, SelfTestScore.overall(m), 0.001f)
    }

    @Test
    fun linesMergedIntoOneBlockStillCount() {
        // 字幕的上下兩行被辨識併成一塊：兩行都算讀對；旁邊多讀到的雜訊（「O」）不扣分
        val expected = listOf(
            Expected(Box(100, 500, 900, 560), "ここから先は立入禁止です"),
            Expected(Box(200, 590, 800, 650), "気をつけてください"),
        )
        val found = listOf(Found(Box(100, 500, 900, 650), "ここから先は立入禁止です気をつけてください"), Found(Box(0, 0, 50, 50), "O"))
        val m = SelfTestScore.match(expected, found)
        assertEquals(1f, m[0].accuracy, 0.001f)
        assertEquals(1f, m[1].accuracy, 0.001f)
        assertEquals(1, SelfTestScore.substringDistance("ここから先は立入禁止です", "立入禁上"))
    }

    @Test
    fun missingBlocksScoreZero() {
        val m = SelfTestScore.match(listOf(Expected(Box(0, 0, 100, 40), "出口")), listOf(Found(Box(500, 500, 600, 540), "出口")))
        assertEquals("", m[0].read)
        assertEquals(0f, m[0].accuracy, 0.001f)
    }

    @Test
    fun reportComparesWithTheLastRun() {
        fun run(version: String, acc: Float, ocr: Long, tr: Long) = SelfTestRun(
            at = 0, version = version, ocrEngine = "PP-OCRv6 漫畫版", translator = "本地・Hy-MT3 1.8B", warmupMs = 1500,
            cases = listOf(
                SelfTestCase(
                    "signs", "招牌、標示", ocr, 2, acc,
                    listOf(SelfTestBlock("本日休業", "本日体業", 0.75f), SelfTestBlock("非常口", "非常口", 1f)),
                    listOf(SelfTestLine("本日休業", "本日公休", tr)), tr, tr,
                ),
            ),
        )
        val text = SelfTest.report(run("1.7.0", 0.9f, 300, 800), run("1.6.2", 0.8f, 400, 900))
        assert(text.contains("v1.7.0")) { text }
        assert(text.contains("辨識正確率 90%")) { text }
        assert(text.contains("上次 v1.6.2：辨識正確率 80%")) { text }
        assert(text.contains("讀錯：本日休業 → 本日体業")) { text }
        assert(!text.contains("讀錯：非常口")) { text }
        assert(text.contains("本日休業 → 本日公休（800 毫秒）")) { text }
    }
}
