package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Glossaries
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Term
import tw.jptranslator.engine.translate.Prompts
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.models.PromptStyle

/** 名詞表：怎麼讀、一句話用到哪些詞、怎麼放進各種模型的提示。 */
class GlossaryTest {

    private val sample = """
        # 轉生史萊姆
        リムル=利姆路 #主角，史萊姆
        リムル様 → 利姆路大人
        テンペスト -> 坦派斯特
        ヴェルドラ	維爾德拉
        壞掉的一行
        =沒有原文
        魔素=
    """.trimIndent()

    @Test
    fun parseAcceptsSeveralSeparatorsAndNotes() {
        val terms = Glossaries.parse(sample)
        assertEquals(
            listOf(
                Term("リムル", "利姆路", "主角，史萊姆"),
                Term("リムル様", "利姆路大人"),
                Term("テンペスト", "坦派斯特"),
                Term("ヴェルドラ", "維爾德拉"),
            ),
            terms,
        )
    }

    @Test
    fun onlyTermsInTheSentenceAreUsedLongestFirst() {
        val terms = Glossaries.parse(sample)
        val used = Glossaries.relevant(terms, "リムル様、テンペストへようこそ！", Lang.JA)
        // 長的排前面（「リムル様」在「リムル」前面）；沒出現的「ヴェルドラ」不帶
        assertEquals(listOf("テンペスト", "リムル様", "リムル"), used.map { it.source })
        assertTrue(Glossaries.relevant(terms, "こんにちは", Lang.JA).isEmpty())
        // 全形半形、大小寫不同也認得
        val latin = listOf(Term("ＧＵＩＬＤ", "公會"))
        assertEquals(1, Glossaries.relevant(latin, "guildへ行こう", Lang.JA).size)
    }

    @Test
    fun chineseToJapaneseUsesTheListBackwards() {
        val terms = Glossaries.parse(sample)
        val used = Glossaries.relevant(terms, "利姆路大人在哪裡？", Lang.ZH)
        assertEquals(Term("利姆路大人", "リムル様"), used.first())
        assertTrue(used.any { it.source == "利姆路" && it.target == "リムル" })
    }

    @Test
    fun substituteAndEnforceReplaceTheTerms() {
        val terms = Glossaries.relevant(Glossaries.parse(sample), "リムル様とヴェルドラ", Lang.JA)
        // 長的先換：「リムル様」整個換成「利姆路大人」，不會變成「利姆路様」
        assertEquals("利姆路大人と維爾德拉", Glossaries.substitute("リムル様とヴェルドラ", terms))
        // 小模型把名字照抄成原文：換掉
        assertEquals("利姆路大人和維爾德拉", Glossaries.enforce("リムル様和ヴェルドラ", terms))
        // 已經翻對的不動
        assertEquals("利姆路大人和維爾德拉", Glossaries.enforce("利姆路大人和維爾德拉", terms))
        // 譯文包含原文的詞（「東京」→「東京都」）不換，免得越換越長
        val tokyo = listOf(Term("東京", "東京都"))
        assertEquals("去東京都", Glossaries.enforce("去東京都", tokyo))
    }

    @Test
    fun replacementsDoNotStackOrTouchOtherWords() {
        // 換上去的字不會再被換；已經翻對的名詞表譯文不動
        val party = listOf(Term("勇者パーティ", "勇者小隊"), Term("勇者", "英雄"))
        assertEquals("勇者小隊出發了", Glossaries.enforce("勇者パーティ出發了", party))
        assertEquals("勇者小隊出發了", Glossaries.enforce("勇者小隊出發了", party))
        assertEquals("勇者小隊和英雄", Glossaries.enforce("勇者パーティ和勇者", party))
        val army = listOf(Term("魔王軍", "魔王軍團"), Term("魔王", "大魔王"))
        assertEquals("魔王軍團が来た、大魔王も", Glossaries.substitute("魔王軍が来た、魔王も", army))
        // 英文字母的詞要是完整的字
        val ai = listOf(Term("Ai", "小愛"))
        assertEquals("Email me, said 小愛", Glossaries.enforce("Email me, said Ai", ai))
        assertTrue(Glossaries.relevant(ai, "Email me", Lang.JA).isEmpty())
        assertEquals(1, Glossaries.relevant(ai, "ai said hi", Lang.JA).size)
    }

