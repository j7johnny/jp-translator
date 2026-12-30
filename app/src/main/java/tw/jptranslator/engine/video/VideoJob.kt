package tw.jptranslator.engine.video

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.llm.LlmDevice
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 一個影片轉字幕工作進行到哪裡。 */
@Serializable
enum class VideoJobPhase(val label: String) {
    /** 排隊中，還沒輪到 */
    QUEUED("排隊中"),
    /** 第一階段：解出聲音、切句、語音辨識（翻譯能放 NPU 時同時翻已經辨識好的） */
    RECOGNIZING("辨識語音"),
    /** 第二階段：把還沒翻的翻完 */
    TRANSLATING("翻譯"),
    /** 寫出字幕檔 */
    SAVING("儲存字幕"),
    DONE("完成"),
    FAILED("失敗"),
    /** 使用者按了暫停：進度都有存檔，按「繼續」接著做 */
    PAUSED("已暫停"),
    CANCELLED("已取消");

    /** 還在排隊或處理中（可以取消）。 */
    val active: Boolean get() = this == QUEUED || running

    /** 正在處理（不含排隊）。 */
    val running: Boolean get() = this == RECOGNIZING || this == TRANSLATING || this == SAVING
}

/**
 * 這個工作的來源是什麼。流程都是同一條（排隊、翻譯、放慢降溫、多份譯文對照），差在一開始的內容怎麼來、最後存成什麼：
 * 影片和錄音要先辨識語音；字幕檔和文件直接把檔案裡的字讀進來。
 */
@Serializable
enum class JobKind(
    /** 不用語音辨識：內容是從檔案讀進來的 */
    val imported: Boolean,
) {
    /** 影片 → 字幕檔 */
    VIDEO(false),
    /** 現成的字幕檔（.srt…）→ 翻好的字幕檔 */
    SUBTITLE(true),
    /** 錄音 → 逐字稿（文字檔） */
    RECORDING(false),
    /** 文件（txt、epub、Word、PDF）→ 翻好的文件 */
    DOCUMENT(true),
}

/** 每個工作各自的選項。 */
@Serializable
data class VideoJobOptions(
    /** 影片裡講的語言；null = 自動判斷中日文（需要能辨識兩種語言的語音模型），日文的部分翻成中文 */
    val sourceLang: Lang? = Lang.JA,
    val outputMode: SrtMode = SrtMode.ZH_ONLY,
    /**
     * 這個工作要用的語音辨識模型（模型清單的 id，必須已下載）；
     * null = 跟平常一樣用設定裡選的模型。指定後只影響這個工作，不會改到設定。
     */
    val asrModelId: String? = null,
    /** 這個工作要用的翻譯模型（模型清單的 id）；null = 跟平常一樣用設定裡選的。只影響這個工作。 */
    val llmModelId: String? = null,
    /** 指定了 [llmModelId] 時在哪裡算；null = 照建議 */
    val llmDevice: LlmDevice? = null,
    /** 這個工作指定用雲端服務翻（[llmModelId] 是 null），不看設定的翻譯模式 */
    val llmCloud: Boolean = false,
    /** 文件：存成哪一種格式（DocFormat 的名稱）；null = 這種來源預設的（多半和原檔一樣） */
    val docTarget: String? = null,
) {
    /** 要翻的語言和翻成的語言：中文影片翻成日文，其他（日文、自動判斷）翻成中文。 */
    val from: Lang get() = sourceLang ?: Lang.JA
    val to: Lang get() = from.other
}

/** 換模型重翻之前的那一份譯文（檔案是 translations-<id>.jsonl），可以拿來對照或換回來。 */
@Serializable
data class TranslationVersion(
    val id: Int,
    /** 用什麼翻的，例如「Hy-MT3 7B・CPU」 */
    val name: String,
    val llmModelId: String? = null,
    val llmDevice: LlmDevice? = null,
    /** 翻了幾句（含失敗的）、失敗幾句 */
    val lines: Int = 0,
    val failed: Int = 0,
    val elapsedMs: Long = 0,
    val restMs: Long = 0,
    val maxBatteryC: Float? = null,
    /** 花在翻譯本身的時間（不含辨識、降溫休息）和這段時間翻了幾句；舊的存檔沒有記是 0 */
    val translateMs: Long = 0,
    val timedLines: Int = 0,
    /** 這一份是自己一句一句挑的：原本是以哪一份為底（見 [VideoJob.mixBase]） */
    val mixBase: String? = null,
)

