package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.engine.video.HeatState
import tw.jptranslator.engine.video.PauseReason
import tw.jptranslator.engine.video.PreviewLine
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.SubtitleTrack
import tw.jptranslator.engine.video.TranslatedLine
import tw.jptranslator.engine.video.TranslationVersion
import tw.jptranslator.engine.video.VideoFailure
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.VideoJobStore
import tw.jptranslator.engine.video.VideoLog
import tw.jptranslator.engine.video.VideoStats
import tw.jptranslator.engine.video.asrWhere
import tw.jptranslator.engine.video.failureNow
import tw.jptranslator.engine.video.failureWhere
import tw.jptranslator.engine.video.heated
import tw.jptranslator.engine.video.logged
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.subtitles.CompareGroup
import tw.jptranslator.ui.subtitles.HeatZone
import tw.jptranslator.ui.subtitles.StepState
import tw.jptranslator.ui.subtitles.Timeline
import tw.jptranslator.ui.subtitles.batteryLow
import tw.jptranslator.ui.subtitles.batteryTitle
import tw.jptranslator.ui.subtitles.compareRows
import tw.jptranslator.ui.subtitles.compareVersions
import tw.jptranslator.ui.subtitles.versionInfo
import tw.jptranslator.ui.subtitles.versionTime
import tw.jptranslator.ui.subtitles.detailLines
import tw.jptranslator.ui.subtitles.exportLabels
import tw.jptranslator.ui.subtitles.failureShort
import tw.jptranslator.ui.subtitles.heatAdvice
import tw.jptranslator.ui.subtitles.heatPointer
import tw.jptranslator.ui.subtitles.heatTitle
import tw.jptranslator.ui.subtitles.heatZone
import tw.jptranslator.ui.subtitles.jobReport
import tw.jptranslator.ui.subtitles.pauseText
import tw.jptranslator.ui.subtitles.progressText
import tw.jptranslator.ui.subtitles.queueOrder
import tw.jptranslator.ui.subtitles.remaining
import tw.jptranslator.ui.subtitles.resumeLabel
import tw.jptranslator.ui.subtitles.steps
import tw.jptranslator.ui.subtitles.stepsSpoken
import tw.jptranslator.ui.subtitles.subtitleLine
import tw.jptranslator.ui.subtitles.timeline
import tw.jptranslator.ui.subtitles.versionName
import java.io.File
import java.nio.file.Files

/** 影片轉字幕（設計規格 S7）畫面上的計算：步驟條、時間軸、量表、各種說明文字、多版本對照、專業模式的「詳細」。 */
class VideoPageTest {

    private fun job(phase: VideoJobPhase = VideoJobPhase.RECOGNIZING, edit: (VideoJob) -> VideoJob = { it }) =
        edit(VideoJob(id = "job-12345678-abcd", uri = "content://x/1", displayName = "第1話.mp4", phase = phase, durationMs = 1_450_000))

    private fun states(j: VideoJob) = steps(j).map { it.state }

    // ── 步驟條 ──

    @Test
    fun stepsHaveFourCellsInOrder() {
        assertEquals(listOf("取出聲音", "辨識語音", "翻譯", "存檔"), steps(job()).map { it.label })
        assertEquals(List(4) { StepState.TODO }, states(job(VideoJobPhase.QUEUED)))
        assertEquals(List(4) { StepState.DONE }, states(job(VideoJobPhase.DONE)))
    }

    @Test
    fun stepsWhileRecognizingAndTranslatingTogether() {
        // 剛開始：還在讀聲音
        assertEquals(listOf(StepState.ACTIVE, StepState.TODO, StepState.TODO, StepState.TODO), states(job()))
        // 讀到聲音了、邊辨識邊翻
        val both = job {
            it.copy(audioReady = true, recognitionProgress = 0.62f, translationProgress = 0.41f, recognizedCount = 80, totalCues = 70, translatedCues = 30)
        }
        val s = steps(both)
        assertEquals(listOf(StepState.DONE, StepState.ACTIVE, StepState.ACTIVE, StepState.TODO), s.map { it.state })
        assertEquals(listOf(null, 62, 41, null), s.map { it.percent })
        assertEquals("取出聲音完成，辨識語音 62%，翻譯 41%，存檔還沒開始", stepsSpoken(s))
        // 舊版留下來的工作沒有記「聲音讀到了」：有辨識進度就算
        assertEquals(StepState.DONE, states(job { it.copy(recognitionProgress = 0.1f) })[0])
    }

    @Test
    fun stepsShowWaitingTranslationAsStopped() {
        // 翻譯和辨識都要用 CPU：先翻的那幾句停著，等辨識完
        val waiting = job { it.copy(audioReady = true, recognitionProgress = 0.5f, translationProgress = 0.1f, translatedCues = 5, totalCues = 40, translatingTogether = false) }
        assertEquals(listOf(StepState.DONE, StepState.ACTIVE, StepState.STOPPED, StepState.TODO), states(waiting))
    }

