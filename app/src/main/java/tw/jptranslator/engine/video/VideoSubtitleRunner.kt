package tw.jptranslator.engine.video

import tw.jptranslator.core.NpuPower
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
import tw.jptranslator.engine.doc.DocException
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.DocOutput
import tw.jptranslator.engine.doc.DocWriter
import tw.jptranslator.engine.llm.NpuPlan
import tw.jptranslator.engine.translate.LlmChoice
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.audio.FireRedVad
import tw.jptranslator.engine.translate.Translation
import tw.jptranslator.models.AsrArch
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSpec
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max

/**
 * 工作無法繼續的原因（訊息直接顯示給使用者）。
 * [pause]：不是出錯，只是現在不適合做（電量太低）：工作停在「已暫停」而不是「失敗」。
 */
class VideoJobException(message: String, val pause: PauseReason? = null) : Exception(message)

/**
 * 執行一個「影片 → 字幕檔」工作：
 *
 * 1. 辨識：解出聲音 → 切句 → 語音辨識（用 CPU）。翻譯在 NPU 或雲端上算的話，同時翻已經辨識好的句子；
 *    翻譯也只能用 CPU 時不同時做，兩個模型搶 CPU 只會更慢更熱
 * 2. 斷句成字幕，把還沒翻的翻完（幾句一起翻，見 [SubtitleBatch]；帶前幾句當上下文）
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
     * 每做完一小段工作就呼叫：手機變熱時在裡面休息，電量太低時丟出 [VideoJobException]。
     */
    private val pace: suspend (jobId: String, work: Work, workMs: Long) -> Unit = { _, _, _ -> },
) {
    /** 哪一條工作線：辨識和翻譯同時跑，各自休息。 */
    enum class Work { RECOGNIZE, TRANSLATE }

    private val exporter = SubtitleExporter(context)
    private val log = VideoLog(store)
    private val recognizer = VideoRecognizer(context.assets, graph.asr) { FireRedVad.create(context) }

    /** 計算已用時間與粗估的剩餘時間。 */
    private class Clock(private val baseElapsedMs: Long) {
        private val runStart = SystemClock.elapsedRealtime()

        @Volatile
        private var phaseStart = runStart

        @Volatile
        private var phaseStartProgress = 0f

        /** 辨識的同時也在翻譯。 */
        @Volatile
        var together = false

        /** 這次執行的翻譯（失敗時要看錯是不是出在翻譯那一邊）。 */
        @Volatile
        var lane: TranslateLane? = null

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
            if (job.phase == VideoJobPhase.RECOGNIZING) {
                // 還要加上翻譯的時間：照目前的句數推估整部影片有幾句
                val left = ((job.totalCues / progress - job.translatedCues) * TranslateLane.msPerCue).toLong()
                remaining = if (together) max(remaining, left) else remaining + left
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
            // 使用者按暫停時狀態已經先改成「已暫停」了，這裡不會動到它
            if (finish(jobId, clock, VideoJobPhase.CANCELLED, CANCELLED_MESSAGE)) log.i(jobId, "已取消")
            throw e
        } catch (e: VideoJobException) {
            val reason = e.pause
            val message = e.message ?: "發生錯誤"
            if (reason == null) {
                fail(jobId, clock, message, e)
            } else if (finish(jobId, clock, VideoJobPhase.PAUSED, message, pause = reason)) {
                log.w(jobId, "暫停：$message")
            }
        } catch (e: Exception) {
            Log.w(TAG, "工作 $jobId 失敗", e)
            fail(jobId, clock, e.message ?: "發生錯誤（${e.javaClass.simpleName}）", e)
        } catch (e: LinkageError) {
            // 原生函式庫載入失敗是 Error，不是 Exception
            Log.e(TAG, "工作 $jobId 失敗", e)
            fail(jobId, clock, "無法載入語音或翻譯元件（${e.javaClass.simpleName}）", e)
        }
    }

    /** 失敗：記下停在哪一步、哪一段，完整的原因寫進紀錄檔（畫面上那一句 [message] 找得回來）。 */
    private fun fail(jobId: String, clock: Clock, message: String, error: Throwable) {
        val before = store.get(jobId) ?: return
        val failure = before.failureNow(translating = clock.lane?.failed == true)
        if (finish(jobId, clock, VideoJobPhase.FAILED, message, failure)) {
            log.e(jobId, "失敗：$message", error, user = message, where = before.failureWhere(failure))
        }
    }

    /**
     * 已經做完的工作不會被改成失敗或取消（例如剛存好檔才收到取消）。
     * @return 有沒有真的改到
     */
    private fun finish(
        jobId: String,
        clock: Clock,
        phase: VideoJobPhase,
        message: String,
        failure: VideoFailure? = null,
        pause: PauseReason? = null,
    ): Boolean {
        var changed = false
        store.update(jobId, save = true) {
            changed = it.phase.running
            if (!changed) {
                it
            } else {
                it.copy(
                    phase = phase,
                    error = message,
                    etaMs = null,
                    heat = null,
                    failure = failure,
                    pauseReason = pause,
                    elapsedMs = clock.elapsed(),
                    finishedAt = System.currentTimeMillis(),
                )
            }
        }
        return changed
    }

    /** 換到下一個階段。已經被暫停或取消的工作不會又變回處理中，而是在這裡停下來。 */
    private suspend fun enter(id: String, change: (VideoJob) -> VideoJob) {
        val job = store.update(id, save = true) { if (it.phase.running) change(it) else it }
        if (job?.phase?.running != true) throw CancellationException("工作已經停下來了")
    }

    private suspend fun process(initial: VideoJob, clock: Clock) {
        val id = initial.id
        val uri = Uri.parse(initial.uri)
        val lang = initial.options.sourceLang

        // 字幕檔要和影片同名，先確定影片的檔名
        withContext(Dispatchers.IO) { exporter.displayName(uri) }?.let { name ->
            store.update(id) { it.copy(displayName = name) }
        }

        var checkpoint = withContext(Dispatchers.IO) { store.loadRecognition(id) }
        // 字幕檔、文件：第一次先把檔案裡的字讀進來存好（之後重翻、繼續都不用再讀原檔）
        if (initial.kind.imported && !checkpoint.complete) {
            log.i(id, "讀取檔案：${initial.displayName}")
            checkpoint = withContext(Dispatchers.IO) {
                store.importSegments(id, JobImport.read(initial.kind, store.get(id)?.displayName ?: initial.displayName, from = initial.options.from) { open(uri) })
                store.loadRecognition(id)
            }
            store.update(id, save = true) { it.copy(recognitionProgress = 1f, recognizedCount = checkpoint.segments.size, audioReady = true) }
        }
        val choice = initial.options.llmModelId?.let { LlmChoice(it, initial.options.llmDevice) }
        val from = initial.options.from
        val saved = withContext(Dispatchers.IO) { store.loadTranslations(id) }
        log.i(
            id,
            "開始：${sourceName(lang)}→${langName(initial.options.to)}・${initial.options.outputMode.name}" + when {
                checkpoint.complete -> "，語音已經辨識完（${checkpoint.segments.size} 段），已翻 ${saved.size} 句"
                checkpoint.resumeMs > 0 -> "，從 ${timeLabel(checkpoint.resumeMs)} 接著辨識，已翻 ${saved.size} 句"
                else -> ""
            },
        )
        val cloud = choice == null && initial.options.llmCloud
        if (!cloud) makeRoom(choice, from)
        // 自己挑的那一份（只重翻其中幾句）：卡片上的名稱不動，每一句各自記是誰翻的
        val mixed = initial.mixBase != null
        val translator = JobTranslator(id, choice, from, cloud, mixed)
        // 實際用的供電模式記一次（換不過去時和設定的不一樣）
        var powerLogged = false
        val lane = TranslateLane(
            id, store, saved, translator, alive,
            pace = {
                if (!powerLogged) {
                    powerLogged = true
                    NpuPower.of(graph.llmBackend.npuPower)?.let { p -> log.i(id, "NPU 供電：${p.label}") }
                }
                pace(id, Work.TRANSLATE, it)
            },
            to = initial.options.to,
            by = { if (mixed) translator.shown else null },
        )
        clock.lane = lane
        lane.show(checkpoint.cues())
        if (!checkpoint.complete) {
            // 已經辨識完的（換模型重翻）用不到語音模型，刪掉了也沒關係
            val model = resolveModel(initial.options)
            // 辨識要花很久，先確認翻譯能用，免得辨識完才發現沒有翻譯模型
            val together = checkTranslator(translator, from)
            store.update(id) { it.copy(translatingTogether = together) }
            clock.together = together
            log.i(id, "翻譯可以用：${store.get(id)?.translatorName ?: "？"}，" + if (together) "和辨識同時進行" else "等辨識完才翻（兩邊都要用 CPU）")
            val start = checkpoint
            checkpoint = if (together) {
                lane.alongside(
                    recognized = { done ->
                        val cues = done.cues()
                        if (cues.isNotEmpty()) startTranslating(id, cues, lane, clock)
                    },
                ) { onCues -> recognize(id, uri, lang, model, start, clock, lane, onCues) }
            } else {
                recognize(id, uri, lang, model, start, clock, lane) {}
            }
        }

        val cues = checkpoint.cues()
        if (cues.isEmpty()) {
            // 把辨識結果丟掉：之後按「繼續」會重新辨識一次，而不是馬上又得到同樣的錯誤
            withContext(Dispatchers.IO) { store.resetRecognition(id) }
            throw VideoJobException(
                when (initial.kind) {
                    JobKind.RECORDING -> "這段錄音沒有辨識到任何語音（可能沒有人說話，或說的不是所選的語言）。按「重試」會重新辨識一次"
                    JobKind.VIDEO -> "這部影片沒有辨識到任何語音（可能沒有人說話，或說的不是所選的語言）。按「重試」會重新辨識一次"
                    else -> "這個檔案裡沒有可以翻的字。"
                },
            )
        }
        // 換模型重翻、接著翻的：聲音早就讀過了
        store.update(id) { it.copy(recognitionProgress = 1f, recognizedCount = checkpoint.segments.size, audioReady = true) }
        save(id, translate(id, cues, lane, clock), clock)
    }

    /** 開原本的檔案（字幕檔、文件）。檔案被刪掉、搬走了會丟出看得懂的說明。 */
    private fun open(uri: Uri): java.io.InputStream = try {
        context.contentResolver.openInputStream(uri)
    } catch (e: Exception) {
        null
    } ?: throw DocException("讀不到原本的檔案，可能被刪掉或搬走了。")

    /**
     * 這個工作要用的本機語音模型。回傳 null 代表沒有合適的本機模型，交給 [tw.jptranslator.engine.asr.AsrEngine.transcribe]
     * 決定（有開雲端語音辨識就用雲端，否則會丟出「請先下載模型」的說明）。
     */
    private fun resolveModel(options: VideoJobOptions): ModelSpec? {
        val lang = options.sourceLang
        val wanted = options.asrModelId ?: return graph.asr.modelFor(lang, UseCase.VIDEO_SUBTITLE)
        val spec = graph.models.spec(wanted)?.takeIf { it.kind == ModelKind.ASR }
            ?: throw VideoJobException("找不到指定的語音模型（$wanted）")
        if (!graph.models.isInstalled(spec)) {
            throw VideoJobException("指定的語音模型「${spec.name}」還沒下載，請先到「更多 → 下載內容」下載")
        }
        if (!supportsLanguage(spec, lang)) {
            throw VideoJobException(
                if (lang == null) "「${spec.shortName}」不能自動判斷中日文，請指定影片的語言或換一個語音模型"
                else "「${spec.shortName}」不能辨識${lang.label}",
            )
        }
        return spec
    }

    /**
     * 開始前先確認指定的翻譯模型還在（沒有就丟出說明，不要等連續失敗十句）；
     * 很大的模型要整個放進記憶體，把剛才用的其他模型先卸掉。
     */
    private suspend fun makeRoom(choice: LlmChoice?, from: Lang) {
        val file = modelFor(choice, from)?.let(graph.models::primaryFile) ?: return
        if (NpuPlan.isBig(file.length())) graph.llm.keepOnly(file)
    }

    private fun modelFor(choice: LlmChoice?, from: Lang): ModelSpec? =
        if (choice != null) graph.translator.chosen(choice, from) else graph.translator.localModel(UseCase.VIDEO_SUBTITLE, from)

    /**
     * 先翻一句試試（順便把模型載好）。
     * @return 翻譯是不是不佔 CPU（在 NPU 或雲端），可以和辨識同時進行
     */
    private suspend fun checkTranslator(translator: JobTranslator, from: Lang): Boolean =
        try {
            translator.offCpu(translator.one(if (from == Lang.ZH) "你好" else "こんにちは", from, emptyList()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: VideoJobException) {
            throw e
        } catch (e: Exception) {
            throw VideoJobException("翻譯還不能用：${e.message ?: "翻譯失敗"}")
        }

    /** [choice]：這個工作指定的翻譯模型；null 是照設定。 */
    private inner class JobTranslator(
        private val id: String,
        private val choice: LlmChoice?,
        private val main: Lang,
        /** 這個工作指定用雲端服務翻 */
        private val cloud: Boolean = false,
        private val mixed: Boolean = false,
    ) : CueTranslator {
        /** 實際用什麼翻的，例如「Hy-MT3 1.8B・NPU」；還沒翻過是 null。 */
        var shown: String? = null
            private set

        override suspend fun lines(texts: List<String>, context: List<ContextLine>) =
            if (cloud) null else graph.translator.translateLines(texts, context, UseCase.VIDEO_SUBTITLE, choice)

        override suspend fun one(text: String, from: Lang, context: List<ContextLine>): Translation =
            try {
                graph.translator.translate(
                    text, from, from.other, context, Purpose.SUBTITLE, UseCase.VIDEO_SUBTITLE,
                    useCache = false, choice = choice, cloudOnly = cloud,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (cloud) throw e
                val spec = runCatching { modelFor(choice, main) }.getOrNull()
                if (spec != null && graph.llmBackend.refusal(graph.models.primaryFile(spec).path) != null) throw VideoJobException(NPU_STUCK_MESSAGE)
                throw e
            }

        override fun offCpu(t: Translation): Boolean {
            val off = !t.local || graph.translator.lastOnNpu
            // 實際用什麼翻的寫在卡片上（自動挑到的、NPU 失敗改用 CPU 的都看得到）
            val name = t.engineLabel.removePrefix("本機・").replace("（NPU）", "") + if (!t.local) "" else if (off) "・NPU" else "・CPU"
            if (name != shown) {
                // 中途換了（NPU 失敗改用 CPU、借用別的模型）也記一筆
                if (shown != null) log.w(id, "翻譯改用 $name（原本是 $shown）")
                shown = name
                store.update(id) {
                    it.copy(translatorName = if (mixed) it.translatorName else name, translatingTogether = if (off) it.translatingTogether else false)
                }
            }
            return off
        }
    }

    /** 語音辨識在哪裡算（「詳細」用）。[model] 是 null 時沒有合適的本機模型，用的是雲端。 */
    private fun asrDevice(model: ModelSpec?): String = when {
        model == null -> "雲端"
        model.asrArch == AsrArch.SENSE_VOICE_ACCEL -> graph.asr.accelUsed?.label ?: "NPU"
        else -> "CPU"
    }

    /** 沒有本機語音模型、改用雲端辨識時的名稱；沒開雲端語音辨識是 null。 */
    private fun cloudAsrName(): String? = graph.settings.current.takeIf { it.cloudAsrUsable }?.cloudAsrModel?.ifBlank { null }

    // ── 第一階段：辨識 ───────────────────────────────────────────

    private suspend fun recognize(
        id: String,
        uri: Uri,
        lang: Lang?,
        model: ModelSpec?,
        from: RecognitionCheckpoint,
        clock: Clock,
        lane: TranslateLane,
        /** 又辨識出一段了（已經放進 [lane]）。 */
        onCues: () -> Unit,
    ): RecognitionCheckpoint {
        val segments = ArrayList(from.segments)
        val durationMs = AtomicLong(store.get(id)?.durationMs ?: 0L)
        fun fraction(positionMs: Long): Float {
            val total = durationMs.get()
            return if (total > 0) (positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
        }
        enter(id) {
            it.copy(
                phase = VideoJobPhase.RECOGNIZING,
                error = null,
                note = null,
                finishedAt = null,
                etaMs = null,
                recognitionProgress = fraction(from.resumeMs),
                recognizedCount = segments.size,
                asrModelName = model?.name ?: cloudAsrName(),
                asrDevice = asrDevice(model),
                elapsedMs = clock.elapsed(),
            )
        }
        log.i(id, "辨識語音開始：${store.get(id)?.asrWhere() ?: "照設定"}")
        lane.publish()
        if (segments.isNotEmpty()) onCues()
        clock.startPhase(fraction(from.resumeMs))

        // 離結尾還很遠就讀不到資料了（在解碼的執行緒上通知）
        val truncatedAt = AtomicLong(-1L)
        val audio = VideoAudioDecoder.decode(context, uri, from.resumeMs, lang, onTruncated = { truncatedAt.set(it) }) { info ->
            // 這時才知道影片多長（在解碼的執行緒上）
            durationMs.set(info.durationMs)
            store.update(id) { it.copy(durationMs = info.durationMs, recognitionProgress = fraction(from.resumeMs), audioReady = true) }
            clock.startPhase(fraction(from.resumeMs))
            log.i(id, "取出聲音：讀得到，全長 ${timeLabel(info.durationMs)}")
        }

        var position = from.resumeMs
        var savedAt = from.resumeMs
        // 辨識有多快（「詳細」裡的幾倍速）：這次掃過多長的影片、花了多久
        var countedAt = SystemClock.elapsedRealtime()
        var deviceKnown = false
        recognizer.recognize(audio, from.resumeMs, lang, model, pace = { pace(id, Work.RECOGNIZE, it) }).collect { event ->
            alive()
            when (event) {
                is RecognitionEvent.Recognized -> {
                    // 先存檔再更新畫面：存檔裡有的才算數
                    store.appendSegment(id, event.segment)
                    segments += event.segment
                    val count = segments.size
                    // 模型載好之後才知道實際在哪裡算（自動時可能從 NPU 退到 GPU、CPU）
                    val device = if (deviceKnown) null else asrDevice(model)
                    deviceKnown = true
                    store.update(id) { it.copy(recognizedCount = count, elapsedMs = clock.elapsed(), asrDevice = device ?: it.asrDevice) }
                    lane.show(CueBuilder.build(segments))
                    lane.publish()
                    onCues()
                }
                is RecognitionEvent.Position -> {
                    val advanced = max(0L, event.positionMs - position)
                    position = max(position, event.positionMs)
                    // 很久都沒有人說話時（片頭、配樂）也要記錄掃到哪裡了
                    if (position - savedAt >= STATE_SAVE_INTERVAL_MS) {
                        store.saveRecognitionState(id, RecognitionState(position))
                        savedAt = position
                    }
                    val progress = fraction(position)
                    val t = SystemClock.elapsedRealtime()
                    val wall = t - countedAt
                    countedAt = t
                    store.update(id) {
                        it.copy(
                            recognitionProgress = max(progress, it.recognitionProgress),
                            elapsedMs = clock.elapsed(),
                            stats = it.stats.recognized(advanced, wall),
                        )
                    }
                }
            }
        }
        store.get(id)?.let { job ->
            val speed = job.stats.recognizeSpeed?.let { "，%.1f 倍速".format(it) }.orEmpty()
            log.i(id, "辨識語音結束：${segments.size} 段$speed")
        }
        val cutAt = truncatedAt.get()
        if (cutAt >= 0 && abs(cutAt - from.truncatedAtMs) > SAME_PLACE_MS) {
            // 第一次在這裡中斷：可能只是儲存空間暫時讀不到，先停下來讓使用者再試一次
            store.saveRecognitionState(id, RecognitionState(position, complete = false, truncatedAtMs = cutAt))
            throw VideoJobException(
                "影片讀到 ${timeLabel(cutAt)} 就讀不下去了（全長 ${timeLabel(durationMs.get())}）。" +
                    "可能是檔案不完整，或儲存空間暫時讀不到。按「重試」再試一次；還是一樣的話，會用讀得到的部分做字幕",
            )
        }
        // 同一個地方連續兩次都讀不下去：影片就只到這裡，用讀得到的部分做字幕
        store.saveRecognitionState(
            id,
            RecognitionState(if (cutAt >= 0) position else max(position, durationMs.get()), complete = true, truncatedAtMs = cutAt),
        )
        return RecognitionCheckpoint(segments, position, complete = true, truncatedAtMs = cutAt)
    }

    // ── 翻譯 ────────────────────────────────────────────────────

    /** 第二階段：把辨識時還沒翻到的（和上次失敗的）翻完。 */
    private suspend fun translate(id: String, cues: List<SubtitleCue>, lane: TranslateLane, clock: Clock): List<SubtitleCue> {
        lane.retryFailed()
        startTranslating(id, cues, lane, clock)
        lane.run(complete = true)
        store.get(id)?.let { job ->
            val speed = job.stats.linesPerSecond?.let { "，每秒 %.1f 句".format(it) }.orEmpty()
            log.i(id, "翻譯結束：${lane.cues.size} 句$speed" + if (job.failedCues > 0) "，${job.failedCues} 句沒翻成功" else "")
        }
        return lane.cues
    }

    /** 語音全部辨識完了，換到翻譯階段（邊辨識邊翻時，這時翻譯可能還在追）。已經在翻譯階段就不用再換。 */
    private suspend fun startTranslating(id: String, cues: List<SubtitleCue>, lane: TranslateLane, clock: Clock) {
        lane.show(cues)
        if (store.get(id)?.phase == VideoJobPhase.TRANSLATING) return lane.publish()
        enter(id) {
            it.copy(
                phase = VideoJobPhase.TRANSLATING,
                error = null,
                note = null,
                finishedAt = null,
                etaMs = null,
                recognitionProgress = 1f,
                elapsedMs = clock.elapsed(),
            )
        }
        lane.publish()
        clock.startPhase(store.get(id)?.translationProgress ?: 0f)
        store.get(id)?.let { log.i(id, "翻譯開始：還有 ${it.totalCues - it.translatedCues}／${it.totalCues} 句・${it.translatorName ?: "照設定"}") }
    }

    // ── 存檔與匯出 ───────────────────────────────────────────────

    private suspend fun save(id: String, cues: List<SubtitleCue>, clock: Clock) {
        enter(id) {
            it.copy(phase = VideoJobPhase.SAVING, translationProgress = 1f, etaMs = null, heat = null, elapsedMs = clock.elapsed())
        }
        val job = store.get(id) ?: return
        alive()
        log.i(id, "儲存字幕開始：${cues.size} 句")
        val (outputs, exportNote) = exportLock.withLock {
            withContext(Dispatchers.IO) {
                store.saveCues(id, cues)
                writeMain(job, cues, job.options.outputMode)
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
                heat = null,
                totalCues = cues.size,
                translatedCues = cues.size,
                failedCues = cues.count { c -> c.failed },
                failure = null,
                elapsedMs = clock.elapsed(),
                finishedAt = System.currentTimeMillis(),
            )
        }
        log.i(id, "完成：存了 ${outputs.count { !it.extra }} 個檔" + (note?.let { "（${it.replace('\n', '；')}）" } ?: ""))
    }

    /**
     * 用已經完成的工作的結果重新產生字幕檔並匯出（不用重新辨識、翻譯）。
     * @param mode 換一種輸出方式；null = 維持原本的
     * @return 更新後的工作；工作不存在或還沒完成時回傳 null
     */
    suspend fun reexport(jobId: String, mode: SrtMode? = null, docTarget: String? = null): VideoJob? {
        val job = store.get(jobId)?.takeIf { it.phase == VideoJobPhase.DONE } ?: return null
        return exportLock.withLock {
            withContext(Dispatchers.IO) {
                val cues = store.loadCues(jobId) ?: return@withContext null
                val target = mode ?: job.options.outputMode
                val options = job.options.copy(outputMode = target, docTarget = docTarget ?: job.options.docTarget)
                val (outputs, note) = writeMain(job.copy(options = options), cues, target)
                store.update(jobId, save = true) {
                    if (it.phase != VideoJobPhase.DONE) {
                        it
                    } else {
                        it.copy(outputs = outputs, note = note, options = it.options.copy(outputMode = target, docTarget = options.docTarget))
                    }
                }
            }
        }
    }

    /**
     * 另外多存一個檔（原本的留著）：文件換一種格式或換成對照；錄音多存一份字幕檔（[srt]）。
     * @return 這次存好的檔；工作還在處理或沒有內容時是 null
     */
    suspend fun exportExtra(jobId: String, mode: SrtMode, docTarget: String? = null, srt: Boolean = false): List<SavedSubtitle>? = exportLock.withLock {
        withContext(Dispatchers.IO) {
            val job = store.get(jobId)?.takeIf { it.canExport } ?: return@withContext null
            val cues = store.exportCues(job)
            if (cues.isEmpty()) return@withContext null
            val before = job.outputs.map { it.fileName }.toSet()
            val (outputs, note) = when {
                job.kind == JobKind.DOCUMENT -> writeDocument(job, cues, JobImport.output(mode), docTarget, extra = true)
                srt -> writeAndExport(job, SrtWriter.files(SubtitlePaths.baseName(job.displayName), cues, mode, job.options.sourceLang), extra = true)
                else -> return@withContext null
            }
            store.update(jobId, save = true) { it.copy(outputs = outputs, note = note ?: it.note) }
            outputs.filter { it.fileName !in before || it.extra }.takeLast(2)
        }
    }

    /**
     * 用留下來的辨識結果和任一份譯文，照 [layout] 匯出字幕檔，不用重新辨識、翻譯。
     * @param replace true：取代影片旁邊原本的字幕檔；false：另外多存一份
     * @return 這次存好的檔；工作還在處理或沒有內容時是 null
     */
    suspend fun export(jobId: String, layout: SubtitleLayout, replace: Boolean): List<SavedSubtitle>? = exportLock.withLock {
        withContext(Dispatchers.IO) {
            val job = store.get(jobId)?.takeIf { it.canExport } ?: return@withContext null
            val names = job.tracks().toMap()
            val used = layout.files.flatten()
            if (used.any { it !in names }) return@withContext null
            val composer = SubtitleComposer(store.exportCues(job), used.mapNotNull { it.version }.associateWith { store.loadTranslations(jobId, it) })
            // 字幕檔翻譯：原本的字幕檔就在旁邊，檔名要加上譯文的語言才不會撞名
            val base = if (job.kind == JobKind.SUBTITLE) JobImport.subtitleBase(job.displayName, job.options.to) else SubtitlePaths.baseName(job.displayName)
            val files = composer.files(base, layout, replace, job.options.from, job.options.to) { names.getValue(it) }
            val (outputs, note) = writeAndExport(job, files, extra = !replace)
            store.update(jobId, save = true) {
                it.copy(
                    outputs = outputs, note = note,
                    // 之後重翻、補翻失敗的句子時照同一種存（用到以前譯文的除外）
                    options = layout.mode?.takeIf { replace }?.let { m -> it.options.copy(outputMode = m) } ?: it.options,
                )
            }
            val saved = files.map { it.fileName }.toSet()
            outputs.filter { it.fileName in saved }
        }
    }

    /** 刪掉一個另外多存的字幕檔。 */
    suspend fun deleteExport(jobId: String, fileName: String) = exportLock.withLock {
        withContext(Dispatchers.IO) {
            val out = store.get(jobId)?.outputs?.firstOrNull { it.fileName == fileName && it.extra } ?: return@withContext
            out.exportedUri?.let { exporter.delete(Uri.parse(it)) }
            File(out.privatePath).delete()
            store.update(jobId, save = true) { it.copy(outputs = it.outputs.filterNot { o -> o.fileName == fileName && o.extra }) }
        }
    }

    /**
     * 把完成的字幕檔寫到使用者用「另存新檔」（ACTION_CREATE_DOCUMENT）選的位置。
     * @param fileName 要存哪一個檔
     */
    suspend fun saveCopyTo(jobId: String, destination: Uri, fileName: String): Boolean {
        val output = store.get(jobId)?.outputs?.firstOrNull { it.fileName == fileName } ?: return false
        return withContext(Dispatchers.IO) {
            runCatching { exporter.copyTo(File(output.privatePath), destination) }
                .onFailure { Log.w(TAG, "另存字幕檔失敗：${it.message}") }
                .isSuccess
        }
    }

    /**
     * 這個工作最主要的那個檔（重翻、補翻之後會被新的取代）：影片和字幕檔是 .srt，錄音是逐字稿，文件是翻好的文件。
     */
    private fun writeMain(job: VideoJob, cues: List<SubtitleCue>, mode: SrtMode): Pair<List<SavedSubtitle>, String?> = when (job.kind) {
        JobKind.VIDEO -> writeAndExport(job, SrtWriter.files(SubtitlePaths.baseName(job.displayName), cues, mode, job.options.sourceLang), extra = false)
        JobKind.SUBTITLE -> {
            // 原本的字幕檔就在旁邊，不用再存一份原文（「中文、原文各一個檔」當成只存中文）
            val one = if (mode == SrtMode.TWO_FILES || mode == SrtMode.SOURCE_ONLY) SrtMode.ZH_ONLY else mode
            writeAndExport(job, SrtWriter.files(JobImport.subtitleBase(job.displayName, job.options.to), cues, one, job.options.sourceLang), extra = false)
        }
        JobKind.RECORDING -> writeAndExport(job, listOf(TranscriptWriter.file(job.displayName, cues, mode)), extra = false)
        JobKind.DOCUMENT -> writeDocument(job, cues, JobImport.output(mode), job.options.docTarget, extra = false)
    }

    /**
     * 把翻好的文件存成檔案。和原檔同一種格式時是在原檔上換字（版面、圖片都留著），所以要讀得到原檔；
     * 讀不到（被刪掉、搬走）就改存成純文字，並且說一聲。
     */
    private fun writeDocument(job: VideoJob, cues: List<SubtitleCue>, output: DocOutput, wanted: String?, extra: Boolean): Pair<List<SavedSubtitle>, String?> {
        val source = DocFormat.of(job.displayName) ?: DocFormat.TXT
        val blocks = JobImport.blocks(cues)
        val uri = Uri.parse(job.uri)
        fun write(target: DocFormat): ByteArray = java.io.ByteArrayOutputStream().also { out ->
            DocWriter.write(source, target, { open(uri) }, blocks.sources, blocks.translations, output, out)
        }.toByteArray()
        var target = JobImport.target(source, wanted)
        var fallbackNote: String? = null
        val bytes = try {
            write(target)
        } catch (e: Exception) {
            if (target == DocFormat.TXT) throw e
            Log.w(TAG, "存成 ${target.label} 失敗，改存純文字：${e.message}")
            fallbackNote = "沒辦法存成 ${target.label}（${e.message ?: "讀不到原本的檔案"}），已改存成純文字"
            target = DocFormat.TXT
            write(target)
        }
        val label = (if (output == DocOutput.BILINGUAL) "對照" else "譯文") + "・" + target.label
        val kind = if (output == DocOutput.BILINGUAL) SubtitleKind.BILINGUAL else SubtitleKind.ZH
        val file = SrtFile(kind, JobImport.docFileName(job.displayName, target, output, job.options.to), "", label)
        val (outputs, note) = writeAndExport(job, listOf(file), extra, bytes = mapOf(file.fileName to bytes))
        return outputs to listOfNotNull(fallbackNote, note).joinToString("\n").ifBlank { null }
    }

    /**
     * 寫出字幕檔（私有空間一定有一份），再匯出到影片旁邊或下載資料夾。在背景執行緒上呼叫。
     * [extra] 是 false 時取代原本的，另外多存的留著。
     * @return 這個工作現在所有的字幕檔，和要給使用者看的提醒
     */
    private fun writeAndExport(
        job: VideoJob,
        files: List<SrtFile>,
        extra: Boolean,
        /** 不是文字的檔（epub、docx）：檔名 → 內容。有給的用這個，不用 [SrtFile.content] */
        bytes: Map<String, ByteArray> = emptyMap(),
    ): Pair<List<SavedSubtitle>, String?> {
        val merge = SubtitleOutputs.plan(job.outputs, files.map { it.fileName }, extra)
        val dir = store.outputDir(job.id)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("無法建立存放檔案的資料夾")
        for (old in merge.dropped) File(old.privatePath).delete()

        val location = exporter.locateVideo(Uri.parse(job.uri))
        val results = files.map { f ->
            val file = File(dir, f.fileName)
            bytes[f.fileName]?.let(file::writeBytes) ?: file.writeText(f.content, Charsets.UTF_8)
            val previous = job.outputs.firstOrNull { it.fileName == f.fileName }?.exportedUri?.let(Uri::parse)
            val exported = exporter.export(file, f.fileName, location, previous, fallbackDir = fallbackDir(job.kind))
            val saved = SavedSubtitle(
                kind = f.kind,
                fileName = f.fileName,
                privatePath = file.path,
                exportedUri = exported?.uri?.toString(),
                exportedPath = exported?.displayPath,
                nextToVideo = exported?.nextToVideo ?: false,
                label = f.label,
                extra = f.fileName in merge.asExtra,
            )
            saved to exported
        }
        // 換了輸出方式之後用不到的舊檔（自己之前匯出的）拿掉，免得播放器載到舊的
        val kept = (results.map { it.first } + merge.kept).mapNotNull { it.exportedUri }.toSet()
        for (old in merge.dropped) {
            val uri = old.exportedUri ?: continue
            if (uri !in kept) exporter.delete(Uri.parse(uri))
        }
        val video = job.kind == JobKind.VIDEO
        val note = when {
            results.any { it.second == null } ->
                (if (video) "字幕" else "檔案") + "存在 App 裡了，但無法存到手機的共用儲存空間；可以用「分享」或「另存新檔」取出"
            // 影片的字幕要在影片旁邊播放器才會自動載入，所以不在旁邊要說；其他的本來就是自己打開，說存在哪裡就好（卡片上有寫）
            video && results.any { it.second?.nextToVideo == false } ->
                "無法存在影片旁邊（看不出影片的位置，或系統不允許 App 在那個資料夾建立檔案），已改存到「下載/翻譯飯糰字幕」"
            video && results.any { it.second?.renamed == true } ->
                "影片旁邊已經有同名的字幕檔，新的字幕存成了另一個檔名，播放器不會自動載入"
            else -> null
        }
        return (merge.kept + results.map { it.first }).sortedBy { it.extra } to note
    }

    companion object {
        private const val TAG = "VideoSubtitleRunner"

        /** 沒辦法存在原檔旁邊時改存哪裡。 */
        internal fun fallbackDir(kind: JobKind): String =
            if (kind == JobKind.VIDEO || kind == JobKind.SUBTITLE) SubtitlePaths.FALLBACK_DIR else SubtitlePaths.FALLBACK_DIR_FILES
        const val NPU_STUCK_MESSAGE = "NPU 沒有回應，先停下來了。做好的都有保留，按「重試」會重新開啟 App，從停下的地方接著翻"
        const val CANCELLED_MESSAGE = "已取消，可以按「繼續」從停下來的地方接著做"

        private const val STATE_SAVE_INTERVAL_MS = 30_000L

        /** 兩次中斷的位置差不到這麼多，就當作是同一個地方。 */
        private const val SAME_PLACE_MS = 5_000L

        /** 83000 → 「1:23」 */
        internal fun timeLabel(ms: Long): String = VideoSubtitleTimes.label(ms)

        /** 同一時間只匯出一個工作的檔案（完成時的匯出和使用者按「重新匯出」不會撞在一起）。 */
        private val exportLock = Mutex()

        /** [spec] 能不能辨識 [lang]（null = 自動判斷，需要能辨識兩種語言、而且會自己判斷語言的模型）。 */
        fun supportsLanguage(spec: ModelSpec, lang: Lang?): Boolean =
            if (lang == null) spec.languages.size > 1 && spec.autoDetect else lang in spec.languages
    }
}