/** 即時預覽的一行。 */
@Serializable
data class PreviewLine(
    val startMs: Long,
    val source: String,
    /** 還在辨識階段、或這句還沒翻時是空的 */
    val translation: String = "",
)

/** 存好的一個字幕檔。 */
@Serializable
data class SavedSubtitle(
    val kind: SubtitleKind,
    val fileName: String,
    /** App 私有空間裡的那一份（一定有；刪除工作時一起刪） */
    val privatePath: String,
    /** 匯出到共用儲存空間的那一份的 content Uri；匯出失敗時是 null */
    val exportedUri: String? = null,
    /** 給使用者看的位置，例如「內部儲存空間/Movies/第1話.srt」 */
    val exportedPath: String? = null,
    /** 是不是存在影片旁邊（false = 存到下載資料夾，或使用者另存的位置） */
    val nextToVideo: Boolean = false,
    /** 裡面是什麼，例如「日文＋Sakura 14B」 */
    val label: String = "",
    /** 使用者另外多存的（重翻、換輸出方式時不會被取代） */
    val extra: Boolean = false,
)

/**
 * 一個「影片 → 字幕檔」工作的完整狀態。畫面直接顯示這個物件就好，不需要再讀別的東西。
 */
@Serializable
data class VideoJob(
    val id: String,
    /** 影片的 content Uri（字串） */
    val uri: String,
    /** 影片檔名 */
    val displayName: String,
    val options: VideoJobOptions = VideoJobOptions(),
    val phase: VideoJobPhase = VideoJobPhase.QUEUED,
    /** 影片長度；還沒讀到或檔案沒有記載時是 0（這時辨識進度無法估計） */
    val durationMs: Long = 0,
    /** 辨識階段的進度 0～1 */
    val recognitionProgress: Float = 0f,
    /** 翻譯階段的進度 0～1 */
    val translationProgress: Float = 0f,
    /** 已辨識出幾段話 */
    val recognizedCount: Int = 0,
    /** 斷句後一共幾句字幕（還在辨識時是到目前為止的句數） */
    val totalCues: Int = 0,
    /** 已處理（翻譯或確定翻不出來）幾句 */
    val translatedCues: Int = 0,
    /** 其中翻譯失敗、用原文頂替的有幾句 */
    val failedCues: Int = 0,
    /** 實際花在處理上的時間（中斷後繼續會累加） */
    val elapsedMs: Long = 0,
    /** 粗估還要多久；無法估計時是 null */
    val etaMs: Long? = null,
    /** 最近幾句的即時預覽（舊 → 新） */
    val preview: List<PreviewLine> = emptyList(),
    /** 存好的字幕檔 */
    val outputs: List<SavedSubtitle> = emptyList(),
    /** 失敗或取消的原因 */
    val error: String? = null,
    /** 不影響結果的提醒，例如「無法存在影片旁邊，已改存到下載資料夾」 */
    val note: String? = null,
    /** 為了降溫休息了多久（算在 [elapsedMs] 裡） */
    val restMs: Long = 0,
    /** 處理時電池最高幾度；讀不到是 null */
    val maxBatteryC: Float? = null,
    /** 現在的溫度狀況，例如「電池 40.2°C・有點熱，放慢速度」；正常時是 null */
    val heat: String? = null,
    /** 這次用的語音辨識模型（顯示用） */
    val asrModelName: String? = null,
    /** 實際用什麼翻譯、在哪裡算，例如「Hy-MT3 1.8B・NPU」；還沒翻過是 null */
    val translatorName: String? = null,
    /** 翻譯不佔 CPU，和辨識同時進行；還不知道是 null */
    val translatingTogether: Boolean? = null,
    /** 換模型重翻之前的譯文（舊 → 新） */
    val versions: List<TranslationVersion> = emptyList(),
    /** 目前這份譯文是第幾份：重翻、換回舊的時候加一，畫面看到變了就整個重讀 */
    val edition: Int = 0,
    val createdAt: Long = 0,
    val finishedAt: Long? = null,
    // ── 2.0 加的；都有預設值，舊的存檔讀得回來 ──
    /** 影片的聲音讀得出來了（步驟的第一格「取出聲音」） */
    val audioReady: Boolean = false,
    /** 現在的溫度等級和電池溫度（溫度量表用）；還沒量到是 null。只有處理中的才有意義 */
    val heatLevel: HeatLevel? = null,
    val batteryC: Float? = null,
    /** 現在的電量（百分比）、是不是在充電（電量量表用）；還沒讀到是 null。只有處理中的才有意義 */
    val batteryPercent: Int? = null,
    val charging: Boolean? = null,
    /** 停在「已暫停」的原因 */
    val pauseReason: PauseReason? = null,
    /** 語音辨識在哪裡算（CPU／NPU／GPU／雲端）；還沒開始辨識是 null */
    val asrDevice: String? = null,
    /** 放慢和暫停的次數、辨識和翻譯的速度 */
    val stats: VideoStats = VideoStats(),
    /** 失敗的時候做到哪裡；沒失敗是 null */
    val failure: VideoFailure? = null,
    /** 這個工作自己的紀錄（開始、每個步驟、放慢、暫停、失敗），一行一件事，不含原文和譯文 */
    val log: List<String> = emptyList(),
    /**
     * 現在這份譯文是自己一句一句挑的（從別份拿、或另外請別的模型翻）：原本是以哪一份為底，例如「GalTransl v4 4B・NPU」。
     * 不是的話是 null。這時 [translatorName] 固定是 [MIX_NAME]。
     */
    val mixBase: String? = null,
    /** 來源是什麼（見 [JobKind]）；舊的存檔都是影片 */
    val kind: JobKind = JobKind.VIDEO,
) {
    /** 目前這個階段的進度 0～1。 */
    val progress: Float
        get() = when (phase) {
            VideoJobPhase.RECOGNIZING -> recognitionProgress
            VideoJobPhase.TRANSLATING -> translationProgress
            VideoJobPhase.SAVING, VideoJobPhase.DONE -> 1f
            else -> 0f
        }

    /** 整個工作的大略進度 0～1（辨識、翻譯各算一半；從檔案讀進來的只有翻譯）。 */
    val overallProgress: Float
        get() = when {
            phase == VideoJobPhase.DONE -> 1f
            kind.imported -> translationProgress
            else -> (recognitionProgress + translationProgress) / 2f
        }

    /** 可以按「繼續」：失敗、取消的工作，或完成但有幾句翻譯失敗（會只重翻那幾句）。 */
    val canResume: Boolean
        get() = phase == VideoJobPhase.FAILED || phase == VideoJobPhase.CANCELLED || phase == VideoJobPhase.PAUSED ||
            (phase == VideoJobPhase.DONE && failedCues > 0)

    /** 可以換一個翻譯模型：停著的、已經有辨識好的內容。 */
    val canRetranslate: Boolean
        get() = !phase.active && recognizedCount > 0

    companion object {
        /** 每個工作自己的紀錄最多留幾行。 */
        const val MAX_LOG = 80

        /** 自己一句一句挑的那一份叫什麼。 */
        const val MIX_NAME = "自己挑的"
    }
}

