package tw.jptranslator.ui.subtitles

import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.engine.video.PauseReason
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.asrWhere
import tw.jptranslator.engine.video.langName
import java.util.Locale

/*
 * 影片工作的文字（進度、順序、時間、暫停和失敗的說明、專業模式的「詳細」）。
 * 純文字，不碰畫面；影片轉字幕的各個畫面和「處理影片中」的說明共用。
 */

/** 顯示順序：正在處理的在最上面，再來是暫停的、排隊的（先排的先做），最後是結束的（新的在上）。 */
internal fun ordered(jobs: List<VideoJob>): List<VideoJob> {
    val running = jobs.filter { it.phase.active && it.phase != VideoJobPhase.QUEUED }
    val queued = jobs.filter { it.phase == VideoJobPhase.QUEUED }
    val paused = jobs.filter { it.phase == VideoJobPhase.PAUSED }
    val rest = jobs.filter { !it.phase.active && it.phase != VideoJobPhase.PAUSED }.asReversed()
    return running + paused + queued + rest
}

/** 排隊中的各是第幾部（正在處理的算第 1 部）：工作 id → 順序。 */
internal fun queueOrder(jobs: List<VideoJob>): Map<String, Int> {
    val ahead = jobs.count { it.phase.running }
    return jobs.filter { it.phase == VideoJobPhase.QUEUED }.mapIndexed { i, job -> job.id to ahead + i + 1 }.toMap()
}

/** 接著做的那顆按鈕：失敗的是「重試」，做完但有幾句沒翻成功的是只重翻那幾句。 */
internal fun resumeLabel(job: VideoJob): String = when (job.phase) {
    VideoJobPhase.DONE -> "重翻失敗的句子"
    VideoJobPhase.FAILED -> "重試"
    else -> "繼續"
}

/** 「日文 → 中文」；自動判斷語言的是「自動判斷 → 中文」。 */
internal fun langLine(job: VideoJob): String =
    "${job.options.sourceLang?.let(::langName) ?: "自動判斷"} → ${langName(job.options.to)}"

/** 0.416 → 41（無條件捨去：還沒做完不會寫成 100）。加一點點是因為 0.29f × 100 這種會算成 28.999998。 */
internal fun percent(fraction: Float): Int = (fraction.coerceIn(0f, 1f) * 100 + 0.001f).toInt()

/**
 * 檔名下面那一行：這個狀態下最想知道的一件事（處理中是還要多久）。
 * [queuePosition]：排隊中的是第幾部。
 */
internal fun subtitleLine(job: VideoJob, queuePosition: Int? = null): String = when (job.phase) {
    VideoJobPhase.QUEUED -> "排隊中" + (queuePosition?.let { "・第 $it 部" } ?: "")
    VideoJobPhase.RECOGNIZING, VideoJobPhase.TRANSLATING, VideoJobPhase.SAVING -> langLine(job) + "・" + when {
        job.phase == VideoJobPhase.SAVING -> "正在存檔"
        job.heatLevel == HeatLevel.STOP -> "降溫中，涼了會自己繼續"
        job.etaMs != null && job.etaMs > 0 -> remaining(job.etaMs)
        job.elapsedMs >= 1000 -> "已經做了 ${duration(job.elapsedMs)}"
        else -> "準備中"
    }
    VideoJobPhase.PAUSED -> "已暫停・做到 ${percent(job.overallProgress)}%"
    VideoJobPhase.CANCELLED -> "已取消・做到 ${percent(job.overallProgress)}%"
    VideoJobPhase.FAILED -> failureShort(job)
    VideoJobPhase.DONE -> "${job.totalCues} 句・花了 ${duration(job.elapsedMs)}" +
        if (job.failedCues > 0) "・${job.failedCues} 句沒翻成功" else ""
}

