package tw.jptranslator.ui.subtitles

import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.engine.video.HeatRule
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.TranslatedLine
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.slow
import tw.jptranslator.models.shortModelName
import tw.jptranslator.service.VideoSubtitleService
import java.util.Locale

/*
 * 影片工作的進度怎麼畫（設計規格 S7）：步驟條、時間軸、溫度和電量的量表、多版本對照。
 * 這裡只有計算，不碰畫面（畫在 VideoMeters.kt、VideoComparePage.kt），可以直接做單元測試。
 */

// ── 步驟條 ──────────────────────────────────────────────────

/** 一個步驟現在的樣子。 */
internal enum class StepState {
    /** 做完了（打勾） */
    DONE,

    /** 正在做（寫百分比；算不出百分比的轉圈） */
    ACTIVE,

    /** 還沒輪到 */
    TODO,

    /** 做到一半停著（暫停、取消） */
    STOPPED,

    /** 在這一步失敗 */
    FAILED,
}

/** 步驟條的一格。[percent]：做到百分之幾；null 是算不出來或不用寫。 */
internal data class JobStep(val label: String, val state: StepState, val percent: Int? = null)

/** 步驟條的四格：取出聲音、辨識語音、翻譯、存檔。 */
internal fun steps(job: VideoJob): List<JobStep> {
    val phase = job.phase
    val past = phase == VideoJobPhase.TRANSLATING || phase == VideoJobPhase.SAVING || phase == VideoJobPhase.DONE
    val audioDone = past || job.audioReady || job.recognitionProgress > 0f || job.recognizedCount > 0
    val recognized = past || job.recognitionProgress >= 1f
    val translated = phase == VideoJobPhase.SAVING || phase == VideoJobPhase.DONE ||
        (recognized && job.totalCues > 0 && job.translatedCues >= job.totalCues)
    val saved = phase == VideoJobPhase.DONE
    val done = listOf(audioDone, recognized, translated, saved)
    // 做到一半的百分比；不知道影片多長時辨識算不出來
    val part = listOf(
        null,
        if (job.durationMs > 0) percent(job.recognitionProgress).coerceAtMost(99) else null,
        if (job.translatedCues > 0 || job.translationProgress > 0f) percent(job.translationProgress).coerceAtMost(99) else null,
        null,
    )
    // 已經動工的步驟（翻譯可能和辨識同時進行）
    val started = listOf(
        true,
        audioDone,
        phase == VideoJobPhase.TRANSLATING || job.translatedCues > 0,
        phase == VideoJobPhase.SAVING,
    )
    val first = done.indexOf(false)
    // 失敗在哪一格：有記下來的照記的；沒有的（舊版留下來的）、或那一格其實做完了，當作第一個沒做完的
    val failedAt = when (job.failure?.step) {
        VideoJobPhase.RECOGNIZING -> if (audioDone) 1 else 0
        VideoJobPhase.TRANSLATING -> 2
        VideoJobPhase.SAVING -> 3
        VideoJobPhase.QUEUED -> -1
        else -> first
    }.let { if (it >= 0 && done[it]) first else it }
    // 翻譯要等辨識完才接著翻（兩邊都用 CPU）：先前翻的那些停著
    val translationWaits = phase == VideoJobPhase.RECOGNIZING && job.translatingTogether == false
    return STEP_LABELS.mapIndexed { i, label ->
        val partly = started[i] && part[i] != null
        val state = when {
            done[i] -> StepState.DONE
            phase.running -> when {
                !started[i] -> StepState.TODO
                i == 2 && translationWaits -> StepState.STOPPED
                else -> StepState.ACTIVE
            }
            phase == VideoJobPhase.QUEUED -> StepState.TODO
            phase == VideoJobPhase.FAILED -> if (i == failedAt) StepState.FAILED else if (partly) StepState.STOPPED else StepState.TODO
            // 暫停、取消：第一個沒做完的，和已經動工的那幾格
            else -> if (i == first || partly) StepState.STOPPED else StepState.TODO
        }
        JobStep(label, state, part[i].takeIf { state != StepState.DONE && state != StepState.TODO })
    }
}

