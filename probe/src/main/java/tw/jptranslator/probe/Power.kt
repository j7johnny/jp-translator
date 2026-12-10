package tw.jptranslator.probe

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlin.math.abs

/**
 * v0.9：耗電量（電池電流 × 電壓）。只在沒有充電時有意義（充電時讀到的是充電電流）。
 * 有的手機回報 µA、有的回報 mA；|值| < 20000 當成 mA。
 */
object Power {

    fun watts(context: Context): Double? {
        val bm = context.getSystemService(BatteryManager::class.java) ?: return null
        val raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (raw == Int.MIN_VALUE || raw == 0) return null
        val mv = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
        if (mv <= 0) return null
        val amps = if (abs(raw) < 20_000) abs(raw) / 1000.0 else abs(raw) / 1e6
        return amps * mv / 1000.0
    }

    fun charging(context: Context): Boolean =
        context.getSystemService(BatteryManager::class.java)?.isCharging == true

    /** 每 0.5 秒取樣一次，直到 stop()。 */
    class Meter(private val context: Context) {
        private val samples = mutableListOf<Double>()
        @Volatile private var running = true
        private var chargingSeen = false
        private val thread = Thread({
            while (running) {
                if (charging(context)) chargingSeen = true
                watts(context)?.let { synchronized(samples) { samples += it } }
                try { Thread.sleep(500) } catch (_: InterruptedException) { break }
            }
        }, "power-meter").apply { isDaemon = true; start() }

        /** 「平均 X.X W（最高 Y.Y W，N 個樣本）」；充電中或讀不到時說明原因。 */
        fun stop(): String {
            running = false
            thread.interrupt()
            runCatching { thread.join(1000) }
            val s = synchronized(samples) { samples.toList() }
            return when {
                chargingSeen -> "（充電中，讀到的是充電電流，不算耗電）"
                s.isEmpty() -> "（這支手機讀不到電池電流）"
                else -> "平均 %.2f W（最高 %.2f W，%d 個樣本）".format(s.average(), s.max(), s.size)
            }
        }

        fun average(): Double? = synchronized(samples) { samples.takeIf { it.isNotEmpty() && !chargingSeen }?.average() }
    }
}
