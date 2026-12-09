package tw.jptranslator.ui.camera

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.ScreenTranslateService
import tw.jptranslator.service.SubtitleBus

/** 相機頁選「螢幕」時的畫面：說明、權限，以及開始／停止螢幕翻譯。 */
@Composable
fun ScreenTranslatePanel(holdMode: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val running by ScreenTranslateBus.running.collectAsState()
    val status by ScreenTranslateBus.status.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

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
        } else {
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

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launch()
        }
    }

    Column(modifier.fillMaxWidth()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("螢幕畫面翻譯", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "翻譯手機螢幕上其他 App 的文字：遊戲、漫畫、網頁、購物或訂位 App 都可以。" +
                    "開啟後畫面上會出現一顆浮動按鈕「譯」，可以拖曳移動，按 ✕ 關閉。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (holdMode) "目前方式：按住翻譯" else "目前方式：即時翻譯",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        if (holdMode) {
                            "按住浮動按鈕：畫面暫停在當下，開始辨識並翻譯；放開按鈕就回到原本的畫面繼續操作。" +
                                "適合遊戲、影片這類一直在動的畫面，也比較省電。"
                        } else {
                            "螢幕上的文字會自動翻譯，譯文直接蓋在原文的位置；捲動或換頁後會重新翻譯。" +
                                "點一下浮動按鈕可以暫停／繼續。畫面一直在動（遊戲動畫、影片）時建議改用「按住翻譯」。"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "上方可以切換「即時翻譯／按住翻譯」與翻譯方向，開著的時候也能改。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!canOverlay) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.WarningAmber, null)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "需要先開啟「顯示在其他應用程式上層」權限，才能把浮動按鈕和譯文顯示在其他 App 上面。",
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
            }

            Text(
                "註：開始時系統會詢問是否允許擷取螢幕畫面；畫面只在手機上辨識文字，" +
                    "只有在你設定使用雲端翻譯時，辨識出來的文字才會送到雲端。" +
                    "有版權保護的 App（例如部分影音串流、銀行 App）擷取到的畫面是黑的，無法翻譯。" +
                    if (subtitlesRunning) "\n目前「影音字幕」開著：Android 同時間只允許一個螢幕擷取，開始螢幕翻譯後，擷取手機播放聲音的字幕會停止。" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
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
            onClick = { if (running) ScreenTranslateService.stop(context) else start() },
            modifier = Modifier.fillMaxWidth().padding(12.dp).height(56.dp),
            enabled = running || canOverlay,
            colors = if (running) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary) else ButtonDefaults.buttonColors(),
        ) {
            Icon(if (running) Icons.Outlined.Stop else Icons.AutoMirrored.Outlined.ScreenShare, null)
            Spacer(Modifier.width(8.dp))
            Text(if (running) "停止螢幕翻譯" else "開始螢幕翻譯", style = MaterialTheme.typography.titleMedium)
        }
    }
}
