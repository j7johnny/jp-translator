package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Movie
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.ui.nav.LocalAppNav

/**
 * 影片轉字幕處理中時，代替「[title]」這一頁：說明為什麼不能用，可以直接在這裡暫停影片。
 * [onBack]：推進去的頁面（設定裡的）要有返回鍵。
 */
@Composable
fun VideoBusyScreen(title: String, onBack: (() -> Unit)? = null) {
    Scaffold(topBar = { AppTopBar(if (onBack == null) title else "正在背景處理", onBack = onBack) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            VideoBusyCard(title)
        }
    }
}

/** 說明＋目前這部影片的進度＋〔暫停影片〕〔看進度〕。 */
@Composable
fun VideoBusyCard(feature: String, modifier: Modifier = Modifier) {
    val nav = LocalAppNav.current
    val jobs by VideoSubtitleBus.jobs.collectAsState()
    val job = jobs.firstOrNull { it.phase.running }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // 在跑的可能是影片、字幕檔、錄音或文件，說法跟著換
        val what = job?.kind?.text?.item ?: "影片"
        EmptyState(
            job?.kind?.text?.icon ?: Icons.Outlined.Movie,
            "正在處理$what，「$feature」先停用",
            body = "處理${what}會把手機的運算能力用滿。先暫停就能用，之後會從停下來的地方接著做。",
        )
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = PagePadding),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (job != null) {
                    Text(job.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // 和影片轉字幕那一頁同一條時間軸：淺色是辨識好的，深色是翻好的
                    TimelineBar(timeline(job), job.durationMs, legend = false, imported = job.kind.imported)
                    Text(subtitleLine(job), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    heatAdvice(job.heatLevel, job.charging)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Text("正在停下來，等手上這一段做完…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = PagePadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { VideoSubtitleService.pause() }, Modifier.fillMaxWidth(), enabled = job != null) { Text("暫停") }
            OutlinedButton(onClick = { nav.openTool(job?.kind ?: JobKind.VIDEO) }, Modifier.fillMaxWidth()) { Text("看處理進度") }
        }
    }
}
