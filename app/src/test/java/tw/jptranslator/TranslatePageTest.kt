package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.core.TextDirection
import tw.jptranslator.engine.translate.Origin
import tw.jptranslator.engine.translate.Translation
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.ui.translate.CONTEXT_MAX_CHARS
import tw.jptranslator.ui.translate.Draft
import tw.jptranslator.ui.translate.DraftMachine
import tw.jptranslator.ui.translate.DraftPhase
import tw.jptranslator.ui.translate.Listening
import tw.jptranslator.ui.translate.MY_LANG
import tw.jptranslator.ui.translate.SpeechInfo
import tw.jptranslator.ui.translate.TranslateCard
import tw.jptranslator.ui.translate.contextOf
import tw.jptranslator.ui.translate.debugDetail
import tw.jptranslator.ui.translate.debugLine
import tw.jptranslator.ui.translate.detectSource
import tw.jptranslator.ui.translate.draftNote
import tw.jptranslator.ui.translate.draftText
import tw.jptranslator.ui.translate.fixedSource
import tw.jptranslator.ui.translate.insertAt
import tw.jptranslator.ui.translate.listenHint
import tw.jptranslator.ui.translate.listenLabel
import tw.jptranslator.ui.translate.mergeInfo
import tw.jptranslator.ui.translate.micLangs
import tw.jptranslator.ui.translate.sourceFor

/** 翻譯頁（設計規格 S2）不碰 Android 的部分：判斷語言、草稿的狀態轉換、上下文、除錯資訊的文字。 */
class TranslatePageTest {

    // ── 方向 ──

    @Test
    fun kanaMeansJapaneseOtherwiseChinese() {
        assertEquals(Lang.JA, detectSource("お会計お願いします"))
        assertEquals(Lang.JA, detectSource("メニュー"))
        // 半形片假名、片假名的長音延伸區也算
        assertEquals(Lang.JA, detectSource("ﾒﾆｭｰ"))
        assertEquals(Lang.JA, detectSource("中文裡夾一個の也算日文"))
        assertEquals(Lang.ZH, detectSource("麻煩結帳"))
        assertEquals(Lang.ZH, detectSource("Hello 123"))
        assertEquals(Lang.ZH, detectSource(""))
    }

    /** 只有漢字的日文會被當成中文：規格接受，靠長按「對調方向重翻」補救。這裡把這個行為釘住。 */
    @Test
    fun kanjiOnlyJapaneseIsTakenAsChinese() {
        assertEquals(Lang.ZH, detectSource("禁煙"))
        assertEquals(Lang.ZH, detectSource("営業中"))
    }

    @Test
    fun fixedDirectionIgnoresTheText() {
        assertNull(TextDirection.AUTO.fixedSource)
        assertEquals(Lang.JA, TextDirection.JA_ZH.fixedSource)
        assertEquals(Lang.ZH, TextDirection.ZH_JA.fixedSource)
        assertEquals(Lang.JA, TextDirection.AUTO.sourceFor("こんにちは"))
        assertEquals(Lang.ZH, TextDirection.AUTO.sourceFor("你好"))
        // 固定方向：內容看起來像另一種語言也照固定的
        assertEquals(Lang.JA, TextDirection.JA_ZH.sourceFor("禁煙"))
        assertEquals(Lang.ZH, TextDirection.ZH_JA.sourceFor("こんにちは"))
    }

    @Test
    fun micButtonsFollowTheDirection() {
        // 自動判斷：每種語言一顆，我這一方在右邊（和卡片同一側）
        assertEquals(listOf(Lang.JA, Lang.ZH), TextDirection.AUTO.micLangs())
        assertEquals(MY_LANG, TextDirection.AUTO.micLangs().last())
        assertEquals(listOf(Lang.JA), TextDirection.JA_ZH.micLangs())
        assertEquals(listOf(Lang.ZH), TextDirection.ZH_JA.micLangs())
    }

