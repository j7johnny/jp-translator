package tw.jptranslator.probe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * 主行程的前景服務：測試時子行程的畫面蓋在主畫面上面，主行程變成背景，
 * 沒有前景服務的話可能被系統凍結（主行程負責收結果、寫檔）。
 * v5：通知上顯示進度條和預估剩餘時間；需要使用者回到 App 時另外發一則會跳出來的通知。
 */
class KeepAliveService : Service() {

    companion object {
        private const val CHANNEL = "probe"
        private const val ALERT_CHANNEL = "probe-alert"
        private const val ID = 1
        private const val ALERT_ID = 2

        @Volatile private var text = "準備中"
        @Volatile private var max = 0
        @Volatile private var cur = 0

        fun start(context: Context) = runCatching {
            context.startForegroundService(Intent(context, KeepAliveService::class.java))
        }

        fun stop(context: Context) = runCatching {
            context.stopService(Intent(context, KeepAliveService::class.java))
            context.getSystemService(NotificationManager::class.java).cancel(ALERT_ID)
        }

        /** 更新通知上的進度（max = 0 表示不顯示進度條）。 */
        fun update(context: Context, line: String, max: Int, cur: Int) {
            text = line; this.max = max; this.cur = cur
            runCatching { context.getSystemService(NotificationManager::class.java).notify(ID, build(context)) }
        }

        /** 請使用者回到 App（下一項需要畫面在最上層）。 */
        fun alert(context: Context, line: String) = runCatching {
            channels(context)
            val n = Notification.Builder(context, ALERT_CHANNEL)
                .setContentTitle("推論探測：請回到 App")
                .setContentText(line)
                .setStyle(Notification.BigTextStyle().bigText(line))
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentIntent(open(context))
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(ALERT_ID, n)
        }

        fun clearAlert(context: Context) = runCatching {
            context.getSystemService(NotificationManager::class.java).cancel(ALERT_ID)
        }

        private fun open(context: Context) = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun channels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "探測進行中", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "需要回到 App", NotificationManager.IMPORTANCE_HIGH))
        }

        private fun build(context: Context): Notification {
            channels(context)
            return Notification.Builder(context, CHANNEL)
                .setContentTitle("推論探測進行中")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(open(context))
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .apply { if (max > 0) setProgress(max, cur.coerceIn(0, max), false) }
                .build()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching { startForeground(ID, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
