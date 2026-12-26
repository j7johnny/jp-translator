package tw.jptranslator

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.translate.Translation
import tw.jptranslator.engine.video.CueBuilder
import tw.jptranslator.engine.video.CueTranslator
import tw.jptranslator.engine.video.HeatGovernor
import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.engine.video.HeatReading
import tw.jptranslator.engine.video.HeatRule
import tw.jptranslator.engine.video.HeatState
import tw.jptranslator.engine.video.RecognizedSegment
import tw.jptranslator.engine.video.SubtitleBatch
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.TranslateLane
import tw.jptranslator.engine.video.TranslatedLine
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobException
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.VideoJobStore
import tw.jptranslator.engine.video.VideoTranscript
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.subtitles.ordered
import java.io.File
import java.nio.file.Files

/** 影片轉字幕 1.9.0-beta5：多句一起翻、邊辨識邊翻、溫度控制、暫停、看全部內容。 */
class VideoFlowTest {

    private fun seg(i: Int, text: String = "せりふ$i") = RecognizedSegment(i * 2000L, i * 2000L + 1500, text)
    private fun cue(i: Int, text: String = "せりふ$i", lang: String = "ja", start: Long = i * 2000L) =
        SubtitleCue(i, start, start + 1500, text, lang)

    private fun tempStore(): Pair<File, VideoJobStore> {
        val dir = Files.createTempDirectory("video-flow").toFile()
        return dir to VideoJobStore(dir).also {
            it.add(VideoJob(id = "j", uri = "content://x", displayName = "a.mp4", phase = VideoJobPhase.RECOGNIZING, recognitionProgress = 0.5f))
        }
    }

    // ── 分組與對句 ───────────────────────────────────────────────

    @Test
    fun batchTakesEightAndWaitsForMoreWhileRecognizing() {
        val cues = (1..10).map { cue(it) }
        val needs: (SubtitleCue) -> Boolean = { it.translation.isBlank() }
        assertEquals(0..7, SubtitleBatch.next(cues, false, needs))
        val left = cues.mapIndexed { i, c -> if (i < 8) c.copy(translation = "好") else c }
        // 還在辨識：剩兩句先等；辨識完了就翻
        assertTrue(SubtitleBatch.next(left, false, needs).isEmpty())
        assertEquals(8..9, SubtitleBatch.next(left, true, needs))
        assertTrue(SubtitleBatch.next(left.map { it.copy(translation = "好") }, true, needs).isEmpty())
    }

    @Test
    fun batchStopsAtSceneChangeLanguageLengthAndDoneLines() {
        val all: (SubtitleCue) -> Boolean = { it.translation.isBlank() }
        val gap = listOf(cue(1), cue(2), cue(3, start = 60_000))
        assertEquals("隔很久就分開，而且不用再等", 0..1, SubtitleBatch.next(gap, false, all))
        assertEquals(0..0, SubtitleBatch.next(listOf(cue(1), cue(2, "你好", "zh")), false, all))
        assertEquals("中文的自己一組", 0..0, SubtitleBatch.next(listOf(cue(1, "你好", "zh"), cue(2, "再見", "zh")), false, all))
        val long = (1..5).map { cue(it, "あ".repeat(80)) }
        assertEquals(0..1, SubtitleBatch.next(long, false, all))
        val holes = listOf(cue(1).copy(translation = "好"), cue(2), cue(3).copy(translation = "好"), cue(4))
        assertEquals(1..1, SubtitleBatch.next(holes, true, all))
    }

