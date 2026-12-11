package tw.jptranslator.probe

import android.content.Context
import android.os.Bundle
import com.geniex.sdk.bean.ChatMessage
import com.geniex.sdk.bean.GenerationConfig
import com.geniex.sdk.bean.LlmStreamResult
import com.geniex.sdk.bean.SamplerConfig
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * v0.9：用正式版 App 的翻譯模型、提示格式和 16 句旅遊對話，在手機上一句一句翻，量每句要幾秒、看譯文。
 *  - tr-cpu：探測 App 自己的 llama.cpp（和正式版同一版 b13044、同樣的斷詞與取樣）＝正式版現在在手機上的速度
 *  - tr-geniex：GenieX 的 llama.cpp（NPU 或 CPU），或 AI Hub 預編譯的 QAIRT 模型（NPU）
 * 一律 greedy（temperature 0），CPU 和 NPU 的譯文應該一樣；不一樣代表 NPU 算出來的數字有差。
 * minutes > 0：字幕模擬——每 interval 秒翻一句日文（輪流用 10 句），連續這麼多分鐘，看延遲、溫度、耗電。
 */
object TranslateJobs {

    /** 翻完全部句子（或字幕模擬），寫結果、摘要、耗電。 */
    fun runSet(
        context: Context, args: Bundle, out: Out, result: Bundle,
        canDo: (TranslateSet.Sentence) -> Boolean,
        one: (TranslateSet.Sentence) -> TranslateSet.Row,
    ) {
        val minutes = args.getInt("minutes", 0)
        val interval = args.getDouble("interval", 3.0)
        // 暖機：第一句先翻一次（不算）
        val warm = one(TranslateSet.SENTENCES.first())
        out.line("暖機：${if (warm.ok) "%.2f 秒".format(warm.totalS) else "失敗：${warm.error}"}")
        if (!warm.ok && minutes <= 0) {
            // 第一句就失敗多半是整個模型不能用，不用再試 15 句
            out.line("!! 暖機就失敗，不繼續")
            return
        }
        out.line("開始前：${SysInfo.thermalLine(context)}，${SysInfo.clusterFreqLine()}")
        if (minutes <= 0) {
            val meter = Power.Meter(context)
            val rows = mutableListOf<TranslateSet.Row>()
            for ((i, s) in TranslateSet.SENTENCES.withIndex()) {
                if (!canDo(s)) continue
                val r = one(s)
                rows += r
                out.line(TranslateSet.line(i, r))
            }
            out.line("摘要：${TranslateSet.summary(rows)}")
            out.line("耗電：${meter.stop()}")
            out.line("結束時：${SysInfo.thermalLine(context)}")
            val ok = rows.filter { it.ok }
            if (ok.isNotEmpty()) {
                result.putBoolean(Jobs.R_OK, true)
                result.putDouble(Jobs.R_BEST_TG, ok.map { it.genTps }.sorted()[ok.size / 2])
            }
            return
        }
        // 字幕模擬
        out.line("字幕模擬：每 %.1f 秒翻一句日文（10 句輪流），連續 %d 分鐘".format(interval, minutes))
        out.line("分鐘｜句數｜每句中位數／最長（秒）｜來不及（超過 %.1f 秒）｜耗電｜溫度".format(interval))
        val start = System.nanoTime()
        val end = start + minutes * 60_000_000_000L
        var k = 0
        var minuteRows = mutableListOf<TranslateSet.Row>()
        var meter = Power.Meter(context)
        var minute = 1
        val all = mutableListOf<TranslateSet.Row>()
        var sample: TranslateSet.Row? = null
        var failsInRow = 0
        while (System.nanoTime() < end) {
            val t0 = System.nanoTime()
            val s = TranslateSet.SUBTITLE[k++ % TranslateSet.SUBTITLE.size]
            val r = one(s)
            minuteRows += r
            all += r
            if (sample == null && r.ok) sample = r
            failsInRow = if (r.ok) 0 else failsInRow + 1
            if (failsInRow >= 5) {
                out.line("!! 連續 5 句失敗（最後一句：${r.error}），停止字幕模擬")
                break
            }
            val elapsed = (System.nanoTime() - t0) / 1e9
            if (elapsed < interval) Thread.sleep(((interval - elapsed) * 1000).toLong())
            if ((System.nanoTime() - start) / 1e9 >= minute * 60 || System.nanoTime() >= end) {
                val ok = minuteRows.filter { it.ok }.map { it.totalS }.sorted()
                val late = minuteRows.count { !it.ok || it.totalS > interval }
                out.line("%3d｜%3d｜%s｜%d｜%s｜%s".format(minute, minuteRows.size,
                    if (ok.isEmpty()) "全部失敗" else "%.2f／%.2f".format(ok[ok.size / 2], ok.last()), late, meter.stop(),
                    SysInfo.thermalLine(context)))
                minute++
                minuteRows = mutableListOf()
                meter = Power.Meter(context)
            }
        }
        meter.stop()
        sample?.let { out.line("譯文例：${it.s.text} → ${it.text}") }
        out.line("全部：${TranslateSet.summary(all)}")
        if (all.any { it.ok }) result.putBoolean(Jobs.R_OK, true)
    }

