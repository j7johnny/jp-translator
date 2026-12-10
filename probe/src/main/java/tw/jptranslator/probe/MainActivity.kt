package tw.jptranslator.probe

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/** 單一畫面：勾選要測的項目 → 開始 → 結果檔可以分享或另存。 */
class MainActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var runner: Runner? = null
    private var resultFile: File? = null

    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var share: Button
    private lateinit var save: Button
    private val logLines = ArrayDeque<String>()

    private val checks = linkedMapOf<String, CheckBox>()
    private val fields = linkedMapOf<String, EditText>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 測試期間不讓螢幕關掉（關掉後系統可能限制背景程式，數字就不準了）
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "推論探測（${BuildConfig.VERSION_NAME}）"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "逐項測試這支手機能用哪些推論方式、不能用的錯誤訊息、能用時的速度。" +
                "每一項都在獨立的子行程裡跑，單一項目閃退不會影響其他項目。\n" +
                "第一次會下載約 4～5 GB 的模型（建議用 Wi-Fi）。全部跑完約 1.5～2 小時（不含下載），" +
                "測試時請接上電源、不要切換 App；子行程的畫面出現時是正常的。"
        })

        fun check(key: String, label: String) {
            val cb = CheckBox(this).apply { text = label; isChecked = true }
            checks[key] = cb
            root.addView(cb)
        }
        fun missing(on: Boolean) = if (on) "" else "（這個 APK 沒有編入）"
        check("top", "測試時把子行程的畫面放到最上層（取得 top-app 的 CPU 權限；建議開）")
        check("sys", "1. CPU 指令集、各核心最高頻率、記憶體")
        check("diag", "A. 核心使用權診斷：主行程／子行程服務／子行程畫面在最上層")
        check("gpu", "2. OpenCL、Vulkan 能不能用（驅動版本、擴充功能）")
        check("cpu", "3. llama.cpp CPU：Q4_0 執行緒 × poll × 綁定、Q4_K_M、優先權、對照組")
        check("kleidi", "3c. llama.cpp CPU（KleidiAI 版）" + missing(BuildConfig.WITH_KLEIDIAI))
        check("gpubench", "4. llama.cpp GPU：OpenCL 與 Vulkan 後端" + missing(BuildConfig.WITH_OPENCL || BuildConfig.WITH_VULKAN))
        check("geniex", "E. GenieX（Qualcomm）llama.cpp：NPU／GPU／CPU" + missing(BuildConfig.WITH_GENIEX))
        check("geniexHub", "E2. GenieX＋AI Hub 預編譯模型（NPU；會再下載約 1～2 GB）" + missing(BuildConfig.WITH_GENIEX))
        check("asr", "5. SenseVoice：sherpa cpu、ONNX Runtime cpu／XNNPACK／NNAPI／QNN NPU／QNN GPU（fp32 模型 900 MB）")
        check("qnn", "6. Qualcomm QNN HTP（NPU）／GPU 後端能不能載入")
        check("sustained", "S. 連續測試（CPU、CPU＋ADPF、CPU＋持續效能模式、NPU；排在最後）")

        fun field(key: String, label: String, value: Int) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(TextView(this).apply { text = label; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
            val et = EditText(this).apply {
                setText(value.toString())
                inputType = InputType.TYPE_CLASS_NUMBER
                minEms = 3
            }
            fields[key] = et
            row.addView(et)
            root.addView(row)
        }
        val d = Options()
        field("pp", "讀入提示 tokens", d.pp)
        field("tg", "生成 tokens", d.tg)
        field("reps", "每組重複次數", d.reps)
        field("maxThreads", "執行緒最多到", d.maxThreads)
        field("cooldown", "每組之間休息（秒）", d.cooldown)
        field("minutes", "連續測試每一種（分鐘）", d.minutes)
        field("rest", "連續測試之間休息（秒）", d.rest)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        start = Button(this).apply { text = "開始"; setOnClickListener { startRun() } }
        stop = Button(this).apply { text = "停止"; isEnabled = false; setOnClickListener { runner?.stop() } }
        buttons.addView(start)
        buttons.addView(stop)
        root.addView(buttons)
        val buttons2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        share = Button(this).apply { text = "分享結果檔"; isEnabled = false; setOnClickListener { shareResult() } }
        save = Button(this).apply { text = "另存結果檔"; isEnabled = false; setOnClickListener { saveResult() } }
        buttons2.addView(share)
        buttons2.addView(save)
        root.addView(buttons2)

        status = TextView(this).apply { setTypeface(typeface, Typeface.BOLD) }
        root.addView(status)
        log = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
        }
        logScroll = ScrollView(this).apply {
            addView(log)
            layoutParams = LinearLayout.LayoutParams(-1, (360 * resources.displayMetrics.density).toInt())
        }
        root.addView(logScroll)

        setContentView(ScrollView(this).apply { addView(root) })

        // 上一次的結果檔（例如 App 被關掉後重新開啟）
        File(getExternalFilesDir(null), "results").listFiles { f -> f.name.startsWith("probe-result-") }
            ?.maxByOrNull { it.lastModified() }?.let {
                resultFile = it
                share.isEnabled = true
                save.isEnabled = true
                status.text = "上一次的結果：${it.name}"
            }
    }

    private fun options(): Options {
        fun n(k: String, def: Int) = fields[k]?.text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: def
        val d = Options()
        return Options(
            sys = checks["sys"]!!.isChecked,
            diag = checks["diag"]!!.isChecked,
            gpuInfo = checks["gpu"]!!.isChecked,
            cpuBench = checks["cpu"]!!.isChecked,
            kleidi = checks["kleidi"]!!.isChecked,
            gpuBench = checks["gpubench"]!!.isChecked,
            geniex = checks["geniex"]!!.isChecked,
            geniexHub = checks["geniexHub"]!!.isChecked,
            asr = checks["asr"]!!.isChecked,
            qnn = checks["qnn"]!!.isChecked,
            sustained = checks["sustained"]!!.isChecked,
            top = checks["top"]!!.isChecked,
            pp = n("pp", d.pp).coerceIn(1, 512),
            tg = n("tg", d.tg).coerceIn(1, 512),
            reps = n("reps", d.reps).coerceIn(1, 10),
            maxThreads = n("maxThreads", d.maxThreads).coerceIn(1, 16),
            cooldown = n("cooldown", d.cooldown).coerceIn(0, 120),
            minutes = n("minutes", d.minutes).coerceIn(1, 60),
            rest = n("rest", d.rest).coerceIn(0, 900),
        )
    }

    private fun startRun() {
        val o = options()
        val r = Runner(applicationContext) { appendLog(it) }
        runner = r
        start.isEnabled = false
        stop.isEnabled = true
        share.isEnabled = false
        save.isEnabled = false
        logLines.clear()
        status.text = "測試中…"
        scope.launch {
            val f = try {
                r.runAll(o)
            } catch (e: Throwable) {
                appendLog("!! 主程式例外：$e")
                null
            }
            runner = null
            start.isEnabled = true
            stop.isEnabled = false
            if (f != null) {
                resultFile = f
                share.isEnabled = true
                save.isEnabled = true
                status.text = "完成。結果檔：${f.path}"
            } else {
                status.text = "沒有產生結果檔"
            }
        }
    }

    private fun appendLog(s: String) {
        logLines.addLast(s)
        while (logLines.size > 300) logLines.removeFirst()
        log.text = logLines.joinToString("\n")
        if (!s.startsWith("  ")) status.text = s
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun shareResult() {
        val f = resultFile ?: return
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, f.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "分享結果檔"))
    }

    private fun saveResult() {
        val f = resultFile ?: return
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, f.name)
        }, REQ_SAVE)
    }

    @Deprecated("Activity API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri = data?.data ?: return
        if (requestCode != REQ_SAVE || resultCode != RESULT_OK) return
        val f = resultFile ?: return
        runCatching {
            contentResolver.openOutputStream(uri)!!.use { it.write(f.readBytes()) }
        }.onSuccess { Toast.makeText(this, "已儲存", Toast.LENGTH_SHORT).show() }
            .onFailure { Toast.makeText(this, "儲存失敗：$it", Toast.LENGTH_LONG).show() }
    }

    override fun onResume() {
        super.onResume()
        current = this
        resumed = true
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onDestroy() {
        if (current === this) current = null
        runner?.stop()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val REQ_SAVE = 1

        /** Runner 要從看得到的主畫面開子行程的畫面。 */
        @Volatile var resumed = false
            private set
        @Volatile var current: MainActivity? = null
            private set
    }
}
