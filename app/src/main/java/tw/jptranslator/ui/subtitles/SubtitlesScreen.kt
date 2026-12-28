package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.FeaturePage

/**
 * 「字幕」分頁：只有即時字幕（選聲音來源、按開始）。影片轉字幕在「更多」裡（見 [VideoSubtitleScreen]）。
 * [autoStart]：從捷徑或快速設定方塊進來時，打開這一頁就直接開始即時字幕。
 */
@Composable
fun SubtitlesScreen(
    autoStart: Boolean = false,
    onAutoStartConsumed: () -> Unit = {},
) {
    // 狀態放在這一層：要權限的結果才收得到（畫面被系統重建時，接收的那一邊要一直都在）
    val live = rememberLiveSubtitleState(autoStart, onAutoStartConsumed)
    // 處理影片時即時字幕不能用（語音辨識和 NPU 都被影片佔著）
    val busy by VideoSubtitleBus.running.collectAsState()
    FeaturePage(
        "字幕",
        actions = { if (!busy) LiveActions() },
        context = { if (!busy) LiveContextBar(live) },
        bottomBar = { if (!busy) LiveActionBar(live) },
    ) { padding ->
        if (busy) {
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                VideoBusyCard("即時字幕")
            }
        } else {
            LiveContent(live, padding)
        }
    }
}
