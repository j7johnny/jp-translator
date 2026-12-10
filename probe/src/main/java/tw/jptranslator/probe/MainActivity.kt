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
                "第三版：預設只勾還沒有答案的項目（v2 已有結論的診斷、GPU 預設不勾）。" +
                "第一次會再下載約 5 GB（Qwen3 4B 2.2 GB、AI Hub Qwen3-4B 約 2～3 GB），建議用 Wi-Fi。" +
                "全部跑完約 1.5～2 小時（不含下載）。\n" +
                "請全程接上電源、不要切換 App 或鎖螢幕；子行程的畫面出現時是正常的。" +
                "結果檔每一項都會記錄電量、是否充電、是否在省電模式。"
        })
        val d = Options()
        fun check(key: String, label: String, on: Boolean) {
            val cb = CheckBox(this).apply { text = label; isChecked = on }
            checks[key] = cb
            root.addView(cb)
        }
        fun missing(on: Boolean) = if (on) "" else "（這個 APK 沒有編入）"
        check("top", "測試時把子行程的畫面放到最上層（取得 top-app 的 CPU 權限；建議開）", d.top)
        check("sys", "1. CPU 指令集、各核心最高頻率、記憶體、電源", d.sys)
        check("diag", "A. 核心使用權診斷（v2 已確認：服務方式只能用 0～5 號核心）", d.diag)
        check("gpu", "2. OpenCL、Vulkan 資訊（v2 已測）", d.gpuInfo)
        check("cpu", "3. llama.cpp CPU 一般版：Q4_0 執行緒 × poll × 綁定（v2 閃退的那項，已修）、Q4_K_M", d.cpuBench)
        check("kleidi", "3c. llama.cpp CPU KleidiAI 版：Q4_0 掃描＋Qwen3 4B" + missing(BuildConfig.WITH_KLEIDIAI), d.kleidi)
        check("gpubench", "4. llama.cpp GPU：OpenCL 與 Vulkan（v2：比 CPU 慢一半以上）" + missing(BuildConfig.WITH_OPENCL || BuildConfig.WITH_VULKAN), d.gpuBench)
        check("geniex", "E. GenieX llama.cpp NPU：Qwen3 1.7B Q4_0／Q4_K_M" + missing(BuildConfig.WITH_GENIEX), d.geniex)
        check("big", "E. 大一號模型 Qwen3 4B Q4_0（NPU 與 KleidiAI CPU；下載 2.2 GB）", d.big)
        check("geniexHub", "E2. AI Hub 預編譯模型（QAIRT NPU）：Qwen3-1.7B、Qwen3-4B" + missing(BuildConfig.WITH_GENIEX), d.geniexHub)
        check("elyza", "E2. 再加日文專用 Llama-v3-ELYZA-JP-8B（AI Hub，下載約 5 GB）", d.elyza)
        check("asr", "5. SenseVoice：sherpa cpu、ONNX Runtime cpu、固定形狀模型的 QNN NPU／GPU（fp32 900 MB）", d.asr)
        check("qnn", "6. Qualcomm QNN HTP（NPU）後端能不能載入", d.qnn)
        check("sustained", "S. 連續測試：CPU 一般版／KleidiAI 版（各有無 ADPF）、NPU（排在最後）", d.sustained)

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
        field("pp", "讀入提示 tokens", d.pp)
        field("tg", "生成 tokens", d.tg)
        field("reps", "每組重複次數", d.reps)
        field("maxThreads", "執行緒最多到", d.maxThreads)
        field("cooldown", "每組之間休息（秒）", d.cooldown)
        field("minutes", "連續測試每一種（分鐘）", d.minutes)
        field("npuMinutes", "NPU 連續測試（分鐘）", d.npuMinutes)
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
            big = checks["big"]!!.isChecked,
            geniexHub = checks["geniexHub"]!!.isChecked,
            elyza = checks["elyza"]!!.isChecked,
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
            npuMinutes = n("npuMinutes", d.npuMinutes).coerceIn(1, 60),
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

    // v3：改用「看得到」（onStart～onStop）判斷，不用 onResume：低電量提示這類對話框蓋上來時畫面只是 pause，
    // 仍然看得到、可以開子行程的畫面；v2 用 resumed 判斷，被對話框蓋住就誤判成「切到別的 App」。
    override fun onStart() {
        super.onStart()
        current = this
        visible = true
    }

    override fun onStop() {
        visible = false
        super.onStop()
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
        @Volatile var visible = false
            private set
        @Volatile var current: MainActivity? = null
            private set
    }
}
