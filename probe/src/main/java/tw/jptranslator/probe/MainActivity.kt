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
import kotlinx.coroutines.withContext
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
    private lateinit var bgButton: Button
    private lateinit var envNote: EditText
    private lateinit var lastButton: Button
    private lateinit var runTitle: TextView
    private lateinit var doneRow: LinearLayout
    private lateinit var settingsView: View
    private lateinit var runView: View
    private lateinit var progressText: TextView
    private lateinit var bar: android.widget.ProgressBar
    private lateinit var remoteStatus: TextView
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
                "第五版：開始前先列出全部項目，顯示進度與預估剩餘時間（通知列也有）。" +
                "NPU、語音辨識這類可以在背景跑的項目，畫面上有「縮到背景」按鈕（預設仍在前景跑）；" +
                "之後遇到需要前景的項目會發通知請你回來。\n" +
                "下面設定 GitHub 權杖後，每一項的結果會貼到 GitHub，Claude 可以看進度、改測試計畫、用留言下指令。\n" +
                "連續測試前會等手機降溫到電池 38°C 以下（最多 10 分鐘）。建議全程接上電源。"
        })
        val d = Options()
        fun check(key: String, label: String, on: Boolean) {
            val cb = CheckBox(this).apply { text = label; isChecked = on }
            checks[key] = cb
            root.addView(cb)
        }
        fun missing(on: Boolean) = if (on) "" else "（這個 APK 沒有編入）"
        check("quick", "快速模式：每組 1 次、掃描的設定變少、連續測試變短（約一半時間）", d.quick)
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
        check("asr", "5. SenseVoice：sherpa cpu、ONNX Runtime cpu、固定形狀模型的 QNN NPU／GPU（fp32 900 MB）", d.asr)
        check("asrFix", "5b. SenseVoice 修正版（LayerNorm 改寫，讓 NPU 的 fp16 不溢位）：cpu／NPU／GPU（下載 2 × 900 MB）", d.asrFix)
        check("systemAi", "5c. 手機內建 AI：系統語音辨識、ML Kit 語音辨識／語音翻譯／Gemini Nano、ASUS 等 AI App 盤點（第一次可能要下載 Google 的模型）", d.systemAi)
        check("translate", "T. 翻譯 16 句：正式版的翻譯模型（Hy-MT3、PLaMo、Index-Translate）在 CPU／NPU，加上 QAIRT、Gemini Nano、ML Kit、Android 翻譯（下載約 6 GB）", d.translate)
        check("translateLarge", "T. 加測 4B 翻譯模型（TranslateGemma、GalTransl；再下載約 5 GB）", d.translateLarge)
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
        field("subMinutes", "字幕模擬每一種（分鐘）", d.subMinutes)
        field("subInterval", "字幕模擬每幾秒一句", d.subInterval)
        envNote = EditText(this).apply {
            hint = "測試環境備註（例如：拆殼、外接風扇、接電源）"
            setText(getSharedPreferences("ui", MODE_PRIVATE).getString("envNote", ""))
        }
        root.addView(TextView(this).apply { text = "測試環境備註（寫進結果檔、貼到 GitHub；不要寫個人資料）" })
        root.addView(envNote)

        start = Button(this).apply { text = "開始測試"; setOnClickListener { startRun() } }
        root.addView(start)
        lastButton = Button(this).apply { text = "看上一次的結果"; isEnabled = false; setOnClickListener { showRun(true) } }
        root.addView(lastButton)

        addRemoteSettings(root)
        settingsView = ScrollView(this).apply { addView(root) }

        // ── v5.1：測試中的畫面（和設定分開；停止、縮到背景固定在上面，記錄在下面自己捲動）──
        val run = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        runTitle = TextView(this).apply { textSize = 18f; setTypeface(typeface, Typeface.BOLD); text = "測試中" }
        run.addView(runTitle)
        progressText = TextView(this).apply { textSize = 14f }
        bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        run.addView(progressText)
        run.addView(bar)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stop = Button(this).apply {
            text = "停止"
            // 0.9.2：先確認（和「縮到背景」在同一排，容易誤按）
            setOnClickListener {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setMessage("確定要停止全部測試嗎？已經跑完的項目會寫進結果檔。")
                    .setPositiveButton("停止") { _, _ ->
                        runner?.stop()
                        status.text = "停止中：等目前這一項結束後寫出結果檔…"
                    }
                    .setNegativeButton("繼續測試", null)
                    .show()
            }
        }
        bgButton = Button(this).apply {
            text = "縮到背景"
            isEnabled = false
            setOnClickListener {
                runner?.bgMode = true
                Toast.makeText(this@MainActivity, "之後能在背景跑的項目都在背景跑；需要前景的項目開始前會發通知請你回來", Toast.LENGTH_LONG).show()
                moveTaskToBack(true)
            }
        }
        row.addView(stop, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(bgButton, LinearLayout.LayoutParams(0, -2, 1f))
        run.addView(row)
        run.addView(TextView(this).apply {
            textSize = 12f
            text = "「縮到背景」：NPU、語音辨識這類項目可以在背景跑，手機可以拿去用；CPU 測速要在前景，輪到時會發通知請你回來。"
        })
        status = TextView(this).apply { setTypeface(typeface, Typeface.BOLD) }
        run.addView(status)
        log = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
        }
        logScroll = ScrollView(this).apply { addView(log) }
        run.addView(logScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        doneRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        share = Button(this).apply { text = "分享結果檔"; setOnClickListener { shareResult() } }
        save = Button(this).apply { text = "另存結果檔"; setOnClickListener { saveResult() } }
        val back = Button(this).apply { text = "回到設定"; setOnClickListener { showRun(false) } }
        doneRow.addView(share, LinearLayout.LayoutParams(0, -2, 1f))
        doneRow.addView(save, LinearLayout.LayoutParams(0, -2, 1f))
        doneRow.addView(back, LinearLayout.LayoutParams(0, -2, 1f))
        run.addView(doneRow)
        runView = run

        setContentView(android.widget.FrameLayout(this).apply {
            addView(settingsView, android.widget.FrameLayout.LayoutParams(-1, -1))
            addView(runView, android.widget.FrameLayout.LayoutParams(-1, -1))
        })
        showRun(false)

        // 上一次的結果檔（例如 App 被關掉後重新開啟）
        File(getExternalFilesDir(null), "results").listFiles { f -> f.name.startsWith("probe-result-") }
            ?.maxByOrNull { it.lastModified() }?.let {
                resultFile = it
                lastButton.isEnabled = true
                lastButton.text = "看上一次的結果（${it.name}）"
                status.text = "上一次的結果：${it.name}"
                doneRow.visibility = View.VISIBLE
            }
    }

    /** 切換「設定」和「測試中／結果」兩個畫面。 */
    private fun showRun(on: Boolean) {
        runView.visibility = if (on) View.VISIBLE else View.GONE
        settingsView.visibility = if (on) View.GONE else View.VISIBLE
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
            asr = checks["asr"]!!.isChecked,
            qnn = checks["qnn"]!!.isChecked,
            asrFix = checks["asrFix"]!!.isChecked,
            systemAi = checks["systemAi"]!!.isChecked,
            translate = checks["translate"]!!.isChecked,
            translateLarge = checks["translateLarge"]!!.isChecked,
            sustained = checks["sustained"]!!.isChecked,
            top = checks["top"]!!.isChecked,
            quick = checks["quick"]!!.isChecked,
            pp = n("pp", d.pp).coerceIn(1, 512),
            tg = n("tg", d.tg).coerceIn(1, 512),
            reps = n("reps", d.reps).coerceIn(1, 10),
            maxThreads = n("maxThreads", d.maxThreads).coerceIn(1, 16),
            cooldown = n("cooldown", d.cooldown).coerceIn(0, 120),
            minutes = n("minutes", d.minutes).coerceIn(1, 60),
            npuMinutes = n("npuMinutes", d.npuMinutes).coerceIn(1, 60),
            rest = n("rest", d.rest).coerceIn(0, 900),
            subMinutes = n("subMinutes", d.subMinutes).coerceIn(1, 30),
            subInterval = n("subInterval", d.subInterval).coerceIn(1, 30),
        )
    }

    /** only：v0.6 遠端「/probe try、run」在閒置時只跑指定的項目（代號＋額外參數）。 */
    private fun startRun(only: List<Pair<String, org.json.JSONObject?>>? = null) {
        if (runner != null) return
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // 通知列的進度、「請回到 App」的提醒要這個權限；不給也照跑
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
        }
        if (checks["systemAi"]?.isChecked == true &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // 系統語音辨識服務會檢查呼叫端的麥克風權限（測試只餵錄音檔，不會錄音）；不給的話那一項會失敗，其他照跑
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), REQ_NOTIFY + 1)
        }
        val r = Runner(applicationContext, { appendLog(it) }) { p -> runOnUiThread { showProgress(p) } }
        r.envNote = envNote.text.toString().trim()
        getSharedPreferences("ui", MODE_PRIVATE).edit().putString("envNote", r.envNote).apply()
        runner = r
        start.isEnabled = false
        stop.isEnabled = true
        stop.visibility = View.VISIBLE
        bgButton.visibility = View.VISIBLE
        doneRow.visibility = View.GONE
        runTitle.text = "測試中"
        progressText.text = "準備中（列出項目、估計時間）…"
        bar.progress = 0
        logLines.clear()
        log.text = ""
        status.text = "測試中…"
        showRun(true)
        scope.launch {
            var o = options()
            val rs = Remote.settings
            if (rs.ok && rs.usePlan) {
                val (plan, err) = withContext(Dispatchers.IO) { Remote.fetchPlan() }
                if (plan != null) {
                    plan.options?.let { o = Remote.applyOptions(o, it) }
                    r.plan = plan
                    appendLog("套用 GitHub 測試計畫：${plan.describe()}")
                } else appendLog("GitHub 測試計畫：$err（照畫面上的設定跑）")
            }
            val f = try {
                if (only != null) r.runOnly(o, only) else r.runAll(o)
            } catch (e: Throwable) {
                appendLog("!! 主程式例外：$e")
                null
            }
            runner = null
            start.isEnabled = true
            stop.isEnabled = false
            bgButton.isEnabled = false
            stop.visibility = View.GONE
            bgButton.visibility = View.GONE
            runTitle.text = if (r.cancelled) "已停止" else "測試完成"
            bar.progress = if (r.cancelled) bar.progress else 1000
            doneRow.visibility = View.VISIBLE
            if (f != null) {
                resultFile = f
                lastButton.isEnabled = true
                lastButton.text = "看上一次的結果（${f.name}）"
                status.text = "結果檔：${f.name}"
            } else {
                status.text = "沒有產生結果檔"
            }
        }
    }

    private fun showProgress(p: Progress) {
        progressText.text = p.text
        bar.progress = p.fraction
        bgButton.isEnabled = runner != null
    }

    // ── v5：GitHub 通道設定 ──

    private fun addRemoteSettings(root: LinearLayout) {
        val s = Remote.load(this)
        root.addView(TextView(this).apply {
            text = "\nGitHub 通道（${Remote.REPO}）"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "權杖：GitHub → Settings → Developer settings → Fine-grained tokens，只選這個 repo，" +
                "Repository permissions 給 Issues、Pull requests「Read and write」，Contents「Read-only」（讀測試計畫）。權杖只存在這支手機。\n" +
                "repo 是公開的：貼上去的只有項目名稱、速度數字、錯誤摘要；路徑只留檔名。"
        })
        val token = EditText(this).apply {
            hint = "github_pat_…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(s.token)
        }
        root.addView(token)
        fun num(label: String, v: Int): EditText {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(TextView(this).apply { text = label; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
            val et = EditText(this).apply { setText(if (v > 0) v.toString() else ""); inputType = InputType.TYPE_CLASS_NUMBER; minEms = 4 }
            row.addView(et)
            root.addView(row)
            return et
        }
        val issue = num("結果 issue 編號", s.issue)
        val pr = num("草稿 PR 編號（即時通知用）", s.pr)
        val live = CheckBox(this).apply {
            text = "即時通知 Claude：重要事件（失敗、閃退、異常、等你回來、跑完）也貼到草稿 PR，會叫醒有訂閱的 Claude 對話"
            isChecked = s.live
        }
        val usePlan = CheckBox(this).apply {
            text = "照 GitHub 上的測試計畫跑（${Remote.PLAN_PATH}；每一項開始前重讀）"
            isChecked = s.usePlan
        }
        val remoteStart = CheckBox(this).apply {
            text = "允許 Claude 用「/probe start」開始測試（只在 App 開著、沒有在測試時）"
            isChecked = s.remoteStart
        }
        root.addView(live); root.addView(usePlan); root.addView(remoteStart)
        remoteStatus = TextView(this).apply { text = "通道狀態：${Remote.lastStatus}" }
        fun current() = Remote.Settings(
            token = token.text.toString().trim(),
            issue = issue.text.toString().toIntOrNull() ?: 0,
            pr = pr.text.toString().toIntOrNull() ?: 0,
            live = live.isChecked, usePlan = usePlan.isChecked, remoteStart = remoteStart.isChecked,
        )
        live.setOnCheckedChangeListener { _, _ -> Remote.save(this, current()) }
        usePlan.setOnCheckedChangeListener { _, _ -> Remote.save(this, current()) }
        remoteStart.setOnCheckedChangeListener { _, _ -> Remote.save(this, current()) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = "儲存"
            setOnClickListener {
                Remote.save(this@MainActivity, current())
                Toast.makeText(this@MainActivity, "已儲存", Toast.LENGTH_SHORT).show()
            }
        })
        row.addView(Button(this).apply {
            text = "儲存並測試連線"
            setOnClickListener {
                Remote.save(this@MainActivity, current())
                remoteStatus.text = "測試連線中…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) { Remote.check() }
                    remoteStatus.text = r
                }
            }
        })
        root.addView(row)
        root.addView(remoteStatus)
        Remote.onStatus = { st -> runOnUiThread { if (::remoteStatus.isInitialized) remoteStatus.text = "通道狀態：$st" } }
        Remote.onCommand = { cmd, args -> handleCommand(cmd, args) }
        Remote.start(applicationContext)
    }

    /** 遠端指令（在背景執行緒）。 */
    private fun handleCommand(cmd: String, args: List<String>): String {
        if (cmd == "live") {
            val on = args.firstOrNull()?.lowercase() in setOf("on", "1", "true", "開")
            Remote.setLive(applicationContext, on)
            return "即時通知 Claude：${if (on) "開" else "關"}（App 的勾選框下次開啟時會更新）"
        }
        if (cmd == "info") return Info.run(applicationContext, args)
        val act = current ?: this
        val r = act.runner
        if (r != null) return r.command(cmd, args)
        fun canStart() = when {
            !Remote.settings.remoteStart -> "App 沒有允許遠端開始（設定裡的勾選框）"
            !visible -> "App 不在螢幕上，不能開始（子行程的畫面要從看得到的主畫面開）"
            else -> null
        }
        return when (cmd) {
            "try", "run", "rerun" -> {
                val only = if (cmd == "try") args.firstOrNull()?.let { listOf(it to parseParams(args.drop(1))) }
                else args.map { it to null }
                when {
                    only.isNullOrEmpty() -> "用法：/probe try <代號> 參數=值 …，或 /probe run <代號…>"
                    else -> canStart() ?: run {
                        act.runOnUiThread { act.startRun(only) }
                        "開始只跑：${only.joinToString { (id, p) -> id + (p?.let { "（$it）" } ?: "") }}"
                    }
                }
            }
            "start" -> canStart() ?: run {
                act.runOnUiThread { act.startRun() }
                "開始測試（照畫面上的勾選＋GitHub 測試計畫）"
            }
            "status" -> "目前沒有在測試（App 開著，${SysInfo.thermalLine(applicationContext)}）"
            "help" -> "目前沒有在測試。指令：start、run <代號…>、try <代號> 參數=值 …、info …、status、live on|off"
            else -> "目前沒有在測試；可用 /probe start、run、try（需要在 App 裡允許遠端開始）、info"
        }
    }

    private fun appendLog(s: String) {
        logLines.addLast(s)
        while (logLines.size > 300) logLines.removeFirst()
        log.text = logLines.joinToString("\n")
        if (!s.startsWith("  ")) status.text = s
        // 使用者往上捲在看舊記錄時不要拉回最下面
        val child = logScroll.getChildAt(0)
        val nearBottom = child == null || logScroll.scrollY + logScroll.height >= child.height - 200
        if (nearBottom) logScroll.post { logScroll.scrollTo(0, log.height) }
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
        // 使用者回到 App：結束「背景模式」，之後的項目恢復在前景跑
        runner?.let { if (it.bgMode) { it.bgMode = false; appendLog("回到 App：之後的項目恢復在前景跑") } }
        KeepAliveService.clearAlert(this)
    }

    override fun onStop() {
        visible = false
        super.onStop()
    }

    // 0.9.2：測試中按返回不要關掉主畫面（關掉會停止測試）；測試畫面沒在跑時回到設定
    @Deprecated("Activity.onBackPressed")
    override fun onBackPressed() {
        when {
            runner != null -> Toast.makeText(this, "測試進行中：要停止請按「停止」；要用手機做別的事請按「縮到背景」", Toast.LENGTH_LONG).show()
            runView.visibility == View.VISIBLE -> showRun(false)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (current === this) current = null
        runner?.stop()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val REQ_SAVE = 1
        private const val REQ_NOTIFY = 2

        /** Runner 要從看得到的主畫面開子行程的畫面。 */
        @Volatile var visible = false
            private set
        @Volatile var current: MainActivity? = null
            private set
    }
}