/** 「還要約 12 分鐘」。不到一分鐘的不寫秒數：估計沒有那麼準。 */
internal fun remaining(ms: Long): String {
    val minutes = (ms + 59_999) / 60_000
    return when {
        minutes <= 1 -> "還要不到 1 分鐘"
        minutes >= 60 -> "還要約 ${minutes / 60} 小時 ${minutes % 60} 分"
        else -> "還要約 $minutes 分鐘"
    }
}

/** 為什麼暫停、接下來可以做什麼。 */
internal fun pauseText(job: VideoJob): String = when (job.pauseReason) {
    PauseReason.USER -> "你按了暫停。做好的都有存起來，按「繼續」從這裡接著做。"
    // 電量低的訊息裡有當時剩多少
    PauseReason.BATTERY -> job.error ?: "電量太低，先停下來了。充電後按「繼續」會從停下的地方接著做"
    PauseReason.RESTART -> "NPU 沒有回應，要重新開啟 App 才能接著翻。按「繼續」會自己重新開啟。"
    null -> (if (job.kind.imported) "" else "已辨識 ${job.recognizedCount} 句、") + "翻好 ${job.translatedCues} 句，按「繼續」從這裡接著做。"
}

/** 失敗時停在哪裡，一行：「停在辨識語音 12:03」「停在翻譯第 132 句」。 */
internal fun failureShort(job: VideoJob): String {
    val f = job.failure ?: return "失敗・做到 ${percent(job.overallProgress)}%"
    return when (f.step) {
        VideoJobPhase.RECOGNIZING -> if (job.kind.imported) "停在讀取檔案" else "停在辨識語音" + (f.atMs?.let { " ${clock(it)}" } ?: "")
        VideoJobPhase.TRANSLATING -> "停在翻譯" + (f.cue?.let { "第 $it 句" } ?: "")
        VideoJobPhase.SAVING -> "停在存檔"
        else -> "還沒開始就停了"
    }
}

/** 處理中的進度，一行字（通知、逐句內容頁、「處理影片中」的說明用）。[pro]：專業模式才寫模型名稱。 */
internal fun progressText(job: VideoJob, pro: Boolean = false): String = buildString {
    when (job.phase) {
        VideoJobPhase.QUEUED -> append("等前面的處理完")
        VideoJobPhase.RECOGNIZING -> if (job.kind.imported) append("讀取檔案") else {
            append("辨識語音 ${percent(job.recognitionProgress)}%")
            if (job.recognizedCount > 0) append("・已辨識 ${job.recognizedCount} 句")
            if (job.translatedCues > 0) append("・已翻 ${job.translatedCues} 句")
        }
        VideoJobPhase.TRANSLATING -> append("翻譯 ${job.translatedCues}／${job.totalCues} 句")
        else -> append(job.phase.label)
    }
    if (pro) job.asrModelName?.takeIf { job.phase == VideoJobPhase.RECOGNIZING }?.let { append("・$it") }
    if (job.elapsedMs > 0) append("・已花 ${duration(job.elapsedMs)}")
    job.etaMs?.takeIf { it > 0 }?.let { append("・大約還要 ${duration(it)}") }
}

/** 用什麼翻、有沒有和辨識同時進行；還沒開始翻是 null。裡面有模型名稱，只有專業模式用。 */
internal fun translatorText(job: VideoJob): String? {
    val name = job.translatorName ?: return null
    val how = when {
        job.phase != VideoJobPhase.RECOGNIZING -> ""
        job.translatingTogether == true -> "，和辨識同時進行"
        job.translatingTogether == false -> "。翻譯也要用 CPU，所以等辨識完才翻；翻譯改用 NPU 就能同時進行"
        else -> ""
    }
    return "翻譯：$name$how"
}

