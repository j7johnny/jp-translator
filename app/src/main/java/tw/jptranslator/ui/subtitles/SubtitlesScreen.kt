package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
 * 「字幕」分頁（設計規格 S5）：只有即時字幕——選聲音來源、按開始。影片轉字幕在「更多」裡（見 [VideoSubtitleScreen]），這一頁沒有它的任何東西。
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
    LivePage(
        ui = live.ui,
        calls = live.calls,
        perms = live.perms,
        busy = busy,
        listState = live.listState,
        onMic = live.grantMic,
        onOverlay = live.grantOverlay,
        onNotify = live.grantNotify,
    )
}

/**
 * 整頁的樣子，拿狀態就能畫。一次只會是下面其中一種：
 * - [busy]（影片處理中）：整頁停用，可以直接在這裡暫停影片。
 * - 權限還沒給齊（[perms]）：整頁只有權限引導，不顯示操作畫面。已經在執行中的不擋（要讓人按得到停止）。
 * - 平常：標題列（字幕樣式、使用說明）＋語言＋內容＋貼底的主要按鈕。
 *
 * [setup]：缺模型時內容最上面的卡片；預設是真的準備卡，畫面測試可以換掉。
 */
@Composable
internal fun LivePage(
    ui: LiveUi,
    calls: LiveCalls,
    perms: LivePerms = LivePerms(),
    busy: Boolean = false,
    listState: LazyListState = rememberLazyListState(),
    onMic: () -> Unit = {},
    onOverlay: () -> Unit = {},
    onNotify: () -> Unit = {},
    setup: @Composable (Modifier) -> Unit = { LiveSetup(it) },
) {
    val guide = !busy && !perms.allGranted && !ui.running
    val usable = !busy && !guide
    FeaturePage(
        "字幕",
        actions = { if (usable) LiveActions() },
        context = if (usable) ({ LiveContextBar(ui, calls.onLang) }) else null,
        bottomBar = { if (usable) LiveActionBar(ui, calls) },
    ) { padding ->
        when {
            busy -> Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                VideoBusyCard("即時字幕")
            }
            guide -> LivePermissionGuide(perms, onMic, onOverlay, onNotify, Modifier.padding(padding))
            else -> LiveContent(ui, calls, padding, listState, setup)
        }
    }
}