    @Test
    fun parseNeedsEveryNumberInOrder() {
        val src = listOf("はい", "うん", "え？")
        assertEquals("1. はい\n2. うん\n3. え？", SubtitleBatch.number(src))
        assertEquals(listOf("好", "嗯", "咦？"), SubtitleBatch.parse("1. 好\n2. 嗯\n\n3. 咦？\n", src))
        assertEquals(listOf("好", "嗯", "3.5 倍"), SubtitleBatch.parse("1．好\n2、嗯\n3. 3.5 倍", src))
        assertNull("漏句", SubtitleBatch.parse("1. 好\n2. 嗯", src))
        assertNull("多句", SubtitleBatch.parse("1. 好\n2. 嗯\n3. 咦\n4. 啊", src))
        assertNull("跳號", SubtitleBatch.parse("1. 好\n3. 嗯\n4. 咦", src))
        assertNull("沒有編號", SubtitleBatch.parse("好\n嗯\n咦", src))
        assertNull("照抄原文", SubtitleBatch.parse("1. 好\n2. うん\n3. 咦", src))
        assertTrue(SubtitleBatch.overrun("1. a\n2. b\n3. c\n4. d", 3))
        assertFalse(SubtitleBatch.overrun("1. a\n2. b\n3. c", 3))
    }

    @Test
    fun plainLinesNeedTheSameCount() {
        val src = listOf("はい", "うん", "え？\nなに")
        assertEquals("はい\nうん\nえ？ なに", SubtitleBatch.plain(src))
        assertEquals(listOf("好", "嗯", "咦？"), SubtitleBatch.parsePlain("好\n嗯\n\n 咦？\n", src))
        assertNull("漏句", SubtitleBatch.parsePlain("好\n嗯", src))
        assertNull("多句", SubtitleBatch.parsePlain("好\n嗯\n咦\n啊", src))
        assertNull("照抄原文", SubtitleBatch.parsePlain("好\nうん\n咦", src))
        assertTrue(SubtitleBatch.overrunPlain("a\nb\nc\nd", 3))
        assertFalse(SubtitleBatch.overrunPlain("a\nb\nc\n", 3))
    }

    /** 邊辨識邊翻靠這一點：後面又辨識出新的句子時，前面的序號和文字不會變。 */
    @Test
    fun earlierCuesStayTheSameWhenMoreIsRecognized() {
        val segs = (0 until 40).map { seg(it, if (it % 7 == 0) "長い話です。".repeat(12) else "せりふ$it") }
        val full = CueBuilder.build(segs).map { it.index to it.source }
        for (n in 1..segs.size) {
            val part = CueBuilder.build(segs.take(n)).map { it.index to it.source }
            assertEquals(full.take(part.size), part)
        }
    }

    // ── 翻譯那條線 ───────────────────────────────────────────────

    private class Fake(
        val linesOk: Boolean = true,
        var npu: Boolean = true,
        val failOn: (String) -> Boolean = { false },
        val before: suspend () -> Unit = {},
    ) : CueTranslator {
        val groups = ArrayList<Int>()
        val singles = ArrayList<String>()
        val contexts = ArrayList<List<String>>()
        override suspend fun lines(texts: List<String>, context: List<ContextLine>): List<Translation>? {
            before()
            groups += texts.size
            contexts += context.map { it.source }
            return if (linesOk) texts.map { Translation("中$it", "", true) } else null
        }

        override suspend fun one(text: String, from: Lang, context: List<ContextLine>): Translation {
            before()
            singles += text
            if (failOn(text)) throw IllegalStateException("壞了")
            return Translation("中$text", "", true)
        }

        override fun offCpu(t: Translation) = npu
    }

    @Test
    fun translatesWhileRecognizingThenFinishesTheRest() = runBlocking {
        val (_, store) = tempStore()
        val fake = Fake()
        val lane = TranslateLane("j", store, emptyMap(), fake)
        val segs = (0 until 11).map { seg(it) }
        lane.show(CueBuilder.build(segs))
        lane.run(complete = false)
        lane.publish()
        assertEquals(listOf(8), fake.groups)
        var job = store.get("j")!!
        assertEquals(8, job.translatedCues)
        assertEquals("辨識一半、其中 8/11 翻好", 0.5f * 8 / 11, job.translationProgress, 0.001f)
        // 卡片上看得到最近翻好的一句和最新辨識到的一句
        assertEquals(listOf("中せりふ7", ""), job.preview.map { it.translation })

        store.update("j") { it.copy(phase = VideoJobPhase.TRANSLATING) }
        lane.run(complete = true)
        assertEquals(listOf(8, 3), fake.groups)
        assertEquals("第二組帶著前三句當上下文", listOf("せりふ5", "せりふ6", "せりふ7"), fake.contexts[1])
        job = store.get("j")!!
        assertEquals(1f, job.translationProgress, 0f)
        assertTrue(lane.cues.all { it.translation == "中" + it.source })
        // 存檔裡每一句都有：中斷後再開不用重翻
        val again = Fake()
        val resumed = TranslateLane("j", store, store.loadTranslations("j"), again)
        resumed.show(CueBuilder.build(segs))
        resumed.run(complete = true)
        assertTrue(again.groups.isEmpty() && again.singles.isEmpty())
    }