    @Test
    fun pasteGoesToTheCursorAndRespectsTheLimit() {
        assertEquals("貼上" to 2, insertAt("", 0, 0, "貼上", 100))
        assertEquals("前貼上後" to 3, insertAt("前後", 1, 1, "貼上", 100))
        // 有選取：取代選取的那一段（選取方向反過來也一樣）
        assertEquals("前貼上後" to 3, insertAt("前中間後", 1, 3, "貼上", 100))
        assertEquals("前貼上後" to 3, insertAt("前中間後", 3, 1, "貼上", 100))
        // 超過上限：只放得下的部分
        assertEquals("abXYc" to 4, insertAt("abc", 2, 2, "XYZW", 5))
        assertEquals("abc" to 3, insertAt("abc", 3, 3, "XYZ", 3))
        // 游標位置超出範圍不會壞
        assertEquals("abcX" to 4, insertAt("abc", 99, 99, "X", 10))
    }

    @Test
    fun unfinishedZhuyinIsLeftOutOfTheDraft() {
        // 沒有在選字
        assertEquals("你好", draftText("你好", -1, -1))
        // 注音還沒選字的那一段不算（前面已經選好的照算）
        assertEquals("你好", draftText("你好ㄇㄚ˙", 2, 5))
        assertEquals("", draftText("ㄋㄧˇ", 0, 3))
        assertEquals("前後", draftText("前ㄓㄜˋ後", 1, 4))
        // 日文輸入法還沒變換的假名、英文字照算
        assertEquals("こんにちは", draftText("こんにちは", 0, 5))
        assertEquals("hello", draftText("hello", 0, 5))
        // 範圍不對就當作沒有
        assertEquals("ㄋㄧˇ", draftText("ㄋㄧˇ", 0, 9))
        assertEquals("ㄋㄧˇ", draftText("ㄋㄧˇ", 2, 2))
    }

    // ── 草稿 ──

    /** 照 ViewModel 的做法執行 [DraftMachine.Step]，時鐘是假的。 */
    private class Bench(val m: DraftMachine = DraftMachine()) {
        var now = 0L
        var wakeAt: Long? = null
        val started = ArrayList<DraftMachine.Job>()
        var cancels = 0

        fun exec(step: DraftMachine.Step) {
            if (step.cancel) cancels++
            if (step.sleep || step.wakeAt != null) wakeAt = null
            step.wakeAt?.let { wakeAt = it }
            step.translate?.let { started += it }
        }

        fun type(text: String, from: Lang = detectSource(text)) = exec(m.onInput(text, from, now))

        /** 時間往前走 [ms]，途中到期的鬧鐘照順序響。 */
        fun pass(ms: Long) {
            val end = now + ms
            while (true) {
                val at = wakeAt?.takeIf { it <= end } ?: break
                now = at
                wakeAt = null
                exec(m.onTick(now))
            }
            now = end
        }

        fun finish(job: DraftMachine.Job = started.last(), text: String, context: List<ContextLine> = emptyList()) =
            m.onTranslated(job.ticket, Translation(text, "本機・測試", true, TranslationInfo("測試", "CPU", ms = 120)), context)

        val draft: Draft? get() = m.draft
    }

    @Test
    fun draftAppearsAfterHalfASecondPauseAndTranslates() {
        val b = Bench()
        b.type("この電車は")
        // 還在打：沒有草稿卡
        assertNull(b.draft)
        b.pass(300)
        b.type("この電車は新宿に")
        b.pass(499)
        assertNull(b.draft)
        assertTrue(b.started.isEmpty())
        b.pass(1)
        // 從最後一次輸入算起停了 0.5 秒：出現草稿卡並開始翻
        assertEquals(Draft("この電車は新宿に", Lang.JA, DraftPhase.TRANSLATING), b.draft)
        assertEquals(1, b.started.size)
        assertEquals("この電車は新宿に", b.started[0].text)
        assertEquals(Lang.JA, b.started[0].from)

        b.m.onPartial(b.started[0].ticket, "這班電車")
        assertEquals("這班電車", b.draft!!.translation)
        b.finish(text = "這班電車在新宿")
        assertEquals(Draft("この電車は新宿に", Lang.JA, DraftPhase.DONE, "這班電車在新宿"), b.draft)
        assertEquals(0, b.cancels)
    }

