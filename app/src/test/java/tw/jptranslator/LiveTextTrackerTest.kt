package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.LiveTextTracker
import tw.jptranslator.engine.vision.ScreenText

/** 相機即時翻譯：前後幾張畫面的文字怎麼對起來。 */
class LiveTextTrackerTest {

    private fun t(text: String, left: Int, top: Int, w: Int = 60, h: Int = 180) = ScreenText(Box(left, top, left + w, top + h), text)

    @Test
    fun translatesAfterTwoSightings() {
        val tracker = LiveTextTracker()
        tracker.update(listOf(t("各々が学生として自覚を持ち", 450, 380, 140)))
        assertEquals("第一次看到還不翻（可能是晃動時認錯的字）", emptyList<String>(), tracker.wanted(emptyMap()))
        assertEquals(listOf(false), tracker.items().map { it.stable })
        tracker.update(listOf(t("各々が学生として自覚を持ち", 452, 383, 140)))
        assertEquals(listOf("各々が学生として自覚を持ち"), tracker.wanted(emptyMap()))
        assertEquals(listOf(true), tracker.items().map { it.stable })
    }

    @Test
    fun slightlyDifferentReadingKeepsTheTranslation() {
        val tracker = LiveTextTracker()
        // 手拿著拍，同一個對話框三張畫面辨識成三種寫法
        tracker.update(listOf(t("健全な精神を育み…", 930, 880, 90)))
        tracker.update(listOf(t("健全な精神を育み…・", 934, 876, 92)))
        assertEquals(1, tracker.items().size)
        assertEquals("兩種寫法各看到一次：翻先看到的那個", listOf("健全な精神を育み…"), tracker.wanted(emptyMap()))
        val translations = mapOf("健全な精神を育み…" to "培養健全的精神…")
        tracker.update(listOf(t("健全な精神を育み", 928, 884, 90)))
        val item = tracker.items().single()
        assertEquals("辨識結果變了，譯文照用", "培養健全的精神…", item.translation(translations))
        assertEquals("已經有譯文，不重翻", emptyList<String>(), tracker.wanted(translations))
        assertEquals(Box(928, 884, 1018, 1064), item.box)
    }

    @Test
    fun followsThePanAcrossTheWholeFrame() {
        val tracker = LiveTextTracker()
        val first = listOf(t("生徒諸君", 730, 340, 70, 220), t("真面目かよ", 220, 925, 35, 120), t("体育館", 740, 700, 120, 45))
        tracker.update(first)
        // 手往旁邊移：整個畫面一起移了 (90, -70)，比小塊的字本身還大
        val moved = first.map { ScreenText(Box(it.box.left + 90, it.box.top - 70, it.box.right + 90, it.box.bottom - 70), it.text) }
        tracker.update(moved)
        assertEquals(3, tracker.items().size)
        assertTrue(tracker.items().all { it.stable })
        assertEquals(moved.map { it.box }.toSet(), tracker.items().map { it.box }.toSet())
        // 大的先翻
        assertEquals(listOf("生徒諸君", "体育館", "真面目かよ"), tracker.wanted(emptyMap()))
    }

    @Test
    fun missedOnceIsKeptThenDropped() {
        val tracker = LiveTextTracker(keepMissed = 1)
        val a = t("勉学に励みながら…", 180, 500, 65)
        val b = t("生徒諸君", 730, 340, 70, 220)
        tracker.update(listOf(a, b))
        tracker.update(listOf(a, b))
        // 晃了一下，這一張只認出一塊，而且整個畫面移了 (20, 10)
        tracker.update(listOf(ScreenText(Box(750, 350, 820, 570), "生徒諸君")))
        val kept = tracker.items().single { "勉学に励みながら…" in it.texts }
        assertEquals("沒看到的那塊跟著畫面一起移", Box(200, 510, 265, 690), kept.box)
        assertEquals("沒看到的先不排隊翻譯", listOf("生徒諸君"), tracker.wanted(emptyMap()))
        tracker.update(listOf(ScreenText(Box(750, 350, 820, 570), "生徒諸君")))
        assertEquals(listOf(listOf("生徒諸君")), tracker.items().map { it.texts })
    }

