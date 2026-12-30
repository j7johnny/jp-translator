package tw.jptranslator.engine.translate

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 「記住翻過的句子」選「跨次保留」時，相機、螢幕、即時字幕翻過的句子存在手機裡，關掉 App 之後再看到同樣的字
 * （遊戲選單、常去的店、反覆出現的狀聲詞）直接用，不用再翻。用它的是 [TranslationMemory]。
 *
 * 裡面是畫面上出現過、聽到過的文字，可能有私人內容：只存在 App 自己的資料夾（不備份、不上傳），
 * 改成另外兩種設定就全部刪掉。App 更新後也全部清掉（[version] 變了）：翻譯的做法可能改了。
 *
 * 檔案一行一句（JSON 陣列：鍵、譯文、引擎），翻好一句就在最後面加一行；太多時丟掉最久沒用到的，重寫一次。
 * 鍵由呼叫端組，要包含會影響譯文的所有東西（模型、方向、名詞表、版本）。
 */
class TranslationStore(private val file: File, val maxEntries: Int = 5000, private val version: Int = 0) {
    data class Entry(val text: String, val engine: String)

    /** 最近用過的排在最後；null 是還沒讀檔。 */
    private var map: LinkedHashMap<String, Entry>? = null

    /** 檔案裡有幾行（同一句寫過好幾次、或已經丟掉的也算）。 */
    private var lines = 0

    /** 這次開 App 以來，直接用存好的譯文幾次。 */
    @Volatile
    var hits = 0
        private set

    @Synchronized
    fun size(): Int = load().size

    /** 檔案現在佔多少位元組。 */
    @Synchronized
    fun bytes(): Long {
        load()
        return if (file.isFile) file.length() else 0
    }

    @Synchronized
    fun get(key: String): Entry? = load()[key]?.also { hits++ }

    @Synchronized
    fun put(key: String, entry: Entry) {
        val m = load()
        if (m.put(key, entry) == entry) return
        if (m.size > maxEntries) {
            // 一次多丟一點，不要之後每一句都重寫整個檔案
            val drop = m.size - maxEntries * 9 / 10
            m.keys.take(drop).forEach(m::remove)
            rewrite(m)
        } else {
            file.parentFile?.mkdirs()
            file.appendText(line(key, entry))
            if (++lines > maxEntries * 2) rewrite(m)
        }
    }

    /** 全部刪掉；回傳刪了幾句。 */
    @Synchronized
    fun clear(): Int {
        val n = runCatching { load().size }.getOrDefault(0)
        file.delete()
        map = LinkedHashMap(16, 0.75f, true)
        lines = 0
        return n
    }

    private fun versionFile() = File(file.path + ".version")

    private fun load(): LinkedHashMap<String, Entry> = map ?: LinkedHashMap<String, Entry>(256, 0.75f, true).also { m ->
        // 別的版本存的不算數
        val stamp = versionFile()
        if (runCatching { stamp.readText().trim() }.getOrNull() != version.toString()) {
            file.delete()
            runCatching {
                file.parentFile?.mkdirs()
                stamp.writeText(version.toString())
            }
        }
        if (file.isFile) {
            file.forEachLine { l ->
                lines++
                // 寫到一半被關掉的那一行讀不懂：跳過就好
                val v = runCatching { Json.decodeFromString(row, l) }.getOrNull()
                if (v != null && v.size == 3) m[v[0]] = Entry(v[1], v[2])
            }
            // 上次最後一行沒寫完的話，補一個換行，下一句才不會接在它後面
            if (lines > 0 && !endsWithNewline()) file.appendText("\n")
        }
        map = m
    }

    private fun endsWithNewline(): Boolean = java.io.RandomAccessFile(file, "r").use { f ->
        if (f.length() == 0L) return true
        f.seek(f.length() - 1)
        f.read() == '\n'.code
    }

    private fun rewrite(m: Map<String, Entry>) {
        val tmp = File(file.path + ".tmp")
        tmp.bufferedWriter().use { w -> m.forEach { (k, e) -> w.write(line(k, e)) } }
        if (!tmp.renameTo(file)) tmp.delete()
        lines = m.size
    }

    private fun line(key: String, e: Entry) = Json.encodeToString(row, listOf(key, e.text, e.engine)) + "\n"

    private companion object {
        val row = ListSerializer(String.serializer())
    }
}