    @Test
    fun stepsNeverShowHundredPercentBeforeDone() {
        val almost = job(VideoJobPhase.TRANSLATING) { it.copy(recognitionProgress = 1f, translationProgress = 0.999f, totalCues = 1000, translatedCues = 999) }
        val s = steps(almost)
        assertEquals(listOf(StepState.DONE, StepState.DONE, StepState.ACTIVE, StepState.TODO), s.map { it.state })
        assertEquals(99, s[2].percent)
        assertEquals(listOf(StepState.DONE, StepState.DONE, StepState.DONE, StepState.ACTIVE), states(job(VideoJobPhase.SAVING)))
    }

    @Test
    fun stepsWithoutDurationSpinInsteadOfPercent() {
        val unknown = job { it.copy(durationMs = 0, audioReady = true, recognizedCount = 3) }
        val s = steps(unknown)
        assertEquals(StepState.ACTIVE, s[1].state)
        assertNull(s[1].percent)
        assertEquals("辨識語音進行中", stepsSpoken(listOf(s[1])))
    }

    @Test
    fun stepsWhenPausedOrFailed() {
        val paused = job(VideoJobPhase.PAUSED) {
            it.copy(audioReady = true, recognitionProgress = 0.5f, translationProgress = 0.2f, translatedCues = 10, totalCues = 50)
        }
        assertEquals(listOf(StepState.DONE, StepState.STOPPED, StepState.STOPPED, StepState.TODO), states(paused))

        val failedAsr = job(VideoJobPhase.FAILED) {
            it.copy(audioReady = true, recognitionProgress = 0.5f, failure = VideoFailure(VideoJobPhase.RECOGNIZING, atMs = 725_000))
        }
        assertEquals(listOf(StepState.DONE, StepState.FAILED, StepState.TODO, StepState.TODO), states(failedAsr))

        // 邊辨識邊翻時錯在翻譯：辨識那一格是「停著」，翻譯那一格是「失敗」
        val failedLlm = job(VideoJobPhase.FAILED) {
            it.copy(
                audioReady = true, recognitionProgress = 0.5f, translationProgress = 0.2f, translatedCues = 10, totalCues = 50,
                failure = VideoFailure(VideoJobPhase.TRANSLATING, cue = 11),
            )
        }
        assertEquals(listOf(StepState.DONE, StepState.STOPPED, StepState.FAILED, StepState.TODO), states(failedLlm))

        // 連聲音都讀不到
        val noAudio = job(VideoJobPhase.FAILED) { it.copy(failure = VideoFailure(VideoJobPhase.RECOGNIZING)) }
        assertEquals(StepState.FAILED, states(noAudio)[0])
        // 舊版留下來的失敗（沒有記停在哪裡）：算在第一個沒做完的
        val old = job(VideoJobPhase.FAILED) { it.copy(recognitionProgress = 1f, totalCues = 10, translatedCues = 4, translationProgress = 0.4f) }
        assertEquals(listOf(StepState.DONE, StepState.DONE, StepState.FAILED, StepState.TODO), states(old))
        // 還沒開始就失敗（服務起不來）：哪一格都不是
        val early = job(VideoJobPhase.FAILED) { it.copy(failure = VideoFailure(VideoJobPhase.QUEUED)) }
        assertFalse(StepState.FAILED in states(early))
    }

    // ── 時間軸 ──

    @Test
    fun timelineKeepsTranslatedInsideRecognized() {
        assertEquals(Timeline(0.62f, 0.41f), timeline(job { it.copy(recognitionProgress = 0.62f, translationProgress = 0.41f) }))
        // 翻譯的進度是「句數」算的，可能比辨識的「時間」比例高：深色不能超出淺色
        assertEquals(Timeline(0.3f, 0.3f), timeline(job { it.copy(recognitionProgress = 0.3f, translationProgress = 0.9f) }))
        assertEquals(Timeline(1f, 1f), timeline(job(VideoJobPhase.DONE)))
        assertEquals(Timeline(0f, 0f), timeline(job { it.copy(recognitionProgress = -1f) }))
    }

    // ── 量表 ──

    @Test
    fun heatZonesFollowTheLevel() {
        assertEquals(HeatZone.FULL, heatZone(null))
        assertEquals(HeatZone.FULL, heatZone(HeatLevel.COOL))
        assertEquals(HeatZone.SLOW, heatZone(HeatLevel.WARM))
        assertEquals(HeatZone.SLOW, heatZone(HeatLevel.HOT))
        assertEquals(HeatZone.STOP, heatZone(HeatLevel.STOP))
        assertEquals(listOf("全速", "放慢", "暫停降溫"), HeatZone.entries.map { it.label })
    }

    @Test
    fun heatPointerStaysInsideTheZoneOfTheLevel() {
        val third = 1f / 3
        // 讀不到溫度：放在那一段的中間
        assertEquals(third / 2, heatPointer(HeatLevel.COOL, null), 1e-4f)
        assertEquals(0.5f, heatPointer(HeatLevel.HOT, null), 1e-4f)
        // 越熱越往右，而且不會跑出那一段
        assertTrue(heatPointer(HeatLevel.COOL, 30f) < heatPointer(HeatLevel.COOL, 36f))
        assertTrue(heatPointer(HeatLevel.WARM, 39f) < heatPointer(HeatLevel.HOT, 43f))
        for (c in listOf(-10f, 20f, 37.9f, 60f)) assertTrue(heatPointer(HeatLevel.COOL, c) in 0f..third)
        for (c in listOf(20f, 38f, 41f, 60f)) assertTrue(heatPointer(HeatLevel.HOT, c) in third..2 * third)
        // 系統說太熱（不是電池溫度高）也會停：指針照等級，在最後一段
        assertTrue(heatPointer(HeatLevel.STOP, 36f) > 2 * third)
        assertTrue(heatPointer(HeatLevel.STOP, 99f) < 1f)
    }

