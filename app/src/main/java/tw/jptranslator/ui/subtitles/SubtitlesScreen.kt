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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Smartphone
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.service.QuickTiles
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.service.SubtitleService
import tw.jptranslator.service.SubtitleSource
import tw.jptranslator.ui.common.BigActionButton
import tw.jptranslator.ui.common.ChoiceCard
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.LocalAppNav
import tw.jptranslator.ui.common.NoticeCard
import tw.jptranslator.ui.common.ScreenHeader
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.common.StateKind
import tw.jptranslator.ui.common.StatePill
import tw.jptranslator.ui.common.TipCard
import tw.jptranslator.ui.common.findActivity
import tw.jptranslator.ui.theme.forLang
import tw.jptranslator.ui.theme.langColor

/**
 * 「字幕」分頁。[autoStart]：從捷徑或快速設定方塊進來時，打開這一頁就直接開始。
 */
@Composable
fun SubtitlesScreen(autoStart: Boolean = false, onAutoStartConsumed: () -> Unit = {}) {
    val context = LocalContext.current
    val g = App.graph
    val nav = LocalAppNav.current
    val running by SubtitleBus.running.collectAsState()
    val status by SubtitleBus.status.collectAsState()
    val lines by SubtitleBus.lines.collectAsState()
    val partial by SubtitleBus.partial.collectAsState()
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()

    // 來源和語言記在設定裡：下次、或從快速設定方塊開始時，用的是上次的選擇
    val source = if (settings.subtitleUseMic) SubtitleSource.MIC else SubtitleSource.PLAYBACK
    val autoLang = settings.subtitleAutoLang
    var showLook by rememberSaveable { mutableStateOf(false) }
    // 從捷徑、快速設定方塊開始的：開始之後自動退到背景，回到原本在看的 App
    var leaveAfterStart by remember { mutableStateOf(false) }
    fun started() {
        if (leaveAfterStart) {
            leaveAfterStart = false
            context.findActivity()?.moveTaskToBack(true)
        }
    }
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
            started()
        } else {
            leaveAfterStart = false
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
            started()
        }
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { launch() }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) {
            leaveAfterStart = false
            Toast.makeText(context, "需要麥克風／錄音權限才能擷取聲音", Toast.LENGTH_LONG).show()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launch()
        }
    }

    fun start() {
        when {
            !hasAsr -> nav.openSpeechModels()
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> launch()
        }
    }

    LaunchedEffect(autoStart) {
        if (autoStart) {
            onAutoStartConsumed()
            if (!SubtitleBus.running.value) {
                // 沒有懸浮視窗權限時字幕只會顯示在這一頁，那就留在 App 裡
                leaveAfterStart = hasAsr && Settings.canDrawOverlays(context)
                start()
            }
        }
    }

    fun openOverlaySettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            )
        }
    }

    val listState = rememberLazyListState()
    // 有新字幕時自動捲到最下面；但使用者自己往上捲（例如要調字幕外觀）之後就不要一直拉回來，
    // 等他捲回最下面才繼續跟
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        // 只有手指真的拖動清單才算「使用者往上捲」；自動捲動被下一句字幕打斷不算
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow = false }
    }
    LaunchedEffect(listState) {
        snapshotFlow { !listState.isScrollInProgress && !listState.canScrollForward }
            .collect { restingAtBottom -> if (restingAtBottom) follow = true }
    }
    LaunchedEffect(running) { if (running) follow = true }
    LaunchedEffect(lines.size, lines.lastOrNull()?.translation, partial) {
        val count = listState.layoutInfo.totalItemsCount
        if (running && follow && count > 0) listState.animateScrollToItem(count - 1)
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("字幕")

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Text("影音字幕", style = MaterialTheme.typography.headlineSmall) }

            // 現在的狀態：聆聽中、出錯，或是還沒開始
            item {
                when {
                    running && (status.isBlank() || status.startsWith("正在聽")) ->
                        StatePill(StateKind.LIVE, status.ifBlank { "聆聽中…" }.removeSuffix("…") + "・切到其他 App 也會顯示字幕")
                    status.isNotBlank() -> StatePill(StateKind.ERROR, status)
                    else -> Text(
                        "播放日文影音時，畫面上浮出中文字幕；字幕可以拖曳，點一下切換顯示原文。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!running) {
                if (!hasAsr) {
                    item {
                        NoticeCard(
                            "建議下載 SenseVoice（239 MB），或日文更準的 Parakeet 日文。",
                            title = "還沒有日文語音辨識模型",
                            actionLabel = "去下載",
                            onAction = nav.openSpeechModels,
                        )
                    }
                }
                item { GroupLabel("聲音來源") }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ChoiceCard(
                            Icons.Outlined.Smartphone,
                            "手機聲音",
                            "YouTube、TVer、Podcast 等任何 App 播放的聲音。",
                            selected = source == SubtitleSource.PLAYBACK,
                            onClick = { g.settings.update { it.copy(subtitleUseMic = false) } },
                            modifier = Modifier.weight(1f),
                        )
                        ChoiceCard(
                            Icons.Outlined.Mic,
                            "麥克風",
                            "車站廣播、電視、導覽；禁止擷取聲音的 App（如 Netflix）也用這個。",
                            selected = source == SubtitleSource.MIC,
                            onClick = { g.settings.update { it.copy(subtitleUseMic = true) } },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                item { GroupLabel("語言") }
                item {
                    SegmentedChoice(
                        listOf(false to "只有日文", true to "中日文自動判斷"),
                        autoLang,
                        { v -> g.settings.update { it.copy(subtitleAutoLang = v) } },
                        Modifier.fillMaxWidth(),
                        fill = true,
                    )
                }
                if (!canOverlay) {
                    item {
                        NoticeCard(
                            "要先開啟「顯示在其他應用程式上層」，字幕才能顯示在其他 App 上面；沒開的話只會顯示在這一頁。",
                            title = "還缺一個權限",
                            actionLabel = "去開啟",
                            onAction = ::openOverlaySettings,
                        )
                    }
                }
            }

            if (!running && !settings.subtitleTileAdded) {
                item {
                    TipCard(
                        "加到快速設定面板：看影片時從上方往下拉，點一下就能開始或停止字幕。",
                        actionLabel = "加入",
                        onAction = {
                            QuickTiles.requestAdd(context, screen = false) {
                                g.settings.update { it.copy(subtitleTileAdded = true) }
                            }
                        },
                        title = "更快開始",
                    )
                }
            }

            // 字幕外觀：平常收起來；執行中也可以調整，馬上看得到效果
            item {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Row(Modifier.fillMaxWidth().clickable { showLook = !showLook }, verticalAlignment = Alignment.CenterVertically) {
                        Text("字幕外觀", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${settings.subtitleFontSp} sp・" + if (settings.subtitleShowOriginal) "含原文" else "只有中文",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Icon(
                            if (showLook) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            if (showLook) "收起" else "展開",
                            Modifier.padding(start = 4.dp).size(22.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    AnimatedVisibility(showLook) {
                        Column(Modifier.padding(top = 8.dp)) {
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
            }

            if (lines.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GroupLabel("字幕紀錄", Modifier.weight(1f))
                        TextButton(onClick = { SubtitleBus.clear() }) { Text("清除") }
                    }
                }
            }
            items(lines, key = { it.id }) { line -> SubtitleRow(line, settings.subtitleShowOriginal) }
            if (running && partial.isNotBlank()) {
                item {
                    // 還沒說完的那一句（辨識到一半）
                    Text(
                        partial,
                        style = MaterialTheme.typography.bodyMedium.forLang(Lang.JA),
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
            item { Spacer(Modifier.height(4.dp)) }
        }

        BigActionButton(
            text = when {
                running -> "停止字幕"
                !hasAsr -> "先下載語音辨識模型"
                else -> "開始字幕"
            },
            icon = Icons.Outlined.ClosedCaption,
            running = running,
            onClick = { if (running) SubtitleService.stop(context) else start() },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
        )
    }
}

/** 一句字幕：左邊一條顏色標示原文的語言，譯文比原文大。 */
@Composable
private fun SubtitleRow(line: SubtitleLine, showOriginal: Boolean) {
    Row(Modifier.fillMaxWidth()) {
        Spacer(
            Modifier
                .padding(top = 4.dp)
                .size(width = 3.dp, height = if (showOriginal) 40.dp else 22.dp)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(langColor(line.from).copy(alpha = 0.7f)),
        )
        Column(Modifier.padding(start = 10.dp)) {
            if (showOriginal) {
                Text(
                    line.source,
                    style = MaterialTheme.typography.bodySmall.forLang(line.from),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                line.translation.ifEmpty { "翻譯中…" },
                style = MaterialTheme.typography.titleMedium.forLang(Lang.ZH),
                color = when {
                    line.error -> MaterialTheme.colorScheme.error
                    line.translation.isEmpty() -> MaterialTheme.colorScheme.outline
                    else -> MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}
