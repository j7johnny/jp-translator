package tw.jptranslator.ui.subtitles

import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase

/*
 * 影片工作的文字（進度、順序、時間）。純文字，不碰畫面；影片轉字幕的各個畫面和「處理影片中」的說明共用。
 */

/** 顯示順序：正在處理的在最上面，再來是暫停的、排隊的（先排的先做），最後是結束的（新的在上）。 */
internal fun ordered(jobs: List<VideoJob>): List<VideoJob> {
    val running = jobs.filter { it.phase.active && it.phase != VideoJobPhase.QUEUED }
    val queued = jobs.filter { it.phase == VideoJobPhase.QUEUED }
    val paused = jobs.filter { it.phase == VideoJobPhase.PAUSED }
    val rest = jobs.filter { !it.phase.active && it.phase != VideoJobPhase.PAUSED }.asReversed()
    return running + paused + queued + rest
}

internal fun resumeLabel(job: VideoJob): String = if (job.phase == VideoJobPhase.DONE) "重翻失敗的句子" else "繼續"

internal fun progressText(job: VideoJob): String = buildString {
    when (job.phase) {
        VideoJobPhase.QUEUED -> append("等前面的影片處理完")
        VideoJobPhase.RECOGNIZING -> {
            append("辨識語音 ${(job.recognitionProgress * 100).toInt()}%")
            if (job.recognizedCount > 0) append("・已辨識 ${job.recognizedCount} 句")
            if (job.translatedCues > 0) append("・已翻 ${job.translatedCues} 句")
        }
        VideoJobPhase.TRANSLATING -> append("翻譯 ${job.translatedCues}／${job.totalCues} 句")
        else -> append(job.phase.label)
    }
    job.asrModelName?.takeIf { job.phase == VideoJobPhase.RECOGNIZING }?.let { append("・$it") }
    if (job.elapsedMs > 0) append("・已花 ${duration(job.elapsedMs)}")
    job.etaMs?.takeIf { it > 0 }?.let { append("・大約還要 ${duration(it)}") }
}

/** 用什麼翻、有沒有和辨識同時進行；還沒開始翻是 null。 */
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

/** 溫度的紀錄：「\n電池最高 41.2°C・其中降溫休息 3 分 5 秒」；沒有就是空的。 */
internal fun heatSummary(job: VideoJob): String {
    val parts = listOfNotNull(
        job.maxBatteryC?.let { "電池最高 ${"%.1f".format(it)}°C" },
        job.restMs.takeIf { it >= 1000 }?.let { "其中降溫休息 ${duration(it)}" },
    )
    return if (parts.isEmpty()) "" else "\n" + parts.joinToString("・")
}

/** 65000 → 「1 分 5 秒」 */
internal fun duration(ms: Long): String {
    val s = ms / 1000
    return when {
        s >= 3600 -> "${s / 3600} 小時 ${s % 3600 / 60} 分"
        s >= 60 -> "${s / 60} 分 ${s % 60} 秒"
        else -> "$s 秒"
    }
}

/** 字幕的時間：83000 → 「1:23」 */
internal fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
