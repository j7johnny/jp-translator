package tw.jptranslator.ui.screen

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import tw.jptranslator.App
import tw.jptranslator.service.QuickTiles
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.ScreenTranslateService
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.ui.camera.CameraViewModel
import tw.jptranslator.ui.common.BigActionButton
import tw.jptranslator.ui.common.ChoiceCard
import tw.jptranslator.ui.common.DirectionSwitch
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.NoticeCard
import tw.jptranslator.ui.common.ScreenHeader
import tw.jptranslator.ui.common.StateKind
import tw.jptranslator.ui.common.StatePill
import tw.jptranslator.ui.common.TipCard
import tw.jptranslator.ui.common.findActivity

/**
 * 「螢幕」分頁：翻譯其他 App 的畫面。這一頁只負責選方式、開始和停止；
 * 真正的翻譯在 [ScreenTranslateService] 裡，用浮動按鈕操作。
 *
 * [autoStart]：從捷徑或快速設定方塊進來時，打開這一頁就直接開始。
 */
@Composable
fun ScreenTranslateScreen(vm: CameraViewModel, autoStart: Boolean = false, onAutoStartConsumed: () -> Unit = {}) {
    val context = LocalContext.current
    val ui by vm.ui.collectAsState()
    val settings by App.graph.settings.state.collectAsState()
    val holdMode = settings.holdToTranslate
    val running by ScreenTranslateBus.running.collectAsState()
    val status by ScreenTranslateBus.status.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var showNotes by rememberSaveable { mutableStateOf(false) }
    // 從捷徑、快速設定方塊開始的：開始之後自動退到背景，回到原本在看的 App
    var leaveAfterStart by remember { mutableStateOf(false) }

    // 從系統設定回來時重新檢查懸浮視窗權限
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            canOverlay = Settings.canDrawOverlays(context)
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenTranslateService.start(context, result.resultCode, data)
            if (leaveAfterStart) {
                leaveAfterStart = false
                context.findActivity()?.moveTaskToBack(true)
            }
        } else {
            leaveAfterStart = false
            Toast.makeText(context, "需要允許「螢幕錄製／投放」才能讀取螢幕上的文字", Toast.LENGTH_LONG).show()
        }
    }

    fun launch() {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        // 一定要擷取整個螢幕（不是單一 App），譯文的位置才對得上
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { launch() }

    fun openOverlaySettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            )
        }
    }

    fun start() {
        if (!Settings.canDrawOverlays(context)) {
            openOverlaySettings()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launch()
        }
    }

    LaunchedEffect(autoStart) {
        if (autoStart) {
            onAutoStartConsumed()
            if (!ScreenTranslateBus.running.value) {
                // 還缺懸浮視窗權限時會先跳去系統設定，那就不要自動離開
                leaveAfterStart = Settings.canDrawOverlays(context)
                start()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("螢幕") { DirectionSwitch(ui.source, { vm.setSource(ui.source.other) }) }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("螢幕翻譯", style = MaterialTheme.typography.headlineSmall)

            // 現在的狀態：沒開、執行中、或是出了什麼問題
            when {
                // 服務回報的狀態不是平常那幾句，就是出了問題（例如翻譯失敗）
                running && status.startsWith("即時翻譯已暫停") -> StatePill(StateKind.IDLE, "已暫停・點一下浮動按鈕繼續")
                running && (status.isBlank() || status.startsWith("按住") || status.startsWith("即時翻譯中")) -> StatePill(
                    StateKind.LIVE,
                    if (holdMode) "執行中・切到其他 App，按住浮動按鈕「譯」翻譯" else "執行中・切到其他 App，文字會自動翻譯",
                )
                status.isNotBlank() -> StatePill(StateKind.ERROR, status)
                running -> StatePill(StateKind.LIVE, "執行中")
                else -> Text(
                    "翻譯其他 App 畫面上的文字：遊戲、漫畫、網頁、訂位 App 都可以。開始後會出現浮動按鈕「譯」。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            GroupLabel(if (running) "翻譯方式（點浮動按鈕下面的標籤也能換）" else "翻譯方式")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceCard(
                    Icons.Outlined.Bolt,
                    "即時翻譯",
                    "譯文自動蓋在原文上，畫面變了會更新。適合網頁、漫畫、訂位 App。",
                    selected = !holdMode,
                    onClick = { vm.setHoldToTranslate(false) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceCard(
                    Icons.Outlined.TouchApp,
                    "按住翻譯",
                    "按住浮動按鈕才暫停畫面並翻譯，放開繼續。適合遊戲、影片，也比較省電。",
                    selected = holdMode,
                    onClick = { vm.setHoldToTranslate(true) },
                    modifier = Modifier.weight(1f),
                )
            }

            if (!canOverlay) {
                NoticeCard(
                    "要先開啟「顯示在其他應用程式上層」，浮動按鈕和譯文才能顯示在其他 App 上面。",
                    title = "還缺一個權限",
                    actionLabel = "去開啟",
                    onAction = ::openOverlaySettings,
                )
            }
            if (subtitlesRunning && !running) {
                NoticeCard("「字幕」正在擷取手機播放的聲音。Android 同時間只允許一個螢幕擷取，開始螢幕翻譯後那邊會停止。")
            }

            if (!running && !settings.screenTileAdded) {
                TipCard(
                    "加到快速設定面板：在任何 App 裡從上方往下拉，點一下就能開始或停止，不用先回到這裡。",
                    actionLabel = "加入",
                    onAction = {
                        QuickTiles.requestAdd(context, screen = true) {
                            App.graph.settings.update { it.copy(screenTileAdded = true) }
                        }
                    },
                    title = "更快開始",
                )
            }

            // 注意事項平常收起來，畫面乾淨一點
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .clickable { showNotes = !showNotes }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("使用須知", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Icon(
                        if (showNotes) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        if (showNotes) "收起" else "展開",
                        Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AnimatedVisibility(showNotes) {
                    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        NOTES.forEach { note ->
                            Row {
                                Text("・", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        BigActionButton(
            text = if (running) "停止螢幕翻譯" else "開始螢幕翻譯",
            icon = Icons.AutoMirrored.Outlined.ScreenShare,
            running = running,
            onClick = { if (running) ScreenTranslateService.stop(context) else start() },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
        )
    }
}

private val NOTES = listOf(
    "開始時系統會問是否允許擷取螢幕，請選「整個螢幕」。",
    "畫面只在手機上辨識文字；只有設定使用雲端翻譯時，辨識出來的文字才會送到雲端。",
    "浮動按鈕可以拖曳；點按鈕下面的「即時 ⇄／按住 ⇄」直接換方式，✕ 是關閉。通知列也有「停止」。",
    "即時翻譯的譯文是半透明的（Android 的規定，這樣才能照常點下面的 App），底下會隱約看到原文。",
    "譯文顯示時，有些 App 的付款、確認按鈕會點不動：先點一下「譯」暫停再操作。",
    "有版權保護的 App（部分影音串流、銀行）擷取到的畫面是黑的，無法翻譯。",
    "鎖定螢幕後系統會結束螢幕擷取，要再開始一次。",
)