    @Test
    fun heatTexts() {
        assertEquals("36.5°C・正常", heatTitle(HeatLevel.COOL, 36.5f))
        assertEquals("41.2°C・放慢中", heatTitle(HeatLevel.HOT, 41.2f))
        assertEquals("44.0°C・暫停降溫中", heatTitle(HeatLevel.STOP, 44f))
        assertEquals("溫度・量測中", heatTitle(null, null))
        assertEquals("溫度・放慢中", heatTitle(HeatLevel.WARM, null))
        assertNull(heatAdvice(HeatLevel.COOL, true))
        assertNull(heatAdvice(null, null))
        assertEquals("有點熱，稍微放慢。", heatAdvice(HeatLevel.WARM, true))
        assertTrue("拔掉" in heatAdvice(HeatLevel.HOT, true)!!)
        assertFalse("拔掉" in heatAdvice(HeatLevel.HOT, false)!!)
        assertTrue("會自己繼續" in heatAdvice(HeatLevel.STOP, null)!!)
    }

    @Test
    fun batteryTextsAndLimit() {
        assertEquals("64%・充電中", batteryTitle(64, true))
        assertEquals("64%・使用電池", batteryTitle(64, false))
        assertEquals("12%・電量低", batteryTitle(12, false))
        assertEquals("12%・充電中", batteryTitle(12, true))
        assertEquals("電量・讀取中", batteryTitle(null, null))
        assertTrue(batteryLow(14, false))
        assertFalse(batteryLow(15, false))
        assertFalse(batteryLow(5, true))
        // 讀不到電量、不知道有沒有在充電：不停
        assertFalse(batteryLow(null, false))
        assertFalse(batteryLow(5, null))
        assertFalse(batteryLow(0, false))
        assertEquals(15, VideoSubtitleService.LOW_BATTERY_PERCENT)
    }

    // ── 一行說明 ──

    @Test
    fun subtitleLineSaysTheOneThingThatMatters() {
        assertEquals("排隊中・第 2 部", subtitleLine(job(VideoJobPhase.QUEUED), 2))
        assertEquals("排隊中", subtitleLine(job(VideoJobPhase.QUEUED)))
        assertEquals("日文 → 中文・還要約 12 分鐘", subtitleLine(job { it.copy(etaMs = 12 * 60_000L) }))
        assertEquals("日文 → 中文・準備中", subtitleLine(job()))
        assertEquals("日文 → 中文・已經做了 1 分 5 秒", subtitleLine(job { it.copy(elapsedMs = 65_000) }))
        assertEquals(
            "日文 → 中文・降溫中，涼了會自己繼續",
            subtitleLine(job { it.copy(etaMs = 60_000, heatLevel = HeatLevel.STOP) }),
        )
        assertEquals("日文 → 中文・正在存檔", subtitleLine(job(VideoJobPhase.SAVING)))
        val auto = job { it.copy(options = VideoJobOptions(sourceLang = null), etaMs = 30_000) }
        assertEquals("自動判斷 → 中文・還要不到 1 分鐘", subtitleLine(auto))
        val zh = job { it.copy(options = VideoJobOptions(sourceLang = Lang.ZH), etaMs = 3 * 3600_000L + 5 * 60_000L) }
        assertEquals("中文 → 日文・還要約 3 小時 5 分", subtitleLine(zh))
        assertEquals("已暫停・做到 37%", subtitleLine(job(VideoJobPhase.PAUSED) { it.copy(recognitionProgress = 0.5f, translationProgress = 0.25f) }))
        assertEquals("212 句・花了 12 分 3 秒", subtitleLine(job(VideoJobPhase.DONE) { it.copy(totalCues = 212, elapsedMs = 723_000) }))
        assertEquals(
            "212 句・花了 12 分 3 秒・3 句沒翻成功",
            subtitleLine(job(VideoJobPhase.DONE) { it.copy(totalCues = 212, elapsedMs = 723_000, failedCues = 3) }),
        )
    }

    @Test
    fun remainingTimeIsRounded() {
        assertEquals("還要不到 1 分鐘", remaining(1))
        assertEquals("還要不到 1 分鐘", remaining(60_000))
        assertEquals("還要約 2 分鐘", remaining(60_001))
        assertEquals("還要約 59 分鐘", remaining(59 * 60_000L))
        assertEquals("還要約 1 小時 0 分", remaining(60 * 60_000L))
    }