    @Test
    fun typingOnCancelsTheTranslationAndDimsTheOldOne() {
        val b = Bench()
        b.type("この電車は新宿に")
        b.pass(500)
        b.finish(text = "這班電車在新宿")
        val first = b.started[0]

        // 翻完之後繼續打：舊譯文留著但變淡，等停下來再翻
        b.type("この電車は新宿に行きますか")
        assertEquals(Draft("この電車は新宿に行きますか", Lang.JA, DraftPhase.WAITING, "這班電車在新宿", stale = true), b.draft)
        assertEquals("還沒送出・停止輸入 0.5 秒後自動翻", draftNote(b.draft!!))
        b.pass(500)
        assertEquals(DraftPhase.TRANSLATING, b.draft!!.phase)
        assertTrue(b.draft!!.stale)
        assertEquals(2, b.started.size)

        // 翻到一半又打字：進行中的翻譯要取消
        b.m.onPartial(b.started[1].ticket, "這班電車會")
        assertFalse(b.draft!!.stale)
        b.type("この電車は新宿に行きますか？")
        assertEquals(1, b.cancels)
        assertEquals(DraftPhase.WAITING, b.draft!!.phase)
        assertTrue(b.draft!!.stale)

        // 被取消的那一次之後才回來的片段、結果都不算數
        b.m.onPartial(b.started[1].ticket, "過期的片段")
        b.finish(b.started[1], "過期的結果")
        b.finish(first, "更舊的結果")
        assertEquals("這班電車會", b.draft!!.translation)
        assertEquals(DraftPhase.WAITING, b.draft!!.phase)

        b.pass(500)
        assertEquals(3, b.started.size)
        b.finish(text = "這班電車會到新宿嗎？")
        assertEquals(Draft("この電車は新宿に行きますか？", Lang.JA, DraftPhase.DONE, "這班電車會到新宿嗎？"), b.draft)
    }

    @Test
    fun eachKeystrokePushesThePauseBack() {
        val b = Bench()
        b.type("a")
        repeat(10) {
            b.pass(400)
            b.type("a".repeat(it + 2))
        }
        // 一直在打（每次間隔不到 0.5 秒）：一次都不翻
        assertTrue(b.started.isEmpty())
        assertNull(b.draft)
        b.pass(500)
        assertEquals(1, b.started.size)
        assertEquals("a".repeat(11), b.started[0].text)
    }

    /** 注音還在選字：要翻的字沒變，但人還在打，不能就這樣開始翻。 */
    @Test
    fun composingPushesThePauseBackWithoutChangingTheText() {
        val b = Bench()
        b.type("你好")
        b.pass(300)
        b.exec(b.m.onInput("你好", Lang.ZH, b.now, composing = true))
        b.pass(499)
        assertTrue(b.started.isEmpty())
        b.pass(1)
        assertEquals("你好", b.started.single().text)
        // 已經在翻了：選字不打斷它（要翻的字沒變）
        assertEquals(DraftMachine.Step(), b.m.onInput("你好", Lang.ZH, b.now, composing = true))
        assertEquals(DraftPhase.TRANSLATING, b.draft!!.phase)
        // 一開始就在選字（輸入框裡只有注音）：什麼都不排
        assertEquals(DraftMachine.Step(), DraftMachine().onInput("", Lang.ZH, 0, composing = true))
    }

    @Test
    fun anEarlyTickOnlyReschedules() {
        val m = DraftMachine()
        assertEquals(500L, m.onInput("你好", Lang.ZH, 0).wakeAt)
        assertEquals(800L, m.onInput("你好嗎", Lang.ZH, 300).wakeAt)
        // 第一個鬧鐘響了，但之後又打了字：不翻，回報新的時間
        val early = m.onTick(500)
        assertNull(early.translate)
        assertEquals(800L, early.wakeAt)
        assertNotNull(m.onTick(800).translate)
        // 沒有排鬧鐘時響了也沒事
        assertEquals(DraftMachine.Step(), m.onTick(5000))
    }

    @Test
    fun whitespaceAndCursorMovesAreNotChanges() {
        val b = Bench()
        b.type("你好")
        b.pass(500)
        b.finish(text = "こんにちは")
        // 後面多打空白、換行：內容沒變，不取消也不重翻
        assertEquals(DraftMachine.Step(), b.m.onInput("你好 ", Lang.ZH, b.now))
        assertEquals(DraftMachine.Step(), b.m.onInput("  你好\n", Lang.ZH, b.now))
        assertEquals(DraftPhase.DONE, b.draft!!.phase)
        assertEquals(1, b.started.size)
    }