    @Test
    fun differentTextAtTheSamePlaceIsANewBlock() {
        val tracker = LiveTextTracker()
        tracker.update(listOf(t("各々が学生として自覚を持ち", 450, 380, 140)))
        tracker.update(listOf(t("各々が学生として自覚を持ち", 450, 380, 140)))
        // 翻頁了：同一個位置換成別的台詞
        tracker.update(listOf(t("今日はいい天気ですね", 450, 380, 140)))
        val items = tracker.items()
        assertEquals(2, items.size)
        val fresh = items.single { "今日はいい天気ですね" in it.texts }
        assertEquals(false, fresh.stable)
        assertNull("舊的譯文不能貼到新的台詞上", fresh.translation(mapOf("各々が学生として自覚を持ち" to "各自作為學生要有自覺")))
        assertEquals(emptyList<String>(), tracker.wanted(emptyMap()))
    }

    @Test
    fun neighbouringMenuRowsNeverShareATranslation() {
        // 菜單上下兩行只差一個字和價錢。第一行有一張沒認到，第二行就在它下面一點點
        val tracker = LiveTextTracker()
        val beerM = ScreenText(Box(100, 300, 520, 340), "生ビール 中 550円")
        val beerL = ScreenText(Box(100, 348, 520, 388), "生ビール 大 750円")
        tracker.update(listOf(beerM))
        tracker.update(listOf(beerM))
        val translations = mapOf("生ビール 中 550円" to "生啤酒 中杯 550 日圓")
        tracker.update(listOf(beerL)) // 這一張只認到第二行
        tracker.update(listOf(beerM, beerL))
        val items = tracker.items()
        assertEquals(2, items.size)
        val large = items.single { "生ビール 大 750円" in it.texts }
        assertEquals(listOf("生ビール 大 750円"), large.texts)
        assertNull("大杯那一行不能貼中杯的譯文", large.translation(translations))
        assertEquals(listOf("生ビール 大 750円"), tracker.wanted(translations))
        // 只有數字不同的兩行也一樣
        assertEquals(0f, LiveTextTracker.similarity("のぞみ 東京行 3番線", "のぞみ 東京行 8番線"), 0f)
        assertEquals(0f, LiveTextTracker.similarity("500円", "800円"), 0f)
    }

    @Test
    fun blurryFirstReadingIsReplacedOnceTheClearOneKeepsComing() {
        val tracker = LiveTextTracker()
        fun at(text: String) = listOf(t(text, 450, 380, 140))
        // 一開始兩張是糊的，少認了一個字，而且已經翻好了
        tracker.update(at("各々が学生として自覚を持"))
        tracker.update(at("各々が学生として自覚を持"))
        val first = mapOf("各々が学生として自覚を持" to "各自作為學生持有自覺")
        assertEquals(emptyList<String>(), tracker.wanted(first))
        // 之後每一張都認成完整的句子
        tracker.update(at("各々が学生として自覚を持ち"))
        tracker.update(at("各々が学生として自覚を持ち"))
        tracker.update(at("各々が学生として自覚を持ち"))
        assertEquals("還不夠確定，先沿用原本的譯文", emptyList<String>(), tracker.wanted(first))
        assertEquals("各自作為學生持有自覺", tracker.items().single().translation(first))
        tracker.update(at("各々が学生として自覚を持ち"))
        assertEquals("後來的寫法明顯比較常見：改翻它", listOf("各々が学生として自覚を持ち"), tracker.wanted(first))
        val both = first + ("各々が学生として自覚を持ち" to "每個人都要有身為學生的自覺")
        assertEquals("每個人都要有身為學生的自覺", tracker.items().single().translation(both))
        assertEquals(emptyList<String>(), tracker.wanted(both))
    }

