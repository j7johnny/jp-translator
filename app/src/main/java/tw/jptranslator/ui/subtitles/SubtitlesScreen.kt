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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.FeaturePage

/** 「字幕」分頁裡的兩個子頁。 */
enum class SubtitlesPage(val label: String) {
    /** 邊播邊翻：浮在畫面上的即時字幕 */
    LIVE("即時字幕"),

    /** 手機裡的影片慢慢轉成 .srt 字幕檔 */
    VIDEO("影片轉字幕"),
}

/**
 * 「字幕」分頁：標題列下面切換兩個子頁，各自有情境列、內容和貼底的主要按鈕（見 LiveSubtitlePage.kt、VideoSubtitlePage.kt）。
 * [autoStart]：從捷徑或快速設定方塊進來時，打開這一頁就直接開始即時字幕。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubtitlesScreen(
    autoStart: Boolean = false,
    onAutoStartConsumed: () -> Unit = {},
    page: SubtitlesPage,
    onPage: (SubtitlesPage) -> Unit,
) {
    // 兩個子頁的狀態都放在這一層：切換子頁、打開逐句內容再回來，選好的東西和捲到的位置都還在；
    // 要權限、選檔的結果也才收得到（畫面被系統重建時，接收的那一邊要一直都在）
    val live = rememberLiveSubtitleState(autoStart, onAutoStartConsumed)
    val video = rememberVideoPageState()
    val jobs by VideoSubtitleBus.jobs.collectAsState()
    val videoRunning by VideoSubtitleBus.running.collectAsState()
    // 處理影片時即時字幕不能用（語音辨識和 NPU 都被影片佔著）
    val liveBusy = page == SubtitlesPage.LIVE && videoRunning

    // 點了某個工作：在字幕分頁裡換成它的逐句內容（工作被移除就回到清單）
    val openId = video.openId?.takeIf { id -> page == SubtitlesPage.VIDEO && jobs.any { it.id == id } }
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
            else -> FeaturePage(
                "字幕",
                actions = {
                    when {
                        liveBusy -> {}
                        page == SubtitlesPage.LIVE -> LiveActions()
                        else -> VideoActions()
                    }
                },
                context = {
                    Column {
                        PrimaryTabRow(selectedTabIndex = page.ordinal) {
                            SubtitlesPage.entries.forEach { p ->
                                Tab(
                                    selected = p == page,
                                    onClick = { onPage(p) },
                                    text = { Text(if (p == SubtitlesPage.VIDEO && videoRunning) "${p.label}・處理中" else p.label, maxLines = 1) },
                                )
                            }
                        }
                        when {
                            liveBusy -> {}
                            page == SubtitlesPage.LIVE -> LiveContextBar(live, Modifier.padding(top = 8.dp))
                            else -> VideoContextBar(video, Modifier.padding(top = 8.dp))
                        }
                    }
                },
                bottomBar = {
                    when {
                        liveBusy -> {}
                        page == SubtitlesPage.LIVE -> LiveActionBar(live)
                        else -> VideoActionBar(video)
                    }
                },
            ) { padding ->
                when {
                    liveBusy -> Column(
                        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                    ) {
                        VideoBusyCard("即時字幕")
                    }
                    page == SubtitlesPage.LIVE -> LiveContent(live, padding)
                    else -> VideoContent(video, padding)
                }
            }
        }
    }

    if (video.optionsOpen) VideoOptionsSheet(video)
}
