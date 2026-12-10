package tw.jptranslator.probe

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 跑在子行程（:worker）裡的畫面。測試要「放在最上層畫面的行程」時，主畫面先開這個畫面再開始測試：
 * Android 會把顯示最上層畫面的行程放進 top-app 的 CPU 群組（可以用全部核心、排程優先）。
 * 子行程結束時這個畫面跟著消失，主畫面回到前面。
 */
class WorkerActivity : Activity() {

    companion object {
        const val EXTRA_SUSTAINED = "sustainedPerformanceMode"
        const val STOP_FILE = "stop-request"

        @Volatile var visible = false
            private set
        /** 測試途中這個畫面曾經離開畫面（被切走、鎖螢幕）：那段時間不是 top-app，數字要打折看。 */
        @Volatile var leftScreen = false
        @Volatile var sustainedModeOn = false
            private set

        private var current: WorkerActivity? = null
        private val main = Handler(Looper.getMainLooper())

        /** 測試做完：先關掉這個畫面，主畫面回到前面（之後主行程才結束這個子行程）。 */
        fun finishCurrent() = main.post { current?.finish() }

        /** 子行程裡的測試把進度送到這個畫面（不在這個行程時什麼都不做）。 */
        fun post(line: String) = main.post { current?.append(line) }
    }

    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private val lines = ArrayDeque<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (intent.getBooleanExtra(EXTRA_SUSTAINED, false)) {
            // 持續效能模式：系統改用能長時間維持的頻率（不保證有效，要看廠商實作）
            window.setSustainedPerformanceMode(true)
            sustainedModeOn = true
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val title = TextView(this).apply {
            text = "測試進行中（子行程 :worker 在最上層，取得 top-app 的 CPU 權限）\n請不要切換 App 或關掉螢幕；按返回鍵不會中斷。"
            setPadding(pad, pad, pad, pad / 2)
            textSize = 15f
        }
        log = TextView(this).apply {
            setPadding(pad, 0, pad, pad)
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            gravity = Gravity.TOP
        }
        scroll = ScrollView(this).apply { addView(log) }
        val stop = android.widget.Button(this).apply {
            text = "停止全部測試"
            setOnClickListener {
                // 主畫面被蓋住按不到：留個檔案給主行程看，然後結束這個子行程（這一項記為「使用者停止」）
                runCatching { java.io.File(filesDir, STOP_FILE).writeText("stop") }
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(stop)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        current = this
    }

    private fun append(line: String) {
        lines.addLast(line)
        while (lines.size > 200) lines.removeFirst()
        log.text = lines.joinToString("\n")
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        visible = false
        if (!isFinishing) leftScreen = true
        super.onStop()
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    @Deprecated("Activity.onBackPressed")
    override fun onBackPressed() {
        Toast.makeText(this, "測試進行中，要停止請回主畫面按「停止」", Toast.LENGTH_SHORT).show()
    }
}