    /** 剛開始湊到 3 句就先翻，讓人早點看到譯文；之後照樣湊滿一組。 */
    @Test
    fun firstGroupStartsEarly() = runBlocking {
        val (_, store) = tempStore()
        val fake = Fake()
        val lane = TranslateLane("j", store, emptyMap(), fake)
        val segs = (0 until 11).map { seg(it) }
        for (n in 1..segs.size) {
            lane.show(CueBuilder.build(segs.take(n)))
            lane.run(complete = false)
        }
        assertEquals(listOf(3, 8), fake.groups)
    }

    @Test
    fun newLinesArrivingDuringTranslationAreNotLost() = runBlocking {
        val (_, store) = tempStore()
        val entered = Channel<Unit>(Channel.UNLIMITED)
        val go = CompletableDeferred<Unit>()
        val lane = TranslateLane("j", store, emptyMap(), Fake(before = { entered.send(Unit); go.await() }))
        val segs = (0 until 20).map { seg(it) }
        lane.show(CueBuilder.build(segs.take(8)))
        val work = launch { lane.run(complete = false) }
        entered.receive()
        // 第一組還在翻，又辨識出 12 段
        lane.show(CueBuilder.build(segs))
        go.complete(Unit)
        work.join()
        assertEquals(20, lane.cues.size)
        assertEquals(16, lane.cues.count { it.translation.isNotBlank() })
    }

    @Test
    fun mismatchedGroupFallsBackToOneByOneAndKeepsFailures() = runBlocking {
        val (_, store) = tempStore()
        val fake = Fake(linesOk = false, failOn = { it == "せりふ2" })
        val lane = TranslateLane("j", store, emptyMap(), fake)
        lane.show((1..4).map { cue(it) })
        lane.run(complete = true)
        assertEquals("失敗的會再試一次", listOf("せりふ1", "せりふ2", "せりふ2", "せりふ3", "せりふ4"), fake.singles)
        assertEquals(listOf(false, true, false, false), lane.cues.map { it.failed })
        lane.publish()
        assertEquals(1, store.get("j")!!.failedCues)
        // 按「重翻失敗的句子」：只翻那一句
        val retry = Fake()
        val again = TranslateLane("j", store, store.loadTranslations("j"), retry)
        again.show((1..4).map { cue(it) })
        again.retryFailed()
        again.run(complete = true)
        assertEquals(listOf("せりふ2"), retry.singles)
        assertTrue(again.cues.none { it.failed })
    }

    @Test
    fun stopsCompetingWhenTranslationFallsBackToCpu() = runBlocking {
        val (_, store) = tempStore()
        val fake = Fake(npu = false)
        val lane = TranslateLane("j", store, emptyMap(), fake)
        lane.show((1..24).map { cue(it) })
        lane.run(complete = false)
        assertEquals("發現在 CPU 上就讓辨識先跑", listOf(8), fake.groups)
        lane.run(complete = false)
        assertEquals(listOf(8), fake.groups)
        lane.run(complete = true)
        assertEquals(listOf(8, 8, 8), fake.groups)
    }

    @Test
    fun manyFailuresInARowStopTheJob() = runBlocking {
        val (_, store) = tempStore()
        val lane = TranslateLane("j", store, emptyMap(), Fake(linesOk = false, failOn = { true }))
        lane.show((1..24).map { cue(it) })
        val e = runCatching { lane.run(complete = true) }.exceptionOrNull()
        assertTrue(e is VideoJobException && "連續 10 句" in e.message!!)
    }

