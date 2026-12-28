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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.nav.LocalAppNav

/**
 * 影片轉字幕（「更多 → 影片轉字幕」推進來的頁面）：工作清單，點一個工作換成它的逐句內容。
 * 各部分在 VideoSubtitlePage.kt、VideoTranscriptPage.kt。
 */
@Composable
fun VideoSubtitleScreen() {
    val nav = LocalAppNav.current
    // 狀態放在這一層：打開逐句內容再回來，選好的東西和捲到的位置都還在；選檔的結果也才收得到
    val video = rememberVideoPageState()
    val jobs by VideoSubtitleBus.jobs.collectAsState()

    // 點了某個工作：換成它的逐句內容（工作被移除就回到清單）
    val openId = video.openId?.takeIf { id -> jobs.any { it.id == id } }
    AnimatedContent(
        targetState = openId,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            // 推進去：新的一頁從右邊滑進來；退回來：往右邊滑出去
            val dir = if (targetState != null) 1 else -1
            (slideInHorizontally(tween(260)) { dir * it / 6 } + fadeIn(tween(200, delayMillis = 60))) togetherWith
                (slideOutHorizontally(tween(200)) { -dir * it / 6 } + fadeOut(tween(90)))
        },
        label = "transcript",
    ) { id ->
        val job = id?.let { shown -> jobs.firstOrNull { it.id == shown } }
        when {
            job != null -> VideoTranscriptPage(job, onClose = { video.open(null) })
            // 轉場到一半、工作剛好被移除：留白到轉場結束
            id != null -> Box(Modifier.fillMaxSize())
            else -> Scaffold(
                topBar = {
                    Column {
                        AppTopBar("影片轉字幕", onBack = nav.back) { VideoActions() }
                        VideoContextBar(video)
                    }
                },
                bottomBar = {
                    // 這一頁下面沒有底部導覽列：主要按鈕自己避開系統的導覽列
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                        Box(Modifier.navigationBarsPadding()) { VideoActionBar(video) }
                    }
                },
            ) { padding -> VideoContent(video, padding) }
        }
    }

    if (video.optionsOpen) VideoOptionsSheet(video)
}
