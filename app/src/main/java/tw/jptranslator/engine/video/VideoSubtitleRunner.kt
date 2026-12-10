package tw.jptranslator.engine.video

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tw.jptranslator.models.UseCase
import tw.jptranslator.AppGraph
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSpec
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max

/** 工作無法繼續的原因（訊息直接顯示給使用者）。 */
class VideoJobException(message: String) : Exception(message)

/**
 * 執行一個「影片 → 字幕檔」工作：
 *
 * 1. 辨識：解出聲音 → 切句 → 語音辨識（整部影片做完才進下一步；兩個模型都很吃資源，不交錯執行）
 * 2. 斷句成字幕、逐句翻譯（帶前幾句當上下文）
 * 3. 寫出 SRT，存到 App 私有空間並匯出給使用者
 *
 * 每辨識一段、每翻一句都會存檔，中斷後再執行同一個工作會從中斷的地方接著做。
 * 進度一律寫回 [store]，畫面與通知都從那裡讀。
 */
class VideoSubtitleRunner(
    private val context: Context,
    private val store: VideoJobStore,
    private val graph: AppGraph,
    /** 每有一點實際進展（讀到一段聲音、辨識或翻好一句）就呼叫一次，服務用它判斷工作是不是卡住了。 */
    private val alive: () -> Unit = {},
    /**
     * 每做完一小段就問一次「可以繼續嗎」：手機太熱時在裡面等到降溫，電量太低時丟出 [VideoJobException]。
     */
    private val guard: suspend (jobId: String) -> Unit = {},
) {
    private val exporter = SubtitleExporter(context)
    private val recognizer = VideoRecognizer(context.assets, graph.asr)

    /** 計算已用時間與粗估的剩餘時間。 */
    private class Clock(private val baseElapsedMs: Long) {
        private val runStart = SystemClock.elapsedRealtime()

        @Volatile
        private var phaseStart = runStart

        @Volatile
        private var phaseStartProgress = 0f

        fun elapsed(): Long = baseElapsedMs + SystemClock.elapsedRealtime() - runStart

        /** 這個階段從進度 [progress] 開始（繼續中斷的工作時不是 0）。 */
        fun startPhase(progress: Float) {
            phaseStart = SystemClock.elapsedRealtime()
            phaseStartProgress = progress
        }

        fun eta(job: VideoJob): Long? {
            val progress = when (job.phase) {
                VideoJobPhase.RECOGNIZING -> job.recognitionProgress
                VideoJobPhase.TRANSLATING -> job.translationProgress
                else -> return null
            }
            val spent = SystemClock.elapsedRealtime() - phaseStart
            val gained = progress - phaseStartProgress
            // 剛開始的幾秒（載入模型）還看不出速度
            if (spent < 5_000 || gained < 0.01f) return null
            var remaining = (spent * (1f - progress) / gained).toLong()
            if (job.phase == VideoJobPhase.RECOGNIZING && job.options.sourceLang != Lang.ZH) {
                // 還要加上之後翻譯的時間：照目前的段數推估整部影片有幾句
                remaining += (job.recognizedCount / progress * translateMsPerCue).toLong()
            }
            return remaining.coerceAtLeast(0)
        }
    }

    /**
     * 執行（或接著執行）一個工作，直到完成、失敗或被取消。
     * 失敗的原因會記在工作上，不會丟出例外；協程被取消時把工作標成「已取消」後照常丟出 CancellationException。
     */
    suspend fun run(jobId: String) {
        val job = store.get(jobId) ?: return
        val clock = Clock(job.elapsedMs)
        try {
            coroutineScope {
                // 就算一句要辨識、翻譯很久，已用時間和剩餘時間也每秒更新；每 15 秒存一次檔
                val ticker = launch {
                    var ticks = 0
                    while (true) {
                        delay(1000)
                        store.update(jobId) {
                            if (it.phase.running) it.copy(elapsedMs = clock.elapsed(), etaMs = clock.eta(it)) else it
                        }
                        if (++ticks % 15 == 0) store.persist()
                    }
                }
                try {
                    process(job, clock)
                } finally {
                    ticker.cancel()
                }
            }
        } catch (e: CancellationException) {
            finish(jobId, clock, VideoJobPhase.CANCELLED, CANCELLED_MESSAGE)
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "工作 $jobId 失敗", e)
            finish(jobId, clock, VideoJobPhase.FAILED, e.message ?: "發生錯誤（${e.javaClass.simpleName}）")
        } catch (e: LinkageError) {
            // 原生函式庫載入失敗是 Error，不是 Exception
            Log.e(TAG, "工作 $jobId 失敗", e)
            finish(jobId, clock, VideoJobPhase.FAILED, "無法載入語音或翻譯元件（${e.javaClass.simpleName}）")
        }
    }

    /** 已經做完的工作不會被改成失敗或取消（例如剛存好檔才收到取消）。 */
    private fun finish(jobId: String, clock: Clock, phase: VideoJobPhase, message: String) {
        store.update(jobId, save = true) {
            if (!it.phase.running) {
                it
            } else {
                it.copy(
                    phase = phase,
                    error = message,
                    etaMs = null,
                    elapsedMs = clock.elapsed(),
                    finishedAt = System.currentTimeMillis(),
                )
            }
        }
    }

    private suspend fun process(initial: VideoJob, clock: Clock) {
        val id = initial.id
        val uri = Uri.parse(initial.uri)
        val lang = initial.options.sourceLang

        // 字幕檔要和影片同名，先確定影片的檔名
        withContext(Dispatchers.IO) { exporter.displayName(uri) }?.let { name ->
            store.update(id) { it.copy(displayName = name) }
        }

        val model = resolveModel(initial.options)
        var checkpoint = withContext(Dispatchers.IO) { store.loadRecognition(id) }
        if (!checkpoint.complete) {
            // 辨識要花很久，先確認翻譯能用，免得辨識完才發現沒有翻譯模型
            if (lang != Lang.ZH) checkTranslator()
            checkpoint = recognize(id, uri, lang, model, checkpoint, clock)
        }

        val cues = CueBuilder.build(checkpoint.segments)
        if (cues.isEmpty()) {
            // 把辨識結果丟掉：之後按「繼續」會重新辨識一次，而不是馬上又得到同樣的錯誤
            withContext(Dispatchers.IO) { store.resetRecognition(id) }
            throw VideoJobException("這部影片沒有辨識到任何語音（可能沒有人說話，或說的不是所選的語言）。按「繼續」會重新辨識一次")
        }
        store.update(id) { it.copy(recognitionProgress = 1f, recognizedCount = checkpoint.segments.size) }
        val translated = translate(id, cues, clock)
        save(id, translated, clock)
    }

    /**
     * 這個工作要用的本地語音模型。回傳 null 代表沒有合適的本地模型，交給 [tw.jptranslator.engine.asr.AsrEngine.transcribe]
     * 決定（有開雲端語音辨識就用雲端，否則會丟出「請先下載模型」的說明）。
     */
    private fun resolveModel(options: VideoJobOptions): ModelSpec? {
        val lang = options.sourceLang
        val wanted = options.asrModelId ?: return graph.asr.modelFor(lang, UseCase.VIDEO_SUBTITLE)
        val spec = graph.models.spec(wanted)?.takeIf { it.kind == ModelKind.ASR }
            ?: throw VideoJobException("找不到指定的語音模型（$wanted）")
        if (!graph.models.isInstalled(spec)) {
            throw VideoJobException("指定的語音模型「${spec.name}」還沒下載，請先到「設定 → 語音模型」下載")
        }
        if (!supportsLanguage(spec, lang)) {
            throw VideoJobException(
                if (lang == null) "「${spec.shortName}」不能自動判斷中日文，請指定影片的語言或換一個語音模型"
                else "「${spec.shortName}」不能辨識${lang.label}",
            )
        }
        return spec
    }

    private suspend fun checkTranslator() {
        try {
            graph.translator.translate("こんにちは", Lang.JA, Lang.ZH, emptyList(), Purpose.SUBTITLE, UseCase.VIDEO_SUBTITLE, useCache = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw VideoJobException("翻譯還不能用：${e.message ?: "翻譯失敗"}")
        }
    }

    // ── 第一階段：辨識 ───────────────────────────────────────────

    private suspend fun recognize(
        id: String,
        uri: Uri,
        lang: Lang?,
        model: ModelSpec?,
        from: RecognitionCheckpoint,
        clock: Clock,
    ): RecognitionCheckpoint {
        val segments = ArrayList(from.segments)
        val durationMs = AtomicLong(store.get(id)?.durationMs ?: 0L)
        fun fraction(positionMs: Long): Float {
            val total = durationMs.get()
            return if (total > 0) (positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
        }
        store.update(id, save = true) {
            it.copy(
                phase = VideoJobPhase.RECOGNIZING,
                error = null,
                note = null,
                finishedAt = null,
                etaMs = null,
                recognitionProgress = fraction(from.resumeMs),
                translationProgress = 0f,
                recognizedCount = segments.size,
                totalCues = 0,
                translatedCues = 0,
                failedCues = 0,
                asrModelName = model?.name,
                preview = previewOfSegments(segments),
                elapsedMs = clock.elapsed(),
            )
        }
        clock.startPhase(fraction(from.resumeMs))

        // 離結尾還很遠就讀不到資料了（在解碼的執行緒上通知）
        val truncatedAt = AtomicLong(-1L)
        val audio = VideoAudioDecoder.decode(context, uri, from.resumeMs, lang, onTruncated = { truncatedAt.set(it) }) { info ->
            // 這時才知道影片多長（在解碼的執行緒上）
            durationMs.set(info.durationMs)
            store.update(id) { it.copy(durationMs = info.durationMs, recognitionProgress = fraction(from.resumeMs)) }
            clock.startPhase(fraction(from.resumeMs))
        }

        var position = from.resumeMs
        var savedAt = from.resumeMs
        recognizer.recognize(audio, from.resumeMs, lang, model).collect { event ->
            alive()
            when (event) {
                is RecognitionEvent.Recognized -> {
                    // 先存檔再更新畫面：存檔裡有的才算數
                    store.appendSegment(id, event.segment)
                    segments += event.segment
                    val preview = previewOfSegments(segments)
                    val count = segments.size
                    store.update(id) { it.copy(recognizedCount = count, preview = preview, elapsedMs = clock.elapsed()) }
                    guard(id)
                }
                is RecognitionEvent.Position -> {
                    position = max(position, event.positionMs)
                    // 很久都沒有人說話時（片頭、配樂）也要記錄掃到哪裡了
                    if (position - savedAt >= STATE_SAVE_INTERVAL_MS) {
                        store.saveRecognitionState(id, RecognitionState(position))
                        savedAt = position
                    }
                    val progress = fraction(position)
                    store.update(id) { it.copy(recognitionProgress = max(progress, it.recognitionProgress), elapsedMs = clock.elapsed()) }
                }
            }
        }
        val cutAt = truncatedAt.get()
        if (cutAt >= 0 && abs(cutAt - from.truncatedAtMs) > SAME_PLACE_MS) {
            // 第一次在這裡中斷：可能只是儲存空間暫時讀不到，先停下來讓使用者再試一次
            store.saveRecognitionState(id, RecognitionState(position, complete = false, truncatedAtMs = cutAt))
            throw VideoJobException(
                "影片讀到 ${timeLabel(cutAt)} 就讀不下去了（全長 ${timeLabel(durationMs.get())}）。" +
                    "可能是檔案不完整，或儲存空間暫時讀不到。按「繼續」再試一次；還是一樣的話，會用讀得到的部分做字幕",
            )
        }
        // 同一個地方連續兩次都讀不下去：影片就只到這裡，用讀得到的部分做字幕
        store.saveRecognitionState(
            id,
            RecognitionState(if (cutAt >= 0) position else max(position, durationMs.get()), complete = true, truncatedAtMs = cutAt),
        )
        return RecognitionCheckpoint(segments, position, complete = true, truncatedAtMs = cutAt)
    }

    // ── 第二階段：翻譯 ───────────────────────────────────────────

    private suspend fun translate(id: String, cues: List<SubtitleCue>, clock: Clock): List<SubtitleCue> {
        val saved = withContext(Dispatchers.IO) { store.loadTranslations(id) }
        val result = cues.toMutableList()
        var processed = 0
        var lastDone = -1
        for ((i, cue) in cues.withIndex()) {
            // 原文對得上、而且上次有翻成功的才沿用；失敗的這次重翻
            val line = saved[cue.index] ?: continue
            if (line.ok && line.source == cue.source && line.translation.isNotBlank()) {
                result[i] = cue.copy(translation = line.translation)
                processed++
                lastDone = i
            }
        }
        val total = cues.size
        var failed = 0
        store.update(id, save = true) {
            it.copy(
                phase = VideoJobPhase.TRANSLATING,
                error = null,
                note = null,
                finishedAt = null,
                etaMs = null,
                recognitionProgress = 1f,
                totalCues = total,
                translatedCues = processed,
                failedCues = 0,
                translationProgress = processed.toFloat() / total,
                preview = previewOfCues(result, lastDone),
                elapsedMs = clock.elapsed(),
            )
        }
        clock.startPhase(processed.toFloat() / total)

        var consecutiveFailures = 0
        var lastError = "翻譯失敗"
        for (i in cues.indices) {
            val cue = result[i]
            if (cue.translation.isNotBlank()) continue
            alive()
            guard(id)
            val from = Lang.fromCode(cue.lang) ?: Lang.JA
            val text: String? = if (from == Lang.ZH) {
                // 本來就是中文（辨識時已轉成台灣正體），不用翻
                cue.source
            } else {
                val started = SystemClock.elapsedRealtime()
                translateWithRetry(cue.source, from, contextFor(result, i)) { lastError = it }.also {
                    val took = (SystemClock.elapsedRealtime() - started).toDouble()
                    translateMsPerCue = translateMsPerCue * 0.9 + took * 0.1
                }
            }
            if (text != null) {
                result[i] = cue.copy(translation = text, failed = false)
                consecutiveFailures = 0
            } else {
                // 翻不出來：這句標成失敗（字幕檔裡用原文頂替），其他句照常繼續
                result[i] = cue.copy(translation = "", failed = true)
                failed++
                consecutiveFailures++
            }
            store.appendTranslation(id, TranslatedLine(cue.index, cue.source, text.orEmpty(), ok = text != null))
            processed++
            val done = processed
            val failedNow = failed
            val preview = previewOfCues(result, i)
            store.update(id) {
                it.copy(
                    translatedCues = done,
                    failedCues = failedNow,
                    translationProgress = done.toFloat() / total,
                    preview = preview,
                    elapsedMs = clock.elapsed(),
                )
            }
            // 連續這麼多句都失敗就不是個別句子的問題（模型被刪了、記憶體不足…），繼續下去只會得到一份沒翻的字幕
            if (consecutiveFailures >= MAX_CONSECUTIVE_TRANSLATION_FAILURES) {
                throw VideoJobException(
                    "連續 $consecutiveFailures 句翻譯失敗（$lastError）。已經翻好的部分有保留，排除問題後按「繼續」會接著翻",
                )
            }
        }
        return result
    }

    /** 失敗就再試一次；兩次都不行回傳 null。 */
    private suspend fun translateWithRetry(
        text: String,
        from: Lang,
        context: List<ContextLine>,
        onError: (String) -> Unit,
    ): String? {
        repeat(2) {
            try {
                val out = graph.translator
                    .translate(text, from, Lang.ZH, context, Purpose.SUBTITLE, UseCase.VIDEO_SUBTITLE, useCache = false)
                    .text.trim()
                if (out.isNotEmpty()) return out
                onError("沒有產生譯文")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e.message ?: "翻譯失敗")
            }
        }
        return null
    }

    /** 前面最多 3 句已翻好、而且時間上夠近的字幕，當作翻譯的上下文。 */
    private fun contextFor(cues: List<SubtitleCue>, index: Int): List<ContextLine> {
        val current = cues[index]
        val lines = ArrayList<ContextLine>(CONTEXT_LINES)
        var i = index - 1
        while (i >= 0 && lines.size < CONTEXT_LINES) {
            val c = cues[i]
            if (current.startMs - c.endMs > CONTEXT_WINDOW_MS) break
            val from = Lang.fromCode(c.lang) ?: Lang.JA
            if (from != Lang.ZH && !c.failed && c.translation.isNotBlank()) {
                lines += ContextLine(from, c.source, c.translation)
            }
            i--
        }
        return lines.asReversed()
    }

    // ── 存檔與匯出 ───────────────────────────────────────────────

    private suspend fun save(id: String, cues: List<SubtitleCue>, clock: Clock) {
        store.update(id, save = true) {
            it.copy(phase = VideoJobPhase.SAVING, translationProgress = 1f, etaMs = null, elapsedMs = clock.elapsed())
        }
        val job = store.get(id) ?: return
        alive()
        val (outputs, exportNote) = exportLock.withLock {
            withContext(Dispatchers.IO) {
                store.saveCues(id, cues)
                writeAndExport(job, cues, job.options.outputMode)
            }
        }
        // 影片沒有讀完的話，字幕只到那裡：要讓使用者知道
        val cutAt = withContext(Dispatchers.IO) { store.loadRecognition(id).truncatedAtMs }
        val cutNote = if (cutAt >= 0) "影片讀到 ${timeLabel(cutAt)} 就讀不下去了，字幕只做到那裡" else null
        val note = listOfNotNull(cutNote, exportNote).joinToString("\n").ifBlank { null }
        store.update(id, save = true) {
            it.copy(
                phase = VideoJobPhase.DONE,
                outputs = outputs,
                note = note,
                error = null,
                etaMs = null,
                totalCues = cues.size,
                translatedCues = cues.size,
                failedCues = cues.count { c -> c.failed },
                elapsedMs = clock.elapsed(),
                finishedAt = System.currentTimeMillis(),
            )
        }
    }

    /**
     * 用已經完成的工作的結果重新產生字幕檔並匯出（不用重新辨識、翻譯）。
     * @param mode 換一種輸出方式；null = 維持原本的
     * @return 更新後的工作；工作不存在或還沒完成時回傳 null
     */
    suspend fun reexport(jobId: String, mode: SrtMode? = null): VideoJob? {
        val job = store.get(jobId)?.takeIf { it.phase == VideoJobPhase.DONE } ?: return null
        return exportLock.withLock {
            withContext(Dispatchers.IO) {
                val cues = store.loadCues(jobId) ?: return@withContext null
                val target = mode ?: job.options.outputMode
                val (outputs, note) = writeAndExport(job, cues, target)
                store.update(jobId, save = true) {
                    if (it.phase != VideoJobPhase.DONE) {
                        it
                    } else {
                        it.copy(outputs = outputs, note = note, options = it.options.copy(outputMode = target))
                    }
                }
            }
        }
    }

    /**
     * 把完成的字幕檔寫到使用者用「另存新檔」（ACTION_CREATE_DOCUMENT）選的位置。
     * @param kind 要存哪一個檔（兩個檔的模式）；null = 第一個（中文）
     */
    suspend fun saveCopyTo(jobId: String, destination: Uri, kind: SubtitleKind? = null): Boolean {
        val job = store.get(jobId) ?: return false
        val output = job.outputs.firstOrNull { kind == null || it.kind == kind } ?: return false
        return withContext(Dispatchers.IO) {
            runCatching { exporter.copyTo(File(output.privatePath), destination) }
                .onFailure { Log.w(TAG, "另存字幕檔失敗：${it.message}") }
                .isSuccess
        }
    }

    /** 寫出字幕檔（私有空間一定有一份），再匯出到影片旁邊或下載資料夾。在背景執行緒上呼叫。 */
    private fun writeAndExport(job: VideoJob, cues: List<SubtitleCue>, mode: SrtMode): Pair<List<SavedSubtitle>, String?> {
        val base = SubtitlePaths.baseName(job.displayName)
        val files = SrtWriter.files(base, cues, mode, (job.options.sourceLang ?: Lang.JA).code)
        val dir = store.outputDir(job.id)
        dir.deleteRecursively()
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("無法建立存放字幕的資料夾")

        val location = exporter.locateVideo(Uri.parse(job.uri))
        val results = files.map { f ->
            val file = File(dir, f.fileName)
            file.writeText(f.content, Charsets.UTF_8)
            val previous = job.outputs.firstOrNull { it.fileName == f.fileName }?.exportedUri?.let(Uri::parse)
            val exported = exporter.export(file, f.fileName, location, previous)
            val saved = SavedSubtitle(
                kind = f.kind,
                fileName = f.fileName,
                privatePath = file.path,
                exportedUri = exported?.uri?.toString(),
                exportedPath = exported?.displayPath,
                nextToVideo = exported?.nextToVideo ?: false,
            )
            saved to exported
        }
        // 換了輸出方式之後用不到的舊檔（自己之前匯出的）拿掉，免得播放器載到舊的
        val kept = results.mapNotNull { it.first.exportedUri }.toSet()
        for (old in job.outputs) {
            val uri = old.exportedUri ?: continue
            if (uri !in kept) exporter.delete(Uri.parse(uri))
        }
        val note = when {
            results.any { it.second == null } ->
                "字幕存在 App 裡了，但無法存到手機的共用儲存空間；可以用「分享」或「另存新檔」取出"
            results.any { it.second?.nextToVideo == false } ->
                "無法存在影片旁邊（看不出影片的位置，或系統不允許 App 在那個資料夾建立檔案），已改存到「下載/旅日翻譯字幕」"
            results.any { it.second?.renamed == true } ->
                "影片旁邊已經有同名的字幕檔，新的字幕存成了另一個檔名，播放器不會自動載入"
            else -> null
        }
        return results.map { it.first } to note
    }

    private fun previewOfSegments(segments: List<RecognizedSegment>): List<PreviewLine> =
        segments.takeLast(PREVIEW_LINES).map { PreviewLine(it.startMs, it.text) }

    /** 到第 [upTo] 句為止最近處理的幾句。 */
    private fun previewOfCues(cues: List<SubtitleCue>, upTo: Int): List<PreviewLine> {
        if (upTo < 0) return emptyList()
        return cues.subList(max(0, upTo - PREVIEW_LINES + 1), upTo + 1)
            .map { PreviewLine(it.startMs, it.source, it.translation) }
    }

    companion object {
        private const val TAG = "VideoSubtitleRunner"
        const val CANCELLED_MESSAGE = "已取消，可以按「繼續」從停下來的地方接著做"

        private const val PREVIEW_LINES = 4
        private const val CONTEXT_LINES = 3
        private const val CONTEXT_WINDOW_MS = 30_000L
        private const val STATE_SAVE_INTERVAL_MS = 30_000L

        /** 兩次中斷的位置差不到這麼多，就當作是同一個地方。 */
        private const val SAME_PLACE_MS = 5_000L

        /** 83000 → 「1:23」 */
        internal fun timeLabel(ms: Long): String {
            val s = max(0L, ms) / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
        private const val MAX_CONSECUTIVE_TRANSLATION_FAILURES = 10

        /** 同一時間只匯出一個工作的檔案（完成時的匯出和使用者按「重新匯出」不會撞在一起）。 */
        private val exportLock = Mutex()

        /** 翻一句大約要多久（毫秒），邊翻邊修正；辨識階段用它估計之後的翻譯時間。 */
        @Volatile
        private var translateMsPerCue = 1500.0

        /** [spec] 能不能辨識 [lang]（null = 自動判斷，需要能辨識兩種語言、而且會自己判斷語言的模型）。 */
        fun supportsLanguage(spec: ModelSpec, lang: Lang?): Boolean =
            if (lang == null) spec.languages.size > 1 && spec.autoDetect else lang in spec.languages
    }
}
