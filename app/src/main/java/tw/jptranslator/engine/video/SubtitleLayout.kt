package tw.jptranslator.engine.video

import tw.jptranslator.core.Lang
import tw.jptranslator.models.shortModelName

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/** 字幕檔裡可以放的一種內容：辨識出來的原文，或某一份譯文（[version] 是 [TranslationVersion.id]，null 是現在這份）。 */
data class SubtitleTrack(val source: Boolean, val version: Int? = null) {
    companion object {
        val SOURCE = SubtitleTrack(source = true)
        val CURRENT = SubtitleTrack(source = false)
    }
}

/** 要匯出的組合。[bottom] 是 null 時只有一行；[separate]：上下兩行各存一個檔，不合在一起。 */
data class SubtitleLayout(val top: SubtitleTrack, val bottom: SubtitleTrack? = null, val separate: Boolean = false) {
    /** 每個檔裡由上到下放什麼。 */
    val files: List<List<SubtitleTrack>>
        get() = when {
            bottom == null || bottom == top -> listOf(listOf(top))
            separate -> listOf(listOf(top), listOf(bottom))
            else -> listOf(listOf(top, bottom))
        }

    /** 對應到哪一種平常的輸出方式；用到以前的譯文時沒有對應的。 */
    val mode: SrtMode?
        get() = SrtMode.entries.firstOrNull { m ->
            m.layout.files == files || (files.size == 2 && m.layout.files.toSet() == files.toSet())
        }
}

/** 介面上的說法 */
fun langName(lang: Lang): String = if (lang == Lang.JA) "日文" else "中文"

/** 自動判斷時可能兩種都有，叫「原文」。 */
fun sourceName(lang: Lang?): String = lang?.let(::langName) ?: "原文"

/** 字幕檔名用的語言代碼，播放器看得懂的。 */
private fun fileCode(lang: Lang) = if (lang == Lang.JA) "ja" else "zh-TW"

/** 一個工作可以匯出的內容和它們的名稱（名稱不會重複，也用在檔名上）。還沒有譯文的不列。 */
fun VideoJob.tracks(): List<Pair<SubtitleTrack, String>> {
    val out = ArrayList<Pair<SubtitleTrack, String>>()
    out += SubtitleTrack.SOURCE to sourceName(options.sourceLang)
    fun add(track: SubtitleTrack, translator: String?) {
        val name = translator?.let { shortModelName(it.removeSuffix("・CPU").removeSuffix("・NPU")) } ?: langName(options.to)
        val used = out.map { it.second }
        out += track to generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name-$it" }.first { it !in used }
    }
    if (translatedCues > failedCues) add(SubtitleTrack.CURRENT, translatorName)
    for (v in versions.asReversed()) if (v.lines > v.failed) add(SubtitleTrack(source = false, version = v.id), v.name)
    return out
}

/** 辨識做完、沒有在處理的都可以匯出（翻到一半的也行，沒翻的句子放原文）。 */
val VideoJob.canExport: Boolean
    get() = !phase.active && recognizedCount > 0 && (phase == VideoJobPhase.DONE || recognitionProgress >= 1f)

/** 把 [layout] 變成字幕檔。 */
class SubtitleComposer(
    private val cues: List<SubtitleCue>,
    /** 用到的以前的譯文 */
    private val versions: Map<Int, Map<Int, TranslatedLine>> = emptyMap(),
) {
    /** [cue] 在 [track] 裡的文字；還沒翻、沒翻成功是空的。 */
    fun text(track: SubtitleTrack, cue: SubtitleCue): String = when {
        track.source -> cue.source
        track.version == null -> cue.translation
        else -> versions[track.version]?.get(cue.index)?.takeIf { it.ok && it.source == cue.source }?.translation.orEmpty()
    }

    /** [track] 有幾句沒有內容。 */
    fun missing(track: SubtitleTrack): Int = cues.count { text(track, it).isBlank() }

    /** 一句字幕由上到下的每一行：沒有內容的、和上一行一樣的不放；都沒有時放原文。 */
    fun lines(tracks: List<SubtitleTrack>, cue: SubtitleCue): List<String> =
        tracks.map { SrtWriter.oneBlock(text(it, cue)) }.filter { it.isNotEmpty() }.distinct()
            .ifEmpty { listOf(SrtWriter.oneBlock(cue.source)) }

    /**
     * @param replace 取代影片旁邊的字幕檔：合成一個檔時和影片同名，播放器會自動載入；
     *   false 是另外多存，檔名後面加上內容（例如「第1話.日文+Sakura 14B.srt」）
     * @param nameOf 每一種內容的名稱（[VideoJob.tracks]）
     */
    fun files(baseName: String, layout: SubtitleLayout, replace: Boolean, from: Lang, to: Lang, nameOf: (SubtitleTrack) -> String): List<SrtFile> {
        val content = layout.files
        val oneTranslation = content.flatten().count { !it.source } == 1
        fun tag(t: SubtitleTrack) = when {
            t.source -> fileCode(from)
            // 兩個檔時照慣例用語言代碼，播放器才認得
            replace && oneTranslation -> fileCode(to)
            else -> SubtitlePaths.sanitize(nameOf(t))
        }
        return content.map { tracks ->
            val suffix = if (replace && content.size == 1) ".srt" else "." + tracks.joinToString("+") { if (tracks.size > 1) SubtitlePaths.sanitize(nameOf(it)) else tag(it) } + ".srt"
            SrtFile(
                kind = when {
                    tracks.size > 1 -> SubtitleKind.BILINGUAL
                    tracks[0].source -> SubtitleKind.SOURCE
                    else -> SubtitleKind.ZH
                },
                fileName = SubtitlePaths.withSuffix(baseName, suffix),
                content = SrtWriter.render(cues) { lines(tracks, it) },
                label = tracks.joinToString("＋", transform = nameOf),
            )
        }
    }
}

/** 存新的字幕檔時，原本的哪些留著、哪些拿掉。 */
class SubtitleOutputs private constructor(val kept: List<SavedSubtitle>, val dropped: List<SavedSubtitle>, /** 新存的裡面哪些算另外多存的 */ val asExtra: Set<String>) {
    companion object {
        /** [extra]：這次是另外多存的。同名的一定取代；和影片旁邊那份同名時，它還是影片旁邊那份。 */
        fun plan(outputs: List<SavedSubtitle>, names: List<String>, extra: Boolean): SubtitleOutputs {
            val (dropped, kept) = outputs.partition { it.fileName in names || (!extra && !it.extra) }
            val main = dropped.filter { !it.extra }.map { it.fileName }.toSet()
            return SubtitleOutputs(kept, dropped, if (extra) names.toSet() - main else emptySet())
        }
    }
}
