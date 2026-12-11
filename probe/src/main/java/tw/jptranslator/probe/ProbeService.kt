package tw.jptranslator.probe

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.io.File

/**
 * 在獨立的子行程（:worker）裡跑一個測試。原生程式崩潰只會結束這個子行程，
 * 主畫面收到 binder 斷線後記錄原因，再開新的子行程跑下一個測試。
 */
class ProbeService : Service() {

    companion object {
        const val MSG_RUN = 1
        const val MSG_PID = 2
        const val MSG_LINE = 3
        const val MSG_DONE = 4

        const val K_JOB = "job"
        const val K_ARGS = "args"
        const val K_PART = "partFile"
        const val K_TEXT = "text"
        const val K_RESULT = "result"
    }

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.what == MSG_RUN) start(msg.data, msg.replyTo)
        true
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun start(data: Bundle, reply: Messenger) {
        fun send(what: Int, b: Bundle? = null) = runCatching {
            reply.send(Message.obtain(null, what).apply { if (b != null) this.data = b })
        }
        send(MSG_PID, Bundle().apply { putInt(K_TEXT, Process.myPid()) })
        val job = data.getString(K_JOB)!!
        val args = data.getBundle(K_ARGS) ?: Bundle()
        val part = File(data.getString(K_PART)!!)
        Thread({
            val out = Out(part) { line ->
                send(MSG_LINE, Bundle().apply { putString(K_TEXT, line) })
                WorkerActivity.post(line)
            }
            var result = Bundle()
            try {
                if (args.getBoolean(Jobs.A_TOP)) {
                    // 等子行程的畫面真的到最上層（最多 10 秒）
                    val until = System.currentTimeMillis() + 10_000
                    while (!WorkerActivity.visible && System.currentTimeMillis() < until) Thread.sleep(50)
                    Thread.sleep(300)
                    WorkerActivity.leftScreen = false
                    out.line("執行位置：子行程畫面在最上層" + if (WorkerActivity.visible) "" else "（!! 10 秒內畫面沒有出現在最上層，下面的數字可能不是 top-app）")
                    if (WorkerActivity.sustainedModeOn) out.line("持續效能模式（Window.setSustainedPerformanceMode）：已開啟")
                } else {
                    out.line("執行位置：子行程只是被綁定的服務（主畫面在最上層）")
                }
                out.line("開始時：${SysInfo.batteryLine(applicationContext)}")
                result = Jobs.run(applicationContext, job, args, out)
                if (args.getBoolean(Jobs.A_TOP) && WorkerActivity.leftScreen) {
                    out.line("!! 測試途中子行程的畫面離開過螢幕（被切走或鎖螢幕），那段時間不是 top-app，數字可能偏低")
                    result.putBoolean(Jobs.R_LEFT_SCREEN, true)
                }
            } catch (e: Throwable) {
                // Kotlin／Java 的例外：記下來就好，不讓子行程閃退
                out.line("!! 例外：${e.stackTraceToString().lines().take(15).joinToString("\n    ")}")
            } finally {
                out.close()
            }
            if (args.getBoolean(Jobs.A_TOP)) {
                WorkerActivity.finishCurrent()
                Thread.sleep(500)
            }
            send(MSG_DONE, Bundle().apply { putBundle(K_RESULT, result) })
        }, "probe-$job").start()
    }
}
