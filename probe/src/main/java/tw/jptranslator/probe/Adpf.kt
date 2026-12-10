package tw.jptranslator.probe

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager

/**
 * Android Dynamic Performance Framework：告訴系統「這些執行緒每一輪要在多少時間內做完」，
 * 系統（理論上）會據此調整頻率與排程。不需要權限，但效果完全看廠商實作。
 */
class Adpf private constructor(private val session: PerformanceHintManager.Session, private val manager: PerformanceHintManager) {

    private var target = 0L
    private var count = 0

    val describe: String
        get() = "已建立，建議回報間隔 ${manager.preferredUpdateRateNanos / 1_000_000} ms" +
            if (Build.VERSION.SDK_INT >= 35) "，已設定不偏好省電（setPreferPowerEfficiency(false)）" else ""

    /** 回報一輪實際花的時間；第一輪的時間 × 0.8 當作目標（要求系統再快一點）。 */
    fun report(actualNs: Long) {
        runCatching {
            if (count++ == 0) {
                target = (actualNs * 0.8).toLong().coerceAtLeast(1_000_000)
                session.updateTargetWorkDuration(target)
            }
            session.reportActualWorkDuration(actualNs)
        }
    }

    fun close() = runCatching { session.close() }

    companion object {
        fun create(context: Context, tids: IntArray, out: Out): Adpf? {
            val m = context.getSystemService(PerformanceHintManager::class.java)
            if (m == null) {
                out.line("ADPF：這支手機沒有 PerformanceHintManager")
                return null
            }
            val s = runCatching { m.createHintSession(tids, 1_000_000_000L) }
                .onFailure { out.line("ADPF：createHintSession 失敗：$it") }.getOrNull()
            if (s == null) {
                out.line("ADPF：createHintSession 回傳 null（系統不支援或這些執行緒不能用）")
                return null
            }
            if (Build.VERSION.SDK_INT >= 35) runCatching { s.setPreferPowerEfficiency(false) }
            return Adpf(s, m)
        }
    }
}