private val STEP_LABELS = listOf("取出聲音", "辨識語音", "翻譯", "存檔")

/** 步驟條唸出來的樣子（螢幕閱讀器）：「取出聲音完成，辨識語音 62%，翻譯 41%，存檔還沒開始」。 */
internal fun stepsSpoken(steps: List<JobStep>): String = steps.joinToString("，") { s ->
    s.label + when (s.state) {
        StepState.DONE -> "完成"
        StepState.ACTIVE -> s.percent?.let { " $it%" } ?: "進行中"
        StepState.TODO -> "還沒開始"
        StepState.STOPPED -> "停在" + (s.percent?.let { " $it%" } ?: "這裡")
        StepState.FAILED -> "失敗"
    }
}

// ── 時間軸 ──────────────────────────────────────────────────

/** 時間軸：整條是影片長度；[recognized] 是辨識好的範圍、[translated] 是翻好的範圍（都是 0～1，翻好的不會超過辨識好的）。 */
internal data class Timeline(val recognized: Float, val translated: Float)

internal fun timeline(job: VideoJob): Timeline {
    if (job.phase == VideoJobPhase.DONE) return Timeline(1f, 1f)
    val recognized = job.recognitionProgress.coerceIn(0f, 1f)
    return Timeline(recognized, job.translationProgress.coerceIn(0f, recognized))
}

// ── 溫度量表 ────────────────────────────────────────────────

/** 溫度量表的三段。 */
internal enum class HeatZone(val label: String) {
    FULL("全速"),
    SLOW("放慢"),
    STOP("暫停降溫"),
}

internal fun heatZone(level: HeatLevel?): HeatZone = when {
    level == HeatLevel.STOP -> HeatZone.STOP
    level?.slow == true -> HeatZone.SLOW
    else -> HeatZone.FULL
}

/**
 * 指針在量表上的位置（0～1；三段一樣寬）。
 * 在哪一段照 [level]（系統的溫度狀態也會讓它放慢，不是只看電池溫度），段內的位置才照電池溫度；
 * 讀不到溫度就放在那一段的中間。
 */
internal fun heatPointer(level: HeatLevel?, batteryC: Float?): Float {
    val zone = heatZone(level)
    val (from, to) = when (zone) {
        HeatZone.FULL -> GAUGE_MIN_C to HeatRule.WARM_C
        HeatZone.SLOW -> HeatRule.WARM_C to HeatRule.STOP_C
        HeatZone.STOP -> HeatRule.STOP_C to GAUGE_MAX_C
    }
    val inside = if (batteryC == null) 0.5f else ((batteryC - from) / (to - from)).coerceIn(ZONE_EDGE, 1f - ZONE_EDGE)
    return (zone.ordinal + inside) / HeatZone.entries.size
}

private const val GAUGE_MIN_C = 28f
private const val GAUGE_MAX_C = 50f

/** 指針不貼在段的邊上，免得看不出在哪一段。 */
private const val ZONE_EDGE = 0.1f

/** 量表上面那一行：「38.0°C・正常」「41.5°C・放慢中」「45.0°C・暫停降溫中」。 */
internal fun heatTitle(level: HeatLevel?, batteryC: Float?): String {
    val state = when (heatZone(level)) {
        HeatZone.FULL -> if (level == null) "量測中" else "正常"
        HeatZone.SLOW -> "放慢中"
        HeatZone.STOP -> "暫停降溫中"
    }
    return (batteryC?.let { "%.1f°C・".format(Locale.US, it) } ?: "溫度・") + state
}

/** 量表下面那一句：現在因為溫度在做什麼、要不要做什麼。 */
internal fun heatAdvice(level: HeatLevel?, charging: Boolean?): String? = when (level) {
    HeatLevel.WARM -> "有點熱，稍微放慢。"
    HeatLevel.HOT -> "偏熱，做一半休息一半。" + if (charging == true) "邊充電比較熱，可以先拔掉。" else ""
    HeatLevel.STOP -> "太熱，先停下來降溫，涼了會自己繼續。" + if (charging == true) "邊充電比較熱，可以先拔掉。" else ""
    else -> null
}

