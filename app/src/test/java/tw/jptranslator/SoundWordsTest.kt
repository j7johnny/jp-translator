package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.SoundWords

/** 漫畫的狀聲詞，和模型把指令吐出來的處理。 */
class SoundWordsTest {

    @Test
    fun commonSoundWordsComeFromTheTable() {
        for ((ja, zh) in listOf(
            "ドヤァ" to "得意", "ドヤッ" to "得意", "ぐるん" to "轉圈", "くるっ" to "轉身", "スッ" to "唰", "ガチャッ" to "喀嚓", "しーん" to "一片寂靜", "シーン…" to null,
            "ゴゴゴゴ" to "轟隆隆", "ドンドンドン" to "咚咚咚", "ドキドキ" to "怦怦", "ぐるぐる" to "團團轉", "ざわざわ…" to "議論紛紛", "ドーン！！" to "轟——！", "ジーッ" to "盯——",
            "ニヤー" to "奸笑", "バサッ" to "啪沙", "ビクッ!" to "一驚！", "ガタガタッ" to "喀噠喀噠", "ドドドドド" to "咚咚咚",
        )) assertEquals(ja, zh, SoundWords.find(ja))
    }

    /** 台詞、外來語、介面文字照樣給模型翻。 */
    @Test
    fun ordinaryWordsAreLeftToTheModel() {
        for (t in listOf("はい", "えっ？", "いいえ", "ガチャ", "シーン", "パン", "ドア", "バン", "メニュー", "ダメダメ", "ハハハ", "コーヒー", "もしもし", "ドキドキする", "静か", "ログイン", "ギャウッ!!", "そろそろ", "まだまだ", "トン", "テスト"))
            assertNull(t, SoundWords.find(t))
    }

    /** 「ガチャ」在漫畫裡是開門聲，在遊戲裡是抽卡。 */
    @Test
    fun someWordsAreSoundsOnlyInComics() {
        assertEquals("喀嚓", SoundWords.find("ガチャ", comic = true))
        assertEquals("一片寂靜", SoundWords.find("シーン…", comic = true))
        assertNull(SoundWords.find("はい", comic = true))
    }

    /** 一個假名多半是把線條讀成字；一個字的感嘆詞不算。 */
    @Test
    fun aLoneKanaIsNotText() {
        for (t in listOf("ニ", "へ", "ッ", "ド", "ノ", "ー", "ーー", "リー")) assertEquals(t, t != "リー", SoundWords.isNoise(t))
        for (t in listOf("え", "あ", "え？", "へ!", "ん", "二", "火", "はい", "OK", "…", "ドッ")) assertFalse(t, SoundWords.isNoise(t))
    }

    @Test
    fun shortKanaLinesLoseTheAddedFullStop() {
        assertEquals("嘎嗚", SoundWords.tidy("ギャウ", "嘎嗚。"))
        assertEquals("譯文還是假名：當作沒翻", "ヌッ", SoundWords.tidy("ヌッ", "ヌッ。"))
        assertEquals("嘎嗚！", SoundWords.tidy("ギャウ!", "嘎嗚！"))
        assertEquals("一般句子不動", "謝謝你。", SoundWords.tidy("本当にありがとう", "謝謝你。"))
    }

    /** 使用者回報的：畫面上出現「根據以上術語表的對應關係…」。模型開頭會改幾個字。 */
    @Test
    fun leakedInstructionsAreCaught() {
        assertTrue(Prompts.leaksInstruction("根据以上术语表的对应关系和备注，结合历史剧情和上下文，将下面的文本从日文翻译成简体中文：", "ザッ"))
        assertTrue(Prompts.leaksInstruction("按照术语表的对应关系和备注", "ノ"))
        assertTrue("以前記住的", Prompts.leaksInstruction("根據以上術語表的對應關係和備註，結合歷史劇情和上下文，將下面的文本從日文翻譯成簡體中文：", "二"))
        assertFalse(Prompts.leaksInstruction("這本書是從日文翻譯成簡體中文的，後來才有正體中文版。", "この本は日本語から簡体字中国語に翻訳され、その後繁体字版が出た。"))
        assertFalse(Prompts.leaksInstruction("得意洋洋。", "ドヤァ"))
    }
}