/** 辨識階段的中斷點。 */
@Serializable
data class RecognitionState(
    /** 這個時間點之前的聲音都處理完了，繼續時從這裡開始解碼 */
    val resumeMs: Long = 0,
    /** 整部影片都辨識完了 */
    val complete: Boolean = false,
    /** 上次讀到這個時間就沒有資料了（離結尾還很遠）；-1 = 沒發生過。同一個地方連續兩次就當作影片只到這裡 */
    val truncatedAtMs: Long = -1,
    /** 內容是從字幕檔、文件讀進來的：一段就是一句，不拆句、不調時間（見 [CueBuilder.build]） */
    val verbatim: Boolean = false,
)

/** 辨識階段目前的存檔內容。 */
data class RecognitionCheckpoint(
    val segments: List<RecognizedSegment>,
    val resumeMs: Long,
    val complete: Boolean,
    val truncatedAtMs: Long = -1,
    val verbatim: Boolean = false,
) {
    /** 到目前為止的字幕。 */
    fun cues(): List<SubtitleCue> = CueBuilder.build(segments, verbatim)
}

/** 一句已處理的翻譯（存檔用）。 */
@Serializable
data class TranslatedLine(
    /** 字幕序號（從 1 開始） */
    val index: Int,
    /** 當時的原文；繼續時原文對不上就重翻 */
    val source: String,
    val translation: String,
    val ok: Boolean = true,
    /** 自己挑的那一份才記：這一句是從哪一份拿的、或另外請誰翻的，例如「Sakura 14B・NPU」 */
    val by: String? = null,
)