    @Test
    fun queueOrderCountsTheRunningOne() {
        val jobs = listOf(
            VideoJob(id = "a", uri = "u", displayName = "a", phase = VideoJobPhase.DONE),
            VideoJob(id = "b", uri = "u", displayName = "b", phase = VideoJobPhase.TRANSLATING),
            VideoJob(id = "c", uri = "u", displayName = "c", phase = VideoJobPhase.QUEUED),
            VideoJob(id = "d", uri = "u", displayName = "d", phase = VideoJobPhase.PAUSED),
            VideoJob(id = "e", uri = "u", displayName = "e", phase = VideoJobPhase.QUEUED),
        )
        assertEquals(mapOf("c" to 2, "e" to 3), queueOrder(jobs))
        assertEquals(mapOf("c" to 1, "e" to 2), queueOrder(jobs.filter { it.id != "b" }))
    }

    @Test
    fun pauseTextSaysWhyAndWhatNext() {
        val user = pauseText(job(VideoJobPhase.PAUSED) { it.copy(pauseReason = PauseReason.USER) })
        assertTrue("你按了暫停" in user && "繼續" in user)
        val low = "電量剩 12%，先停下來。充電後按「繼續」會從停下的地方接著做"
        assertEquals(low, pauseText(job(VideoJobPhase.PAUSED) { it.copy(pauseReason = PauseReason.BATTERY, error = low) }))
        assertTrue("充電" in pauseText(job(VideoJobPhase.PAUSED) { it.copy(pauseReason = PauseReason.BATTERY) }))
        assertTrue("重新開啟" in pauseText(job(VideoJobPhase.PAUSED) { it.copy(pauseReason = PauseReason.RESTART) }))
        // 舊版留下來的沒有記原因：至少說做到哪裡、怎麼接著做
        val old = pauseText(job(VideoJobPhase.PAUSED) { it.copy(recognizedCount = 40, translatedCues = 12) })
        assertTrue("40" in old && "12" in old && "繼續" in old)
    }

    @Test
    fun resumeButtonSaysRetryOnlyForFailures() {
        assertEquals("重試", resumeLabel(job(VideoJobPhase.FAILED)))
        assertEquals("繼續", resumeLabel(job(VideoJobPhase.PAUSED)))
        assertEquals("繼續", resumeLabel(job(VideoJobPhase.CANCELLED)))
        assertEquals("重翻失敗的句子", resumeLabel(job(VideoJobPhase.DONE)))
    }

    @Test
    fun failureShortSaysWhereItStopped() {
        assertEquals("停在辨識語音 12:03", failureShort(job(VideoJobPhase.FAILED) { it.copy(failure = VideoFailure(VideoJobPhase.RECOGNIZING, atMs = 723_000)) }))
        assertEquals("停在辨識語音", failureShort(job(VideoJobPhase.FAILED) { it.copy(failure = VideoFailure(VideoJobPhase.RECOGNIZING)) }))
        assertEquals("停在翻譯第 132 句", failureShort(job(VideoJobPhase.FAILED) { it.copy(failure = VideoFailure(VideoJobPhase.TRANSLATING, cue = 132)) }))
        assertEquals("停在存檔", failureShort(job(VideoJobPhase.FAILED) { it.copy(failure = VideoFailure(VideoJobPhase.SAVING)) }))
        assertEquals("還沒開始就停了", failureShort(job(VideoJobPhase.FAILED) { it.copy(failure = VideoFailure(VideoJobPhase.QUEUED)) }))
        assertEquals("失敗・做到 25%", failureShort(job(VideoJobPhase.FAILED) { it.copy(recognitionProgress = 0.5f) }))
        assertEquals("停在翻譯第 132 句", subtitleLine(job(VideoJobPhase.FAILED) { it.copy(failure = VideoFailure(VideoJobPhase.TRANSLATING, cue = 132)) }))
    }

    @Test
    fun simpleModeNeverShowsModelNames() {
        val j = job { it.copy(asrModelName = "Haas v1.5", translatorName = "Hy-MT3 1.8B・NPU", recognitionProgress = 0.3f, elapsedMs = 5000) }
        assertFalse("Haas" in progressText(j))
        assertTrue("Haas v1.5" in progressText(j, pro = true))
        for (phase in VideoJobPhase.entries) {
            val line = subtitleLine(j.copy(phase = phase), 1)
            assertFalse(line, "Haas" in line || "Hy-MT3" in line || "NPU" in line)
        }
        // 匯出面板：簡易模式只說語言
        val tracks = listOf(
            SubtitleTrack.SOURCE to "日文",
            SubtitleTrack.CURRENT to "Hy-MT3 1.8B",
            SubtitleTrack(source = false, version = 1) to "Sakura 14B",
        )
        assertEquals(tracks, exportLabels(tracks, Lang.ZH, pro = true))
        assertEquals(listOf("日文", "中文 1", "中文 2"), exportLabels(tracks, Lang.ZH, pro = false).map { it.second })
        assertEquals(listOf("日文", "中文"), exportLabels(tracks.take(2), Lang.ZH, pro = false).map { it.second })
        assertEquals(tracks.map { it.first }, exportLabels(tracks, Lang.ZH, pro = false).map { it.first })
    }

    // ── 專業模式的「詳細」 ──

