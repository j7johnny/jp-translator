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
        /** v5：使用者按了「縮到背景」（主行程看到這個檔案就把之後能在背景跑的項目改在背景跑）。 */
        const val BG_FILE = "bg-request"
        const val EXTRA_BG_OK = "bgOk"
        const val EXTRA_HEAD = "head"
        const val EXTRA_TITLE = "title"
        const val EXTRA_EST = "est"
        const val EXTRA_AFTER = "after"
        const val EXTRA_ELAPSED = "elapsed"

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
    private lateinit var progressText: TextView
    private lateinit var bar: android.widget.ProgressBar
    private val ticker = Handler(Looper.getMainLooper())
    private var opened = 0L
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
        opened = System.currentTimeMillis()
        progressText = TextView(this).apply { setPadding(pad, 0, pad, 0); textSize = 13f }
        bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            setPadding(pad, 0, pad, 0)
        }
        val bgOk = intent.getBooleanExtra(EXTRA_BG_OK, false)
        val bg = android.widget.Button(this).apply {
            text = if (bgOk) "縮到背景（這一項可以在背景跑，手機可以拿去用）" else "這一項要在前景跑（CPU 測速需要畫面在最上層）"
            isEnabled = bgOk
            setOnClickListener {
                runCatching { java.io.File(filesDir, BG_FILE).writeText("bg") }
                Toast.makeText(this@WorkerActivity, "之後能在背景跑的項目都在背景跑；需要前景時會發通知請你回來", Toast.LENGTH_LONG).show()
                moveTaskToBack(true)
            }
        }
        val stop = android.widget.Button(this).apply {
            text = "停止全部測試"
            setOnClickListener {
                android.app.AlertDialog.Builder(this@WorkerActivity)
                    .setMessage("確定要停止全部測試嗎？已經跑完的項目會寫進結果檔。")
                    .setPositiveButton("停止") { _, _ ->
                        // 主畫面被蓋住按不到：留個檔案給主行程看，然後結束這個子行程（這一項記為「使用者停止」）
                        runCatching { java.io.File(filesDir, STOP_FILE).writeText("stop") }
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                    .setNegativeButton("繼續測試", null)
                    .show()
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title)
            addView(progressText)
            addView(bar)
            addView(bg)
            addView(stop)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        current = this
        tick()
    }

    /** 進度：主行程開畫面時給了「這一項預估多久、之後還要多久」，這裡自己每 5 秒倒數。 */
    private fun tick() {
        val est = intent.getIntExtra(EXTRA_EST, 0)
        val after = intent.getIntExtra(EXTRA_AFTER, 0)
        val before = intent.getIntExtra(EXTRA_ELAPSED, 0)
        val e = ((System.currentTimeMillis() - opened) / 1000).toInt()
        val remaining = after + maxOf(est - e, 5)
        val done = before + e
        bar.progress = if (done + remaining > 0) (1000L * done / (done + remaining)).toInt() else 0
        val finish = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(System.currentTimeMillis() + remaining * 1000L))
        progressText.text = "${intent.getStringExtra(EXTRA_HEAD).orEmpty()}｜這一項約 ${fmt(est)}（已 ${fmt(e)}）｜" +
            "全部預估還要約 ${fmt(remaining)}（約 $finish 完成）\n${intent.getStringExtra(EXTRA_TITLE).orEmpty()}"
        ticker.postDelayed(::tick, 5000)
    }

    private fun fmt(sec: Int) = when {
        sec < 60 -> "$sec 秒"
        sec < 3600 -> "${(sec + 30) / 60} 分鐘"
        else -> "%d 小時 %d 分".format(sec / 3600, (sec % 3600) / 60)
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
        ticker.removeCallbacksAndMessages(null)
        if (current === this) current = null
        super.onDestroy()
    }

    @Deprecated("Activity.onBackPressed")
    override fun onBackPressed() {
        Toast.makeText(this, "測試進行中：要停止請按「停止全部測試」；要用手機做別的事請按「縮到背景」（可以在背景跑的項目才有）", Toast.LENGTH_LONG).show()
    }
}
