package tw.jptranslator

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.PauseReason
import tw.jptranslator.engine.video.PreviewLine
import tw.jptranslator.engine.video.RecognizedSegment
import tw.jptranslator.engine.video.SavedSubtitle
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.SubtitleKind
import tw.jptranslator.engine.video.TranslatedLine
import tw.jptranslator.engine.video.TranslationVersion
import tw.jptranslator.engine.video.VideoFailure
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.VideoStats
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.subtitles.ExportContent
import tw.jptranslator.ui.subtitles.FileExportContent
import tw.jptranslator.ui.subtitles.RecordContent
import tw.jptranslator.ui.subtitles.ToolHelpContent
import tw.jptranslator.ui.subtitles.RetranslateContent
import tw.jptranslator.ui.subtitles.VideoCompareView
import tw.jptranslator.ui.subtitles.VideoHelpContent
import tw.jptranslator.ui.subtitles.VideoJobCard
import tw.jptranslator.ui.subtitles.VideoOptionsContent
import tw.jptranslator.ui.subtitles.VideoOptionsState
import tw.jptranslator.ui.subtitles.VideoTranscriptView
import tw.jptranslator.ui.subtitles.compareRows
import tw.jptranslator.ui.subtitles.compareVersions

/** S6 更多、S7 影片轉字幕。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualVideoTest(dark: Boolean) : VisualBase(dark) {

    private val store get() = VideoSubtitleBus.store

    // ── 假的工作 ─────────────────────────────────────────────────

    private val preview = listOf(
        PreviewLine(754_000, "こちらが名物のだし巻き卵です。", "這是招牌的高湯蛋捲。"),
        PreviewLine(758_500, "ふわふわで、出汁の香りがすごい。", "口感鬆軟，高湯的香氣很濃。"),
        PreviewLine(763_000, "朝からこんな贅沢していいんでしょうか。", ""),
    )

    /** 處理到一半的一部影片（辨識和翻譯同時進行）。模型名稱都有填：簡易模式的畫面不能把它們畫出來。 */
    private fun working(phase: VideoJobPhase = VideoJobPhase.RECOGNIZING) = VideoJob(
        id = "v", uri = "content://x/2", displayName = "旅番組_京都の朝ごはん.mkv", phase = phase,
        durationMs = 47 * 60_000L, recognitionProgress = 0.45f, translationProgress = 0.43f, recognizedCount = 262, totalCues = 266,
        translatedCues = 254, elapsedMs = 11 * 60_000L, etaMs = 8 * 60_000L,
        asrModelName = "Haas-ja v1.5", asrDevice = "CPU", translatorName = "Hy-MT3 1.8B（翻譯專用）・CPU", translatingTogether = true,
        heatLevel = HeatLevel.COOL, batteryC = 36.4f, batteryPercent = 78, charging = false, maxBatteryC = 37.2f,
        preview = preview, createdAt = 3,
        stats = VideoStats(audioMs = 21 * 60_000L, recognizeMs = 10 * 60_000L, lines = 254, translateMs = 6 * 60_000L),
        log = listOf("12:01:03 開始辨識（Haas-ja v1.5・CPU）", "12:01:05 開始翻譯（Hy-MT3 1.8B・CPU）", "12:09:40 電池 39.6°C，放慢"),
    )

    private fun done() = VideoJob(
        id = "a", uri = "content://x/1", displayName = "孤独のグルメ 第3話.mp4", phase = VideoJobPhase.DONE,
        durationMs = 24 * 60_000L, recognitionProgress = 1f, translationProgress = 1f, recognizedCount = 312, totalCues = 318,
        translatedCues = 316, failedCues = 2, elapsedMs = 9 * 60_000L, maxBatteryC = 40.8f, restMs = 95_000,
        asrModelName = "Haas-ja v1.5", translatorName = "Hy-MT3 1.8B（翻譯專用）・CPU",
        outputs = listOf(SavedSubtitle(SubtitleKind.ZH, "孤独のグルメ 第3話.srt", "/x", "content://y", "內部儲存空間/Movies/孤独のグルメ 第3話.srt", true)),
        stats = VideoStats(slowCount = 2, slowMs = 95_000, audioMs = 24 * 60_000L, recognizeMs = 5 * 60_000L, lines = 318, translateMs = 4 * 60_000L),
        createdAt = 1, finishedAt = 2,
    )

    private fun queued(id: String = "c", name: String = "NHKニュース 12月10日.mp4") =
        VideoJob(id = id, uri = "content://x/$id", displayName = name, phase = VideoJobPhase.QUEUED, durationMs = 15 * 60_000L, createdAt = 4)

    private fun hot() = working(VideoJobPhase.TRANSLATING).copy(
        heatLevel = HeatLevel.HOT, batteryC = 42.1f, maxBatteryC = 42.6f, restMs = 180_000, recognitionProgress = 1f, translationProgress = 0.6f,
        stats = VideoStats(slowCount = 3, slowMs = 180_000, audioMs = 47 * 60_000L, recognizeMs = 14 * 60_000L, lines = 160, translateMs = 5 * 60_000L),
    )

    private fun paused(reason: PauseReason) = working(VideoJobPhase.PAUSED).copy(
        pauseReason = reason, etaMs = null, heatLevel = null, batteryPercent = 12,
        error = if (reason == PauseReason.BATTERY) "電量剩 12%，先停下來了。充電後按「繼續」會從停下的地方接著做" else null,
    )

    private val failMessage = "翻譯到一半停下來了：翻譯模型沒有回應"

    private fun failed() = working(VideoJobPhase.FAILED).copy(
        error = failMessage, failure = VideoFailure(VideoJobPhase.TRANSLATING, cue = 132), etaMs = null, heatLevel = null,
    )

    private fun withJobs(vararg jobs: VideoJob, running: Boolean = false, block: () -> Unit) {
        jobs.forEach { store.add(it) }
        VideoSubtitleBus._running.value = running
        block()
    }

    // ── S6 更多 ──────────────────────────────────────────────────

    @Test
    fun more() {
        standardModels()
        app("S6-more", "more")
    }

    /** 什麼都還沒下載：「下載內容」那一列寫還缺什麼。 */
    @Test
    fun moreNothingDownloaded() = app("S6-more-nomodel", "more")

    /** 影片處理中：「影片轉字幕」那一列寫進度，底部「更多」有紅點。 */
    @Test
    fun moreVideoRunning() {
        standardModels()
        withJobs(working(), queued(), running = true) { app("S6-more-video-running", "more") }
    }

    /**
     * NPU 的提醒卡。測試環境判斷不出這支手機可能支援 NPU（`App.graph.npuMaybe` 是 false），
     * 整頁畫不出這張卡，所以照 MoreScreen 裡的參數直接畫這一張。
     */
    @Test
    fun moreNpuNudge() {
        g.settings.update { it.copy(localTranslations = 20, npuCheck = NpuCheckState.NONE) }
        shot("S6-more-npu-nudge") {
            Column(Modifier.padding(16.dp)) {
                Banner(
                    "這支手機可能支援 NPU 加速，做一次 3 分鐘的檢測就知道。",
                    title = "翻譯可以更快", icon = Icons.Outlined.Memory, actionLabel = "檢測", onAction = {}, onDismiss = {},
                )
            }
        }
    }

    // ── S7 影片轉字幕：清單 ──────────────────────────────────────

    @Test
    fun videoEmpty() {
        standardModels()
        app("S7-video-empty", "video")
    }

    /** 還沒下載模型。 */
    @Test
    fun videoNoModel() = app("S7-video-nomodel", "video")

    /** 處理中：步驟條＋時間軸＋溫度、電量。後面還有一部在排隊、一部做完了。 */
    @Test
    fun videoProcessing() {
        standardModels()
        withJobs(done(), working(), queued(), running = true) { app("S7-video-processing", "video") }
    }

    @Test
    fun videoProcessingPro() {
        standardModels()
        pro()
        withJobs(working(), queued(), running = true) { app("S7-video-processing-pro", "video") }
    }

    @Test
    fun videoPaused() {
        standardModels()
        withJobs(paused(PauseReason.USER)) { app("S7-video-paused", "video") }
    }

    @Test
    fun videoDoneAndQueued() {
        standardModels()
        withJobs(done(), queued(), queued("d", "とても長い名前の動画ファイル_2026年12月の旅行記録_その1_最終版.mp4")) { app("S7-video-done-queued", "video") }
    }

    // ── S7 一張卡片的各種狀態（直接畫卡片：簡易和專業各一張）──────

    private fun card(name: String, job: VideoJob, npuHint: Boolean = false, expanded: Boolean = true) = shot(name) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            VideoJobCard(job, npuHint = npuHint, expanded = expanded)
        }
    }

    @Test
    fun cardProcessing() = card("S7-card-processing", working())

    @Test
    fun cardProcessingCollapsed() = card("S7-card-processing-collapsed", hot(), expanded = false)

    /** 過熱放慢，而且這支手機可以試 NPU：多一行「去檢測」。 */
    @Test
    fun cardHot() = card("S7-card-hot", hot(), npuHint = true)

    /** 太熱，整個停下來降溫。 */
    @Test
    fun cardCooling() = card("S7-card-cooling", hot().copy(heatLevel = HeatLevel.STOP, batteryC = 45.3f, charging = true))

    @Test
    fun cardPausedBattery() = card("S7-card-paused-battery", paused(PauseReason.BATTERY))

    @Test
    fun cardPausedRestart() = card("S7-card-paused-restart", paused(PauseReason.RESTART))

    @Test
    fun cardDone() = card("S7-card-done", done())

    private fun logFailure() {
        AppLog.e("影片", "翻譯第 132 句失敗", IllegalStateException("llama_decode 逾時（30000 ms）"), user = failMessage, where = "影片轉字幕")
    }

    @Test
    fun cardFailed() {
        logFailure()
        card("S7-card-failed", failed())
    }

    @Test
    fun cardCancelled() = card("S7-card-cancelled", working(VideoJobPhase.CANCELLED).copy(error = "已取消。辨識好的 262 句還留著。", heatLevel = null))

    @Test
    fun cardQueued() = shot("S7-card-queued") {
        Column(Modifier.padding(16.dp)) {
            VideoJobCard(queued(), queuePosition = 2)
        }
    }

    @Test
    fun cardProcessingPro() {
        pro()
        card("S7-card-processing-pro", working())
    }

    /** 專業模式＋除錯資訊：卡片最下面多「詳細」。 */
    @Test
    fun cardHotPro() {
        pro()
        card("S7-card-hot-pro", hot(), npuHint = true)
    }

    private val versions = listOf(TranslationVersion(1, "Hy-MT3 7B（翻譯專用・高品質）・CPU", "hy-mt3-7b", lines = 318, failed = 0, elapsedMs = 14 * 60_000L))

    @Test
    fun cardDonePro() {
        pro()
        card("S7-card-done-pro", done().copy(versions = versions, translatorName = "GalTransl v4 4B（漫畫、遊戲・只會日翻中）・CPU"))
    }

    @Test
    fun cardFailedPro() {
        pro()
        logFailure()
        card("S7-card-failed-pro", failed())
    }

    // ── S7 逐句內容、對照、匯出 ──────────────────────────────────

    private val sentences = listOf(
        "今日は京都の嵐山に来ています" to "今天來到京都的嵐山", "すごい人ですね" to "人真多呢", "平日なのに" to "明明是平日",
        "まずは竹林の小径を歩いてみましょう" to "首先去竹林小徑走走吧", "こちらが名物のだし巻き卵です。" to "這是招牌的高湯蛋捲。",
        "ふわふわで、出汁の香りがすごい。" to "口感鬆軟，高湯的香氣很濃。",
    )

    /** 30 句：前 26 句翻好了、第 27 句沒翻成、後面還沒翻。 */
    private fun cues(translated: Int = 26) = List(30) { i ->
        val (ja, zh) = sentences[i % sentences.size]
        SubtitleCue(i + 1, i * 4000L, i * 4000L + 3000, ja, translation = if (i < translated) zh else "", failed = i == translated)
    }

    @Test
    fun transcript() = shot("S7-transcript") { VideoTranscriptView(working(), cues()) }

    /** 做完了的：下面是匯出。 */
    @Test
    fun transcriptDone() = shot("S7-transcript-done") { VideoTranscriptView(done(), cues(30)) }

    @Test
    fun transcriptPro() {
        pro()
        shot("S7-transcript-pro") { VideoTranscriptView(done().copy(versions = versions), cues(30)) }
    }

    private fun compared(): Triple<VideoJob, List<SubtitleCue>, List<Map<Int, TranslatedLine>>> {
        val job = done().copy(
            translatorName = "GalTransl v4 4B（漫畫、遊戲・只會日翻中）・CPU",
            stats = VideoStats(lines = 30, translateMs = 21_000),
            versions = versions + TranslationVersion(2, "Hy-MT3 1.8B（翻譯專用）・CPU", "hy-mt3-1.8b", lines = 318, failed = 2, elapsedMs = 4 * 60_000L),
        )
        val all = cues(30)
        val older = listOf(
            all.associate { it.index to TranslatedLine(it.index, it.source, if (it.index % 3 == 0) it.translation else it.translation + "呢") },
            all.associate { it.index to TranslatedLine(it.index, it.source, if (it.index % 2 == 0) it.translation else "（直譯）" + it.translation, ok = it.index != 5) },
        )
        return Triple(job, all, older)
    }

    /** 專業模式：好幾份譯文對照。 */
    @Test
    fun compare() {
        pro()
        val (job, all, older) = compared()
        shot("S7-compare") { VideoCompareView(job, compareVersions(job), compareRows(all, older)) }
    }

    /** 選了兩句：底下出現「換成別份／請別的模型翻」。 */
    @Test
    fun compareSelected() {
        pro()
        val (job, all, older) = compared()
        shot("S7-compare-selected") { VideoCompareView(job, compareVersions(job), compareRows(all, older), selected = setOf(1, 2)) }
    }

    /** 自己挑的那一份：每一句打勾的是用的那一份；有一句是另外請別的模型翻的，有一句等著重翻。 */
    @Test
    fun compareMix() {
        pro()
        val base = "GalTransl v4 4B（漫畫、遊戲・只會日翻中）・CPU"
        val job = done().copy(
            translatorName = VideoJob.MIX_NAME, mixBase = base,
            versions = versions + TranslationVersion(2, base, "galtransl-v4-4b", lines = 30, translateMs = 21_000, timedLines = 30),
        )
        val all = cues(30)
        val mine = all.map {
            when (it.index) {
                2 -> it.copy(translation = it.translation + "呢")
                3 -> it.copy(translation = "明明今天是平日啊")
                4 -> it.copy(translation = "")
                else -> it
            }
        }
        val older = listOf(
            all.associate { it.index to TranslatedLine(it.index, it.source, it.translation) },
            all.associate { it.index to TranslatedLine(it.index, it.source, if (it.index % 3 == 0) it.translation else it.translation + "呢") },
        )
        shot("S7-compare-mix") {
            VideoCompareView(
                job, compareVersions(job), compareRows(mine, older, mixed = true, by = mapOf(3 to "雲端・gpt-x")),
                onlyDiff = false, changed = 2,
            )
        }
    }

    /** 對照頁選了幾句之後的「請別的模型翻」。 */
    @Test
    fun redoSheet() {
        pro()
        val job = done().copy(versions = versions)
        sheet("S7-sheet-redo") { RetranslateContent(job, lines = setOf(3, 4, 8)) {} }
    }

    /** 把逐句內容存進工作檔，匯出面板才讀得到。 */
    private fun stored(job: VideoJob): VideoJob {
        store.add(job)
        repeat(30) { i ->
            val (ja, zh) = sentences[i % sentences.size]
            store.appendSegment(job.id, RecognizedSegment(i * 4000L, i * 4000L + 3000, ja))
            store.appendTranslation(job.id, TranslatedLine(i + 1, ja, zh))
        }
        return store.get(job.id)!!
    }

    @Test
    fun export() {
        val job = stored(done())
        sheet("S7-sheet-export", before = ::settle) { ExportContent(job) }
    }

    /** 專業模式的匯出：好幾份譯文可以選，用模型名稱。 */
    @Test
    fun exportPro() {
        pro()
        val job = stored(
            done().copy(
                options = done().options.copy(outputMode = SrtMode.SOURCE_FIRST), versions = versions,
                translatorName = "GalTransl v4 4B（漫畫、遊戲・只會日翻中）・CPU",
                outputs = listOf(
                    SavedSubtitle(SubtitleKind.BILINGUAL, "孤独のグルメ 第3話.srt", "/x", "content://y", "內部儲存空間/Movies/a.srt", true, "日文＋GalTransl v4 4B"),
                    SavedSubtitle(SubtitleKind.ZH, "孤独のグルメ 第3話.Hy-MT3 7B.srt", "/x", "content://z", "內部儲存空間/Movies/b.srt", true, "Hy-MT3 7B", extra = true),
                ),
            ),
        )
        sheet("S7-sheet-export-pro", before = ::settle) { ExportContent(job) }
    }

    /** 專業模式：換模型重翻。 */
    @Test
    fun retranslate() {
        fakeModels("hy-mt3-1.8b", "hy-mt3-7b", "galtransl-v4-4b", "sensevoice", "haas-ja-v1.5")
        pro()
        val job = stored(done())
        sheet("S7-sheet-retranslate") { RetranslateContent(job) {} }
    }

    /** 選好影片之後的選項。 */
    @Test
    fun options() {
        standardModels()
        sheet("S7-sheet-options") { VideoOptionsContent(VideoOptionsState(), pending = 2) }
    }

    @Test
    fun optionsPro() {
        standardModels()
        pro()
        sheet("S7-sheet-options-pro") { VideoOptionsContent(VideoOptionsState(SrtMode.BILINGUAL, null, fast = true), pending = 1) }
    }

    @Test
    fun help() = sheet("S7-sheet-help") { VideoHelpContent() }

    @Test
    fun helpOpen() = sheet("S7-sheet-help-open") { VideoHelpContent(expanded = setOf(0)) }

    // ── S15 字幕檔翻譯、錄音轉逐字稿、文件翻譯 ────────────────────

    private fun novel(phase: VideoJobPhase = VideoJobPhase.TRANSLATING) = VideoJob(
        id = "n", uri = "content://x/9", displayName = "吾輩は猫である.epub", kind = JobKind.DOCUMENT, phase = phase,
        recognitionProgress = 1f, translationProgress = 0.37f, recognizedCount = 4210, totalCues = 4210, translatedCues = 1558,
        elapsedMs = 31 * 60_000L, etaMs = 52 * 60_000L, translatorName = "Hy-MT3 1.8B（翻譯專用）・CPU",
        heatLevel = HeatLevel.COOL, batteryC = 37.1f, batteryPercent = 64, charging = true, createdAt = 5,
        preview = listOf(PreviewLine(1557, "吾輩は猫である。名前はまだ無い。", "我是貓。還沒有名字。")),
    )

    private fun report() = VideoJob(
        id = "r", uri = "content://x/8", displayName = "取扱説明書.pdf", kind = JobKind.DOCUMENT, phase = VideoJobPhase.DONE,
        recognitionProgress = 1f, translationProgress = 1f, recognizedCount = 380, totalCues = 380, translatedCues = 380,
        elapsedMs = 6 * 60_000L, translatorName = "Hy-MT3 1.8B（翻譯專用）・CPU", createdAt = 4, finishedAt = 6,
        options = VideoJobOptions(outputMode = SrtMode.ZH_ONLY),
        outputs = listOf(SavedSubtitle(SubtitleKind.ZH, "取扱説明書.zh-TW.docx", "/x", "content://y", "內部儲存空間/Download/翻譯飯糰/取扱説明書.zh-TW.docx", true, label = "只有譯文・Word")),
    )

    private fun subs() = VideoJob(
        id = "s", uri = "content://x/7", displayName = "孤独のグルメ 第4話.ja.srt", kind = JobKind.SUBTITLE, phase = VideoJobPhase.DONE,
        durationMs = 24 * 60_000L, recognitionProgress = 1f, translationProgress = 1f, recognizedCount = 331, totalCues = 331, translatedCues = 331,
        elapsedMs = 3 * 60_000L, translatorName = "Hy-MT3 1.8B（翻譯專用）・CPU", createdAt = 4, finishedAt = 6,
        outputs = listOf(SavedSubtitle(SubtitleKind.ZH, "孤独のグルメ 第4話.zh-TW.srt", "/x", "content://y", "內部儲存空間/Movies/孤独のグルメ 第4話.zh-TW.srt", true)),
    )

    private fun memo() = VideoJob(
        id = "m", uri = "content://x/6", displayName = "錄音 2026-12-28 14.05.11.m4a", kind = JobKind.RECORDING, phase = VideoJobPhase.DONE,
        durationMs = 18 * 60_000L, recognitionProgress = 1f, translationProgress = 1f, recognizedCount = 142, totalCues = 142, translatedCues = 142,
        elapsedMs = 5 * 60_000L, asrModelName = "Haas-ja v1.5", translatorName = "Hy-MT3 1.8B（翻譯專用）・CPU", createdAt = 4, finishedAt = 6,
        options = VideoJobOptions(outputMode = SrtMode.SOURCE_FIRST),
        outputs = listOf(SavedSubtitle(SubtitleKind.BILINGUAL, "錄音 2026-12-28 14.05.11.逐字稿.txt", "/x", "content://y", "內部儲存空間/Download/翻譯飯糰/錄音 2026-12-28 14.05.11.逐字稿.txt", true, label = "逐字稿・原文和譯文")),
    )

    @Test
    fun toolsInMore() {
        standardModels()
        withJobs(done(), novel(), subs(), running = true) { app("S15-more-tools", "more") }
    }

    @Test
    fun subtitleFilesEmpty() {
        standardModels()
        app("S15-subtitle-empty", "tool-subtitle")
    }

    @Test
    fun subtitleFilesDone() {
        standardModels()
        withJobs(subs()) { app("S15-subtitle-done", "tool-subtitle") }
    }

    @Test
    fun recordingsEmpty() {
        standardModels()
        app("S15-recording-empty", "tool-recording")
    }

    @Test
    fun recordingsDone() {
        standardModels()
        withJobs(memo()) { app("S15-recording-done", "tool-recording") }
    }

    @Test
    fun documentsEmpty() {
        standardModels()
        app("S15-document-empty", "tool-document")
    }

    @Test
    fun documentsWorking() {
        standardModels()
        withJobs(report(), novel(), running = true) { app("S15-document-working", "tool-document") }
    }

    /** 別的工具正在跑：這一頁說明要排隊。 */
    @Test
    fun documentsWhileVideoRuns() {
        standardModels()
        withJobs(working(), running = true) { app("S15-document-other-running", "tool-document") }
    }

    @Test
    fun documentCard() = card("S15-card-document", novel())

    @Test
    fun documentTranscript() = shot("S15-document-transcript") {
        val lines = listOf(
            "吾輩は猫である。名前はまだ無い。" to "我是貓。還沒有名字。",
            "どこで生れたかとんと見当がつかぬ。" to "完全不知道自己是在哪裡出生的。",
            "何でも薄暗いじめじめした所でニャーニャー泣いていた事だけは記憶している。" to "只記得在一個昏暗潮濕的地方喵喵地哭著。",
            "吾輩はここで始めて人間というものを見た。" to "",
        )
        VideoTranscriptView(novel(), lines.mapIndexed { i, (a, b) -> SubtitleCue(i + 1, i.toLong(), i.toLong(), a, translation = b, lang = "ja", block = i) })
    }

    @Test
    fun documentExport() = sheet("S15-sheet-export-document") { FileExportContent(report()) }

    @Test
    fun recordingExport() = sheet("S15-sheet-export-recording") { FileExportContent(memo()) }

    @Test
    fun recordSheet() = sheet("S15-sheet-record") { RecordContent(active = true, seconds = 83, level = 0.42f) }

    @Test
    fun documentOptions() = sheet("S15-sheet-options-document") {
        VideoOptionsContent(VideoOptionsState(mode = SrtMode.ZH_ONLY), kind = JobKind.DOCUMENT)
    }

    @Test
    fun documentHelp() = sheet("S15-sheet-help-document") { ToolHelpContent(JobKind.DOCUMENT) }

    @Test
    fun recordingHelp() = sheet("S15-sheet-help-recording") { ToolHelpContent(JobKind.RECORDING) }

    @Test
    fun subtitleHelp() = sheet("S15-sheet-help-subtitle") { ToolHelpContent(JobKind.SUBTITLE) }

    // ── S7 處理影片時，其他頁面 ──────────────────────────────────

    /** 其他功能頁換成「正在處理影片」。 */
    @Test
    fun busyTab() {
        standardModels()
        withJobs(working(), running = true) { app("S7-busy-translate-tab", "translate") }
    }

    @Test
    fun busyCameraTab() {
        standardModels()
        withJobs(working(VideoJobPhase.TRANSLATING), running = true) { app("S7-busy-camera-tab", "camera") }
    }

    /** 會影響影片的頁面（下載內容…）先鎖起來。 */
    @Test
    fun busyLockedPage() {
        standardModels()
        withJobs(working(), running = true) { app("S7-busy-downloads-page", "models") }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun params() = bothThemes()
    }
}