    @Test
    fun statsCountSlowdownsAndSpeeds() {
        var s = VideoStats()
        assertNull(s.recognizeSpeed)
        assertNull(s.linesPerSecond)
        // 全速 → 放慢算一次；放慢之間換等級不重複算；停下來另外算
        s = s.entered(HeatLevel.COOL, HeatLevel.WARM)
        s = s.entered(HeatLevel.WARM, HeatLevel.HOT)
        s = s.entered(HeatLevel.HOT, HeatLevel.STOP)
        s = s.entered(HeatLevel.STOP, HeatLevel.HOT)
        s = s.entered(HeatLevel.HOT, HeatLevel.COOL)
        s = s.entered(HeatLevel.COOL, HeatLevel.HOT)
        s = s.entered(HeatLevel.COOL, HeatLevel.STOP)
        assertEquals(2, s.slowCount)
        assertEquals(2, s.stopCount)

        s = s.rested(3000, stopped = false).rested(0, stopped = false).rested(60_000, stopped = true).rested(-5, stopped = true)
        assertEquals(3000L, s.slowMs)
        assertEquals(60_000L, s.stopMs)

        // 10 分鐘的影片花 2 分鐘辨識，其中 20 秒在降溫：6 倍速
        s = s.recognized(600_000, 120_000).copy(recognizeRestMs = 20_000)
        assertEquals(6f, s.recognizeSpeed!!, 1e-3f)
        s = s.translated(30, 20_000).translated(-3, -1)
        assertEquals(1.5f, s.linesPerSecond!!, 1e-3f)

        // 換模型全部重翻：辨識的留著，其他從頭
        val again = s.retranslated()
        assertEquals(6f, again.recognizeSpeed!!, 1e-3f)
        assertNull(again.linesPerSecond)
        assertEquals(0, again.slowCount + again.stopCount)
        assertEquals(0L, again.slowMs + again.stopMs)
    }

    @Test
    fun heatedStampsTheGaugeAndCounts() {
        var j = job { it.copy(etaMs = 60_000) }
        j = j.heated(HeatState(HeatLevel.WARM, 38.5f), "有點熱")
        assertEquals(HeatLevel.WARM, j.heatLevel)
        assertEquals(38.5f, j.batteryC)
        assertEquals(1, j.stats.slowCount)
        assertEquals(60_000L, j.etaMs)
        j = j.heated(HeatState(HeatLevel.STOP, 44.5f), "太熱")
        assertEquals(1, j.stats.stopCount)
        assertNull(j.etaMs)
        assertEquals(44.5f, j.maxBatteryC)
        // 讀不到溫度時留著上一次的；最高溫不會往下掉
        j = j.heated(HeatState(HeatLevel.COOL, null), null)
        assertEquals(44.5f, j.batteryC)
        assertNull(j.heat)
        j = j.heated(HeatState(HeatLevel.COOL, 36f), null)
        assertEquals(44.5f, j.maxBatteryC)
        assertEquals(1, j.stats.slowCount)
    }

    @Test
    fun failureNowKnowsTheStepAndPlace() {
        val recognizing = job { it.copy(recognitionProgress = 0.5f, translatedCues = 10, totalCues = 40) }
        assertEquals(VideoFailure(VideoJobPhase.RECOGNIZING, atMs = 725_000), recognizing.failureNow())
        // 邊辨識邊翻，錯在翻譯那一邊
        assertEquals(VideoFailure(VideoJobPhase.TRANSLATING, cue = 11), recognizing.failureNow(translating = true))
        assertEquals(VideoFailure(VideoJobPhase.RECOGNIZING), recognizing.copy(durationMs = 0).failureNow())
        val translating = job(VideoJobPhase.TRANSLATING) { it.copy(translatedCues = 40, totalCues = 40) }
        assertEquals(VideoFailure(VideoJobPhase.TRANSLATING, cue = 40), translating.failureNow())
        assertEquals(VideoFailure(VideoJobPhase.SAVING), job(VideoJobPhase.SAVING).failureNow())
        assertEquals(VideoFailure(VideoJobPhase.QUEUED), job(VideoJobPhase.QUEUED).failureNow(translating = true))
    }

    @Test
    fun detailLinesCoverModelsSpeedHeatAndFailure() {
        val j = job(VideoJobPhase.FAILED) {
            it.copy(
                asrModelName = "Haas v1.5", asrDevice = "CPU", translatorName = "Hy-MT3 1.8B・NPU", translatingTogether = true,
                totalCues = 200, maxBatteryC = 41.26f,
                stats = VideoStats(
                    slowCount = 2, slowMs = 65_000, stopCount = 1, stopMs = 120_000,
                    audioMs = 600_000, recognizeMs = 120_000, recognizeRestMs = 20_000, lines = 30, translateMs = 20_000,
                ),
                failure = VideoFailure(VideoJobPhase.TRANSLATING, cue = 132),
            )
        }
        assertEquals("Haas v1.5・CPU", j.asrWhere())
        val lines = detailLines(j)
        assertEquals(
            listOf(
                "辨識：Haas v1.5・CPU｜6.0 倍速（影片 10:00／用了 1 分 40 秒）",
                "翻譯：Hy-MT3 1.8B・NPU｜每秒 1.5 句（30 句／20 秒）｜和辨識同時",
                "溫度：放慢 2 次・共休息 1 分 5 秒｜暫停降溫 1 次・共 2 分 0 秒｜最高 41.3°C",
                "失敗：翻譯，停在第 132 句／共 200 句",
            ),
            lines,
        )
        // 還沒開始的工作也畫得出來
        assertEquals(listOf("辨識：還沒開始", "翻譯：還沒開始", "溫度：沒有放慢或暫停"), detailLines(job(VideoJobPhase.QUEUED)))
        assertNull(job(VideoJobPhase.QUEUED).asrWhere())
        assertEquals("雲端", job().copy(asrDevice = "雲端").asrWhere())

        val where = j.failureWhere()
        assertTrue(where, "階段：翻譯（第 132 句／目前共 200 句）" in where)
        assertTrue("語音辨識：Haas v1.5・CPU" in where && "翻譯：Hy-MT3 1.8B・NPU" in where)
        val asr = j.copy(failure = VideoFailure(VideoJobPhase.RECOGNIZING, atMs = 723_000)).failureWhere()
        assertTrue(asr, "（停在 12:03／全長 24:10）" in asr)
    }

