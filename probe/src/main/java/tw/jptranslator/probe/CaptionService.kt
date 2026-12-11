package tw.jptranslator.probe

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

/**
 * v0.9.5：讀 Android System Intelligence「即時字幕」視窗上的文字。
 * 只在測試進行時（[ARM_FILE] 存在）記錄，而且只記即時字幕所屬 App 的視窗；其他 App 的內容一律不讀。
 * 每次文字有變化就寫一行「毫秒時間戳\t套件\t文字」到 [LOG_FILE]（測試子行程讀這個檔）。
 */
class CaptionService : AccessibilityService() {

    companion object {
        const val ARM_FILE = "caption-arm"
        const val LOG_FILE = "caption-log.txt"
        /** 即時字幕可能屬於這些套件（不同手機不一樣）；測試時另外記下看到的視窗套件名稱。 */
        val CAPTION_PKGS = setOf("com.google.android.as")

        fun enabled(context: Context): Boolean {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return list.split(':').any { it.endsWith("/.CaptionService") || it.endsWith("/tw.jptranslator.probe.CaptionService") } &&
                list.contains(context.packageName)
        }
    }

    private var last = ""
    private val seenPkgs = mutableSetOf<String>()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val arm = File(filesDir, ARM_FILE)
        if (!arm.exists()) return
        val pkgs = runCatching { windows.mapNotNull { it.root?.packageName?.toString() } }.getOrDefault(emptyList())
        val log = File(filesDir, LOG_FILE)
        for (p in pkgs) if (seenPkgs.add(p)) runCatching { log.appendText("${System.currentTimeMillis()}\t#window\t$p\n") }
        val texts = runCatching {
            windows.filter { it.root?.packageName?.toString() in CAPTION_PKGS }.mapNotNull { w ->
                w.root?.let { collect(it).joinToString(" ").trim() }?.takeIf { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
        val text = texts.joinToString(" | ")
        if (text.isNotEmpty() && text != last) {
            last = text
            runCatching { log.appendText("${System.currentTimeMillis()}\t${pkgs.firstOrNull { it in CAPTION_PKGS }}\t${text.replace('\n', ' ')}\n") }
        }
    }

    private fun collect(n: AccessibilityNodeInfo, out: MutableList<String> = mutableListOf(), depth: Int = 0): List<String> {
        if (depth > 25) return out
        n.text?.toString()?.takeIf { it.isNotBlank() }?.let { out += it }
        for (i in 0 until n.childCount) n.getChild(i)?.let { collect(it, out, depth + 1) }
        return out
    }

    override fun onInterrupt() {}
}
