package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Settings
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SliderItem
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.theme.OnImage
import tw.jptranslator.ui.theme.forLang

/*
 * 即時字幕頁標題列上的兩個面板：字幕樣式、使用說明。
 * 面板的內容都是拿狀態就能畫的（[SubtitleStyleContent]、[LiveHelpContent]）；ModalBottomSheet 只是薄薄一層包起來。
 */

private enum class LivePanel { NONE, STYLE, HELP }

/** 標題列上的動作：字幕樣式、使用說明。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LiveActions() {
    val g = App.graph
    var panel by rememberSaveable { mutableStateOf(LivePanel.NONE) }
    IconButton(onClick = { panel = LivePanel.STYLE }) { Icon(Icons.Outlined.Tune, "字幕樣式") }
    IconButton(onClick = { panel = LivePanel.HELP }) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "使用說明") }
    when (panel) {
        LivePanel.STYLE -> ModalBottomSheet(onDismissRequest = { panel = LivePanel.NONE }) {
            val settings by g.settings.state.collectAsState()
            SubtitleStyleContent(settings) { change -> g.settings.update(change) }
        }
        LivePanel.HELP -> ModalBottomSheet(onDismissRequest = { panel = LivePanel.NONE }) { LiveHelpContent() }
        LivePanel.NONE -> {}
    }
}

/**
 * 浮動字幕的樣子。字幕顯示中也可以調整，浮動字幕馬上跟著變。
 * 簡易模式只有大小和要不要顯示原文；專業模式（[Settings.proMode]）多背景的不透明度，
 * 有開除錯資訊（[Settings.showDebug]）時再多「在字幕上顯示除錯資訊」。
 */
@Composable
internal fun SubtitleStyleContent(settings: Settings, onChange: ((Settings) -> Settings) -> Unit) {
    SheetColumn {
        SheetHeader("字幕樣式", "字幕顯示中也可以調整，馬上看得到效果。")
        SubtitlePreview(settings, Modifier.padding(horizontal = PagePadding))
        SliderItem(
            "字幕大小",
            value = settings.subtitleFontSp.toFloat(),
            onValueChange = { v -> onChange { it.copy(subtitleFontSp = v.roundToInt()) } },
            valueRange = 14f..40f,
            valueLabel = "${settings.subtitleFontSp} sp",
            steps = 25,
        )
        SwitchItem(
            "同時顯示原文",
            checked = settings.subtitleShowOriginal,
            onCheckedChange = { v -> onChange { it.copy(subtitleShowOriginal = v) } },
            body = "譯文上面多一行聽到的原文。在字幕上點一下也可以切換。",
        )
        if (settings.proMode) {
            SliderItem(
                "背景不透明度",
                value = settings.subtitleOpacity,
                onValueChange = { v -> onChange { it.copy(subtitleOpacity = v) } },
                valueRange = 0.2f..1f,
                valueLabel = "${(settings.subtitleOpacity * 100).toInt()}%",
                body = "越低越看得到後面的影片，字也越不清楚。",
            )
        }
        if (settings.showDebug) {
            SwitchItem(
                "在字幕上顯示除錯資訊",
                checked = settings.subtitleDebugLine,
                onCheckedChange = { v -> onChange { it.copy(subtitleDebugLine = v) } },
                body = "字幕下面多一行：語音和翻譯用的模型、各花多久、延遲。字幕右上角的 ⋮ 也可以開關。",
            )
        }
    }
}

/** 照現在的設定畫一塊字幕的樣子。底色和浮動字幕一樣固定用深色（不跟主題），後面墊一塊中間色當作影片。 */
@Composable
private fun SubtitlePreview(settings: Settings, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.outline, MaterialTheme.shapes.medium)
            .padding(12.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(OnImage.scrim.copy(alpha = settings.subtitleOpacity.coerceIn(0f, 1f)), MaterialTheme.shapes.medium)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            if (settings.subtitleShowOriginal) {
                Text(
                    "まもなく電車が参ります。",
                    style = MaterialTheme.typography.bodyMedium.forLang(Lang.JA),
                    fontSize = (settings.subtitleFontSp * 0.68f).sp,
                    lineHeight = (settings.subtitleFontSp * 0.68f * 1.3f).sp,
                    color = OnImage.contentDim,
                    maxLines = 1,
                )
            }
            Text(
                "列車即將進站。",
                style = MaterialTheme.typography.titleMedium.forLang(Lang.ZH),
                fontSize = settings.subtitleFontSp.sp,
                lineHeight = (settings.subtitleFontSp * 1.3f).sp,
                color = OnImage.content,
                maxLines = 2,
            )
        }
    }
}

/** 使用說明：怎麼開始、字幕怎麼操作、收不到聲音怎麼辦。 */
@Composable
internal fun LiveHelpContent() {
    SheetColumn {
        SheetHeader("怎麼用字幕", "把手機正在播放的聲音，或現場的聲音，變成浮在畫面上的中文字幕。")
        HelpRow(Icons.Outlined.PlayCircle, "選聲音來源，按「開始字幕」", "選「手機播放的聲音」時系統會問一次要不要擷取；只取聲音，不看畫面。")
        HelpRow(Icons.Outlined.ClosedCaption, "切到要看的 App", "字幕浮在最上面，聽到一句、翻一句。")
        HelpRow(Icons.Outlined.OpenWith, "字幕可以操作", "拖曳可以移動；點一下切換顯示原文；按 ✕ 停止。")
        HelpRow(Icons.Outlined.Mic, LiveText.NETFLIX_TITLE, LiveText.NETFLIX_BODY)
        HelpRow(
            Icons.Outlined.ViewAgenda,
            "更快開始",
            "把「${stringResource(R.string.tile_subtitles)}」加到快速設定面板：看影片時從上方往下拉，點一下就能開始或停止。",
        )
    }
}

/** 說明裡的一項：圖示、一句標題、一兩句說明。 */
@Composable
private fun HelpRow(icon: ImageVector, title: String, body: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = PagePadding + 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
