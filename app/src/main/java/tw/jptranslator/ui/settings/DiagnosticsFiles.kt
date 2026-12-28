package tw.jptranslator.ui.settings

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.core.DiagnosticsExport
import tw.jptranslator.engine.selftest.SelfTest
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.findActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「匯出診斷資料」和紀錄檔的「匯出成檔案」碰 Android 的那一半：收集手機和模型的資料、寫成檔案、交給系統的分享或存到下載資料夾。
 * 內容怎麼組、金鑰怎麼遮在 [DiagnosticsExport]（純邏輯，有測試）。
 */
internal object DiagnosticsFiles {
    /** 匯出的檔案放在 cache/diagnostics/（res/xml/subtitle_file_paths.xml 裡開放分享的就是這個資料夾）。 */
    private const val DIR = "diagnostics"

    /** 留在 cache 裡的匯出檔過這麼久就刪：裡面有紀錄檔，不要一直留著；太早刪，接收的 App 可能還沒讀完。 */
    private const val KEEP_MS = 60 * 60 * 1000L

    /** 檔名：「前綴-20261228-140322.txt」。 */
    fun fileName(prefix: String, at: Long = System.currentTimeMillis()): String =
        "$prefix-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(at))}.txt"

    /** 收集所有資料、組成診斷資料的文字。要讀檔、可能要載入原生函式庫，所以整段在背景執行緒。 */
    suspend fun collect(context: Context, appName: String): String = withContext(Dispatchers.IO) {
        val g = App.graph
        val s = g.settings.current
        val glossaries = g.glossary.lists.value
        val bench = g.benchmark.state.value
        val selfTest = g.selfTest.state.value
        DiagnosticsExport.build(
            DiagnosticsExport.Input(
                appName = appName,
                at = System.currentTimeMillis(),
                device = listOf(
                    "型號" to "${Build.MANUFACTURER} ${Build.MODEL}（${Build.DEVICE}）",
                    "晶片" to "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}",
                    "記憶體" to String.format(Locale.US, "%.1f GB", g.totalMemBytes / 1073741824.0) +
                        runCatching { g.ambient() }.getOrDefault("").let { if (it.isBlank()) "" else "（現在：$it）" },
                    "Android" to "${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）",
                ),
                app = listOfNotNull(
                    "版本" to "${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                    // 第一次呼叫會載入 llama.cpp 的原生函式庫；載不起來就不寫這一項
                    runCatching { g.llm.systemInfo() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { "推論函式庫" to it.trim() },
                    "NPU 執行環境" to if (g.llmBackend.npuBundled) "有" else "這個版本沒有",
                ),
                settings = s,
                extra = listOf(
                    // 只寫數量：名詞表和記住的句子都是使用者看過的內容，不放進診斷資料
                    "名詞表" to "${glossaries.size} 份（使用 ${glossaries.count { it.enabled }} 份，共 ${glossaries.sumOf { it.terms.size }} 條；內容不匯出）",
                    "記住翻過的句子" to "${s.memoryMode.label}・跨次保留 ${g.memory.keptSize()} 句・${ModelManager.formatBytes(g.memory.keptBytes())}（內容不匯出）",
                ),
                installed = g.models.models.value.filter { !it.bundled && g.models.isInstalled(it) }
                    .map { "${it.name}（${kindLabel(it.kind)}・${ModelManager.formatBytes(it.totalBytes)}・${it.id}）" },
                inUse = UseCase.entries.map { u ->
                    "${u.label}：" + ModePlan.slots(u).joinToString("；") { slot ->
                        val choice = g.chooser.choose(u, slot)
                        val spec = choice.spec
                        slot.label + " " + (spec?.shortName ?: "沒有") +
                            (if (spec != null && slot.kind == ModelKind.LLM) "・${g.llmDevice(u, spec).label}" else "") +
                            if (choice.pinned) "（指定）" else ""
                    }
                },
                npuNotes = listOfNotNull(
                    "這支手機可能支援：${if (g.npuMaybe) "是" else "否"}",
                    "上次在 NPU 上翻譯時 App 被關閉".takeIf { g.npuCrashedLastTime },
                    "這次開 App NPU 沒有回應過".takeIf { g.llmBackend.npuHung },
                    g.llmBackend.npuError.value?.let { "最近一次 NPU 錯誤：$it" },
                ),
                speedTest = bench.takeIf { it.rows.isNotEmpty() }?.report(),
                selfTest = selfTest.latest?.let { SelfTest.report(it, selfTest.previous) },
                crashes = runCatching { CrashReporter.all(context) }.getOrDefault(emptyList())
                    .sortedByDescending { it.time }.map { DiagnosticsExport.Crash(it.title, it.text) },
                log = AppLog.dump(),
            ),
        )
    }

    private fun kindLabel(kind: ModelKind) = when (kind) {
        ModelKind.LLM -> "翻譯模型"
        ModelKind.ASR -> "語音辨識模型"
        ModelKind.OCR -> "文字辨識模型"
    }

    /** 寫成 cache 裡的一個檔案（給 [share] 用）。順便把放太久的舊檔清掉。 */
    suspend fun write(context: Context, name: String, text: String): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val old = System.currentTimeMillis() - KEEP_MS
        dir.listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        File(dir, name).apply { writeText(text) }
    }

    /** 用系統的分享把 [file] 送出去。開不起來（沒有可以接的 App）回傳 false。 */
    fun share(context: Context, file: File, subject: String): Boolean = runCatching {
        // authority 和 AndroidManifest.xml 裡 SubtitleFileProvider 的一致
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.subtitles", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            // 分享面板的預覽、接收的 App 都靠這兩樣才讀得到檔案
            clipData = ClipData.newUri(context.contentResolver, subject, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, subject)
        val activity = context.findActivity()
        if (activity != null) activity.startActivity(chooser) else context.startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /** 存到「下載」資料夾（透過 MediaStore，不需要儲存權限）。 */
    suspend fun saveToDownloads(context: Context, name: String, text: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("建立不了檔案")
            resolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: error("寫不進檔案")
        }.onFailure { AppLog.e("診斷", "存到下載資料夾失敗", it) }.isSuccess
    }
}
