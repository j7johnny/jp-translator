package tw.jptranslator.ui.subtitles

import androidx.compose.runtime.Composable
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.EmptyState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier

@Composable
internal fun Todo(title: String) {
    FeaturePage(title) { padding -> EmptyState(Icons.Outlined.Construction, "$title（重做中）", Modifier.padding(padding)) }
}

/** 「字幕」分頁裡的兩個子頁。 */
enum class SubtitlesPage(val label: String) {
    /** 邊播邊翻：浮在畫面上的即時字幕 */
    LIVE("即時字幕"),

    /** 手機裡的影片慢慢轉成 .srt 字幕檔 */
    VIDEO("影片轉字幕"),
}

@Composable
fun SubtitlesScreen(autoStart: Boolean = false, onAutoStartConsumed: () -> Unit = {}, page: SubtitlesPage, onPage: (SubtitlesPage) -> Unit) = Todo("字幕")
