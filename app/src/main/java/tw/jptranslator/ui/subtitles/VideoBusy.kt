package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.common.Button
import tw.jptranslator.ui.common.LocalAppNav
import tw.jptranslator.ui.common.OutlinedButton
import tw.jptranslator.ui.common.ScreenHeader
import tw.jptranslator.ui.theme.paper
import tw.jptranslator.ui.theme.plain

/** 影片轉字幕處理中時，代替「[title]」這一頁：說明為什麼不能用，可以直接在這裡暫停影片。 */
@Composable
fun VideoBusyScreen(title: String) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(title)
        VideoBusyCard(title, Modifier.padding(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoBusyCard(feature: String, modifier: Modifier = Modifier) {
    val nav = LocalAppNav.current
    val jobs by VideoSubtitleBus.jobs.collectAsState()
    val job = jobs.firstOrNull { it.phase.running }
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().paper().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("影片轉字幕處理中，「$feature」先停用", style = MaterialTheme.typography.titleMedium)
        Text(
            "處理影片會用滿語音辨識和 NPU。這時翻別的、換模型或改設定，會更燙、更慢，也可能讓影片中斷。要用的話先暫停影片，之後會從停下來的地方接著做。",
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
        if (job != null) {
            Text(job.displayName, style = MaterialTheme.typography.titleSmall.plain(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            ProgressLine(job.overallProgress)
            Text(progressText(job), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            job.heat?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
        } else {
            Text("正在停下來，等手上這一段做完…", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { VideoSubtitleService.pause() }, enabled = job != null) { Text("暫停影片，先用這個") }
            OutlinedButton(onClick = nav.openVideo) { Text("看處理進度") }
        }
    }
}