    @Test
    fun jobReportHasStateDetailAndLogButNoSubtitleText() {
        val j = job(VideoJobPhase.FAILED) {
            it.copy(
                error = "翻譯連續 10 句失敗", totalCues = 50, translatedCues = 20, failedCues = 10, elapsedMs = 61_000,
                log = listOf("12:00:01 開始", "12:00:09 ✕ 翻譯連續 10 句失敗"),
                preview = listOf(PreviewLine(0, "こんにちは", "你好")),
            )
        }
        val report = jobReport(j)
        assertTrue(report.startsWith("第1話.mp4\n狀態：失敗"))
        assertTrue("訊息：翻譯連續 10 句失敗" in report)
        assertTrue("── 紀錄（最近 2 行）──\n12:00:01 開始\n12:00:09 ✕ 翻譯連續 10 句失敗" in report)
        assertTrue("辨識：" in report && "溫度：" in report)
        assertFalse("こんにちは" in report || "你好" in report)
    }

    @Test
    fun jobLogKeepsOnlyTheLatestLines() {
        var j = job()
        repeat(VideoJob.MAX_LOG + 25) { n -> j = j.logged("第 $n 行") }
        assertEquals(VideoJob.MAX_LOG, j.log.size)
        assertEquals("第 25 行", j.log.first())
        assertEquals("第 ${VideoJob.MAX_LOG + 24} 行", j.log.last())
    }

    @Test
    fun videoLogWritesToTheAppLogAndTheJob() {
        AppLog.resetForTest()
        val dir = tempDir()
        val store = VideoJobStore(dir)
        store.add(job(VideoJobPhase.RECOGNIZING))
        val log = VideoLog(store) { 0L }
        log.i("job-12345678-abcd", "辨識語音：開始")
        log.w("job-12345678-abcd", "偏熱，做一半休息一半")
        val shown = "翻譯連續 10 句失敗，請再試一次"
        log.e("job-12345678-abcd", "失敗：$shown", IllegalStateException("boom"), user = shown, where = "階段：翻譯中\n翻譯：Hy-MT3")

        val kept = store.get("job-12345678-abcd")!!.log
        assertEquals(6, kept.size)
        assertTrue(kept[0].endsWith(" 辨識語音：開始"))
        assertTrue(kept[1].endsWith(" ⚠ 偏熱，做一半休息一半"))
        assertTrue(kept[2].endsWith(" ✕ 失敗：$shown"))
        assertEquals("　　階段：翻譯中", kept[3])
        assertEquals("　　翻譯：Hy-MT3", kept[4])
        assertTrue(kept[5].startsWith("　　原因：") && "boom" in kept[5])

        // 失敗卡片用畫面上那一句找回完整原因；紀錄檔裡只有工作代號的前 8 碼，沒有檔名
        val found = AppLog.findError(shown)
        assertNotNull(found)
        assertEquals("影片", found!!.tag)
        assertTrue(found.text.startsWith("〔job-1234〕"))
        assertFalse("第1話" in found.format())
        assertTrue("階段：翻譯中" in found.format())
        // 不認得的工作不會出錯
        log.i("no-such-job", "沒事")
    }

    @Test
    fun heatLogLinesSayWhatChanged() {
        fun line(from: HeatLevel, to: HeatLevel, c: Float? = null) = VideoSubtitleService.heatLogText(from, HeatState(to, c))
        assertNull(line(HeatLevel.WARM, HeatLevel.WARM))
        assertEquals("有點熱，稍微放慢（電池 38.5°C）", line(HeatLevel.COOL, HeatLevel.WARM, 38.5f))
        assertTrue("恢復全速" in line(HeatLevel.HOT, HeatLevel.COOL)!!)
        assertTrue("降溫" in line(HeatLevel.STOP, HeatLevel.HOT)!!)
        assertNotNull(line(HeatLevel.HOT, HeatLevel.STOP))
    }