    @Test
    fun clearingTheInputRemovesTheDraft() {
        val b = Bench()
        b.type("你好")
        b.pass(500)
        assertNotNull(b.draft)
        // 翻到一半清空：草稿卡消失，翻譯取消
        b.type("")
        assertNull(b.draft)
        assertEquals(1, b.cancels)
        b.finish(b.started[0], "過期的結果")
        assertNull(b.draft)

        // 還沒出現草稿卡就清空：排好的鬧鐘也不用了
        b.type("再見")
        b.type("   ")
        assertNull(b.wakeAt)
        b.pass(2000)
        assertNull(b.draft)
        assertEquals(1, b.started.size)
    }

    @Test
    fun longTextIsNotTranslatedAutomatically() {
        val m = DraftMachine()
        assertFalse(m.tooLong("字".repeat(300)))
        assertTrue(m.tooLong("字".repeat(301)))
        assertFalse(m.tooLong("一\n二\n三\n四\n五"))
        assertTrue(m.tooLong("一\n二\n三\n四\n五\n六"))

        val b = Bench()
        val long = "字".repeat(301)
        b.type(long)
        assertNull(b.draft)
        b.pass(500)
        // 停了 0.5 秒：草稿卡出現，但不翻，寫「按送出開始翻譯」
        assertEquals(Draft(long, Lang.ZH, DraftPhase.TOO_LONG), b.draft)
        assertEquals("還沒送出・按送出開始翻譯", draftNote(b.draft!!))
        assertTrue(b.started.isEmpty())

        // 刪到夠短：又會自動翻
        b.type("字".repeat(20))
        assertEquals(DraftPhase.WAITING, b.draft!!.phase)
        b.pass(500)
        assertEquals(1, b.started.size)
        b.finish(text = "字")

        // 翻好的草稿又貼成一大段：馬上停止自動翻，舊譯文變淡
        b.type("一\n二\n三\n四\n五\n六")
        assertEquals(DraftPhase.TOO_LONG, b.draft!!.phase)
        assertTrue(b.draft!!.stale)
        assertNull(b.wakeAt)
        b.pass(5000)
        assertEquals(1, b.started.size)
    }

    @Test
    fun submitReusesAFinishedDraftOfTheSameText() {
        val b = Bench()
        val context = listOf(ContextLine(Lang.JA, "こんにちは", "你好"))
        b.type("麻煩結帳")
        b.pass(500)
        b.finish(text = "お会計お願いします", context = context)

        // 文字沒變、草稿翻完了：把那份譯文交出去（連同當時的上下文，讓呼叫端比對）
        val (kept, step) = b.m.submit("麻煩結帳 ", Lang.ZH)
        assertEquals("お会計お願いします", kept!!.result.text)
        assertEquals(context, kept.context)
        assertEquals("測試", kept.result.info!!.model)
        assertFalse(step.cancel)
        // 草稿收掉；下一句從頭來
        assertNull(b.draft)
        b.type("謝謝")
        assertNull(b.draft)
        b.pass(500)
        assertEquals(Draft("謝謝", Lang.ZH, DraftPhase.TRANSLATING), b.draft)
    }

    @Test
    fun submitDoesNotReuseWhenTextOrDirectionChangedOrNotDone() {
        // 草稿翻完後又改了字（還沒停夠 0.5 秒就送出）
        Bench().apply {
            type("麻煩結帳")
            pass(500)
            finish(text = "お会計お願いします")
            type("麻煩結帳，謝謝")
            val (kept, _) = m.submit("麻煩結帳，謝謝", Lang.ZH)
            assertNull(kept)
            assertNull(draft)
        }
        // 方向不一樣（固定成另一個方向）
        Bench().apply {
            type("禁煙")
            pass(500)
            finish(text = "禁煙")
            assertNull(m.submit("禁煙", Lang.JA).first)
        }
        // 還在翻就送出：進行中的要取消，由正式卡片重新翻
        Bench().apply {
            type("麻煩結帳")
            pass(500)
            val (kept, step) = m.submit("麻煩結帳", Lang.ZH)
            assertNull(kept)
            assertTrue(step.cancel)
            finish(started[0], "過期的結果")
            assertNull(draft)
        }
        // 還沒停夠 0.5 秒就送出：沒有草稿，鬧鐘也不用了
        Bench().apply {
            type("麻煩結帳")
            val (kept, step) = m.submit("麻煩結帳", Lang.ZH)
            assertNull(kept)
            assertTrue(step.sleep)
            exec(step)
            pass(2000)
            assertTrue(started.isEmpty())
        }
        // 沒翻出來的草稿
        Bench().apply {
            type("麻煩結帳")
            pass(500)
            m.onFailed(started[0].ticket)
            assertEquals(DraftPhase.FAILED, draft!!.phase)
            assertEquals("還沒送出・這次沒翻出來，按送出再試一次", draftNote(draft!!))
            assertNull(m.submit("麻煩結帳", Lang.ZH).first)
        }
    }