    // ── 探測 App 自己的 llama.cpp（CPU）──

    /** 模型參數可以只寫檔名（例如用 /probe try fetch 下載的檔案）：到模型資料夾找。 */
    private fun resolve(context: Context, args: Bundle) {
        val m = args.getString("model") ?: return
        if (!m.startsWith("/")) args.putString("model", File(Models.dir(context), m).path)
    }

    fun cpu(context: Context, args: Bundle, out: Out, result: Bundle) {
        resolve(context, args)
        val path = args.getString("model")!!
        val style = TranslateSet.Style.valueOf(args.getString("style")!!)
        val threads = args.getInt("threads", 6)
        val pin = args.getBoolean("pin", true)
        val cpuLib = args.getString("cpuLib").orEmpty()
        val maxTokens = args.getInt("maxTokens", 128)
        Jobs.llamaInit(context, out, File(args.getString("partFile")!!), cpuLib)
        if (!File(path).isFile) {
            out.line("找不到模型檔：$path（下載失敗或還沒下載）")
            return
        }
        val h = Native.benchLoad(path, false, 2048, 512)
        val msg = Native.text(Native.lastError())
        if (h == 0L) {
            out.line("!! 載入失敗：$msg")
            Jobs.flushLlamaLog(out, onlyProblems = true)
            return
        }
        out.line("模型：$msg；提示格式 $style；CPU 執行緒 $threads${if (pin) "（綁在最快的核心）" else ""}；${if (cpuLib.isEmpty()) "一般版" else cpuLib}；greedy，最多 $maxTokens tokens")
        Native.text(Native.chatTemplate(h)).takeIf { it.isNotBlank() }?.let { out.line("GGUF 內建 chat template（前 160 字）：${it.take(160).replace("\n", "⏎")}") }
        val cpus = if (pin) SysInfo.coresFastestFirst().take(threads).toIntArray() else null
        if (!Native.benchAttach(h, threads, cpus, -1, Native.PRIO_NORMAL)) {
            out.line("!! 建立 threadpool 失敗：${Native.text(Native.lastError())}")
            Native.benchFree(h)
            return
        }
        val params = floatArrayOf(maxTokens.toFloat(), 0f, 1f, 1f, 0f, 1f)
        try {
            runSet(context, args, out, result, { TranslateSet.supports(style, it) }) { s ->
                val st = DoubleArray(7)
                val bytes = Native.genRun(h, TranslateSet.prompt(style, s).toByteArray(), params, st)
                if (bytes == null) TranslateSet.Row(s, false, "", Native.text(Native.lastError()))
                else TranslateSet.Row(
                    s, true, TranslateSet.clean(Native.text(bytes)),
                    totalS = st[5], ttftS = st[2], promptTokens = st[0].toInt(), genTokens = st[3].toInt(),
                    genTps = if (st[4] > 0) st[3] / st[4] else 0.0, prefillTps = if (st[1] > 0) st[0] / st[1] else 0.0,
                )
            }
        } finally {
            Native.benchDetach(h)
            Native.benchFree(h)
        }
        Jobs.flushLlamaLog(out, onlyProblems = true)
    }