    @Test
    fun signatureChangesWithTheTerms() {
        val a = listOf(Term("リムル", "利姆路"))
        val b = listOf(Term("リムル", "利慕路"))
        assertEquals("", Glossaries.signature(emptyList()))
        assertNotEquals(Glossaries.signature(a), Glossaries.signature(b))
        assertEquals(Glossaries.signature(a), Glossaries.signature(listOf(Term("リムル", "利姆路"))))
    }

    @Test
    fun promptsCarryTheGlossary() {
        val terms = listOf(Term("リムル", "利姆路", "主角"))
        // Hy-MT：官方的「術語干預」格式
        val hy = Prompts.localPrompt(PromptStyle.HY_MT3, "リムルが来た", Lang.JA, Lang.ZH, emptyList(), Purpose.SCREEN, terms) { _, _ -> null }
        assertTrue(hy, hy.contains("参考下面的翻译：\nリムル 翻译成 利姆路"))
        assertTrue(hy.contains("リムルが来た"))
        // GalTransl：它自己的術語表
        val gal = Prompts.galTranslUser("リムルが来た", emptyList(), terms)
        assertTrue(gal, gal.contains("（可为空，格式为src->dst #备注）：\nリムル->利姆路 #主角\n"))
        // 一般的聊天模型：系統提示
        val chat = Prompts.localChatSystem(Lang.JA, Lang.ZH, emptyList(), Purpose.SCREEN, terms)
        assertTrue(chat, chat.contains("リムル → 利姆路 (主角)"))
        // 雲端
        val cloud = Prompts.cloudUser("リムルが来た", Lang.JA, Lang.ZH, emptyList(), Purpose.SCREEN, terms)
        assertTrue(cloud, cloud.contains("<glossary>\nリムル → 利姆路 (主角)\n</glossary>"))
        // 沒有名詞表時提示和以前一樣
        assertEquals(
            Prompts.hyMt("リムルが来た", Lang.ZH, emptyList()),
            Prompts.hyMt("リムルが来た", Lang.ZH, emptyList(), emptyList()),
        )
        assertFalse(Prompts.cloudUser("a", Lang.JA, Lang.ZH, emptyList(), Purpose.SCREEN).contains("<glossary>"))
        // 不會看名詞表的格式：改成先換掉原文
        assertFalse(Prompts.takesGlossary(PromptStyle.PLAMO))
        assertTrue(Prompts.takesGlossary(PromptStyle.HY_MT))
    }

    /** 影片、漫畫、遊戲都會翻：提示裡不能假設使用者在旅行，禮貌的口氣只有面對面對話才要求。 */
    @Test
    fun promptsDoNotAssumeTravel() {
        val all = Purpose.entries.flatMap { p ->
            Lang.entries.flatMap { to ->
                listOf(Prompts.localChatSystem(to.other, to, emptyList(), p), Prompts.cloudUser("あ", to.other, to, emptyList(), p))
            }
        } + Prompts.CLOUD_SYSTEM
        for (s in all) assertFalse(s, Regex("travel|tourist|shop clerk", RegexOption.IGNORE_CASE).containsMatchIn(s))
        fun toJa(p: Purpose) = Prompts.localChatSystem(Lang.ZH, Lang.JA, emptyList(), p)
        assertTrue("です/ます" in toJa(Purpose.CONVERSATION))
        assertFalse("です/ます" in toJa(Purpose.SCREEN))
    }
}