    @Test
    fun pausingInTheMiddleKeepsWhatIsDone() = runBlocking {
        val (_, store) = tempStore()
        var groups = 0
        val hold = CompletableDeferred<Unit>()
        val lane = TranslateLane("j", store, emptyMap(), Fake(before = { if (++groups == 2) hold.await() }))
        lane.show((1..20).map { cue(it) })
        val work = launch { lane.run(complete = true) }
        while (groups < 2) yield()
        work.cancelAndJoin()
        assertEquals((1..8).toList(), store.loadTranslations("j").keys.sorted())
        assertTrue(store.loadTranslations("j").values.all { it.ok })
    }

    // ── 溫度 ─────────────────────────────────────────────────────

    @Test
    fun heatLevelsFollowBatteryAndSystemStatus() {
        fun level(c: Float?, status: Int = 0, head: Float? = null, prev: HeatLevel = HeatLevel.COOL) =
            HeatRule.level(HeatReading(c, status, head), prev)
        assertEquals(HeatLevel.COOL, level(35f))
        assertEquals(HeatLevel.WARM, level(38f))
        assertEquals(HeatLevel.HOT, level(41f))
        assertEquals(HeatLevel.STOP, level(44f))
        assertEquals("電池不熱但系統說嚴重", HeatLevel.STOP, level(36f, status = 3))
        assertEquals(HeatLevel.HOT, level(null, head = 0.97f))
        assertEquals("什麼都讀不到就照常", HeatLevel.COOL, level(null))
        // 不會在交界忽快忽慢
        assertEquals(HeatLevel.HOT, level(40.5f, prev = HeatLevel.HOT))
        assertEquals(HeatLevel.WARM, level(39.9f, prev = HeatLevel.HOT))
        // 停下來之後要降到 40 度才繼續
        assertEquals(HeatLevel.STOP, level(41f, prev = HeatLevel.STOP))
        assertEquals("剛降下來先用一半的速度", HeatLevel.HOT, level(40f, prev = HeatLevel.STOP))
    }

    private class Clock {
        var t = 0L
        val sleeps = ArrayList<Long>()
        var temp = 35f
        var onSleep: () -> Unit = {}
        val states = ArrayList<HeatState>()
        val governor = HeatGovernor({ HeatReading(temp) }, { t }, { t += it; sleeps += it; onSleep() }, { states += it })
        suspend fun work(ms: Long, lane: HeatGovernor.Lane): Long {
            t += ms
            return governor.pace(lane, ms)
        }
    }

    @Test
    fun warmerMeansMoreRest() = runBlocking {
        for ((temp, share) in listOf(35f to 0f, 39f to 0.35f, 42f to 1f)) {
            val c = Clock().also { it.temp = temp }
            val lane = HeatGovernor.Lane()
            repeat(100) { c.work(1000, lane) }
            assertEquals("$temp 度", share * 100_000, c.sleeps.sum().toFloat(), 3_000f)
            assertTrue("休息不要太零碎", c.sleeps.all { it >= 2000 })
        }
    }

    @Test
    fun tooHotStopsUntilCooledAndTellsItIsAlive() = runBlocking {
        val c = Clock().also { it.temp = 45f }
        c.onSleep = { c.temp -= 1f }
        var alive = 0
        val rested = c.governor.pace(HeatGovernor.Lane(), 1000) { alive++ }
        assertEquals(5 * HeatGovernor.STOP_WAIT_MS, rested)
        assertTrue(alive >= 5)
        assertEquals(HeatLevel.STOP, c.states.first().level)
        assertEquals(HeatLevel.HOT, c.governor.state.level)
    }

    @Test
    fun hotRoomDoesNotStopForeverButVeryHotDoes() = runBlocking {
        // 停在 41.5 度降不下去：十分鐘後用一半的速度繼續
        val c = Clock().also { it.temp = 44f }
        c.onSleep = { c.temp = 41.5f }
        val rested = c.governor.pace(HeatGovernor.Lane(), 1000)
        assertTrue(rested in HeatGovernor.STOP_MAX_MS..HeatGovernor.STOP_MAX_MS + HeatGovernor.STOP_WAIT_MS)
        assertEquals(HeatLevel.HOT, c.governor.state.level)
        // 一直很燙就一直停著
        val hot = Clock().also { it.temp = 46f }
        hot.onSleep = { if (hot.t > 3_600_000) hot.temp = 39f }
        assertTrue(hot.governor.pace(HeatGovernor.Lane(), 1000) > 3_600_000)
    }