    @Test
    fun jitterIsFollowedEvenWhenNoTextMatchesExactly() {
        // 手晃了 60 個點，而且每一塊字都認得有一點不一樣：還是要對得起來（位移用「很像」的字來估）
        val tracker = LiveTextTracker()
        tracker.update(listOf(t("健全な精神を育み…", 930, 880, 90), ScreenText(Box(220, 925, 255, 1045), "真面目かよ！")))
        tracker.update(listOf(t("健全な精神を育み", 990, 850, 90), ScreenText(Box(280, 895, 315, 1015), "真面日かよ！")))
        assertEquals(2, tracker.items().size)
        assertTrue(tracker.items().all { it.stable })
    }

    @Test
    fun sameTextInTwoPlacesStaysTwoBlocks() {
        val tracker = LiveTextTracker()
        val two = listOf(t("そうだね", 100, 100), t("そうだね", 600, 700))
        tracker.update(two)
        tracker.update(two)
        assertEquals(2, tracker.items().size)
        assertEquals("同樣的字只翻一次", listOf("そうだね"), tracker.wanted(emptyMap()))
    }

    @Test
    fun similarityIsStrictForShortText() {
        assertEquals(1f, LiveTextTracker.similarity("はい", "はい"), 0f)
        assertEquals("很短的字差一個就是別的字", 0f, LiveTextTracker.similarity("はい", "いい"), 0f)
        assertEquals(0f, LiveTextTracker.similarity("体育館", "體育館"), 0f)
        assertEquals(0.8f, LiveTextTracker.similarity("真面目かよ", "真面日かよ"), 1e-4f)
        assertTrue(LiveTextTracker.similarity("精神を育み…", "精神を育み…・") >= LiveTextTracker.MIN_SIMILARITY)
        assertTrue(LiveTextTracker.similarity("各々が学生として自覚を持ち", "今日はいい天気ですね") < LiveTextTracker.MIN_SIMILARITY)
        assertEquals(0f, LiveTextTracker.similarity("abcdefgh", "ab"), 0f)
    }

    @Test
    fun looksLessOftenOnceEverythingIsTranslated() {
        val tracker = LiveTextTracker()
        assertEquals("還沒看到字：最密", 450L, LiveTextTracker.nextIntervalMs(tracker.items(), emptyMap()))
        val page = listOf(t("生徒諸君", 730, 340, 70, 220), t("真面目かよ", 220, 925, 35, 120))
        tracker.update(page)
        assertEquals("剛看到、還沒確認", 450L, LiveTextTracker.nextIntervalMs(tracker.items(), emptyMap()))
        tracker.update(page)
        assertEquals("確認了、正在翻：放慢，CPU 讓給翻譯", 900L, LiveTextTracker.nextIntervalMs(tracker.items(), mapOf("生徒諸君" to "各位同學")))
        val all = mapOf("生徒諸君" to "各位同學", "真面目かよ" to "也太認真了吧")
        assertEquals("都翻好了", 1200L, LiveTextTracker.nextIntervalMs(tracker.items(), all))
        // 畫面上多了一塊新的字：馬上恢復最密
        tracker.update(page + t("体育館", 740, 700, 120, 45))
        assertEquals(450L, LiveTextTracker.nextIntervalMs(tracker.items(), all))
    }

    @Test
    fun wantedIsLimitedAndSkipsFailedOnes() {
        val tracker = LiveTextTracker(maxWanted = 2)
        val many = listOf(t("一番大きい文字", 0, 0, 300, 300), t("二番目の文字", 400, 0, 200, 200), t("小さい文字です", 700, 0, 60, 60))
        tracker.update(many)
        tracker.update(many)
        assertEquals(listOf("一番大きい文字", "二番目の文字"), tracker.wanted(emptyMap()))
        assertEquals(listOf("二番目の文字", "小さい文字です"), tracker.wanted(emptyMap(), skip = setOf("一番大きい文字")))
        tracker.reset()
        assertEquals(0, tracker.items().size)
    }
}
