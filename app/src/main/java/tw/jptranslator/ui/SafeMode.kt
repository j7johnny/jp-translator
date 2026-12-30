package tw.jptranslator.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Process
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import tw.jptranslator.BuildConfig
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.core.StartupGuard
import kotlin.concurrent.thread

/**
 * 安全模式的畫面（見 [StartupGuard]）：只用最基本的 Android 元件（不用 Compose、不碰 App 的任何元件），
 * 顯示上次閃退的原因、系統記錄的結束原因和這個 App 最近的 logcat，可以整段複製或分享。
 */
object SafeMode {

    fun show(activity: Activity) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val body = TextView(activity).apply {
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Color.BLACK)
            text = "正在收集資料…"
        }
        val heading = TextView(activity).apply {
            textSize = 18f
            setTextColor(Color.BLACK)
            setTypeface(typeface, Typeface.BOLD)
            this.text = "翻譯飯糰（${BuildConfig.VERSION_NAME}）上次打開時閃退了"
        }
        val hint = TextView(activity).apply {
            textSize = 14f
            setTextColor(Color.DKGRAY)
            this.text = "這次用安全模式打開，沒有載入任何功能。請按「複製全部」把下面的內容貼給開發者；" +
                "按「正常啟動」會再試一次（如果還是閃退，下次又會回到這個畫面）。"
        }
        var report = ""
        fun button(label: String, onClick: () -> Unit) = Button(activity).apply {
            this.text = label
            setOnClickListener { onClick() }
        }
        val buttons = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(button("複製全部") {
                val cm = activity.getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("翻譯飯糰 閃退紀錄", report))
                Toast.makeText(activity, "已複製", Toast.LENGTH_SHORT).show()
            })
            addView(button("分享") {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                runCatching { activity.startActivity(Intent.createChooser(send, "分享閃退紀錄")) }
            })
            addView(button("正常啟動") {
                StartupGuard.skipNextSafeMode(activity)
                val launch = Intent.makeRestartActivityTask(ComponentName(activity, HomeActivity::class.java))
                activity.finishAffinity()
                activity.startActivity(launch)
                Process.killProcess(Process.myPid())
            })
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad * 3)
            setBackgroundColor(Color.WHITE)
            addView(heading)
            addView(hint)
            addView(buttons)
            addView(body)
        }
        activity.setContentView(ScrollView(activity).apply {
            setBackgroundColor(Color.WHITE)
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        thread(name = "safe-mode-report") {
            val r = collect(activity.applicationContext)
            activity.runOnUiThread {
                report = r
                body.text = r
            }
        }
    }

    /** 收集：這次啟動的錯誤、當機紀錄（含系統記錄的原生當機）、logcat。 */
    fun collect(context: Context): String {
        val sb = StringBuilder()
        sb.append("翻譯飯糰 ${BuildConfig.VERSION_NAME}（${context.packageName}）｜${Build.MANUFACTURER} ${Build.MODEL}")
        if (Build.VERSION.SDK_INT >= 31) sb.append(" ${Build.SOC_MODEL}")
        sb.append("｜Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）\n\n")
        StartupGuard.startupError?.let {
            sb.append("== 這次建立 App 元件時的錯誤 ==\n").append(it.stackTraceToString().take(20_000)).append("\n\n")
        }
        val reports = runCatching { CrashReporter.all(context) }.getOrElse {
            sb.append("讀取當機紀錄失敗：$it\n\n")
            emptyList()
        }
        for (r in reports.take(5)) {
            sb.append("== ").append(r.title).append(" ==\n").append(r.text.take(30_000)).append("\n\n")
        }
        if (reports.isEmpty() && StartupGuard.startupError == null) sb.append("（沒有當機紀錄）\n\n")
        sb.append("== logcat（這個 App 最近的警告與錯誤）==\n").append(logcat())
        return sb.toString()
    }

    /** 這個 App（同一個 UID）最近的 logcat：上一次閃退的行程也看得到。 */
    private fun logcat(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "4000", "*:W").redirectErrorStream(true).start()
        val lines = p.inputStream.bufferedReader().readLines()
        p.waitFor()
        lines.takeLast(400).joinToString("\n")
    }.getOrElse { "讀不到 logcat：$it" }
}