/**
 * 工作清單與各工作的中斷點，存在 App 私有空間的 `subtitles/`：
 *
 * ```
 * subtitles/jobs.json              所有工作的狀態（重開 App 後列出來）
 * subtitles/<工作 id>/segments.jsonl      已辨識的段落，一行一段，邊辨識邊加
 * subtitles/<工作 id>/recognition.json    辨識的中斷點
 * subtitles/<工作 id>/translations.jsonl  已翻譯的句子，一行一句，邊翻邊加
 * subtitles/<工作 id>/translations-<n>.jsonl  換模型重翻之前的譯文（見 [TranslationVersion]）
 * subtitles/<工作 id>/cues.json           最後的字幕（重新匯出、換輸出方式時用）
 * subtitles/<工作 id>/out/                字幕檔（.srt）
 * ```
 *
 * 所有方法都可以從任何執行緒呼叫。[jobs] 的更新是原子的；寫 jobs.json 在自己的背景執行緒上做。
 */
class VideoJobStore(private val root: File, private val now: () -> Long = System::currentTimeMillis) {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val indexFile = File(root, "jobs.json")
    private val indexBackup = File(root, "jobs.json.bak")

    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "video-jobs-io").apply { isDaemon = true }
    }
    private val writePending = AtomicBoolean(false)

    private val _jobs = MutableStateFlow(loadIndex())

    /** 所有工作，依加入的順序（舊 → 新）。 */
    val jobs: StateFlow<List<VideoJob>> = _jobs.asStateFlow()

    fun get(id: String): VideoJob? = _jobs.value.firstOrNull { it.id == id }

    fun add(job: VideoJob) {
        requireValidId(job.id)
        _jobs.update { list -> list.filterNot { it.id == job.id } + job }
        persist()
    }

    /**
     * 原子地更新一個工作。[transform] 可能被呼叫不只一次，不能有副作用。
     * @param save 要不要馬上存檔（階段改變時用 true；一直在變的進度不用每次都存）
     * @return 更新後的工作；找不到這個 id 時是 null
     */
    fun update(id: String, save: Boolean = false, transform: (VideoJob) -> VideoJob): VideoJob? {
        var result: VideoJob? = null
        _jobs.update { list ->
            result = null
            list.map { if (it.id == id) transform(it).also { updated -> result = updated } else it }
        }
        if (save && result != null) persist()
        return result
    }

    /** 從清單拿掉並刪除它的所有檔案。 */
    fun remove(id: String) {
        requireValidId(id)
        _jobs.update { list -> list.filterNot { it.id == id } }
        dir(id).deleteRecursively()
        persist()
    }

    /** 在背景把工作清單寫到磁碟（短時間內多次呼叫只會寫一次）。 */
    fun persist() {
        if (!writePending.compareAndSet(false, true)) return
        writer.execute {
            writePending.set(false)
            runCatching { writeAtomically(indexFile, json.encodeToString(_jobs.value), backup = indexBackup) }
        }
    }

    /** 等背景的存檔做完（測試、服務結束前用）。 */
    fun flush() {
        runCatching { writer.submit {}.get() }
    }

    private fun loadIndex(): List<VideoJob> {
        root.mkdirs()
        val loaded = (if (indexFile.exists()) readIndex(indexFile) else null) ?: run {
            // 清單讀不出來（寫到一半斷電之類）：改用上一次存好的備份，壞掉的那份留著不要蓋掉
            if (indexFile.exists()) indexFile.renameTo(File(indexFile.path + ".bad"))
            readIndex(indexBackup).orEmpty()
        }
        // 行程剛啟動時不可能有工作正在跑：還停在處理中的，都是上次被中斷的
        return loaded.filter { ID.matches(it.id) }.map { job ->
            if (job.phase.active) {
                job.copy(
                    phase = VideoJobPhase.FAILED,
                    error = INTERRUPTED_MESSAGE,
                    etaMs = null,
                    heat = null,
                    failure = job.failureNow(),
                    finishedAt = job.finishedAt ?: now(),
                )
            } else {
                job
            }
        }
    }

    // ── 各工作的檔案 ─────────────────────────────────────────────

    fun dir(id: String): File {
        requireValidId(id)
        return File(root, id)
    }

    /** 放字幕檔的資料夾。 */
    fun outputDir(id: String): File = File(dir(id), "out")

    private fun segmentsFile(id: String) = File(dir(id), "segments.jsonl")
    private fun recognitionFile(id: String) = File(dir(id), "recognition.json")
    private fun translationsFile(id: String, version: Int? = null) =
        File(dir(id), if (version == null) "translations.jsonl" else "translations-$version.jsonl")
    private fun cuesFile(id: String) = File(dir(id), "cues.json")

    fun appendSegment(id: String, segment: RecognizedSegment) =
        appendLine(segmentsFile(id), json.encodeToString(segment))

    fun saveRecognitionState(id: String, state: RecognitionState) {
        dir(id).mkdirs()
        writeAtomically(recognitionFile(id), json.encodeToString(state))
    }

    fun loadRecognition(id: String): RecognitionCheckpoint {
        val state = recognitionState(id)
        val segments = readLines(segmentsFile(id)) { json.decodeFromString<RecognizedSegment>(it) }
            // 讀進來的照檔案裡的順序，不重排（文件沒有時間；穩定排序對字幕檔也沒有影響，但不排最單純）
            .let { if (state.verbatim) it else it.sortedBy { s -> s.startMs } }
        // 段落是先寫的：中斷點至少要在最後一段的結尾，否則繼續時同一段會被辨識兩次
        val resumeMs = maxOf(state.resumeMs, segments.maxOfOrNull { it.endMs } ?: 0L)
        return RecognitionCheckpoint(segments, resumeMs, state.complete, state.truncatedAtMs, state.verbatim)
    }

    private fun recognitionState(id: String): RecognitionState = runCatching {
        json.decodeFromString<RecognitionState>(recognitionFile(id).readText())
    }.getOrDefault(RecognitionState())

    /**
     * 字幕檔、文件：把讀進來的內容一次存好，當成「已經辨識完」。之後換模型重翻、繼續，都不用再讀原檔。
     */
    fun importSegments(id: String, segments: List<RecognizedSegment>) {
        dir(id).mkdirs()
        writeAtomically(segmentsFile(id), segments.joinToString("") { "\n" + json.encodeToString(it) })
        saveRecognitionState(id, RecognitionState(complete = true, verbatim = true))
    }

    fun appendTranslation(id: String, line: TranslatedLine) =
        appendLine(translationsFile(id), json.encodeToString(line))

    /** 每個序號取最後寫入的那一筆（失敗後重翻成功的會蓋掉舊的）。[version]：換模型之前的哪一份；null 是現在的。 */
    fun loadTranslations(id: String, version: Int? = null): Map<Int, TranslatedLine> {
        val map = LinkedHashMap<Int, TranslatedLine>()
        for (line in readLines(translationsFile(id, version)) { json.decodeFromString<TranslatedLine>(it) }) map[line.index] = line
        return map
    }

    /**
     * 換一個翻譯模型，語音不重新辨識；工作排進佇列。沒有真的停下來的工作不能換（回傳 null）。
     * [all]：全部重翻，現在的譯文留成一個 [TranslationVersion]；false 是翻好的留著，只用新的模型翻剩下的。
     */
    @Synchronized
    fun retranslate(id: String, llmModelId: String?, llmDevice: LlmDevice?, all: Boolean, cloud: Boolean = false): VideoJob? {
        val job = get(id)?.takeIf { it.canRetranslate } ?: return null
        val versions = if (all) archive(job) else job.versions
        return update(id, save = true) {
            val base = if (!all) it else it.copy(
                translationProgress = 0f, translatedCues = 0, failedCues = 0,
                elapsedMs = 0, restMs = 0, maxBatteryC = null, stats = it.stats.retranslated(),
                translatorName = null, mixBase = null,
                preview = it.preview.map { p -> p.copy(translation = "") },
                versions = versions,
                edition = it.edition + 1,
            )
            base.copy(
                options = it.options.copy(llmModelId = llmModelId, llmDevice = llmDevice, llmCloud = cloud && llmModelId == null),
                phase = VideoJobPhase.QUEUED, translatingTogether = null,
                error = null, note = null, etaMs = null, heat = null, finishedAt = null,
                failure = null, pauseReason = null,
            )
        }
    }

    /**
     * 換回以前的一份譯文，現在的那份留成一個 [TranslationVersion]。
     * 那一份整部都翻完了就變成「完成」（字幕檔由呼叫的人重新匯出），沒翻完的是「已暫停」。
     */
    @Synchronized
    fun useVersion(id: String, versionId: Int): VideoJob? {
        val job = get(id)?.takeIf { it.canRetranslate } ?: return null
        val wanted = job.versions.firstOrNull { it.id == versionId } ?: return null
        if (!translationsFile(id, versionId).exists()) return null
        val versions = archive(job, keep = setOf(versionId)).filterNot { it.id == versionId }
        translationsFile(id).delete()
        if (!translationsFile(id, versionId).renameTo(translationsFile(id))) return null
        val cues = transcript(id).read()
        val done = cues.count { it.translation.isNotBlank() || it.failed }
        val complete = cues.isNotEmpty() && done == cues.size && loadRecognition(id).complete
        if (complete) saveCues(id, cues)
        return update(id, save = true) {
            it.copy(
                options = it.options.copy(llmModelId = wanted.llmModelId, llmDevice = wanted.llmDevice, llmCloud = false),
                phase = if (complete) VideoJobPhase.DONE else VideoJobPhase.PAUSED,
                translationProgress = if (cues.isEmpty()) 0f else done.toFloat() / cues.size,
                totalCues = cues.size, translatedCues = done, failedCues = cues.count { c -> c.failed },
                elapsedMs = wanted.elapsedMs, restMs = wanted.restMs, maxBatteryC = wanted.maxBatteryC,
                // 那一份當時放慢了幾次沒有留下來
                stats = it.stats.retranslated().copy(lines = wanted.timedLines, translateMs = wanted.translateMs),
                translatorName = wanted.name, mixBase = wanted.mixBase, translatingTogether = null,
                error = null, note = null, etaMs = null, heat = null, failure = null, pauseReason = null,
                versions = versions,
                edition = it.edition + 1,
            )
        }
    }

    /**
     * 把現在的譯文改名留下來（一句都還沒翻的不留），回傳新的清單；太多份時丟掉最舊的（[keep] 除外）。
     * [copy]：現在的也留著（開始自己挑的時候用）。
     */
    private fun archive(job: VideoJob, keep: Set<Int> = emptySet(), copy: Boolean = false): List<TranslationVersion> {
        val lines = loadTranslations(job.id)
        val current = translationsFile(job.id)
        if (lines.isEmpty()) {
            if (!copy) current.delete()
            return job.versions
        }
        val next = (job.versions.maxOfOrNull { it.id } ?: 0) + 1
        val file = translationsFile(job.id, next)
        file.delete()
        if (copy) current.copyTo(file, overwrite = true) else if (!current.renameTo(file)) throw java.io.IOException("無法保留現在的譯文")
        val all = job.versions + TranslationVersion(
            next, job.translatorName ?: "先前的譯文", job.options.llmModelId, job.options.llmDevice,
            lines.size, lines.values.count { !it.ok }, job.elapsedMs, job.restMs, job.maxBatteryC,
            translateMs = job.stats.translateMs, timedLines = job.stats.lines, mixBase = job.mixBase,
        )
        val drop = all.filter { it.id !in keep }.dropLast(MAX_VERSIONS)
        drop.forEach { translationsFile(job.id, it.id).delete() }
        return all - drop.toSet()
    }

    // ── 自己挑：一句一句從別份拿，或另外請別的模型翻 ──────────────

    /**
     * 開始自己挑：現在這一份原封不動另外留一份（之後可以對照、換回去），接下來改的是「自己挑的」這一份。
     * 已經在挑的不用再留。回傳要寫回工作的清單和「以哪一份為底」。
     */
    private fun startMix(job: VideoJob, keep: Set<Int>): Pair<List<TranslationVersion>, String> =
        if (job.mixBase != null) job.versions to job.mixBase
        else archive(job, keep, copy = true) to (job.translatorName ?: "還沒翻的")

    /**
     * 這幾句改用別份的譯文。[picks]：字幕序號 → 要用哪一份（[TranslationVersion.id]）。那一份沒有翻好的句子不動。
     * 沒有真的停下來的工作不能挑（回傳 null）。完成的工作，字幕檔由呼叫的人重新匯出。
     * @return 更新後的工作和實際換了幾句
     */
    @Synchronized
    fun pick(id: String, picks: Map<Int, Int>): Pair<VideoJob, Int>? {
        val job = get(id)?.takeIf { it.canRetranslate } ?: return null
        val cues = transcript(id).read().associateBy { it.index }
        val wanted = picks.values.toSet()
        val sources = job.versions.filter { it.id in wanted }.associate { it.id to (it.name to loadTranslations(id, it.id)) }
        val lines = picks.mapNotNull { (index, versionId) ->
            val (name, all) = sources[versionId] ?: return@mapNotNull null
            val cue = cues[index] ?: return@mapNotNull null
            all[index]?.takeIf { it.ok && it.translation.isNotBlank() && it.source == cue.source }?.copy(by = name)
        }
        if (lines.isEmpty()) return job to 0
        val (versions, base) = startMix(job, keep = wanted)
        lines.forEach { appendTranslation(id, it) }
        val now = transcript(id).read()
        val done = now.count { it.translation.isNotBlank() || it.failed }
        if (job.phase == VideoJobPhase.DONE) saveCues(id, now)
        val updated = update(id, save = true) {
            it.copy(
                translatorName = VideoJob.MIX_NAME, mixBase = base, versions = versions,
                totalCues = now.size, translatedCues = done, failedCues = now.count { c -> c.failed },
                translationProgress = if (now.isEmpty()) 0f else done.toFloat() / now.size,
                edition = it.edition + 1,
            )
        } ?: return null
        return updated to lines.size
    }

    /**
     * 這幾句（字幕序號）另外請別的模型重翻，其他句子不動；工作排進佇列。沒有真的停下來的工作不能做（回傳 null）。
     * [cloud]：用雲端服務翻（這時 [llmModelId] 是 null）。
     */
    @Synchronized
    fun redo(id: String, indices: Set<Int>, llmModelId: String?, llmDevice: LlmDevice?, cloud: Boolean = false): VideoJob? {
        val job = get(id)?.takeIf { it.canRetranslate } ?: return null
        val known = transcript(id).read().map { it.index }.toSet()
        val which = indices.filter { it in known }
        if (which.isEmpty()) return null
        val (versions, base) = startMix(job, keep = emptySet())
        // 原文對不上的紀錄 = 這一句還沒翻（見 TranslateLane）
        which.forEach { appendTranslation(id, TranslatedLine(it, "", "", ok = false)) }
        val now = transcript(id).read()
        val done = now.count { it.translation.isNotBlank() || it.failed }
        return update(id, save = true) {
            it.copy(
                options = it.options.copy(llmModelId = llmModelId, llmDevice = llmDevice, llmCloud = cloud && llmModelId == null),
                translatorName = VideoJob.MIX_NAME, mixBase = base, versions = versions,
                totalCues = now.size, translatedCues = done, failedCues = now.count { c -> c.failed },
                translationProgress = if (now.isEmpty()) 0f else done.toFloat() / now.size,
                phase = VideoJobPhase.QUEUED, translatingTogether = null,
                error = null, note = null, etaMs = null, heat = null, finishedAt = null,
                failure = null, pauseReason = null,
                edition = it.edition + 1,
            )
        }
    }

    /** 邊處理邊看全部內容用的（見 [VideoTranscript]）。 */
    fun transcript(id: String) = VideoTranscript(dir(id), verbatim = { recognitionState(id).verbatim })

    fun saveCues(id: String, cues: List<SubtitleCue>) {
        dir(id).mkdirs()
        writeAtomically(cuesFile(id), json.encodeToString(cues))
    }

    /** 匯出要用的字幕：完成的用最後存的那份，其他的用到目前為止的內容。 */
    fun exportCues(job: VideoJob): List<SubtitleCue> =
        (if (job.phase == VideoJobPhase.DONE) loadCues(job.id) else null) ?: transcript(job.id).read()

    fun loadCues(id: String): List<SubtitleCue>? = runCatching {
        json.decodeFromString<List<SubtitleCue>>(cuesFile(id).readText())
    }.getOrNull()

    /** 丟掉辨識的結果和中斷點：下次會從影片開頭重新辨識。 */
    fun resetRecognition(id: String) {
        segmentsFile(id).delete()
        recognitionFile(id).delete()
    }

    /** 刪掉中斷點與結果（從頭重做之前用）。 */
    fun clearCheckpoints(id: String) {
        dir(id).deleteRecursively()
    }

    /**
     * 每一筆前面先寫換行：就算上一筆寫到一半 App 被關掉（留下半行），這一筆也還是獨立的一行。
     */
    private fun appendLine(file: File, line: String) {
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use { it.write(("\n" + line).toByteArray(Charsets.UTF_8)) }
    }

    private inline fun <T> readLines(file: File, crossinline parse: (String) -> T): List<T> {
        if (!file.exists()) return emptyList()
        val out = ArrayList<T>()
        runCatching {
            file.forEachLine(Charsets.UTF_8) { line ->
                // 寫到一半的殘行解析不了，跳過
                if (line.isNotBlank()) runCatching { parse(line) }.onSuccess { out += it }
            }
        }
        return out
    }

    /** 檔案不存在時是空清單；內容讀不出來時是 null。 */
    private fun readIndex(file: File): List<VideoJob>? {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<VideoJob>>(file.readText()) }.getOrNull()
    }

    /**
     * 先寫到暫存檔、確定寫進儲存空間了再換上去：中途斷電也不會留下寫到一半的檔案。
     * [backup]：換上去之前，把原本那份留作備份。
     */
    private fun writeAtomically(file: File, text: String, backup: File? = null) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            runCatching { out.fd.sync() }
        }
        if (backup != null && file.exists()) {
            backup.delete()
            file.renameTo(backup)
        }
        if (!tmp.renameTo(file)) {
            file.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        /** 換模型重翻時，最多留幾份以前的譯文。 */
        const val MAX_VERSIONS = 5

        const val INTERRUPTED_MESSAGE = "上次還沒處理完 App 就被關閉了。按「重試」會從中斷的地方接著做"

        private val ID = Regex("[A-Za-z0-9_-]{1,64}")

        /** 工作 id 會拿來當資料夾名稱，只接受自己產生的那種格式。 */
        private fun requireValidId(id: String) = require(ID.matches(id)) { "工作 id 格式不正確" }

        fun parseJobs(text: String): List<VideoJob> =
            Json { ignoreUnknownKeys = true; coerceInputValues = true }.decodeFromString(text)

        fun encodeJobs(jobs: List<VideoJob>): String = Json.encodeToString(jobs)
    }
}
