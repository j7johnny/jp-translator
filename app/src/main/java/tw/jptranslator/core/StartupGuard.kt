package tw.jptranslator.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * 啟動保護：App 一打開就閃退（連畫面都沒出來）時，下次打開改用「安全模式」——
 * 不建立任何元件、不載入任何函式庫，只顯示上次閃退的原因（見 ui/SafeMode.kt），可以整段複製。
 *
 * 做法：最早執行的 [EarlyInitProvider] 寫一個「啟動中」的記號，App 撐過 [STARTUP_MS] 才刪掉。
 * 下次打開時記號還在、而且系統記錄上次是當掉的 → 安全模式。
 */
object StartupGuard {
    private const val TAG = "StartupGuard"
    private const val STARTUP_MS = 10_000L

    /** 這次用安全模式。 */
    @Volatile
    var safeMode = false
        private set

    /** 這次啟動時（建立 App 的元件）丟出的例外；有的話也是安全模式。 */
    @Volatile
    var startupError: Throwable? = null
        private set

    @Volatile
    private var begun = false

    private fun marker(context: Context) = File(File(context.filesDir, "crash").apply { mkdirs() }, "starting")
    private fun skipFile(context: Context) = File(File(context.filesDir, "crash").apply { mkdirs() }, "skip-safe-mode")

    /** 在最早的時候呼叫一次（[EarlyInitProvider]）。 */
    fun begin(context: Context) {
        if (begun) return
        begun = true
        val m = marker(context)
        val skip = skipFile(context)
        if (skip.exists()) {
            // 使用者在安全模式按了「正常啟動」：這次不進安全模式
            skip.delete()
        } else if (m.exists() && !beforeBoot(m) && lastExitWasCrash(context)) {
            safeMode = true
            Log.w(TAG, "上次啟動時閃退，這次用安全模式")
        }
        runCatching { m.writeText(System.currentTimeMillis().toString()) }
        Handler(Looper.getMainLooper()).postDelayed({ if (!safeMode) m.delete() }, STARTUP_MS)
    }

    /** App.onCreate 建立元件時出錯：不讓 App 閃退，改進安全模式顯示錯誤。 */
    fun failed(t: Throwable) {
        startupError = t
        safeMode = true
    }

    /** 安全模式裡按「正常啟動」：下次打開不進安全模式。 */
    fun skipNextSafeMode(context: Context) {
        runCatching { skipFile(context).writeText("1") }
        marker(context).delete()
    }

    /** 記號是這次開機之前留下的：剛打開 App 就重新開機，是系統關機時把它關掉的，不是閃退。 */
    private fun beforeBoot(marker: File): Boolean =
        startedBeforeBoot(runCatching { marker.readText() }.getOrNull(), System.currentTimeMillis(), SystemClock.elapsedRealtime())

    internal fun startedBeforeBoot(marker: String?, now: Long, sinceBoot: Long): Boolean {
        val started = marker?.trim()?.toLongOrNull() ?: return false
        return started < now - sinceBoot
    }

    private fun lastExitWasCrash(context: Context): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return true
        val last = runCatching { am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() }.getOrNull() ?: return true
        return when (last.reason) {
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ApplicationExitInfo.REASON_ANR,
            -> true
            // SIGKILL（9）是系統或手機的清理功能把 App 關掉，不是閃退
            ApplicationExitInfo.REASON_SIGNALED -> last.status != 9
            ApplicationExitInfo.REASON_EXIT_SELF -> last.status != 0
            else -> false
        }
    }
}

/**
 * 比其他元件（ML Kit、androidx.startup…）都早執行（initOrder 最大）：先裝好當機紀錄、寫啟動記號，
 * 其他函式庫在啟動時當掉也記得到。
 */
class EarlyInitProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        val c = context ?: return true
        runCatching {
            CrashReporter.install(c)
            StartupGuard.begin(c)
        }.onFailure { Log.e("EarlyInit", "啟動保護失敗", it) }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
