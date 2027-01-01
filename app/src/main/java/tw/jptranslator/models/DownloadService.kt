package tw.jptranslator.models

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.service.OverlayPalette
import tw.jptranslator.ui.HomeActivity

/**
 * 下載大型模型時（最大約 4.6 GB）讓 App 保持在前景服務狀態，
 * 切到其他 App 時下載也不會被系統中斷。沒有進行中的下載就自動結束。
 */
class DownloadService : LifecycleService() {

    private var watching = false

    override fun onCreate() {
        super.onCreate()
        App.graph.leave.holds.begin("下載")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        ensureChannel(this)
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification("準備下載模型…", 0, 0),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: Exception) {
            // 例如 Android 15 的資料同步時數用完：不當前景服務，下載仍會在 App 開著時繼續
            Log.w("DownloadService", "無法成為前景服務：${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (watching) return START_NOT_STICKY
        watching = true
        val manager = App.graph.models
        lifecycleScope.launch {
            manager.states.collect { states ->
                val active = states.filterValues { it is InstallState.Downloading }
                if (active.isEmpty() && !manager.hasActiveDownloads) {
                    stopSelf()
                    return@collect
                }
                val downloaded = active.values.sumOf { (it as InstallState.Downloading).downloaded }
                val total = active.values.sumOf { (it as InstallState.Downloading).total }
                // 簡易模式不出現模型名稱：只說是哪一種（翻譯模型、語音辨識模型…）
                val specs = active.keys.mapNotNull { manager.spec(it) }
                val names = if (App.graph.settings.current.proMode) {
                    specs.joinToString("、") { it.shortName }
                } else {
                    specs.map { kindLabel(it.kind) }.distinct().joinToString("、")
                }
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(
                    NOTIFICATION_ID,
                    buildNotification(
                        // 全部都在等網路時說清楚：不是卡住，會自己接著下載
                        if (active.values.all { (it as InstallState.Downloading).waiting }) "連線中斷，會自動接著下載：$names" else "下載中：$names",
                        (downloaded / 1_000_000).toInt(),
                        (total / 1_000_000).toInt(),
                    ),
                )
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15：資料同步類前景服務每天最多 6 小時，時間到要自己停止，否則系統會讓 App 閃退。 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w("DownloadService", "前景服務時間已用完，停止服務（下載會在 App 開著時繼續）")
        stopSelf()
    }

    override fun onDestroy() {
        App.graph.leave.holds.end("下載")
        super.onDestroy()
    }

    private fun buildNotification(text: String, progress: Int, max: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, HomeActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(OverlayPalette.PRIMARY)
            .setContentTitle("下載模型")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .setProgress(max, progress, max == 0)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 2001

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
            }
        }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "模型下載", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
    }
}