    @Test
    fun oldSavedJobsLoadWithDefaults() {
        val dir = tempDir()
        // 2.0 以前存的清單：沒有統計、紀錄、暫停原因這些欄位
        File(dir, "jobs.json").writeText(
            """[{"id":"old-1","uri":"content://x/1","displayName":"舊的.mp4","phase":"PAUSED","durationMs":60000,
               "recognitionProgress":0.5,"recognizedCount":12,"heat":"偏熱"},
               {"id":"old-2","uri":"content://x/2","displayName":"跑到一半.mp4","phase":"RECOGNIZING","durationMs":60000,
               "recognitionProgress":0.5}]""",
        )
        val jobs = VideoJobStore(dir).jobs.value
        assertEquals(listOf("old-1", "old-2"), jobs.map { it.id })
        val old = jobs[0]
        assertEquals(VideoJobPhase.PAUSED, old.phase)
        assertEquals(VideoStats(), old.stats)
        assertNull(old.pauseReason)
        assertNull(old.failure)
        assertNull(old.heatLevel)
        assertFalse(old.audioReady)
        assertTrue(old.log.isEmpty())
        // 畫得出步驟條和說明
        assertEquals(listOf(StepState.DONE, StepState.STOPPED, StepState.TODO, StepState.TODO), states(old))
        assertTrue("繼續" in pauseText(old))
        // 上次被關掉時正在跑的：變成失敗，記得停在辨識的哪裡，按鈕是「重試」
        val interrupted = jobs[1]
        assertEquals(VideoJobPhase.FAILED, interrupted.phase)
        assertEquals(VideoFailure(VideoJobPhase.RECOGNIZING, atMs = 30_000), interrupted.failure)
        assertTrue("重試" in VideoJobStore.INTERRUPTED_MESSAGE)
        assertEquals("重試", resumeLabel(interrupted))

        // 新的欄位存得回去、讀得回來
        val store = VideoJobStore(dir)
        store.update("old-1", save = true) {
            it.copy(pauseReason = PauseReason.BATTERY, stats = VideoStats(slowCount = 3), failure = VideoFailure(VideoJobPhase.TRANSLATING, cue = 5), batteryPercent = 12)
                .logged("12:00:00 開始")
        }
        store.flush()
        val again = VideoJobStore(dir).jobs.value[0]
        assertEquals(PauseReason.BATTERY, again.pauseReason)
        assertEquals(3, again.stats.slowCount)
        assertEquals(VideoFailure(VideoJobPhase.TRANSLATING, cue = 5), again.failure)
        assertEquals(12, again.batteryPercent)
        assertEquals(listOf("12:00:00 開始"), again.log)
    }

    // ── 對照所有版本 ──

    @Test
    fun compareVersionsPutTheCurrentOneFirst() {
        val j = job(VideoJobPhase.DONE) {
            it.copy(
                translatorName = "Hy-MT3 1.8B（翻譯專用）・NPU",
                versions = listOf(TranslationVersion(1, "Sakura 14B・CPU"), TranslationVersion(2, "雲端：gpt-x")),
            )
        }
        val v = compareVersions(j)
        assertEquals(listOf("A", "B", "C"), v.map { it.letter })
        assertEquals(listOf(null, 2, 1), v.map { it.versionId })
        assertEquals(listOf(true, false, false), v.map { it.current })
        assertTrue(v[0].name.endsWith("・NPU"))
        assertEquals(versionName("Sakura 14B・CPU"), v[2].name)
        assertEquals(1, compareVersions(job()).size)
    }

    @Test
    fun compareRowsMergeIdenticalTranslations() {
        val cues = listOf(
            SubtitleCue(1, 0, 1000, "おはよう", translation = "早安"),
            SubtitleCue(2, 1000, 2000, "行こう", translation = "走吧"),
            SubtitleCue(3, 2000, 3000, "だめだ", failed = true),
            SubtitleCue(4, 3000, 4000, "新しい文"),
        )
        val b = mapOf(
            1 to TranslatedLine(1, "おはよう", "早安 "),
            2 to TranslatedLine(2, "行こう", "我們走"),
            3 to TranslatedLine(3, "だめだ", "不行"),
            // 原文對不上（之後重新辨識過）：不算有翻
            4 to TranslatedLine(4, "古い文", "舊的句子"),
        )
        val c = mapOf(
            1 to TranslatedLine(1, "おはよう", "早安"),
            2 to TranslatedLine(2, "行こう", "走吧"),
            3 to TranslatedLine(3, "だめだ", "", ok = false),
        )
        val rows = compareRows(cues, listOf(b, c))
        assertEquals(4, rows.size)

        // 三份都一樣：合成一行，不算有差異
        assertEquals(listOf(CompareGroup(listOf(0, 1, 2), CompareGroup.Kind.TEXT, "早安")), rows[0].groups)
        assertFalse(rows[0].differs)
        // A、C 一樣，B 不一樣：兩行，A 那一行在上面
        assertEquals(
            listOf(CompareGroup(listOf(0, 2), CompareGroup.Kind.TEXT, "走吧"), CompareGroup(listOf(1), CompareGroup.Kind.TEXT, "我們走")),
            rows[1].groups,
        )
        assertTrue(rows[1].differs)
        // 只有一份翻出來：其他是「沒翻成功」，不算「翻得不一樣」
        assertEquals(
            listOf(CompareGroup(listOf(0, 2), CompareGroup.Kind.FAILED), CompareGroup(listOf(1), CompareGroup.Kind.TEXT, "不行")),
            rows[2].groups,
        )
        assertFalse(rows[2].differs)
        assertEquals(listOf(CompareGroup(listOf(0, 1, 2), CompareGroup.Kind.MISSING)), rows[3].groups)
        assertEquals(1, rows.count { it.differs })

        // 只有現在這一份
        assertEquals(listOf(CompareGroup(listOf(0), CompareGroup.Kind.TEXT, "早安")), compareRows(cues.take(1), emptyList())[0].groups)
    }