    // ── GenieX（llama.cpp NPU／CPU，或 QAIRT）──

    fun geniex(context: Context, args: Bundle, out: Out, result: Bundle) {
        if (!BuildConfig.WITH_GENIEX) {
            out.line("這個 APK 建置時關閉了 GenieX，略過")
            return
        }
        resolve(context, args)
        val runtime = args.getString("runtime")!!
        val style = args.getString("style")?.let { TranslateSet.Style.valueOf(it) }
        val maxTokens = args.getInt("maxTokens", 128)
        if (!GenieXJobs.initSdk(context, out)) return
        out.line("執行環境 $runtime，裝置 ${args.getString("device")}，模型 ${File(args.getString("model")!!).name}，" +
            "提示格式 ${style ?: "模型自己的 chat template（系統提示＝正式版一般聊天模型的系統提示）"}；greedy，最多 $maxTokens tokens")
        runBlocking {
            val llm = GenieXJobs.create(args, out) ?: return@runBlocking
            val gen = GenerationConfig().apply {
                this.maxTokens = maxTokens
                samplerConfig = SamplerConfig(0f, 1f, 1, 0f, 1f, 0f, 0f, 42, null, null, null)
            }
            fun prompt(s: TranslateSet.Sentence): String = if (style != null) TranslateSet.prompt(style, s) else runBlocking {
                llm.applyChatTemplate(
                    arrayOf(
                        ChatMessage(role = "system", content = TranslateSet.chatSystem(s.from, s.to)),
                        ChatMessage(role = "user", content = s.text),
                    ),
                    tools = "", enableThinking = false,
                ).getOrThrow().formattedText
            }
            try {
                runSet(context, args, out, result, { style == null || TranslateSet.supports(style, it) }) { s ->
                    runCatching {
                        runBlocking {
                            runCatching { llm.reset() }
                            val p = prompt(s)
                            val text = StringBuilder()
                            var profile: com.geniex.sdk.bean.ProfilingData? = null
                            var err: Throwable? = null
                            var stopped = false
                            val t0 = System.nanoTime()
                            var first = -1.0
                            llm.generateStreamFlow(prompt = p, config = gen).collect { r ->
                                when (r) {
                                    is LlmStreamResult.Token -> {
                                        if (first < 0) first = (System.nanoTime() - t0) / 1e9
                                        text.append(r.text)
                                        // 和 CPU 一樣：空一行就算翻完
                                        if (!stopped && blankLine(text.toString())) { stopped = true; runCatching { llm.stopStream() } }
                                    }
                                    is LlmStreamResult.Completed -> profile = r.profile
                                    is LlmStreamResult.Error -> err = r.throwable
                                    else -> {}
                                }
                            }
                            val total = (System.nanoTime() - t0) / 1e9
                            if (err != null && text.isEmpty()) throw err!!
                            val pf = profile
                            TranslateSet.Row(
                                s, true, TranslateSet.clean(text.toString()),
                                totalS = total, ttftS = if (first >= 0) first else total,
                                promptTokens = pf?.promptTokens?.toInt() ?: 0, genTokens = pf?.generatedTokens?.toInt() ?: 0,
                                genTps = pf?.decodingSpeed ?: 0.0, prefillTps = pf?.prefillSpeed ?: 0.0,
                            )
                        }
                    }.getOrElse { TranslateSet.Row(s, false, "", "$it") }
                }
            } finally {
                runCatching { llm.close() }
            }
        }
        Jobs.appendLogcat(out, GenieXJobs.LOG_FILTER, maxLines = 40, exclude = Regex("adsprpc|fastrpc"))
    }

    private fun blankLine(t: String): Boolean {
        val end = t.lastIndexOf("</think>")
        val from = if (end >= 0) end + 8 else if (t.contains("<think>")) return false else 0
        return t.substring(from).trimStart().contains("\n\n")
    }
}
