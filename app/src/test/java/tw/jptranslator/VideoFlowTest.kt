package tw.jptranslator

import tw.jptranslator.engine.video.TranslationVersion
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.SrtWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import tw.jptranslator.engine.video.SrtFile
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.SavedSubtitle
import tw.jptranslator.engine.video.SubtitleKind
import tw.jptranslator.engine.video.SubtitleComposer
import tw.jptranslator.engine.video.SubtitleLayout
import tw.jptranslator.engine.video.SubtitleOutputs
import tw.jptranslator.engine.video.SubtitleTrack
import tw.jptranslator.engine.video.canExport
import tw.jptranslator.engine.video.tracks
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
import tw.jptranslator.core.Heat
import tw.jptranslator.core.HeatLimits
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.translate.Translation
import tw.jptranslator.engine.video.CueBuilder
import tw.jptranslator.engine.video.CueTranslator
import tw.jptranslator.engine.video.HeatGovernor
import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.engine.video.HeatReading
import tw.jptranslator.engine.video.HeatRule
import tw.jptranslator.engine.video.HeatState
import tw.jptranslator.engine.video.RecognitionState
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

    // ── 換模型重翻 ───────────────────────────────────────────────

    /** 一部辨識完、翻完（第 3 句失敗）的影片。 */
    private fun finished(): Pair<File, VideoJobStore> {
        val (dir, store) = tempStore()
        (0..2).forEach { store.appendSegment("j", seg(it)) }
        store.saveRecognitionState("j", RecognitionState(6000, complete = true))
        val src = CueBuilder.build(store.loadRecognition("j").segments)
        assertEquals(3, src.size)
        src.forEachIndexed { i, c -> store.appendTranslation("j", TranslatedLine(c.index, c.source, if (i == 2) "" else "舊$i", ok = i != 2)) }
        store.update("j") {
            it.copy(
                phase = VideoJobPhase.DONE, recognizedCount = 3, totalCues = 3, translatedCues = 3, failedCues = 1,
                recognitionProgress = 1f, translationProgress = 1f, elapsedMs = 9000, translatorName = "舊模型・CPU",
            )
        }
        return dir to store
    }

    @Test
    fun retranslateKeepsRecognitionAndTheOldTranslation() = runBlocking {
        val (dir, store) = finished()
        val job = store.retranslate("j", "galtransl-v4-4b", null, all = true)!!
        assertEquals(VideoJobPhase.QUEUED, job.phase)
        assertEquals("galtransl-v4-4b", job.options.llmModelId)
        assertEquals(0, job.translatedCues)
        assertEquals(0L, job.elapsedMs)
        assertTrue("辨識不用重來", store.loadRecognition("j").let { it.complete && it.segments.size == 3 })
        assertTrue(store.loadTranslations("j").isEmpty())
        val old = job.versions.single()
        assertEquals("舊模型・CPU", old.name)
        assertEquals(listOf(3, 1), listOf(old.lines, old.failed))
        assertEquals("舊0", store.loadTranslations("j", old.id).values.first().translation)
        assertNull("排隊中的不能再換", store.retranslate("j", "x", null, all = true))

        // 用新的翻完，再換回舊的：兩份都還在，舊的整部翻完所以直接是完成
        val fake = Fake()
        val lane = TranslateLane("j", store, store.loadTranslations("j"), fake)
        lane.show(CueBuilder.build(store.loadRecognition("j").segments))
        lane.run(complete = true)
        store.update("j") { it.copy(phase = VideoJobPhase.DONE, translatorName = "新模型・NPU", elapsedMs = 500) }
        val back = store.useVersion("j", old.id)!!
        assertEquals(VideoJobPhase.DONE, back.phase)
        assertEquals("舊模型・CPU", back.translatorName)
        assertNull(back.options.llmModelId)
        assertEquals(listOf(3, 1), listOf(back.translatedCues, back.failedCues))
        assertEquals(9000L, back.elapsedMs)
        assertEquals("舊0", store.loadCues("j")!!.first().translation)
        assertEquals(listOf("新模型・NPU"), back.versions.map { it.name })
        assertEquals("galtransl-v4-4b", back.versions.single().llmModelId)
        assertEquals(3, store.loadTranslations("j", back.versions.single().id).size)
        // 重開 App 還在
        store.flush()
        assertEquals(back.versions, VideoJobStore(dir).get("j")!!.versions)
    }

    // ── 自己挑：從別份拿、另外請別的模型翻 ──

    /** 舊模型翻完（第 3 句失敗）之後換新模型全部重翻完：現在是「新模型」，以前的一份是「舊模型」。 */
    private fun twoVersions(): Pair<VideoJobStore, Int> {
        val (_, store) = finished()
        val old = store.retranslate("j", "new", null, all = true)!!.versions.single()
        val lane = TranslateLane("j", store, store.loadTranslations("j"), Fake())
        lane.show(CueBuilder.build(store.loadRecognition("j").segments))
        runBlocking { lane.run(complete = true) }
        store.saveCues("j", lane.cues)
        store.update("j") {
            it.copy(phase = VideoJobPhase.DONE, translatorName = "新模型・NPU", elapsedMs = 500, stats = tw.jptranslator.engine.video.VideoStats(lines = 3, translateMs = 3000))
        }
        return store to old.id
    }

    @Test
    fun pickingALineKeepsTheOriginalAndMarksWhereItCameFrom() {
        val (store, old) = twoVersions()
        val first = CueBuilder.build(store.loadRecognition("j").segments).first()
        val (job, count) = store.pick("j", mapOf(first.index to old))!!
        assertEquals(1, count)
        assertEquals(VideoJobPhase.DONE, job.phase)
        assertEquals(VideoJob.MIX_NAME, job.translatorName)
        assertEquals("新模型・NPU", job.mixBase)
        // 原本那一份原封不動另外留著，時間也記下來
        assertEquals(listOf("舊模型・CPU", "新模型・NPU"), job.versions.map { it.name })
        val base = job.versions.last()
        assertEquals(3000L, base.translateMs)
        assertEquals(3, base.timedLines)
        assertEquals("中" + first.source, store.loadTranslations("j", base.id).getValue(first.index).translation)
        // 現在這一份：第一句換成舊的，其他不動
        val mine = store.loadTranslations("j")
        assertEquals("舊0", mine.getValue(first.index).translation)
        assertEquals("舊模型・CPU", mine.getValue(first.index).by)
        assertNull(mine.getValue(first.index + 1).by)
        assertEquals("字幕檔的內容也換了", "舊0", store.loadCues("j")!!.first().translation)

        // 再挑一句：不會再多留一份；挑回原本那一份的不算換過
        val again = store.pick("j", mapOf(first.index to base.id, first.index + 1 to old))!!
        assertEquals(2, again.second)
        assertEquals(2, again.first.versions.size)
        assertEquals(1, tw.jptranslator.ui.subtitles.changedLines(store.loadTranslations("j"), again.first.mixBase))
    }

    @Test
    fun pickingALineTheOtherVersionFailedChangesNothing() {
        val (store, old) = twoVersions()
        val third = CueBuilder.build(store.loadRecognition("j").segments)[2]
        val (job, count) = store.pick("j", mapOf(third.index to old))!!
        assertEquals(0, count)
        assertNull("沒有換到就不算開始自己挑", job.mixBase)
        assertEquals(1, job.versions.size)
        store.update("j") { it.copy(phase = VideoJobPhase.TRANSLATING) }
        assertNull("處理中不能挑", store.pick("j", mapOf(1 to old)))
    }

    @Test
    fun redoTranslatesOnlyTheChosenLinesAndRecordsWho() = runBlocking {
        val (store, _) = twoVersions()
        val cues = CueBuilder.build(store.loadRecognition("j").segments)
        val job = store.redo("j", setOf(cues[1].index, 999), "third", LlmDevice.CPU)!!
        assertEquals(VideoJobPhase.QUEUED, job.phase)
        assertEquals("third", job.options.llmModelId)
        assertEquals(VideoJob.MIX_NAME, job.translatorName)
        assertEquals("新模型・NPU", job.mixBase)
        assertEquals("只有那一句變成還沒翻", 2, job.translatedCues)
        assertEquals(500L, job.elapsedMs)

        val fake = Fake()
        val lane = TranslateLane("j", store, store.loadTranslations("j"), fake, by = { "第三個・CPU" })
        lane.show(cues)
        lane.run(complete = true)
        assertEquals("只翻了一句", listOf(cues[1].source), fake.singles)
        assertTrue(fake.groups.isEmpty())
        val mine = store.loadTranslations("j")
        assertEquals("第三個・CPU", mine.getValue(cues[1].index).by)
        assertNull(mine.getValue(cues[0].index).by)
        // 換回原本那一份：自己挑的這一份留著，之後換回來還是「自己挑的」
        store.update("j") { it.copy(phase = VideoJobPhase.DONE) }
        val base = job.versions.last()
        val back = store.useVersion("j", base.id)!!
        assertEquals("新模型・NPU", back.translatorName)
        assertNull(back.mixBase)
        assertEquals(3000L, back.stats.translateMs)
        val mix = back.versions.last()
        assertEquals(listOf(VideoJob.MIX_NAME, "新模型・NPU"), listOf(mix.name, mix.mixBase))
        assertEquals("新模型・NPU", store.useVersion("j", mix.id)!!.mixBase)
    }

    @Test
    fun retranslatingEverythingEndsTheMix() {
        val (store, old) = twoVersions()
        store.pick("j", mapOf(1 to old))
        val job = store.retranslate("j", null, null, all = true, cloud = true)!!
        assertNull(job.mixBase)
        assertNull(job.translatorName)
        assertTrue(job.options.llmCloud)
        assertEquals(VideoJob.MIX_NAME, job.versions.last().name)
    }

    @Test
    fun retranslateOnlyTheRestKeepsWhatIsDone() {
        val (_, store) = finished()
        store.update("j") { it.copy(phase = VideoJobPhase.PAUSED) }
        val job = store.retranslate("j", "galtransl-v4-4b", LlmDevice.CPU, all = false)!!
        assertTrue(job.versions.isEmpty())
        assertEquals(LlmDevice.CPU, job.options.llmDevice)
        assertEquals(9000L, job.elapsedMs)
        assertEquals("舊1", store.loadTranslations("j").getValue(2).translation)
    }

    @Test
    fun switchingBackToAnUnfinishedVersionStaysPaused() {
        val (_, store) = finished()
        val src = CueBuilder.build(store.loadRecognition("j").segments)
        val old = store.retranslate("j", "a", null, all = true)!!.versions.single()
        store.appendTranslation("j", TranslatedLine(1, src[0].source, "新0"))
        store.update("j") { it.copy(phase = VideoJobPhase.PAUSED, translatorName = "新模型・CPU") }
        val partial = store.useVersion("j", old.id)!!.versions.single()
        val job = store.useVersion("j", partial.id)!!
        assertEquals(VideoJobPhase.PAUSED, job.phase)
        assertEquals(1, job.translatedCues)
        assertTrue(job.canResume)
    }

    @Test
    fun onlyAFewOldVersionsAreKept() {
        val (dir, store) = finished()
        val src = CueBuilder.build(store.loadRecognition("j").segments)
        repeat(8) { n ->
            store.retranslate("j", "m$n", null, all = true)!!
            store.appendTranslation("j", TranslatedLine(1, src[0].source, "第$n"))
            store.update("j") { it.copy(phase = VideoJobPhase.PAUSED) }
        }
        val kept = store.get("j")!!.versions
        assertEquals(VideoJobStore.MAX_VERSIONS, kept.size)
        assertEquals(kept.map { "translations-${it.id}.jsonl" }.toSet(), File(dir, "j").list()!!.filter { it.startsWith("translations-") }.toSet())
        // 一句都沒翻就又換：不留空的
        store.retranslate("j", "x", null, all = true)
        store.update("j") { it.copy(phase = VideoJobPhase.PAUSED) }
        val before = store.get("j")!!.versions
        assertEquals(before, store.retranslate("j", "y", null, all = true)!!.versions)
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

    /** 辨識一做完就換階段，不等翻譯追上（以前會停在「辨識 99%」，暫停再繼續才跳過去）。 */
    @Test
    fun recognitionEndsWithoutWaitingForTheTranslation() = runBlocking {
        val (_, store) = tempStore()
        val gate = CompletableDeferred<Unit>()
        val fake = Fake(before = { gate.await() })
        val lane = TranslateLane("j", store, emptyMap(), fake)
        var doneBefore = -1
        val out = withTimeout(5_000) {
            lane.alongside(recognized = { n: Int ->
                doneBefore = lane.cues.count { it.translation.isNotBlank() }
                assertEquals(20, n)
                gate.complete(Unit)
            }) { onCues ->
                lane.show((1..20).map { cue(it) })
                onCues()
                delay(50)
                20
            }
        }
        assertEquals(20, out)
        assertEquals("換階段時翻譯還沒翻好任何一句", 0, doneBefore)
        lane.run(complete = true)
        assertEquals(20, lane.cues.count { it.translation.isNotBlank() })
        // 辨識失敗時不會卡住，也不會換階段
        val e = runCatching { withTimeout(5_000) { lane.alongside<Int>(recognized = { throw AssertionError() }) { throw VideoJobException("讀不到") } } }.exceptionOrNull()
        assertTrue(e is VideoJobException)
    }

    /** 中文影片翻成日文：中文的句子都要翻、一句一句翻，前文也給中文的。 */
    @Test
    fun chineseVideosAreTranslatedIntoJapanese() = runBlocking {
        val (_, store) = tempStore()
        store.update("j") { it.copy(options = VideoJobOptions(sourceLang = Lang.ZH)) }
        val fake = Fake()
        val lane = TranslateLane("j", store, emptyMap(), fake, to = store.get("j")!!.options.to)
        lane.show((1..3).map { cue(it, "句子$it", "zh") } + cue(4, "はい", "ja"))
        lane.run(complete = true)
        assertEquals(listOf("句子1", "句子2", "句子3"), fake.singles)
        assertEquals(listOf("中句子1", "中句子2", "中句子3", "はい"), lane.cues.map { it.translation })
        assertTrue(fake.groups.isEmpty())

        // 換模型重翻、匯出：同一份中文配不同的日文
        val job = store.get("j")!!.copy(
            phase = VideoJobPhase.DONE, recognizedCount = 4, recognitionProgress = 1f, translatorName = "Hy-MT3 7B・NPU",
            versions = listOf(TranslationVersion(1, "舊模型", lines = 4)),
        )
        assertTrue(job.canRetranslate && job.canExport)
        val tracks = job.tracks()
        assertEquals(listOf("中文", "Hy-MT3 7B", "舊模型"), tracks.map { it.second })
        val names = tracks.toMap()
        val composer = SubtitleComposer(lane.cues, mapOf(1 to mapOf(1 to TranslatedLine(1, "句子1", "ふるい"))))
        fun files(l: SubtitleLayout, replace: Boolean = true) = composer.files("片", l, replace, job.options.from, job.options.to) { names.getValue(it) }
        assertTrue(files(SubtitleLayout(SubtitleTrack.SOURCE, tracks[2].first)).single().content.contains("句子1\r\nふるい"))
        assertEquals(listOf("片.ja.srt", "片.zh-TW.srt"), files(SrtMode.TWO_FILES.layout).map { it.fileName })
        assertEquals("片.中文+舊模型.srt", files(SubtitleLayout(SubtitleTrack.SOURCE, tracks[2].first), false).single().fileName)
        assertEquals(listOf("片.ja.srt", "片.zh-TW.srt"), SrtWriter.files("片", lane.cues, SrtMode.TWO_FILES, Lang.ZH).map { it.fileName })
        // 日文、自動判斷的影片還是翻成中文
        assertEquals(listOf(Lang.ZH, Lang.ZH), listOf(VideoJobOptions(), VideoJobOptions(sourceLang = null)).map { it.to })
    }

    // ── 匯出 ────────────────────────────────────────────────────

    /** 三句都翻好的一份，換模型重翻後第 3 句失敗、再換一個模型只翻了第 1 句。 */
    private fun threeVersions(): Pair<VideoJobStore, VideoJob> {
        val (_, store) = finished()
        store.retranslate("j", "a", null, all = true)
        val src = CueBuilder.build(store.loadRecognition("j").segments)
        src.forEachIndexed { i, c -> store.appendTranslation("j", TranslatedLine(c.index, c.source, "新$i")) }
        store.update("j") { it.copy(phase = VideoJobPhase.DONE, translatorName = "Sakura 14B（NPU 版）・NPU", translatedCues = 3, failedCues = 0) }
        store.saveCues("j", store.transcript("j").read())
        return store to store.get("j")!!
    }

    @Test
    fun exportMixesAnyTracksInAnyOrder() {
        val (store, job) = threeVersions()
        assertTrue(job.canExport)
        val tracks = job.tracks()
        assertEquals(listOf("日文", "Sakura 14B", "舊模型"), tracks.map { it.second })
        val names = tracks.toMap()
        val old = tracks[2].first
        val composer = SubtitleComposer(store.exportCues(job), mapOf(old.version!! to store.loadTranslations("j", old.version)))
        fun files(l: SubtitleLayout, replace: Boolean) = composer.files("第1話", l, replace, Lang.JA, Lang.ZH) { names.getValue(it) }
        fun text(f: SrtFile) = f.content.split("\r\n\r\n").filter { it.isNotBlank() }.map { b -> b.split("\r\n").drop(2).filter { it.isNotBlank() } }
        val ja = store.exportCues(job).map { it.source }

        // 日文在上、同一份日文配不同的譯文
        val a = files(SubtitleLayout(SubtitleTrack.SOURCE, SubtitleTrack.CURRENT), true).single()
        assertEquals("第1話.srt", a.fileName)
        assertEquals(listOf(listOf(ja[0], "新0"), listOf(ja[1], "新1"), listOf(ja[2], "新2")), text(a))
        val b = files(SubtitleLayout(SubtitleTrack.SOURCE, old), false).single()
        assertEquals("第1話.日文+舊模型.srt", b.fileName)
        assertEquals("日文＋舊模型", b.label)
        // 舊的那份第 3 句沒翻成功：只放日文，不要留空行
        assertEquals(listOf(listOf(ja[0], "舊0"), listOf(ja[1], "舊1"), listOf(ja[2])), text(b))
        assertEquals(1, composer.missing(old))
        // 兩份中文對照、各存一個檔
        assertEquals(listOf(listOf("新0", "舊0"), listOf("新1", "舊1"), listOf("新2")), text(files(SubtitleLayout(SubtitleTrack.CURRENT, old), false).single()))
        val two = files(SubtitleLayout(old, SubtitleTrack.SOURCE, separate = true), true)
        assertEquals(listOf("第1話.zh-TW.srt", "第1話.ja.srt"), two.map { it.fileName })
        assertEquals(listOf("第1話.Sakura 14B.srt", "第1話.舊模型.srt"), files(SubtitleLayout(SubtitleTrack.CURRENT, old, separate = true), true).map { it.fileName })
        // 只有一份沒翻好的中文：那一句用日文頂著
        assertEquals(ja[2], text(files(SubtitleLayout(old), false).single())[2].single())
        // 檔名太長也不超過系統的上限，字尾留著
        val long = composer.files("あ".repeat(80), SubtitleLayout(SubtitleTrack.SOURCE, old), false, Lang.JA, Lang.ZH) { names.getValue(it) }.single().fileName
        assertTrue(long.toByteArray().size <= 255 && long.endsWith(".日文+舊模型.srt"))
    }

    @Test
    fun exportLayoutsMatchTheUsualModes() {
        for (m in SrtMode.entries) assertEquals(m, m.layout.mode)
        assertEquals(SrtMode.TWO_FILES, SubtitleLayout(SubtitleTrack.SOURCE, SubtitleTrack.CURRENT, separate = true).mode)
        assertNull(SubtitleLayout(SubtitleTrack.SOURCE, SubtitleTrack(false, 1)).mode)
        assertEquals(1, SubtitleLayout(SubtitleTrack.SOURCE, SubtitleTrack.SOURCE, separate = true).files.size)
    }

    @Test
    fun onlyTranslationsThatExistCanBeExported() {
        val (_, store) = finished()
        // 重翻才剛開始就暫停：現在這份還沒有內容，舊的還可以匯出
        store.retranslate("j", "a", null, all = true)
        assertFalse(store.get("j")!!.canExport)
        val paused = store.update("j") { it.copy(phase = VideoJobPhase.PAUSED) }!!
        assertTrue(paused.canExport)
        assertEquals(listOf("日文", "舊模型"), paused.tracks().map { it.second })
        // 同一個模型翻了兩次，名稱要分得出來
        val twice = paused.copy(translatedCues = 3, translatorName = "舊模型・NPU")
        assertEquals(listOf("日文", "舊模型", "舊模型-2"), twice.tracks().map { it.second })
        // 語音還沒辨識完的不能
        assertFalse(paused.copy(recognitionProgress = 0.99f).canExport)
    }

    @Test
    fun extraExportsSurviveReplacingTheMainOne() {
        fun out(name: String, extra: Boolean = false) = SavedSubtitle(SubtitleKind.ZH, name, "/x/$name", extra = extra)
        val now = listOf(out("a.srt"), out("a.日文+舊.srt", extra = true))
        // 換掉原本的：另外多存的留著
        SubtitleOutputs.plan(now, listOf("a.zh-TW.srt", "a.ja.srt"), extra = false).let {
            assertEquals(listOf("a.日文+舊.srt"), it.kept.map { o -> o.fileName })
            assertEquals(listOf("a.srt"), it.dropped.map { o -> o.fileName })
            assertTrue(it.asExtra.isEmpty())
        }
        // 再多存一個：原本的都留著；同名的換新
        SubtitleOutputs.plan(now, listOf("a.ja.srt"), extra = true).let { assertEquals(now, it.kept); assertEquals(setOf("a.ja.srt"), it.asExtra) }
        SubtitleOutputs.plan(now, listOf("a.日文+舊.srt"), extra = true).let { assertEquals(listOf("a.srt"), it.kept.map { o -> o.fileName }); assertEquals(1, it.asExtra.size) }
        // 和影片旁邊那份同名：它還是影片旁邊那份
        SubtitleOutputs.plan(listOf(out("a.zh-TW.srt"), out("a.ja.srt")), listOf("a.ja.srt"), extra = true).let { assertTrue(it.asExtra.isEmpty()); assertEquals(1, it.kept.size) }
    }

    /** NPU 卡住：再試也沒有用，馬上停下來，沒翻到的留著下次接著翻，不要記成「失敗」。 */
    @Test
    fun jobLevelTroubleStopsRightAwayAndLeavesTheRestUntouched() = runBlocking {
        val (_, store) = tempStore()
        val fake = object : CueTranslator {
            var asked = 0
            override suspend fun lines(texts: List<String>, context: List<ContextLine>): List<Translation>? = null
            override suspend fun one(text: String, from: Lang, context: List<ContextLine>): Translation {
                if (++asked > 2) throw VideoJobException("NPU 沒有回應")
                return Translation("中$text", "", true)
            }
            override fun offCpu(t: Translation) = true
        }
        val lane = TranslateLane("j", store, emptyMap(), fake)
        lane.show((1..24).map { cue(it) })
        val e = runCatching { lane.run(complete = true) }.exceptionOrNull()
        assertTrue(e is VideoJobException && e.message == "NPU 沒有回應")
        assertEquals(3, fake.asked)
        assertEquals(2, lane.cues.count { it.translation.isNotBlank() })
        assertEquals(0, lane.cues.count { it.failed })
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
        assertEquals(HeatLevel.WARM, level(37f))
        assertEquals(HeatLevel.HOT, level(40f))
        assertEquals(HeatLevel.STOP, level(41.5f))
        assertEquals("電池不熱但系統說嚴重", HeatLevel.STOP, level(36f, status = 3))
        assertEquals(HeatLevel.HOT, level(null, head = 0.97f))
        assertEquals("什麼都讀不到就照常", HeatLevel.COOL, level(null))
        // 不會在交界忽快忽慢
        assertEquals(HeatLevel.HOT, level(39.5f, prev = HeatLevel.HOT))
        assertEquals(HeatLevel.WARM, level(38.9f, prev = HeatLevel.HOT))
        // 停下來之後要降到 39 度才繼續
        assertEquals(HeatLevel.STOP, level(40f, prev = HeatLevel.STOP))
        assertEquals("剛降下來先用一半的速度", HeatLevel.HOT, level(39f, prev = HeatLevel.STOP))
    }

    /** 即時螢幕、相機翻譯也看電池溫度，不等系統說很熱（那時早就超過 43 度了）。 */
    @Test
    fun liveTranslationSlowsAndPausesByBatteryTemperature() {
        assertEquals(Heat.NORMAL, Heat.ofBattery(39.9f, Heat.NORMAL))
        assertEquals(Heat.WARM, Heat.ofBattery(40f, Heat.NORMAL))
        assertEquals(Heat.HOT, Heat.ofBattery(42f, Heat.WARM))
        assertEquals("降夠了才繼續", Heat.HOT, Heat.ofBattery(41f, Heat.HOT))
        assertEquals(Heat.WARM, Heat.ofBattery(40.5f, Heat.HOT))
        assertEquals(Heat.WARM, Heat.ofBattery(39.5f, Heat.WARM))
        assertEquals(Heat.NORMAL, Heat.ofBattery(39f, Heat.WARM))
    }

    /**
     * 用手機量過的升溫速度（NPU 滿載 10 分鐘 38 → 52.5°C）模擬翻一部很長的影片：電池不能超過 43 度，而且要一直有進展。
     * 停下來時照 30 度的室溫慢慢降；電池比晶片慢熱，所以熱度晚一點才傳到。
     */
    @Test
    fun longJobStaysUnderTheGoal() = runBlocking {
        // 調到最高：45 度一定停，停之前手上那一段多衝的不超過 2 度
        val highest = HeatLimits.Item.entries.fold(HeatLimits.STANDARD) { h, i -> h.with(i, 99f) }
        val share = HashMap<Pair<HeatLimits, Long>, Long>()
        for ((limits, goal) in listOf(HeatLimits.STANDARD to 43.0, HeatLimits.RELAXED to 45.0, highest to 47.0)) for (chunk in listOf(3_000L, 27_000L)) {
            var t = 0L
            var chip = 36.0
            var battery = 36.0
            var hottest = 0.0
            fun pass(ms: Long, working: Boolean) {
                repeat((ms / 1000).toInt()) {
                    t += 1000
                    chip += (if (working) 0.0353 else 0.0) - (chip - 30) * 0.00035
                    battery += (chip - battery) / 30
                    hottest = maxOf(hottest, battery)
                }
            }
            val g = HeatGovernor({ HeatReading(battery.toFloat()) }, { t }, { pass(it, false) }, limits = { limits })
            val lane = HeatGovernor.Lane()
            var worked = 0L
            while (t < 2 * 3_600_000L) {
                pass(chunk, true)
                worked += chunk
                g.pace(lane, chunk)
            }
            assertTrue("一段 $chunk 毫秒：最高 $hottest 度", hottest < goal)
            assertTrue("一段 $chunk 毫秒：只做了 ${worked * 100 / t}%", worked * 100 / t in 10..80)
            share[limits to chunk] = worked * 100 / t
            println("停在 ${limits.stop} 度、一段 ${chunk / 1000} 秒：最高 ${"%.1f".format(hottest)} 度，${worked * 100 / t}% 的時間在工作")
        }
        for (chunk in listOf(3_000L, 27_000L)) {
            assertTrue("$share", share.getValue(HeatLimits.RELAXED to chunk) > share.getValue(HeatLimits.STANDARD to chunk))
        }
    }

    /** 等降溫的時候放寬了界線：馬上照新的判斷，不繼續停著。 */
    @Test
    fun changingTheLimitsWhileCoolingTakesEffect() = runBlocking {
        var t = 0L
        var limits = HeatLimits.STANDARD
        val g = HeatGovernor({ HeatReading(42.5f) }, { t }, { t += it; if (t > 60_000) limits = HeatLimits.RELAXED }, limits = { limits })
        val rested = g.pace(HeatGovernor.Lane(), 1000)
        assertTrue("$rested", rested in 60_000..120_000)
        assertEquals(HeatLevel.HOT, g.state.level)
    }

    /** 等降溫的時候調的是即時翻譯的溫度：和背景工作無關，要照樣等到降溫。 */
    @Test
    fun changingUnrelatedLimitsKeepsCooling() = runBlocking {
        var t = 0L
        var limits = HeatLimits.STANDARD
        var temp = 42f
        val g = HeatGovernor(
            { HeatReading(temp) }, { t },
            {
                t += it
                if (t > 40_000) temp = 40.5f // 低於停的溫度、還沒降到可以繼續的
                if (t > 60_000) limits = limits.copy(liveSlow = 39f)
                if (t > 200_000) temp = 38.9f
            },
            limits = { limits },
        )
        val rested = g.pace(HeatGovernor.Lane(), 1000)
        assertTrue("$rested", rested >= 200_000)
    }

    /** 電池到 45 度：不管怎麼設定都要停，降 1.5 度才解除。 */
    @Test
    fun theTopTemperatureAlwaysStops() {
        assertFalse(Heat.overMax(null, true))
        assertFalse(Heat.overMax(44.9f, false))
        assertTrue(Heat.overMax(45f, false))
        assertTrue(Heat.overMax(43.6f, true))
        assertFalse(Heat.overMax(43.5f, true))
    }

    @Test
    fun liveTranslationFollowsTheLimits() {
        val h = HeatLimits.RELAXED
        assertEquals(Heat.NORMAL, Heat.ofBattery(41.9f, Heat.NORMAL, h))
        assertEquals(Heat.WARM, Heat.ofBattery(43.9f, Heat.WARM, h))
        assertEquals(Heat.HOT, Heat.ofBattery(44f, Heat.WARM, h))
        assertEquals(Heat.HOT, Heat.ofBattery(42.6f, Heat.HOT, h))
        assertEquals(Heat.WARM, Heat.ofBattery(42.5f, Heat.HOT, h))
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
        for ((temp, share) in listOf(35f to 0f, 39f to 0.35f, 41f to 1f)) {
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
        assertEquals(6 * HeatGovernor.STOP_WAIT_MS, rested)
        assertTrue(alive >= 5)
        assertEquals(HeatLevel.STOP, c.states.first().level)
        assertEquals(HeatLevel.HOT, c.governor.state.level)
    }

    @Test
    fun hotRoomDoesNotStopForeverButVeryHotDoes() = runBlocking {
        // 停在 40.2 度降不下去：十分鐘後用一半的速度繼續
        val c = Clock().also { it.temp = 44f }
        c.onSleep = { c.temp = 40.2f }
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