    @Test
    fun compareRowsOfAMixSayWhichVersionEachLineUses() {
        val cues = listOf(
            SubtitleCue(1, 0, 1000, "おはよう", translation = "早安"),
            SubtitleCue(2, 1000, 2000, "行こう", translation = "我們走"),
            SubtitleCue(3, 2000, 3000, "だめだ", translation = "不可以"),
            SubtitleCue(4, 3000, 4000, "待って"),
        )
        val a = mapOf(
            1 to TranslatedLine(1, "おはよう", "早安"), 2 to TranslatedLine(2, "行こう", "走吧"),
            3 to TranslatedLine(3, "だめだ", "不行"), 4 to TranslatedLine(4, "待って", "等等"),
        )
        val b = mapOf(
            1 to TranslatedLine(1, "おはよう", "早安"), 2 to TranslatedLine(2, "行こう", "我們走"),
            3 to TranslatedLine(3, "だめだ", "不行"), 4 to TranslatedLine(4, "待って", "等一下"),
        )
        val rows = compareRows(cues, listOf(a, b), mixed = true, by = mapOf(3 to "雲端・gpt-x"))
        // 自己挑的那一份不佔字母：第一份就是 A（0）。用的那一行一定在最上面
        assertEquals(listOf(CompareGroup(listOf(0, 1), CompareGroup.Kind.TEXT, "早安")), rows[0].groups)
        assertEquals(
            listOf(CompareGroup(listOf(1), CompareGroup.Kind.TEXT, "我們走"), CompareGroup(listOf(0), CompareGroup.Kind.TEXT, "走吧")),
            rows[1].groups,
        )
        // 另外請別的模型翻的：自己一行，沒有字母
        assertEquals(
            listOf(CompareGroup(emptyList(), CompareGroup.Kind.TEXT, "不可以"), CompareGroup(listOf(0, 1), CompareGroup.Kind.TEXT, "不行")),
            rows[2].groups,
        )
        assertEquals("雲端・gpt-x", rows[2].by)
        // 等著重翻的
        assertEquals(CompareGroup(emptyList(), CompareGroup.Kind.MISSING), rows[3].groups[0])
        assertTrue(rows.all { it.used == 0 })
        assertEquals(listOf(false, true, true, true), rows.map { it.differs })

        val j = job(VideoJobPhase.DONE) {
            it.copy(
                translatorName = VideoJob.MIX_NAME, mixBase = "Sakura 14B・NPU",
                versions = listOf(TranslationVersion(1, "Hy-MT3 1.8B・CPU"), TranslationVersion(2, "Sakura 14B・NPU")),
            )
        }
        val v = compareVersions(j)
        assertEquals(listOf("A", "B"), v.map { it.letter })
        assertEquals(listOf(2, 1), v.map { it.versionId })
    }

    @Test
    fun everyVersionSaysHowLongItTook() {
        assertEquals("翻譯花了 12 分 5 秒・每句 0.7 秒", versionTime(725_000, 1005, 900_000))
        assertEquals("翻譯花了 1 小時 35 分・每句 5.7 秒", versionTime(5_700_000 + 28_500, 1005, 0))
        assertEquals("每句十秒以上不用小數", "翻譯花了 5 分 0 秒・每句 15 秒", versionTime(300_000, 20, 0))
        assertEquals("舊的存檔只有整個過程的時間", "花了 1 小時 35 分", versionTime(0, 0, 5_700_000))
        assertNull(versionTime(0, 0, 0))

        val j = job(VideoJobPhase.DONE) {
            it.copy(
                totalCues = 1005, translatedCues = 1005, failedCues = 0, elapsedMs = 900_000,
                translatorName = "GalTransl v4 4B・NPU", stats = it.stats.translated(1005, 725_000),
                versions = listOf(
                    TranslationVersion(1, "Sakura 14B・NPU", lines = 1005, elapsedMs = 5_700_000),
                    TranslationVersion(2, VideoJob.MIX_NAME, lines = 1005, mixBase = "Sakura 14B・NPU"),
                ),
            )
        }
        val v = compareVersions(j)
        assertEquals("使用中的那一份也看得到花多久", "翻了 1005／1005 句・翻譯花了 12 分 5 秒・每句 0.7 秒", versionInfo(j, v[0]))
        assertEquals("翻了 1005 句・以 Sakura 14B・NPU 為底", versionInfo(j, v[1]))
        assertEquals("翻了 1005 句・花了 1 小時 35 分", versionInfo(j, v[2]))
    }

    private fun tempDir(): File = Files.createTempDirectory("video-page").toFile().apply { deleteOnExit() }
}