    @Test
    fun heatTextSaysWhatIsHappening() {
        assertEquals("電池 35.0°C", VideoSubtitleService.heatText(HeatState(HeatLevel.COOL, 35f), true))
        assertNull(VideoSubtitleService.heatText(HeatState(HeatLevel.COOL, null), false))
        assertTrue("拔掉" in VideoSubtitleService.heatText(HeatState(HeatLevel.HOT, 42f), true)!!)
        assertTrue("自動繼續" in VideoSubtitleService.heatText(HeatState(HeatLevel.STOP, 45f), false)!!)
    }

    // ── 暫停 ─────────────────────────────────────────────────────

    @Test
    fun pausedJobStaysPausedAfterRestartAndCanResume() {
        val (dir, store) = tempStore()
        store.update("j", save = true) { it.copy(phase = VideoJobPhase.PAUSED) }
        store.flush()
        val job = VideoJobStore(dir).get("j")!!
        assertEquals(VideoJobPhase.PAUSED, job.phase)
        assertTrue(job.canResume && !job.phase.active && !job.phase.running)
        assertNull(job.error)
        assertEquals(0.25f, job.overallProgress, 0f)
        val list = ordered(
            listOf(job.copy(id = "done", phase = VideoJobPhase.DONE), job.copy(id = "q", phase = VideoJobPhase.QUEUED), job, job.copy(id = "r", phase = VideoJobPhase.TRANSLATING)),
        )
        assertEquals(listOf("r", "j", "q", "done"), list.map { it.id })
    }

    // ── 看全部內容 ───────────────────────────────────────────────

    @Test
    fun transcriptGrowsAsTheJobRuns() {
        val (_, store) = tempStore()
        val t = store.transcript("j")
        assertTrue(t.read().isEmpty())
        store.appendSegment("j", seg(0))
        store.appendSegment("j", seg(1))
        assertEquals(listOf("せりふ0", "せりふ1"), t.read().map { it.source })
        store.appendTranslation("j", TranslatedLine(1, "せりふ0", "台詞零"))
        store.appendTranslation("j", TranslatedLine(2, "せりふ1", "", ok = false))
        var cues = t.read()
        assertEquals(listOf("台詞零", ""), cues.map { it.translation })
        assertTrue(cues[1].failed)
        // 寫到一半的那一行：先不管，寫完了再讀
        val file = File(store.dir("j"), "segments.jsonl")
        val whole = "\n{\"startMs\":4000,\"endMs\":5500,\"text\":\"せりふ2\"}".toByteArray()
        file.appendBytes(whole.copyOf(40))
        assertEquals(2, t.read().size)
        file.appendBytes(whole.copyOfRange(40, whole.size))
        store.appendSegment("j", seg(3))
        cues = t.read()
        assertEquals(listOf("せりふ0", "せりふ1", "せりふ2", "せりふ3"), cues.map { it.source })
        assertEquals("和從頭讀的一樣", store.transcript("j").read(), cues)
        // 重新辨識：從頭來
        store.resetRecognition("j")
        assertTrue(t.read().isEmpty())
    }

    @Test
    fun followsNewestUnlessTranslationIsFarBehind() {
        fun list(n: Int, done: Int) = (1..n).map { cue(it).copy(translation = if (it <= done) "好" else "") }
        assertEquals(19, VideoTranscript.followIndex(list(20, 12)))
        assertEquals("還沒開始翻：看最新辨識到的", 99, VideoTranscript.followIndex(list(100, 0)))
        assertEquals(12, VideoTranscript.followIndex(list(100, 10)))
        assertEquals(-1, VideoTranscript.followIndex(emptyList()))
    }
}
