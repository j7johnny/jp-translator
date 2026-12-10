package tw.jptranslator.probe

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 使用者勾選的項目與參數。 */
data class Options(
    val sys: Boolean = true,
    val gpuInfo: Boolean = true,
    val cpuBench: Boolean = true,
    val sustained: Boolean = true,
    val openclBench: Boolean = true,
    val asr: Boolean = true,
    val qnn: Boolean = true,
    val pp: Int = 128,
    val tg: Int = 32,
    val reps: Int = 2,
    val cooldown: Int = 3,
    val maxThreads: Int = 8,
    val minutes: Int = 5,
)

/**
 * 主行程這一端：一個測試開一個子行程，等它做完（或閃退、逾時），把結果合成一個文字檔。
 */
class Runner(private val context: Context, private val onLine: (String) -> Unit) {

    private data class Job(val section: String, val title: String, val name: String, val args: Bundle, val timeoutMin: Int)

    private sealed class Ev {
        data class Connected(val messenger: Messenger) : Ev()
        data class Pid(val pid: Int) : Ev()
        data class Line(val text: String) : Ev()
        data class Done(val result: Bundle) : Ev()
        data object Died : Ev()
    }

    @Volatile var cancelled = false
    @Volatile private var workerPid = 0

    private val resultsDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "results").apply { mkdirs() }
    private val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    private val partsDir = File(resultsDir, "parts-$stamp").apply { mkdirs() }
    private val summary = mutableListOf<String>()
    private var partIndex = 0
    private val parts = mutableListOf<File>()

    fun stop() {
        cancelled = true
        workerPid.takeIf { it > 0 }?.let { Process.killProcess(it) }
    }

    /** 跑完回傳結果檔。 */
    suspend fun runAll(o: Options): File {
        val started = System.currentTimeMillis()
        val models = Models.dir(context)

        if (o.sys) run(Job("1", "CPU 指令集、各核心頻率、記憶體", "sys", Bundle(), 3))
        if (o.gpuInfo) {
            run(Job("2", "OpenCL（直接呼叫手機的 libOpenCL.so）", "opencl-info", Bundle(), 3))
            run(Job("2", "Vulkan", "vulkan-info", Bundle(), 3))
        }

        // 需要模型的項目：先下載
        val needGguf = o.cpuBench || o.sustained || o.openclBench
        val ggufErr = mutableMapOf<String, String>()
        var asrErr: String? = null
        if (needGguf || o.asr) {
            val part = newPart("0", "模型下載")
            val lines = StringBuilder()
            fun note(s: String) {
                synchronized(lines) { lines.appendLine(s) }
                onLineMain(s)
            }
            note("模型資料夾：${models.path}（也可以自己用 adb push 把同名檔案放進來）")
            withContext(Dispatchers.IO) {
                if (needGguf) for (q in Models.QUANTS) {
                    val m = Models.gguf.getValue(q)
                    val err = Models.download(context, m, ::onLineMain, { cancelled })
                    if (err != null) ggufErr[q] = err
                    note("${m.name}：${err ?: "就緒"}")
                }
                if (o.asr) for (m in Models.senseVoice) {
                    val err = Models.download(context, m, ::onLineMain, { cancelled })
                    if (err != null) asrErr = "${m.name}：$err"
                    note("${m.name}：${err ?: "就緒"}")
                }
            }
            part.appendText(lines.toString())
        }
        fun gguf(q: String) = Models.file(context, Models.gguf.getValue(q)).path

        val threads = (1..o.maxThreads.coerceIn(1, 16)).toList().toIntArray()
        var best: Triple<String, Int, Boolean>? = null // 量化、執行緒、綁定
        var bestTg = 0.0
        if (o.cpuBench) for (q in Models.QUANTS) {
            if (ggufErr[q] != null) {
                skip("3", "llama.cpp CPU 測速：$q", "模型下載失敗：${ggufErr[q]}")
                continue
            }
            val args = Bundle().apply {
                putString("quant", q); putString("model", gguf(q))
                putInt("pp", o.pp); putInt("tg", o.tg); putInt("reps", o.reps); putInt("cooldown", o.cooldown)
                putIntArray("threads", threads)
            }
            val r = run(Job("3", "llama.cpp CPU 測速：$q（執行緒 1～${o.maxThreads}，有無綁定核心）", "cpu-bench", args, 60))
            if (r != null && r.getDouble(Jobs.R_BEST_TG) > bestTg) {
                bestTg = r.getDouble(Jobs.R_BEST_TG)
                best = Triple(q, r.getInt(Jobs.R_BEST_THREADS), r.getBoolean(Jobs.R_BEST_PIN))
            }
        }

        if (o.openclBench) for (q in Models.QUANTS) {
            if (ggufErr[q] != null) {
                skip("4", "llama.cpp OpenCL 後端：$q", "模型下載失敗：${ggufErr[q]}")
                continue
            }
            val args = Bundle().apply {
                putString("quant", q); putString("model", gguf(q))
                putInt("pp", o.pp); putInt("tg", o.tg); putInt("reps", o.reps)
            }
            run(Job("4", "llama.cpp OpenCL 後端：$q", "opencl-bench", args, 40))
        }

        if (o.asr) {
            run(Job("5", "NNAPI 裝置清單", "nnapi-info", Bundle(), 2))
            for (p in listOf("cpu", "nnapi", "xnnpack", "qnn")) {
                if (asrErr != null) {
                    skip("5", "sherpa-onnx SenseVoice：provider=$p", "模型下載失敗：$asrErr")
                    continue
                }
                val args = Bundle().apply {
                    putString("provider", p)
                    putString("model", Models.file(context, Models.senseVoice[0]).path)
                    putString("tokens", Models.file(context, Models.senseVoice[1]).path)
                    putString("wav", Models.file(context, Models.senseVoice[2]).path)
                }
                run(Job("5", "sherpa-onnx SenseVoice：provider=$p", "asr", args, 5))
            }
        }

        if (o.qnn) {
            run(Job("6", "Qualcomm QNN：HTP（NPU）後端", "qnn", Bundle().apply { putString("lib", "libQnnHtp.so") }, 3))
            run(Job("6", "Qualcomm QNN：GPU 後端（參考）", "qnn", Bundle().apply { putString("lib", "libQnnGpu.so") }, 3))
        }

        // 放最後：連續跑會讓手機變熱，放前面會影響其他項目的數字
        if (o.sustained) {
            val (q, t, pin) = best ?: Triple("Q4_0", 6, false)
            if (ggufErr[q] != null) {
                skip("3b", "連續 ${o.minutes} 分鐘（看降頻）", "模型下載失敗：${ggufErr[q]}")
            } else {
                val args = Bundle().apply {
                    putString("quant", q); putString("model", gguf(q))
                    putInt("threads", t); putBoolean("pin", pin); putInt("minutes", o.minutes)
                    putInt("pp", o.pp); putInt("tg", o.tg)
                }
                val why = if (best != null) "用 CPU 測速裡生成最快的設定" else "沒有 CPU 測速結果，用預設設定"
                run(Job("3b", "連續 ${o.minutes} 分鐘（看降頻；$why）", "sustained", args, o.minutes + 15))
            }
        }

        return writeReport(o, started)
    }

    private fun onLineMain(s: String) = Handler(Looper.getMainLooper()).post { onLine(s) }

    private fun newPart(section: String, title: String): File {
        val f = File(partsDir, "%02d.txt".format(partIndex++))
        f.writeText("\n=== [$section] $title ===\n")
        parts += f
        return f
    }

    private fun skip(section: String, title: String, why: String) {
        newPart(section, title).appendText("略過：$why\n")
        summary += "[$section] $title：略過（$why）"
        onLine("略過 $title：$why")
    }

    /** 跑一個測試。正常結束回傳它的結果；閃退、逾時、取消回傳 null。 */
    private suspend fun run(job: Job): Bundle? {
        val part = newPart(job.section, job.title)
        if (cancelled) {
            part.appendText("略過：使用者停止了測試\n")
            summary += "[${job.section}] ${job.title}：略過（已停止）"
            return null
        }
        onLine("▶ [${job.section}] ${job.title}")
        val t0 = System.currentTimeMillis()
        val ch = Channel<Ev>(Channel.UNLIMITED)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder) {
                runCatching { binder.linkToDeath({ ch.trySend(Ev.Died) }, 0) }.onFailure { ch.trySend(Ev.Died) }
                ch.trySend(Ev.Connected(Messenger(binder)))
            }
            override fun onServiceDisconnected(name: ComponentName?) { ch.trySend(Ev.Died) }
            override fun onBindingDied(name: ComponentName?) { ch.trySend(Ev.Died) }
            override fun onNullBinding(name: ComponentName?) { ch.trySend(Ev.Died) }
        }
        val replyTo = Messenger(Handler(Looper.getMainLooper()) { msg ->
            val d = msg.data
            when (msg.what) {
                ProbeService.MSG_PID -> ch.trySend(Ev.Pid(d.getInt(ProbeService.K_TEXT)))
                ProbeService.MSG_LINE -> ch.trySend(Ev.Line(d.getString(ProbeService.K_TEXT).orEmpty()))
                ProbeService.MSG_DONE -> ch.trySend(Ev.Done(d.getBundle(ProbeService.K_RESULT) ?: Bundle()))
            }
            true
        })

        var status: String
        var result: Bundle? = null
        var pid = 0
        var died = false
        if (!context.bindService(Intent(context, ProbeService::class.java), conn, Context.BIND_AUTO_CREATE)) {
            part.appendText("!! 無法啟動子行程（bindService 失敗）\n")
            summary += "[${job.section}] ${job.title}：無法啟動子行程"
            return null
        }
        try {
            val connected = withTimeoutOrNull(30_000) {
                var m: Messenger? = null
                while (m == null) {
                    when (val e = ch.receive()) {
                        is Ev.Connected -> m = e.messenger
                        is Ev.Died -> { died = true; break }
                        else -> {}
                    }
                }
                m
            }
            if (connected == null) {
                status = "無法連上子行程"
                part.appendText("!! $status\n")
            } else {
                val args = Bundle(job.args).apply { putString("partFile", part.path) }
                connected.send(Message.obtain(null, ProbeService.MSG_RUN).apply {
                    this.replyTo = replyTo
                    data = Bundle().apply {
                        putString(ProbeService.K_JOB, job.name)
                        putBundle(ProbeService.K_ARGS, args)
                        putString(ProbeService.K_PART, part.path)
                    }
                })
                val deadline = System.currentTimeMillis() + job.timeoutMin * 60_000L
                status = "逾時（超過 ${job.timeoutMin} 分鐘，已強制結束）"
                loop@ while (true) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) break
                    val e = withTimeoutOrNull(minOf(left, 1000)) { ch.receive() }
                    if (cancelled && e == null) { status = "使用者停止"; break }
                    when (e) {
                        is Ev.Pid -> { pid = e.pid; workerPid = pid }
                        is Ev.Line -> onLine("  " + e.text)
                        is Ev.Done -> { result = e.result; status = "完成"; break@loop }
                        is Ev.Died -> { died = true; status = if (cancelled) "使用者停止" else "子行程閃退"; break@loop }
                        else -> {}
                    }
                }
                if (status != "完成") {
                    part.appendText("\n!! $status\n")
                    if (pid > 0 && status != "子行程閃退") Process.killProcess(pid)
                    if (pid > 0) crashReport(pid, part)
                }
            }
        } finally {
            runCatching { context.unbindService(conn) }
            if (pid > 0) {
                Process.killProcess(pid)
                if (!died) withTimeoutOrNull(5_000) { while (ch.receive() != Ev.Died) {} }
            }
            workerPid = 0
        }
        val sec = (System.currentTimeMillis() - t0) / 1000
        summary += "[${job.section}] ${job.title}：$status（${sec} 秒）"
        onLine("■ ${job.title}：$status（${sec} 秒）")
        return result
    }

    /** 子行程不正常結束：查系統記錄的結束原因，並附上它的 logcat。 */
    private suspend fun crashReport(pid: Int, part: File) {
        delay(1500) // 等系統把結束原因記下來
        val sb = StringBuilder()
        val am = context.getSystemService(ActivityManager::class.java)
        val info = runCatching { am.getHistoricalProcessExitReasons(context.packageName, pid, 1).firstOrNull() }.getOrNull()
        if (info == null) {
            sb.appendLine("系統沒有這個子行程（pid $pid）的結束紀錄")
        } else {
            sb.appendLine("結束原因：${reasonName(info.reason)}（${info.reason}），status ${info.status}，描述：${info.description}")
            if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                sb.appendLine("（原生程式崩潰：status 是 signal 編號，例如 11 = SIGSEGV、6 = SIGABRT、4 = SIGILL）")
            }
        }
        sb.appendLine("logcat（這個子行程的最後 150 行）：")
        withContext(Dispatchers.IO) { Jobs.ownLogcat(pid) }.takeLast(150).forEach { sb.appendLine("    $it") }
        part.appendText(sb.toString())
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生程式崩潰"
        ApplicationExitInfo.REASON_CRASH -> "Java 例外"
        ApplicationExitInfo.REASON_ANR -> "沒有回應"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "記憶體不足被系統結束"
        ApplicationExitInfo.REASON_SIGNALED -> "收到 signal"
        ApplicationExitInfo.REASON_EXIT_SELF -> "自己結束"
        ApplicationExitInfo.REASON_OTHER -> "其他"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "資源用量過高"
        ApplicationExitInfo.REASON_FREEZER -> "被凍結"
        else -> "代碼 $r"
    }

    private fun writeReport(o: Options, started: Long): File {
        val out = File(resultsDir, "probe-result-$stamp.txt")
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        val sb = StringBuilder()
        sb.appendLine("旅日翻譯 推論探測結果")
        sb.appendLine("探測 App ${pkg.versionName}（${context.packageName}），llama.cpp b13044，sherpa-onnx 2.0.3，qnn-runtime ${BuildConfig.QNN_VERSION}，OpenCL 後端${if (BuildConfig.WITH_OPENCL) "有編入" else "未編入"}")
        sb.appendLine("裝置：${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}），${Build.DISPLAY}")
        sb.appendLine("開始：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(started))}，共 ${(System.currentTimeMillis() - started) / 1000} 秒")
        sb.appendLine("參數：$o")
        if (cancelled) sb.appendLine("※ 使用者中途停止了測試")
        sb.appendLine()
        sb.appendLine("=== 摘要（每一項的狀態）===")
        summary.forEach { sb.appendLine(it) }
        out.writeText(sb.toString())
        parts.forEach { out.appendText(runCatching { it.readText() }.getOrElse { e -> "（讀不到 ${it.name}：$e）\n" }) }
        return out
    }
}
