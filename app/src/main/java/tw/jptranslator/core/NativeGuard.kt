package tw.jptranslator.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.util.Log
import java.io.File

/**
 * 記錄「目前正在執行的原生步驟」（載入模型、語音辨識、本地翻譯）。
 *
 * 原生程式（llama.cpp、sherpa-onnx）當機時整個 App 會直接被關掉，Java 端來不及留下任何紀錄。
 * 每個步驟開始前先寫一個小檔案、結束後刪掉；如果下次開 App 時檔案還在，
 * 就知道上次是在哪一步被關掉的：
 * - 寫進當機紀錄，讓使用者知道是哪個模型出問題；
 * - 這次開 App 先不自動預載模型，避免一打開就又閃退（閃退循環）。
 */
object NativeGuard {
    private const val TAG = "NativeGuard"

    private var stepsDir: File? = null

    @Volatile
    var interrupted: List<String> = emptyList()
        private set

    /** 在 App.onCreate 最前面呼叫（任何原生步驟開始之前）。 */
    fun init(context: Context) {
        val crashDir = File(context.filesDir, "crash").apply { mkdirs() }
        val dir = File(crashDir, "steps").apply { mkdirs() }
        stepsDir = dir
        val left = dir.listFiles().orEmpty()
        if (left.isEmpty()) return
        val labels = left.mapNotNull { runCatching { it.readText().trim() }.getOrNull()?.takeIf(String::isNotEmpty) }
        left.forEach { it.delete() }
        // 使用者自己滑掉 App、更新 App 等正常關閉不算
        if (!lastExitLooksLikeCrash(context) || labels.isEmpty()) return
        interrupted = labels
        val now = System.currentTimeMillis()
        runCatching {
            File(crashDir, "step-$now.txt").writeText(labels.joinToString("\n"))
        }
        Log.w(TAG, "上次 App 被關閉時正在：$labels")
    }

    private fun lastExitLooksLikeCrash(context: Context): Boolean {
        val am = context.getSystemService(ActivityManager::class.java) ?: return true
        val last = runCatching { am.getHistoricalProcessExitReasons(null, 0, 1).firstOrNull() }.getOrNull()
            ?: return true
        return when (last.reason) {
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_FREEZER,
            -> false
            else -> true
        }
    }

    /** 執行一個原生步驟；[slot] 相同的步驟共用一個紀錄檔（例如 "llm"、"asr"）。 */
    inline fun <T> step(slot: String, label: String, block: () -> T): T {
        begin(slot, label)
        try {
            return block()
        } finally {
            end(slot)
        }
    }

    /** App 要自己重新開啟：正在做的步驟（例如背景載入模型）不是當機，之後也不再記。 */
    fun leaving() {
        val dir = stepsDir ?: return
        stepsDir = null
        dir.listFiles().orEmpty().forEach { it.delete() }
    }

    fun begin(slot: String, label: String) {
        val dir = stepsDir ?: return
        runCatching { File(dir, slot).writeText("$label（${timeNow()} 開始）") }
    }

    fun end(slot: String) {
        val dir = stepsDir ?: return
        runCatching { File(dir, slot).delete() }
    }

    private fun timeNow(): String =
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
}