/** 溫度的紀錄：「電池最高 41.2°C・其中降溫休息 3 分 5 秒」；沒有就是 null。 */
internal fun heatSummary(job: VideoJob): String? = listOfNotNull(
    job.maxBatteryC?.let { "電池最高 ${"%.1f".format(Locale.US, it)}°C" },
    job.restMs.takeIf { it >= 1000 }?.let { "其中降溫休息 ${duration(it)}" },
).joinToString("・").ifEmpty { null }

/**
 * 專業模式的「詳細」（設計規格 S14）：每個步驟用的模型和運算位置、辨識是影片長度的幾倍速、翻譯每秒幾句、
 * 因為溫度放慢或暫停了幾次多久、失敗時是哪一段哪一步。一項一行。
 */
internal fun detailLines(job: VideoJob): List<String> {
    val s = job.stats
    val lines = ArrayList<String>()
    if (!job.kind.imported) lines += "辨識：" + listOfNotNull(
        job.asrWhere() ?: "還沒開始",
        s.recognizeSpeed?.let {
            "%.1f 倍速（影片 %s／用了 %s）".format(Locale.US, it, clock(s.audioMs), duration(s.recognizeMs - s.recognizeRestMs))
        },
    ).joinToString("｜")
    lines += "翻譯：" + listOfNotNull(
        job.translatorName ?: "還沒開始",
        s.linesPerSecond?.let { "每秒 %.1f 句（%d 句／%s）".format(Locale.US, it, s.lines, duration(s.translateMs)) },
        when (job.translatingTogether.takeIf { !job.kind.imported }) {
            true -> "和辨識同時"
            false -> "等辨識完才翻"
            null -> null
        },
    ).joinToString("｜")
    lines += "溫度：" + (
        listOfNotNull(
            if (s.slowCount > 0 || s.slowMs > 0) "放慢 ${s.slowCount} 次・共休息 ${duration(s.slowMs)}" else null,
            if (s.stopCount > 0 || s.stopMs > 0) "暫停降溫 ${s.stopCount} 次・共 ${duration(s.stopMs)}" else null,
        ).joinToString("｜").ifEmpty { "沒有放慢或暫停" }
        ) + (job.maxBatteryC?.let { "｜最高 %.1f°C".format(Locale.US, it) } ?: "")
    val f = job.failure
    if (f != null && job.phase == VideoJobPhase.FAILED) {
        lines += "失敗：" + f.step.label + when {
            f.atMs != null -> "，停在 ${clock(f.atMs)}／全長 ${clock(job.durationMs)}"
            f.cue != null -> "，停在第 ${f.cue} 句／共 ${job.totalCues} 句"
            f.step == VideoJobPhase.QUEUED -> "之前（還沒開始）"
            else -> ""
        }
    }
    return lines
}

/** 這個工作可以整段複製的紀錄：現在的狀態、「詳細」的幾行、發生過的事。不含原文和譯文。 */
internal fun jobReport(job: VideoJob): String = buildString {
    append(job.displayName).append('\n')
    append("狀態：").append(job.phase.label).append("・").append(subtitleLine(job)).append('\n')
    append("進度：辨識 ${percent(job.recognitionProgress)}%・翻譯 ${percent(job.translationProgress)}%")
    append("（${job.translatedCues}／${job.totalCues} 句，${job.failedCues} 句沒翻成功）・已花 ${duration(job.elapsedMs)}\n")
    detailLines(job).forEach { append(it).append('\n') }
    job.error?.let { append("訊息：").append(it).append('\n') }
    if (job.log.isNotEmpty()) {
        append("── 紀錄（最近 ${job.log.size} 行）──\n")
        job.log.forEach { append(it).append('\n') }
    }
}.trimEnd()

/** 65000 → 「1 分 5 秒」 */
internal fun duration(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return when {
        s >= 3600 -> "${s / 3600} 小時 ${s % 3600 / 60} 分"
        s >= 60 -> "${s / 60} 分 ${s % 60} 秒"
        else -> "$s 秒"
    }
}

/** 字幕的時間：83000 → 「1:23」 */
internal fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
