package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.ScreenLiveTracker
import tw.jptranslator.engine.vision.ScreenTapSession
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.SoundNotes
import tw.jptranslator.engine.vision.TextInk

/** 漫畫畫在圖上的狀聲詞：保留原圖，旁邊放小字；對話不能被當成狀聲詞。 */
class SoundNotesTest {
    private fun sound(text: String, size: Float = 40f, usual: Float = 40f, art: Boolean = true) = SoundNotes.isSound(text, size, usual) { art }

    @Test
    fun wordsDrawnOnTheArtAreSounds() {
        for (t in listOf("ガチャ", "スッ", "ドンドン", "ギシッ", "ワァァァ", "ギャウゥ!!")) assertTrue(t, sound(t))
        assertTrue("比對話大很多：對話框裡也算", sound("ガチャ", size = 80f, art = false))
        assertTrue("讀錯的大片假名", sound("ゴゴフゴ", size = 120f))
    }

    @Test
    fun dialogueIsStillTranslated() {
        for (t in listOf("はい", "えっ？", "ルーシー", "お前は誰だ", "ありがとう", "二人")) assertFalse(t, sound(t))
        assertFalse("對話框裡一般大小的字", sound("ガチャ", art = false))
        assertFalse("平假名的大字常是旁白", sound("そして", size = 90f))
        assertFalse("不知道對話多大，就不算大", sound("ルーシー", size = 90f, usual = 0f))
    }

    @Test
    fun aBubbleIsPlainAndArtIsNot() {
        val inner = Box(8, 8, 32, 32)
        val white = IntArray(40 * 40) { -1 }
        assertEquals(1f, SoundNotes.plainRatio(white, 40, inner), 0f)
        val lines = IntArray(40 * 40) { if (it % 40 % 6 < 3) -1 else 0xFF000000.toInt() }
        assertTrue(SoundNotes.plainRatio(lines, 40, inner) < 0.7f)
    }

    @Test
    fun theNoteGoesWhereThereIsRoom() {
        val source = Box(100, 100, 160, 260)
        val quiet = { _: Box -> 0f }
        assertEquals("右邊", 166, SoundNotes.spot(source, 40, 20, listOf(source), 400, 400, quiet)!!.left)
        val wall = Box(161, 0, 400, 400)
        assertTrue("右邊有字：放左邊", SoundNotes.spot(source, 40, 20, listOf(source, wall), 400, 400, quiet)!!.right <= 100)
        val all = listOf(source, wall, Box(0, 0, 99, 400), Box(99, 0, 161, 99), Box(99, 261, 161, 400))
        assertNull("旁邊都滿了：不放", SoundNotes.spot(source, 40, 20, all, 400, 400, quiet))
        assertEquals("挑比較單純的地方", 266, SoundNotes.spot(source, 40, 20, listOf(source), 400, 400) { if (it.top > 260) 0f else 9f }!!.top)
    }

    private val note = ScreenText(Box(166, 100, 206, 120), "ガチャ", TextInk(-1, 0, 20), note = "喀嚓", source = Box(100, 100, 160, 260))

    @Test
    fun notesNeverWaitForTheModel() {
        val t = ScreenLiveTracker()
        t.onOcr(listOf(note, ScreenText(Box(10, 300, 90, 380), "お前は誰だ"))) { true }
        assertEquals(listOf("お前は誰だ"), t.wanted(emptyMap()))
        assertTrue(t.place(emptyMap()))
        val s = t.shown.single()
        assertEquals("喀嚓", s.translation)
        assertEquals("只蓋小字的地方", note.box, s.box)
        assertTrue("連原文一起看有沒有變", s.watch == Box(100, 100, 206, 260))
        // 原文沒有蓋住，會再讀到：不能再貼一次、也不能算新的字
        t.onOcr(listOf(ScreenText(Box(98, 102, 161, 258), "ガチャ"))) { true }
        assertTrue(t.candidates.isEmpty())
        assertFalse(t.place(emptyMap()))
        assertEquals(1, t.shown.size)
    }

    @Test
    fun aNoteIsNotPlacedOnTheNextPage() {
        val t = ScreenLiveTracker()
        t.onOcr(listOf(note)) { true }
        t.refresh(changed = { it.intersects(Box(100, 200, 160, 260)) }, stable = { false }, quiet = { true })
        assertFalse("原文那裡變了", t.place(emptyMap()))
    }

    @Test
    fun aNoteDisappearsWhenItsSoundDoes() {
        val t = ScreenLiveTracker()
        t.onOcr(listOf(note)) { true }
        t.place(emptyMap())
        t.checkShown(0) { b -> IntArray(b.width * b.height) { if (it % 3 == 0) 0xFF000000.toInt() else -1 } }
        assertEquals(1, t.checkShown(1) { b -> IntArray(b.width * b.height) { -1 } }.size)
        assertTrue(t.shown.isEmpty())
    }

    @Test
    fun tapProgressDoesNotCountNotes() {
        val s = ScreenTapSession()
        s.start(IntArray(100 * 100) { -1 }, 100, listOf(note, ScreenText(Box(10, 300, 90, 380), "お前は誰だ")))
        assertEquals(1, s.total)
    }
}