// ── 電量量表 ────────────────────────────────────────────────

/** 電量低於這個百分比（而且沒在充電）會先停下來。 */
internal const val LOW_BATTERY = VideoSubtitleService.LOW_BATTERY_PERCENT

/** 量表上面那一行：「64%・充電中」「64%・使用電池」「12%・電量低」。 */
internal fun batteryTitle(percent: Int?, charging: Boolean?): String = when {
    percent == null -> "電量・讀取中"
    charging == true -> "$percent%・充電中"
    percent < LOW_BATTERY -> "$percent%・電量低"
    else -> "$percent%・使用電池"
}

/** 電量會不會讓工作停下來（低於 [LOW_BATTERY]% 而且沒在充電）。 */
internal fun batteryLow(percent: Int?, charging: Boolean?): Boolean = VideoSubtitleService.tooLow(percent, charging)

// ── 對照所有版本 ────────────────────────────────────────────

/** 對照頁的一份譯文。[versionId]：以前的哪一份；null 是現在正式的這一份。 */
internal data class CompareVersion(val index: Int, val versionId: Int?, val name: String) {
    /** 字母標記：A、B、C… */
    val letter: String get() = ('A' + index).toString()
    val current: Boolean get() = versionId == null
}

/** 這個工作的每一份譯文：現在這份是 A，再來是以前的（新的在前）。 */
internal fun compareVersions(job: VideoJob): List<CompareVersion> {
    val names = listOf<Pair<Int?, String>>(null to (job.translatorName?.let(::versionName) ?: "現在這份（還沒開始翻）")) +
        job.versions.asReversed().map { it.id to versionName(it.name) }
    return names.mapIndexed { i, (id, name) -> CompareVersion(i, id, name) }
}

/** 「Hy-MT3 1.8B（翻譯專用）・NPU」→「Hy-MT3 1.8B・NPU」 */
internal fun versionName(raw: String): String {
    val device = listOf("・CPU", "・NPU").firstOrNull { raw.endsWith(it) }.orEmpty()
    return shortModelName(raw.removeSuffix(device)) + device
}

/** 一句裡面翻得一樣的幾份。[versions]：是哪幾份（[CompareVersion.index]）。 */
internal data class CompareGroup(val versions: List<Int>, val kind: Kind, val text: String = "") {
    enum class Kind { TEXT, FAILED, MISSING }
}

/** 對照頁的一句：時間和原文，下面每一種譯文一行。[differs]：至少有兩份翻得不一樣。 */
internal data class CompareRow(val cue: SubtitleCue, val groups: List<CompareGroup>) {
    val differs: Boolean get() = groups.count { it.kind == CompareGroup.Kind.TEXT } > 1
}

/**
 * 把每一句在各份譯文裡的內容排好：翻得一樣的合成一行。
 * [cues] 帶著現在這一份的譯文；[others] 是以前的每一份（順序和 [compareVersions] 去掉第一個之後一樣）。
 * 原文對不上的（重新辨識過）不算有翻。
 */
internal fun compareRows(cues: List<SubtitleCue>, others: List<Map<Int, TranslatedLine>>): List<CompareRow> = cues.map { cue ->
    val current = when {
        cue.translation.isNotBlank() -> CompareGroup.Kind.TEXT to cue.translation.trim()
        cue.failed -> CompareGroup.Kind.FAILED to ""
        else -> CompareGroup.Kind.MISSING to ""
    }
    val all = listOf(current) + others.map { lines ->
        val line = lines[cue.index]?.takeIf { it.source == cue.source }
        when {
            line == null -> CompareGroup.Kind.MISSING to ""
            !line.ok || line.translation.isBlank() -> CompareGroup.Kind.FAILED to ""
            else -> CompareGroup.Kind.TEXT to line.translation.trim()
        }
    }
    // 照第一次出現的順序分組：A 一定在最上面
    val groups = LinkedHashMap<Pair<CompareGroup.Kind, String>, MutableList<Int>>()
    all.forEachIndexed { i, key -> groups.getOrPut(key) { ArrayList() } += i }
    CompareRow(cue, groups.map { (key, who) -> CompareGroup(who, key.first, key.second) })
}
