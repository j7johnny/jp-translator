package tw.jptranslator.engine.doc

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// 讀檔、讀寫 zip（EPUB 和 DOCX 都是 zip）的共用工具。不依賴 Android。

internal object DocIo {
    /** 單一個文字／XML 檔最多讀這麼大（解壓縮後）。正常的書一章頂多幾 MB，超過的不是壞檔就是 zip 炸彈。 */
    const val MAX_ENTRY_BYTES = 50L * 1024 * 1024

    /** 一個檔案裡讀進記憶體的文字合計上限。 */
    private const val MAX_TEXT_BYTES = 200L * 1024 * 1024

    /** 重新打包時，整個檔案解壓縮後的上限（圖片、字型是邊讀邊寫，不佔記憶體，但也不能無限大）。 */
    private const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024

    private const val TOO_BIG = "這個檔案太大了，沒辦法處理。"

    /** 把串流讀完（最多 [limit] 位元組，超過就丟 [DocException]）；不負責關。 */
    fun readLimited(input: InputStream, limit: Long = MAX_ENTRY_BYTES): ByteArray {
        val out = ByteArrayOutputStream(maxOf(32, minOf(input.available(), 1 shl 20)))
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) throw DocException(TOO_BIG)
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * 把 zip 裡 [wanted] 要的項目讀進記憶體（檔名 → 內容）。同名的只留第一個。
     * 不是 zip（或壞了）會讀到 0 個項目，由呼叫的人判斷。
     */
    fun readZip(open: () -> InputStream, wanted: (String) -> Boolean): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        open().use { raw ->
            val zip = ZipInputStream(raw.buffered())
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (entry.isDirectory || name in entries || !wanted(name)) continue
                val bytes = readLimited(zip)
                total += bytes.size
                if (total > MAX_TEXT_BYTES) throw DocException(TOO_BIG)
                entries[name] = bytes
            }
        }
        return entries
    }

    /**
     * 把原本的 zip 重新打包到 [out]：[replaced] 裡有的項目換成新內容，其他的內容原封不動地抄過去。
     * [storedFirst]（EPUB 的 mimetype）依規定要放第一個而且不能壓縮。寫完不會關 [out]。
     */
    fun rewriteZip(open: () -> InputStream, replaced: Map<String, ByteArray>, out: OutputStream, storedFirst: String? = null) {
        val zipOut = ZipOutputStream(out)
        val written = HashSet<String>()
        if (storedFirst != null) {
            val bytes = replaced[storedFirst] ?: readZip(open) { it == storedFirst }[storedFirst]
            if (bytes != null) {
                val entry = ZipEntry(storedFirst)
                entry.method = ZipEntry.STORED
                entry.size = bytes.size.toLong()
                entry.compressedSize = bytes.size.toLong()
                entry.crc = CRC32().apply { update(bytes) }.value
                // 不寫 extra 欄位：有些閱讀器是直接看檔案開頭第 38 個位元組認 EPUB 的
                zipOut.putNextEntry(entry)
                zipOut.write(bytes)
                zipOut.closeEntry()
                written += storedFirst
            }
        }
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        open().use { raw ->
            val zip = ZipInputStream(raw.buffered())
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (!written.add(name)) continue
                val copy = ZipEntry(name)
                if (entry.time >= 0) copy.time = entry.time
                zipOut.putNextEntry(copy)
                val fresh = replaced[name]
                if (fresh != null) {
                    zipOut.write(fresh)
                } else if (!entry.isDirectory) {
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL_BYTES) throw DocException(TOO_BIG)
                        zipOut.write(buffer, 0, n)
                    }
                }
                zipOut.closeEntry()
            }
        }
        // 原檔裡沒有、新加的項目
        for ((name, bytes) in replaced) {
            if (!written.add(name)) continue
            zipOut.putNextEntry(ZipEntry(name))
            zipOut.write(bytes)
            zipOut.closeEntry()
        }
        zipOut.finish()
    }

    /** 從零開始寫一個 zip（項目照 [entries] 的順序）。寫完不會關 [out]。 */
    fun writeZip(entries: List<Pair<String, ByteArray>>, out: OutputStream) {
        val zipOut = ZipOutputStream(out)
        for ((name, bytes) in entries) {
            zipOut.putNextEntry(ZipEntry(name))
            zipOut.write(bytes)
            zipOut.closeEntry()
        }
        zipOut.finish()
    }

    /** XML 1.0 不能有的字元（控制字元、落單的代理對）；PDF 抽出來的文字偶爾會有，寫進 XML 檔會整個打不開。 */
    fun xmlSafe(text: String): String {
        var clean = true
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (!isXmlChar(c) || (c.isSurrogate() && !validPair(text, i))) {
                clean = false
                break
            }
            i += if (c.isHighSurrogate()) 2 else 1
        }
        if (clean) return text
        val sb = StringBuilder(text.length)
        i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isSurrogate()) {
                if (validPair(text, i)) {
                    sb.append(c).append(text[i + 1])
                    i += 2
                    continue
                }
            } else if (isXmlChar(c)) {
                sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    private fun isXmlChar(c: Char): Boolean =
        c == '\t' || c == '\n' || c == '\r' || (c >= ' ' && c != '\uFFFE' && c != '\uFFFF')

    private fun validPair(text: String, i: Int): Boolean =
        text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()

    /** 文字和屬性值的跳脫。 */
    fun xmlEscape(text: String, attribute: Boolean = false): String {
        val sb = StringBuilder(text.length + 16)
        for (c in xmlSafe(text)) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> if (attribute) sb.append("&quot;") else sb.append(c)
                '\t', '\n', '\r' -> if (attribute) sb.append("&#").append(c.code).append(';') else sb.append(c)
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }
}