    @Test
    fun goingBackToTheTranslatedTextNeedsNoRetranslation() {
        val b = Bench()
        b.type("你好")
        b.pass(500)
        b.finish(text = "こんにちは")
        b.type("你好嗎")
        assertTrue(b.draft!!.stale)
        // 多打的字又刪掉：譯文還是對的，不用等、不用重翻
        b.type("你好")
        assertEquals(Draft("你好", Lang.ZH, DraftPhase.DONE, "こんにちは"), b.draft)
        assertNull(b.wakeAt)
        b.pass(2000)
        assertEquals(1, b.started.size)
        assertNotNull(b.m.submit("你好", Lang.ZH).first)
    }

    @Test
    fun changingDirectionRetranslatesTheDraft() {
        val b = Bench()
        b.type("禁煙", Lang.ZH)
        b.pass(500)
        b.finish(text = "禁煙")
        // 同一段字，方向固定成日文 → 中文：當成改了，要重翻
        b.type("禁煙", Lang.JA)
        assertEquals(DraftPhase.WAITING, b.draft!!.phase)
        assertEquals(Lang.JA, b.draft!!.from)
        b.pass(500)
        assertEquals(Lang.JA, b.started.last().from)
    }

    @Test
    fun draftNotesCoverEveryPhase() {
        val notes = DraftPhase.entries.map { draftNote(Draft("字", Lang.ZH, it)) }
        assertEquals(DraftPhase.entries.size, notes.toSet().size)
        assertTrue(notes.all { it.startsWith("還沒送出・") || it == "暫時的譯文・按送出確定" })
    }

    // ── 卡片、上下文 ──

    private fun card(id: Long, from: Lang, source: String, translation: String, pending: Boolean = false, error: String? = null) =
        TranslateCard(id, from, source, translation, pending, error)

    @Test
    fun onlyFinishedCardsBeforeThisOneCountAsContext() {
        val cards = listOf(
            card(1, Lang.ZH, "一", "いち"),
            card(2, Lang.JA, "に", "二"),
            card(3, Lang.ZH, "還在翻", "", pending = true),
            card(4, Lang.ZH, "失敗", "", error = "翻譯失敗"),
            card(5, Lang.ZH, "貼進來的一大段".repeat(CONTEXT_MAX_CHARS), "長い"),
            card(6, Lang.JA, "さん\nよん", "三\n四"),
            card(7, Lang.ZH, "七", "なな"),
        )
        // 還在翻的、失敗的、太長的不算；換行變成空白
        assertEquals(
            listOf(ContextLine(Lang.ZH, "一", "いち"), ContextLine(Lang.JA, "に", "二"), ContextLine(Lang.JA, "さん よん", "三 四")),
            contextOf(cards, 7),
        )
        // 只看這一張之前的
        assertEquals(listOf(ContextLine(Lang.ZH, "一", "いち")), contextOf(cards, 2))
        assertTrue(contextOf(cards, 1).isEmpty())
        // 草稿、新的一句：全部卡片都算，最多四張
        val many = (1L..9L).map { card(it, Lang.ZH, "第 $it 句", "$it") }
        assertEquals(listOf("第 6 句", "第 7 句", "第 8 句", "第 9 句"), contextOf(many, Long.MAX_VALUE).map { it.source })
    }

    @Test
    fun readyMeansTranslatedWithoutError() {
        assertTrue(card(1, Lang.ZH, "一", "いち").ready)
        assertFalse(card(1, Lang.ZH, "一", "い", pending = true).ready)
        assertFalse(card(1, Lang.ZH, "一", "", error = "翻譯失敗").ready)
        // 按了停止、一個字都還沒翻出來
        assertFalse(card(1, Lang.ZH, "一", "").ready)
        assertEquals(Lang.JA, card(1, Lang.ZH, "一", "いち").to)
    }

