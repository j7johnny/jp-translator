package tw.jptranslator.ui.subtitles

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.nav.LocalAppNav

/** 影片轉字幕現在在哪一層：工作清單、某個工作的逐句內容、某個工作的各版對照。[depth] 決定轉場往哪邊滑。 */
private data class VideoLayer(val depth: Int, val jobId: String?)

/**
 * 影片轉字幕（「更多 → 影片轉字幕」推進來的頁面）：工作清單，點一個工作換成它的逐句內容；專業模式還能換成各版譯文的對照。
 * 各部分在 VideoSubtitlePage.kt、VideoTranscriptPage.kt、VideoComparePage.kt。
 */
@Composable
fun VideoSubtitleScreen(kind: JobKind = JobKind.VIDEO) {
    val nav = LocalAppNav.current
    // 狀態放在這一層：打開逐句內容再回來，選好的東西和捲到的位置都還在；選檔的結果也才收得到
    val video = rememberVideoPageState(kind)
    val jobs by VideoSubtitleBus.jobs.collectAsState()
    val pro = isProMode()

    // 工作被移除就回到清單；對照是專業模式的，切回簡易就收起來
    val openId = video.openId?.takeIf { id -> jobs.any { it.id == id } }
    val compareId = video.compareId?.takeIf { id -> pro && jobs.any { it.id == id && it.versions.isNotEmpty() } }
    val layer = when {
        compareId != null -> VideoLayer(2, compareId)
        openId != null -> VideoLayer(1, openId)
        else -> VideoLayer(0, null)
    }
    AnimatedContent(
        targetState = layer,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            // 推進去：新的一頁從右邊滑進來；退回來：往右邊滑出去
            val dir = if (targetState.depth >= initialState.depth) 1 else -1
            (slideInHorizontally(tween(260)) { dir * it / 6 } + fadeIn(tween(200, delayMillis = 60))) togetherWith
                (slideOutHorizontally(tween(200)) { -dir * it / 6 } + fadeOut(tween(90)))
        },
        label = "video",
    ) { shown ->
        val job = shown.jobId?.let { id -> jobs.firstOrNull { it.id == id } }
        when {
            shown.depth == 2 && job != null -> VideoComparePage(job, onClose = { video.compare(null) })
            shown.depth == 1 && job != null ->
                VideoTranscriptPage(job, onClose = { video.open(null) }, onCompare = { video.compare(job.id) })
            // 轉場到一半、工作剛好被移除：留白到轉場結束
            shown.jobId != null -> Box(Modifier.fillMaxSize())
            else -> Scaffold(
                topBar = {
                    Column {
                        AppTopBar(kind.text.title, onBack = nav.back) { VideoActions(kind) }
                        VideoContextBar(video)
                    }
                },
                bottomBar = { VideoActionBar(video) },
            ) { padding -> VideoContent(video, padding) }
        }
    }

    if (video.optionsOpen) VideoOptionsSheet(video)
    if (video.recording) RecordSheet(onDone = video.recorded, onDismiss = video.stopRecording)
}
