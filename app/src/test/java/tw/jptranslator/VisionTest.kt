package tw.jptranslator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.asr.AsrStatus
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.ScreenDiff
import tw.jptranslator.engine.vision.ScreenLiveTracker
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.TextGroup
import tw.jptranslator.engine.vision.TextLayout
import tw.jptranslator.engine.vision.TextLine
import tw.jptranslator.ui.common.EngineNotices
import tw.jptranslator.ui.common.NoticeKind
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** 螢幕翻譯、文字排隊翻譯與左上角狀態提示的邏輯。 */
class VisionTest {

    // ── 模擬一個小螢幕 ─────────────────────────────────────────────

    private val w = 240
    private val h = 320
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun blank() = IntArray(w * h) { white }

    /** 在 [box] 裡畫出像文字的黑白條紋；[seed] 不同，條紋的位置就不同（代表不同的字）。 */
    private fun drawText(screen: IntArray, box: Box, seed: Int) {
        for (y in box.top until box.bottom) {
            for (x in box.left until box.right) {
                if ((x + y * 3 + seed * 7) % 5 == 0) screen[y * w + x] = black
            }
        }
    }

    /** 模擬 80% 不透明的譯文視窗：白底蓋在原本的畫面上，底下的畫面還透出 20%。 */
    private fun withOverlays(screen: IntArray, overlays: List<Box>): IntArray {
        val out = screen.copyOf()
        for (b in overlays) {
            for (y in b.top until b.bottom) {
                for (x in b.left until b.right) {
                    val under = out[y * w + x] and 0xFF
                    val v = (0.8 * 255 + 0.2 * under).toInt()
                    out[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                }
            }
        }
        return out
    }

    private fun crop(screen: IntArray, box: Box): IntArray {
        val out = IntArray(box.width * box.height)
        var i = 0
        for (y in box.top until box.bottom) for (x in box.left until box.right) out[i++] = screen[y * w + x]
        return out
    }

    private val factor = 4

    private fun thumb(screen: IntArray): IntArray {
        val tw = w / factor
        val th = h / factor
        return IntArray(tw * th) { i -> screen[(i / tw) * factor * w + (i % tw) * factor] }
    }

    // ── 畫面比對 ──────────────────────────────────────────────────

    @Test
    fun boxGeometry() {
        val a = Box(10, 10, 50, 30)
        assertEquals(40, a.width)
        assertEquals(800, a.area)
        assertTrue(a.intersects(Box(49, 29, 60, 60)))
        assertFalse(a.intersects(Box(50, 10, 60, 30))) // 邊貼著邊不算重疊
        assertEquals(Box(7, 7, 53, 33), a.inflate(3))
        assertEquals(Box(0, 0, 20, 30), Box(-5, -5, 20, 40).clip(100, 30))
        // 縮小時外緣無條件擴大，原本的範圍一定被蓋到
        assertEquals(Box(2, 2, 13, 8), a.shrink(4))
        assertTrue(Box(5, 5, 5, 9).isEmpty)
    }

    @Test
    fun regionChangeIgnoresSmallBlinksButSeesNewText() {
        val box = Box(20, 40, 220, 80)
        val first = blank().also { drawText(it, box, seed = 1) }
        val second = blank().also { drawText(it, box, seed = 2) }
        val overlays = listOf(box)
        val ref = crop(withOverlays(first, overlays), box)

        // 完全一樣
        assertFalse(ScreenDiff.regionChanged(ref, crop(withOverlays(first, overlays), box)))
        // 底下的字換了：雖然被譯文蓋住只透出 20%，還是看得出來
        assertTrue(ScreenDiff.regionChanged(ref, crop(withOverlays(second, overlays), box)))

        // 只有角落一個小游標在閃（不到 1% 的面積）：不算
        val blink = first.copyOf()
        for (y in 70 until 76) for (x in 205 until 215) blink[y * w + x] = black
        assertFalse(ScreenDiff.regionChanged(ref, crop(withOverlays(blink, overlays), box)))

        // 大小不同（螢幕旋轉）一律當作變了
        assertTrue(ScreenDiff.regionChanged(ref, IntArray(10)))
    }

    @Test
    fun changedOutsideOnlyLooksOutsideOurOwnOverlays() {
        val box = Box(20, 40, 220, 80)
        val base = blank().also { drawText(it, box, seed = 1) }
        val a = thumb(base)
        val covered = thumb(withOverlays(base, listOf(box)))
        val ignore = listOf(box.inflate(ScreenLiveTracker.MASK_MARGIN).shrink(factor))

        // 只多了我們自己的譯文：忽略那一塊之後沒有差別
        assertFalse(ScreenDiff.changedOutside(a, covered, w / factor, ignore))
        // 沒有忽略的話當然不一樣
        assertTrue(ScreenDiff.changedOutside(a, covered, w / factor, emptyList()))

        // 別的地方出現新的文字
        val other = base.copyOf().also { drawText(it, Box(20, 200, 220, 240), seed = 3) }
        assertTrue(ScreenDiff.changedOutside(a, thumb(withOverlays(other, listOf(box))), w / factor, ignore))
    }

    // ── 即時翻譯的流程 ─────────────────────────────────────────────

    @Test
    fun liveTrackerPlacesTranslationAndRemovesItWhenTextChanges() {
        val tracker = ScreenLiveTracker(thumbFactor = factor)
        val box = Box(20, 40, 220, 80)
        val hello = ScreenText(box, "こんにちは")
        var screen = blank().also { drawText(it, box, seed = 1) }
        val translations = HashMap<String, String>()

        fun shownBoxes() = tracker.shown.map { it.box }
        fun frame() = withOverlays(screen, shownBoxes())

        // 第一次看到：還不確定是不是穩定的文字，先不翻
        var f = frame()
        assertFalse(tracker.checkShown { crop(f, it) })
        assertTrue(tracker.needsOcr(thumb(f), w / factor))
        tracker.onOcr(listOf(hello), thumb(f), w / factor)
        assertFalse(tracker.place(translations))
        assertEquals(emptyList<String>(), tracker.wanted(translations))

        // 畫面沒有再動：確定要翻
        tracker.onUnchanged()
        assertFalse(tracker.place(translations))
        assertEquals(listOf("こんにちは"), tracker.wanted(translations))

        // 譯文回來了：貼上去
        translations["こんにちは"] = "你好"
        assertTrue(tracker.place(translations))
        assertEquals(listOf("你好"), tracker.shown.map { it.translation })
        assertEquals(emptyList<String>(), tracker.wanted(translations))

        // 下一張畫面上多了我們的譯文：記下那一塊的樣子，而且不需要重新辨識
        f = frame()
        assertFalse(tracker.checkShown { crop(f, it) })
        assertFalse(tracker.needsOcr(thumb(f), w / factor))
        tracker.onUnchanged()
        assertFalse(tracker.place(translations))
        assertEquals(1, tracker.shown.size)

        // 畫面不變時譯文一直留著
        f = frame()
        assertFalse(tracker.checkShown { crop(f, it) })
        assertEquals(1, tracker.shown.size)

        // 底下的對話換成下一句：把譯文拿掉
        screen = blank().also { drawText(it, box, seed = 2) }
        f = frame()
        assertTrue(tracker.checkShown { crop(f, it) })
        assertEquals(0, tracker.shown.size)

        // 譯文消失後重新辨識、等穩定、再翻
        f = frame()
        assertFalse(tracker.checkShown { crop(f, it) })
        assertTrue(tracker.needsOcr(thumb(f), w / factor))
        tracker.onOcr(listOf(ScreenText(box, "ありがとう")), thumb(f), w / factor)
        assertEquals(emptyList<String>(), tracker.wanted(translations))
        tracker.onUnchanged()
        assertEquals(listOf("ありがとう"), tracker.wanted(translations))
    }

    @Test
    fun liveTrackerSkipsUnchangedTextAndCoveredBlocks() {
        val tracker = ScreenLiveTracker(thumbFactor = factor, maxWanted = 2)
        val small = ScreenText(Box(10, 10, 60, 20), "設定")
        val big = ScreenText(Box(10, 100, 230, 160), "大きい文字")
        val mid = ScreenText(Box(10, 200, 150, 230), "中くらい")
        val screen = blank()
        tracker.onOcr(listOf(small, big, mid), thumb(screen), w / factor)
        tracker.onUnchanged()

        // 一次只排幾塊，大的先翻
        assertEquals(listOf("大きい文字", "中くらい"), tracker.wanted(emptyMap()))
        // 剛剛翻譯失敗的先讓給其他文字，不要一直佔著名額
        assertEquals(listOf("中くらい", "設定"), tracker.wanted(emptyMap(), skip = setOf("大きい文字")))

        // 譯文和原文一樣（手機介面本來就是中文）：不貼，也不再排隊
        val translations = mapOf("設定" to "設定", "大きい文字" to "大字")
        assertTrue(tracker.place(translations))
        assertEquals(listOf("大きい文字"), tracker.shown.map { it.text })
        assertEquals(listOf("中くらい"), tracker.wanted(translations))

        // 辨識結果裡和已經貼上的譯文重疊的、和浮動按鈕重疊的都不要
        val button = Box(200, 250, 240, 320)
        tracker.onOcr(
            listOf(ScreenText(Box(0, 120, 100, 150), "大字"), ScreenText(Box(190, 260, 235, 300), "譯"), mid),
            thumb(screen), w / factor, extra = listOf(button),
        )
        assertEquals(listOf("中くらい"), tracker.candidates.map { it.text })

        tracker.reset()
        assertEquals(0, tracker.shown.size)
        assertTrue(tracker.needsOcr(thumb(screen), w / factor))
    }

    // ── 文字排隊翻譯 ───────────────────────────────────────────────

    @Test
    fun blockTranslatorTranslatesInOrderAndRetriesFailures() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val calls = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<String>()
        var failB = true
        val tr = BlockTranslator(scope, Lang.JA, onError = { errors += it }) { text, from ->
            calls += "${from.code}:$text"
            if (text == "b" && failB) throw IllegalStateException("壞掉了")
            text.uppercase()
        }
        try {
            tr.want(listOf("a", "b", "c"))
            withTimeout(5000) { tr.translations.first { it.size == 2 } }
            assertEquals(mapOf("a" to "A", "c" to "C"), tr.translations.value)
            assertEquals(listOf("ja:a", "ja:b", "ja:c"), calls.toList())
            assertEquals(listOf("壞掉了"), errors.toList())
            assertEquals(setOf("b"), tr.failedTexts)

            // 失敗的再試一次
            failB = false
            tr.retryFailed()
            withTimeout(5000) { tr.translations.first { it.size == 3 } }
            assertEquals("B", tr.translations.value["b"])
            assertTrue(tr.failedTexts.isEmpty())

            // 換方向：之前的結果清掉，用新的語言重翻
            tr.setSource(Lang.ZH)
            assertTrue(tr.translations.value.isEmpty())
            tr.want(listOf("a"))
            withTimeout(5000) { tr.translations.first { it.isNotEmpty() } }
            assertEquals("zh:a", calls.last())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun blockTranslatorRunsSeveralAtOnceUpToTheLimit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        var limit = 3
        var now = 1000L
        val tr = BlockTranslator(scope, Lang.JA, parallel = { limit }, clock = { now }) { text, _ ->
            peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            gate.await()
            running.decrementAndGet()
            text.uppercase()
        }
        try {
            val texts = ('a'..'j').map { it.toString() }
            tr.want(texts)
            // 三個同時在翻，其他的在等
            withTimeout(5000) { while (running.get() < 3) delay(5) }
            delay(100)
            assertEquals(3, running.get())
            assertNull(tr.lastRound.value)
            now = 3500L
            gate.complete(Unit)
            withTimeout(5000) { tr.translations.first { it.size == texts.size } }
            assertEquals(3, peak.get())
            assertEquals(texts.associateWith { it.uppercase() }, tr.translations.value)

            // 全部翻完之後才算一輪：十塊，從開始到結束 2.5 秒
            val round = withTimeout(5000) { tr.lastRound.first { it != null } }!!
            assertEquals(10, round.count)
            assertEquals(2500L, round.firstMs)
            assertEquals(2500L, round.totalMs)

            // 同樣的文字不會重翻；上限改了，下一批馬上用新的
            limit = 1
            peak.set(0)
            tr.want(texts + listOf("k", "l"))
            withTimeout(5000) { tr.translations.first { it.size == texts.size + 2 } }
            assertEquals(1, peak.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun blockTranslatorNeverExceedsTheLimitOrTranslatesTwice(): Unit = runBlocking {
        // 好幾個工作同時搶名額：不能擠過上限，同一塊也不能被翻兩次。這種錯要碰運氣才會出現，所以多跑幾輪
        repeat(150) { round ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val running = AtomicInteger()
            val peak = AtomicInteger()
            val calls = CopyOnWriteArrayList<String>()
            val gate = CompletableDeferred<Unit>()
            val limit = 1 + round % 3
            val tr = BlockTranslator(scope, Lang.JA, parallel = { limit }) { text, _ ->
                calls += text
                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                gate.await()
                running.decrementAndGet()
                text.uppercase()
            }
            try {
                val texts = ('a'..'j').map { it.toString() }
                tr.want(texts)
                withTimeout(5000) { while (running.get() < limit) delay(1) }
                gate.complete(Unit)
                withTimeout(5000) { tr.translations.first { it.size == texts.size } }
                val done = withTimeout(5000) { tr.lastRound.first { it != null } }!!
                assertEquals("第 $round 輪同時翻的塊數", limit, peak.get())
                assertEquals("第 $round 輪翻譯的次數", texts, calls.sorted())
                assertEquals("第 $round 輪算進這一輪的塊數", texts.size, done.count)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun blockTranslatorDropsResultsOfTheOldDirection(): Unit = runBlocking {
        // 翻到一半換方向：舊方向的譯文不能混進新的結果
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val tr = BlockTranslator(scope, Lang.JA) { text, from ->
            if (from == Lang.JA) {
                started.complete(Unit)
                gate.await()
            }
            "${from.code}:$text"
        }
        try {
            tr.want(listOf("a"))
            withTimeout(5000) { started.await() }
            tr.setSource(Lang.ZH)
            gate.complete(Unit)
            tr.want(listOf("a"))
            withTimeout(5000) { tr.translations.first { it.isNotEmpty() } }
            delay(50)
            assertEquals(mapOf("a" to "zh:a"), tr.translations.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun blockTranslatorCanStartOnAnImmediateDispatcher() = runBlocking {
        // viewModelScope 用的是「馬上執行」的 dispatcher：建構到一半工作就開始跑了，那時所有屬性都要已經初始化好
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val tr = BlockTranslator(scope, Lang.JA, parallel = { 2 }) { text, _ -> text.uppercase() }
        try {
            tr.want(listOf("a", "b"))
            withTimeout(5000) { tr.translations.first { it.size == 2 } }
            assertEquals(2, withTimeout(5000) { tr.lastRound.first { it != null } }!!.count)
        } finally {
            scope.cancel()
        }
    }

    // ── 直排文字（漫畫對話框）──────────────────────────────────────

    private fun column(text: String, left: Int, top: Int, width: Int = 30) =
        TextLine(text, Box(left, top, left + width, top + text.length * width))

    @Test
    fun verticalColumnsAreReadRightToLeftAndMergedPerBubble() {
        // 一個對話框被拆成三塊（每一欄一塊），順序還是亂的；右邊遠處是另一個對話框
        val bubble = listOf(
            TextGroup(listOf(column("本気で", 160, 100))),
            TextGroup(listOf(column("お前、", 200, 100))),
            TextGroup(listOf(column("言ってるのか", 120, 110), column("？", 85, 110))),
        )
        val other = TextGroup(listOf(column("逃げろ！", 400, 90), column("早く", 360, 90)))
        val caption = TextGroup(listOf(TextLine("第3話 決戦", Box(100, 20, 320, 50))))

        val merged = TextLayout.arrange(bubble + other + caption)
        assertEquals(3, merged.size)
        assertEquals(listOf("お前、", "本気で", "言ってるのか", "？"), merged[0].lines.map { it.text })
        assertEquals(Box(85, 100, 230, 290), merged[0].box)
        assertEquals(listOf("逃げろ！", "早く"), merged[1].lines.map { it.text })
        assertEquals(caption, merged[2])

        // 關掉合併時完全不動：保留文字辨識原本的分塊和順序
        assertEquals(bubble + other + caption, TextLayout.arrange(bubble + other + caption, merge = false))
    }

    @Test
    fun verticalColumnSplitIntoPiecesIsReadTopToBottom() {
        // 同一欄被拆成上下兩段，下面那段（句尾的「！」）的中心偏右了幾個像素：還是要接在後面
        val body = TextLine("逃げろ", Box(200, 100, 230, 190))
        val mark = TextLine("！", Box(204, 195, 230, 225))
        val next = TextLine("早く行け", Box(160, 100, 190, 220))
        val out = TextLayout.arrange(listOf(TextGroup(listOf(mark, next, body))))
        assertEquals(listOf("逃げろ", "！", "早く行け"), out.single().lines.map { it.text })
    }

    @Test
    fun verticalMergeIgnoresSmallTextBesideTheBubble() {
        val bubble = TextGroup(listOf(TextLine("そうだな", Box(300, 100, 340, 260))))
        // 旁邊的小字（字只有一半大）：就算靠得很近也不是同一句話
        val aside = TextGroup(listOf(TextLine("ちいさい", Box(275, 100, 293, 172))))
        // 振假名：緊貼在右邊的一小欄
        val ruby = TextGroup(listOf(TextLine("ふり", Box(342, 110, 356, 138))))
        assertFalse(TextLayout.sameBubble(bubble, aside))
        assertFalse(TextLayout.sameBubble(bubble, ruby))
        // 字差不多大（假名的欄比漢字窄一點）還是會合併
        val kana = TextGroup(listOf(TextLine("ですよね", Box(256, 100, 290, 250))))
        assertTrue(TextLayout.sameBubble(bubble, kana))
    }

    @Test
    fun blockTranslatorDropsOffScreenBlocksOnlyWhenSlotsAreNeeded(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val started = java.util.concurrent.CopyOnWriteArrayList<String>()
        val cancelled = java.util.concurrent.CopyOnWriteArrayList<String>()
        val gate = CompletableDeferred<Unit>()
        val tr = BlockTranslator(scope, Lang.JA, parallel = { 2 }) { text, _ ->
            started += text
            try {
                gate.await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled += text
                throw e
            }
            text.uppercase()
        }
        try {
            tr.want(listOf("a", "b"))
            withTimeout(5000) { while (started.size < 2) delay(5) }

            // 畫面換成只有一塊新的：名額滿了，停掉一塊舊的讓位就夠了，另一塊繼續翻完
            tr.want(listOf("c"))
            withTimeout(5000) { while ("c" !in started) delay(5) }
            assertEquals(1, cancelled.size)

            // 沒有新的在等：舊的不用停
            tr.want(emptyList())
            delay(100)
            assertEquals(1, cancelled.size)

            gate.complete(Unit)
            val survivor = listOf("a", "b").single { it !in cancelled }
            withTimeout(5000) { tr.translations.first { it.size == 2 } }
            assertEquals(mapOf(survivor to survivor.uppercase(), "c" to "C"), tr.translations.value)
            // 被讓位的那一塊不算失敗：回到畫面上會再翻一次
            assertTrue(tr.failedTexts.isEmpty())
            tr.want(cancelled.toList())
            withTimeout(5000) { tr.translations.first { it.size == 3 } }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun verticalMergeLeavesSeparateBubblesAndHorizontalTextAlone() {
        val a = TextGroup(listOf(column("そうだな", 300, 100)))
        // 隔了超過一欄的寬度：不同的對話框
        val far = TextGroup(listOf(column("なるほど", 240, 100)))
        // 左右緊鄰但上下幾乎沒有重疊：上下兩個對話框
        val below = TextGroup(listOf(column("まさか", 265, 215)))
        // 橫排的兩行（寬大於高）不會被當成直排
        val horizontal = TextGroup(
            listOf(TextLine("営業時間のお知らせ", Box(10, 400, 280, 430)), TextLine("本日は休業します", Box(10, 435, 250, 465))),
        )
        assertFalse(TextLayout.sameBubble(a, far))
        assertFalse(TextLayout.sameBubble(a, below))
        assertFalse(TextLayout.isVertical(horizontal))
        val out = TextLayout.arrange(listOf(a, far, below, horizontal))
        assertEquals(listOf(a, far, below, horizontal), out)
    }

    // ── 左上角的模型狀態提示 ────────────────────────────────────────

    @Test
    fun engineNoticeShowsLoadingSwitchingDoneAndErrors() {
        val now = 100_000L
        val idle = EngineNotices.of(LlmStatus.Idle, AsrStatus.Idle, now)
        assertNull(idle)

        val loading = EngineNotices.of(LlmStatus.Loading("Hy-MT3 1.8B", null, now - 2000), AsrStatus.Idle, now)!!
        assertEquals(NoticeKind.LOADING, loading.kind)
        assertEquals("載入翻譯模型中", loading.title)
        assertEquals("Hy-MT3 1.8B", loading.detail)
        assertEquals(now - 2000, loading.since)

        val switching = EngineNotices.of(LlmStatus.Loading("PLaMo", "Hy-MT3 1.8B", now), AsrStatus.Idle, now)!!
        assertEquals("切換翻譯模型中", switching.title)
        assertEquals("Hy-MT3 1.8B → PLaMo", switching.detail)

        val reload = EngineNotices.of(LlmStatus.Loading("PLaMo", "PLaMo", now), AsrStatus.Idle, now)!!
        assertEquals("重新載入翻譯模型中", reload.title)

        val asr = EngineNotices.of(LlmStatus.Ready("PLaMo", "", 1500, now - 60_000), AsrStatus.Loading("SenseVoice", now), now)!!
        assertEquals("載入語音模型中", asr.title)

        val both = EngineNotices.of(LlmStatus.Loading("PLaMo", null, now - 500), AsrStatus.Loading("SenseVoice", now), now)!!
        assertEquals("載入模型中", both.title)
        assertEquals(now - 500, both.since)

        // 剛載入完成：提示幾秒後自己消失
        val ready = LlmStatus.Ready("PLaMo", "", 3250, now - 1000)
        val done = EngineNotices.of(ready, AsrStatus.Idle, now)!!
        assertEquals(NoticeKind.DONE, done.kind)
        assertEquals("PLaMo（3.2 秒）", done.detail)
        assertNull(EngineNotices.of(ready, AsrStatus.Idle, now + EngineNotices.DONE_FLASH_MS))

        // 載入失敗會一直顯示；只用雲端時不顯示本地翻譯模型的錯誤
        val error = EngineNotices.of(LlmStatus.Error("無法載入 X"), AsrStatus.Idle, now)!!
        assertEquals(NoticeKind.ERROR, error.kind)
        assertNull(EngineNotices.of(LlmStatus.Error("無法載入 X"), AsrStatus.Idle, now, localInUse = false))
        val asrError = EngineNotices.of(LlmStatus.Idle, AsrStatus.Error("無法載入 Y"), now, localInUse = false)!!
        assertEquals("語音模型載入失敗", asrError.title)
    }
}
