package tw.jptranslator.ui.subtitles

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleService
import tw.jptranslator.service.SubtitleSource
import tw.jptranslator.ui.common.EngineStatusBar
import tw.jptranslator.ui.common.Pill
import tw.jptranslator.ui.theme.forLang

@Composable
fun SubtitlesScreen(onOpenModels: () -> Unit) {
    val context = LocalContext.current
    val g = App.graph
    val running by SubtitleBus.running.collectAsState()
    val status by SubtitleBus.status.collectAsState()
    val lines by SubtitleBus.lines.collectAsState()
    val partial by SubtitleBus.partial.collectAsState()
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()

    var source by rememberSaveable { mutableStateOf(SubtitleSource.PLAYBACK) }
    var autoLang by rememberSaveable { mutableStateOf(false) }
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    // 從系統設定回來時重新檢查懸浮視窗權限
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            canOverlay = Settings.canDrawOverlays(context)
        }
    }

    val lang: Lang? = if (autoLang) null else Lang.JA
    val hasAsr = remember(states, settings, autoLang) { g.asr.hasLocalModel(lang) || settings.cloudAsrEnabled }

    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            SubtitleService.start(context, SubtitleSource.PLAYBACK, lang, result.resultCode, result.data)
        } else {
            Toast.makeText(context, "需要允許「螢幕錄製／投放」才能擷取手機播放的聲音（只會錄聲音，不會錄畫面）", Toast.LENGTH_LONG).show()
        }
    }

    fun launch() {
        if (source == SubtitleSource.PLAYBACK) {
            val mpm = context.getSystemService(MediaProjectionManager::class.java)
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
            projectionLauncher.launch(intent)
        } else {
            SubtitleService.start(context, SubtitleSource.MIC, lang)
        }
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { launch() }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            Toast.makeText(context, "需要麥克風／錄音權限才能擷取聲音", Toast.LENGTH_LONG).show()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launch()
        }
    }

    fun start() {
        when {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> launch()
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(lines.size, lines.lastOrNull()?.translation) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.size - 1)
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            EngineStatusBar()
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!running) {
                item { Intro() }
                if (!hasAsr) {
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.WarningAmber, null)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("還沒有日文語音辨識模型", fontWeight = FontWeight.Bold)
                                    Text("建議下載 SenseVoice（239 MB）或日文專用的 ReazonSpeech。", style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = onOpenModels) { Text("去下載") }
                            }
                        }
                    }
                }
                item { OptionsCard(source, { source = it }, autoLang, { autoLang = it }, canOverlay, context) }
            }
            if (lines.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("字幕紀錄", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { SubtitleBus.clear() }) { Text("清除") }
                    }
                }
            }
            items(lines, key = { it.id }) { line ->
                Column {
                    if (settings.subtitleShowOriginal) {
                        Text(line.source, style = MaterialTheme.typography.bodySmall.forLang(line.from), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        line.translation.ifEmpty { "…" },
                        style = MaterialTheme.typography.titleMedium.forLang(Lang.ZH),
                        color = if (line.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            if (running && partial.isNotBlank()) {
                item {
                    Text(partial, style = MaterialTheme.typography.bodyMedium.forLang(Lang.JA), color = MaterialTheme.colorScheme.outline)
                }
            }
        }

        if (status.isNotBlank()) {
            Text(
                status,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        Button(
            onClick = { if (running) SubtitleService.stop(context) else start() },
            modifier = Modifier.fillMaxWidth().padding(12.dp).height(56.dp),
            enabled = running || hasAsr,
            colors = if (running) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary) else ButtonDefaults.buttonColors(),
        ) {
            Icon(if (running) Icons.Outlined.Stop else Icons.Outlined.ClosedCaption, null)
            Spacer(Modifier.width(8.dp))
            Text(if (running) "停止字幕" else "開始字幕", style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun Intro() {
    Column {
        Text("影音即時中文字幕", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "開啟後切到 YouTube、TVer、Podcast 等任何 App 播放日文影音，畫面上會浮出中文字幕。" +
                "字幕可以拖曳移動、點一下切換顯示原文。也可以改用麥克風，聽車站廣播、電視或導覽。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "註：部分 App 會禁止其他程式擷取聲音（例如 Netflix 等有版權保護的串流），這時請改用「麥克風」來源。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun OptionsCard(
    source: SubtitleSource,
    onSource: (SubtitleSource) -> Unit,
    autoLang: Boolean,
    onAutoLang: (Boolean) -> Unit,
    canOverlay: Boolean,
    context: android.content.Context,
) {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("聲音來源", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SubtitleSource.entries.forEach { s -> Pill(s.label, s == source, { onSource(s) }) }
            }
            Text("語言", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("日文", !autoLang, { onAutoLang(false) })
                Pill("自動判斷（中日混合）", autoLang, { onAutoLang(true) })
            }
            HorizontalDivider()
            if (!canOverlay) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "要在其他 App 上顯示字幕，需要開啟「顯示在其他應用程式上層」權限。沒開的話字幕只會顯示在這一頁。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                            )
                        }
                    }) { Text("去開啟") }
                }
            }
            Text("字幕大小：${settings.subtitleFontSp} sp", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.subtitleFontSp.toFloat(),
                onValueChange = { v -> g.settings.update { it.copy(subtitleFontSp = v.toInt()) } },
                valueRange = 14f..40f,
                steps = 25,
            )
            Text("背景不透明度：${(settings.subtitleOpacity * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.subtitleOpacity,
                onValueChange = { v -> g.settings.update { it.copy(subtitleOpacity = v) } },
                valueRange = 0.2f..1f,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("同時顯示日文原文", Modifier.weight(1f))
                Switch(settings.subtitleShowOriginal, { v -> g.settings.update { it.copy(subtitleShowOriginal = v) } })
            }
        }
    }
}
