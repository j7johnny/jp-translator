package tw.jptranslator.probe

import android.content.Context
import java.io.File

/**
 * v0.6：`/probe info …`：只讀的手機狀態查詢（不能執行任意指令）。
 * 回傳的文字會貼到公開的 GitHub，路徑只留檔名（Remote.redact）。
 */
object Info {
    const val USAGE = "用法：/probe info freq|thermal|mem|cpu|process|models|logcat [行數]|last|part <代號>"

    fun run(context: Context, args: List<String>): String {
        val what = args.firstOrNull()?.lowercase() ?: return USAGE
        val text = runCatching {
            when (what) {
                "freq" -> SysInfo.clusterFreqLine() + "\n" + (0 until SysInfo.cpuCount()).joinToString("\n") { c ->
                    "cpu$c：目前 ${SysInfo.mhz(SysInfo.curFreqKHz(c))}，最高 ${SysInfo.mhz(SysInfo.maxFreqKHz(c))}"
                }
                "thermal", "battery" -> SysInfo.thermalLine(context) + "\n" + SysInfo.powerReport(context)
                "mem" -> SysInfo.memoryReport(context)
                "cpu" -> SysInfo.cpuReport()
                "process" -> SysInfo.processReport(context)
                "models" -> listDir(Models.dir(context), 2) + "\n" + listDir(File(context.filesDir, "static"), 1)
                "logcat" -> {
                    val n = args.getOrNull(1)?.toIntOrNull()?.coerceIn(10, 400) ?: 120
                    val lines = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "2000")).inputStream
                        .bufferedReader().readLines()
                    Jobs.squeeze(lines.filterNot { Jobs.NOISE.containsMatchIn(it) }).takeLast(n)
                        .joinToString("\n") { if (it.length > 300) it.take(300) + "…" else it }
                }
                "last" -> lastResult(context)?.let { f ->
                    f.name + "\n" + f.readText().substringBefore("\n=== [").take(20_000)
                } ?: "手機上沒有結果檔"
                "part" -> {
                    val id = args.getOrNull(1) ?: return "用法：/probe info part <代號>"
                    val f = lastResult(context) ?: return "手機上沒有結果檔"
                    val sections = f.readText().split("\n=== [")
                    val hit = sections.filter { it.contains("代號：$id\n") || it.contains("代號：$id#") }
                    if (hit.isEmpty()) "${f.name} 裡沒有代號 $id" else hit.joinToString("\n") { "=== [$it" }
                }
                else -> USAGE
            }
        }.getOrElse { "查詢失敗：$it" }
        return Remote.excerpt(text, head = 40, tail = 200, maxChars = 30_000)
    }

    private fun lastResult(context: Context) =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "results")
            .listFiles { f -> f.name.startsWith("probe-result-") }?.maxByOrNull { it.lastModified() }

    private fun listDir(dir: File, depth: Int, indent: String = ""): String = buildString {
        if (!dir.exists()) { appendLine("$indent${dir.name}/：不存在"); return@buildString }
        appendLine("$indent${dir.name}/")
        dir.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (f.isDirectory) { if (depth > 1) append(listDir(f, depth - 1, "$indent  ")) else appendLine("$indent  ${f.name}/") }
            else appendLine("$indent  ${f.name}  ${SysInfo.mib(f.length())}")
        }
    }
}