    // ── 除錯資訊（S14） ──

    @Test
    fun debugLineShowsTranslationAndSpeech() {
        val info = TranslationInfo("Hy-MT3 1.8B", "CPU", ms = 580)
        val typed = card(1, Lang.JA, "お会計", "結帳").copy(info = info)
        assertEquals("Hy-MT3 1.8B・CPU｜翻譯 0.58s｜新翻", debugLine(typed))
        // 用說的：再加語音模型・運算位置、辨識花的時間
        val spoken = typed.copy(speech = SpeechInfo("SenseVoice", "CPU", 60, audioMs = 2300))
        assertEquals("Hy-MT3 1.8B・CPU｜翻譯 0.58s｜新翻｜SenseVoice・CPU｜辨識 0.06s", debugLine(spoken))
        // 拿不到運算位置（雲端語音辨識）：只寫模型和時間
        assertEquals("雲端・whisper-1｜辨識 1.20s", SpeechInfo("雲端・whisper-1", null, 1200).line())
        // 還在翻、失敗：沒有資訊就不畫這一行
        assertNull(debugLine(card(2, Lang.ZH, "一", "", pending = true)))
    }

    @Test
    fun debugDetailIsMultiLineAndExplainsTheFallback() {
        val info = TranslationInfo("Hy-MT3 1.8B", "CPU", fellBack = "NPU 載入失敗：逾時", ms = 580)
        val c = card(1, Lang.JA, "お会計", "結帳").copy(info = info, speech = SpeechInfo("SenseVoice", "CPU", 60, audioMs = 2300))
        assertEquals(
            """
            翻譯：Hy-MT3 1.8B・NPU→CPU｜翻譯 0.58s｜新翻
            　NPU→CPU：NPU 載入失敗：逾時
            語音：SenseVoice・CPU｜辨識 0.06s｜聲音 2.30s
            方向：日本語 → 中文（自動判斷）
            長度：原文 3 字・譯文 2 字
            """.trimIndent(),
            debugDetail(c, TextDirection.AUTO),
        )
        // 打字、還沒有翻譯資訊：只有方向和長度
        assertEquals("方向：中文 → 日本語（固定）\n長度：原文 1 字・譯文 0 字", debugDetail(card(2, Lang.ZH, "一", ""), TextDirection.ZH_JA))
    }

    @Test
    fun mergedInfoAddsUpTheLines() {
        assertNull(mergeInfo(emptyList()))
        val merged = mergeInfo(
            listOf(
                TranslationInfo("Hy-MT3 1.8B", "CPU", fellBack = "NPU 沒有回應", ms = 300),
                TranslationInfo("Hy-MT3 1.8B", "CPU", ms = 200, origin = Origin.NEW),
            ),
        )!!
        assertEquals(500L, merged.ms)
        assertEquals("NPU 沒有回應", merged.fellBack)
        assertEquals("Hy-MT3 1.8B", merged.model)
    }

    // ── 收音列 ──

    @Test
    fun listeningLabelsAndHints() {
        assertEquals("日本語・聆聽中", listenLabel(Listening(Lang.JA, continuous = false)))
        assertEquals("中文・聆聽中", listenLabel(Listening(Lang.ZH, continuous = false)))
        assertEquals("連續對話中", listenLabel(Listening(null, continuous = true)))
        assertEquals("日本語・連續對話中", listenLabel(Listening(Lang.JA, continuous = true)))
        assertEquals("辨識中…", listenLabel(Listening(Lang.JA, continuous = false, recognizing = true)))
        // 提示用那個語言寫：按的人可能是對方
        assertTrue(listenHint(Listening(Lang.JA, continuous = false)).startsWith("日本語で"))
        assertTrue(listenHint(Listening(Lang.ZH, continuous = false)).startsWith("請說中文"))
        assertTrue("判斷語言" in listenHint(Listening(null, continuous = true)))
        assertEquals(4, listOf(Lang.JA to false, Lang.JA to true, Lang.ZH to false, Lang.ZH to true).map { listenHint(Listening(it.first, it.second)) }.toSet().size)
    }
}
