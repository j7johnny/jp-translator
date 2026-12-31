package tw.jptranslator.engine.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 事先編譯給 Snapdragon NPU 的翻譯模型（Qualcomm QAIRT 的 context binary）：一個資料夾，裡面有 genie_config.json、
 * tokenizer.json 和幾個 .bin。GenieX 的 qairt 外掛直接載入，不經過 llama.cpp。
 *
 * App 裡用 genie_config.json 的路徑代表整個模型（外掛也是拿它所在的資料夾）。只給「編譯版模型測試」用。
 */
object QairtBundle {
    const val CONFIG = "genie_config.json"
    private const val METADATA = "metadata.json"
    private const val HTP = "htp_backend_ext_config.json"
    private const val SUMS = "SHA256SUMS"
    private const val TOKENIZER_CONFIG = "tokenizer_config.json"
    private const val TEMPLATE = "chat_template.jinja"

    /** GenieX 0.12.0 附的 QAIRT 版本：比它新的工具編出來的檔案，手機上不能載入。 */
    const val RUNTIME = "2.51"

    /** 這個版本的 App 只打包 V79（Snapdragon 8 Elite）的函式庫。 */
    private const val ARCH = "v79"

    fun isBundle(path: String): Boolean = File(path).name == CONFIG

    /** 模型多大：GGUF 就是那個檔案，編譯版是整個資料夾。 */
    fun bytes(path: String): Long {
        val f = File(path)
        return if (isBundle(path)) f.parentFile?.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() } else f.length()
    }

    /** 給人看的檔名。 */
    fun label(path: String): String = File(path).let { if (isBundle(path)) it.parentFile?.name ?: it.name else it.name }

    data class Info(val modelId: String, /** 編譯用的 QAIRT 版本；不知道是空的。 */ val qairt: String, val nCtx: Int)

    private fun json(f: File): JsonObject =
        runCatching { Json.parseToJsonElement(f.readText()) as JsonObject }.getOrElse { throw IOException("讀不懂 ${f.name}") }

    private fun JsonElement?.at(key: String): JsonElement? = (this as? JsonObject)?.get(key)
    private fun JsonElement?.first(): JsonElement? = (this as? JsonArray)?.firstOrNull()
    private fun JsonElement?.text(): String? = runCatching { this?.jsonPrimitive?.content }.getOrNull()

    /** 讀 [dir] 裡的模型；檔案不齊、這個版本的 App 不能用時丟出說明。 */
    fun read(dir: File): Info {
        fun need(name: String) = File(dir, name).also { if (!it.isFile) throw IOException("少了 $name，這不是完整的編譯版模型") }
        val dialog = json(need(CONFIG)).at("dialog")
        need("tokenizer.json")
        val engine = dialog.at("engine").let { it.first() ?: it }
        val bins = (engine.at("model").at("binary").at("ctx-bins") as? JsonArray).orEmpty().mapNotNull { it.text() }
        if (bins.isEmpty()) throw IOException("$CONFIG 沒有寫模型檔")
        bins.forEach { need(it) }
        val meta = json(need(METADATA))
        val qairt = Regex("""\d+\.\d+[\d.]*""").find(meta.at("runtime").text().orEmpty())?.value.orEmpty()
        if (qairt.isNotEmpty() && newer(qairt, RUNTIME)) throw IOException("這個模型是用 QAIRT $qairt 編譯的，App 裡的是 $RUNTIME，不能載入")
        val arch = File(dir, HTP).takeIf { it.isFile }?.let { json(it).at("devices").first().at("dsp_arch").text() }
        if (arch != null && arch != ARCH) throw IOException("這個模型是編譯給 $arch 的，App 只支援 $ARCH（Snapdragon 8 Elite）")
        return Info(meta.at("model_id").text() ?: dir.name, qairt, dialog.at("context").at("size").text()?.toIntOrNull() ?: 0)
    }

    /**
     * GenieX 只從 tokenizer_config.json 的 chat_template 讀對話格式，沒有的話，模型檔全部讀完之後才說載入失敗。
     * Qualcomm 的工具會把它另外存成 chat_template.jinja：在這裡放回去。已經有的不動；兩邊都沒有就丟出說明。
     */
    fun ensureTemplate(dir: File) {
        val config = File(dir, TOKENIZER_CONFIG)
        val old = if (config.isFile) json(config) else JsonObject(emptyMap())
        if ((old["chat_template"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.isNotBlank() == true) return
        val template = File(dir, TEMPLATE).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }
            ?: throw IOException("這個模型沒有附對話格式（chat template），不能載入")
        // 先寫好再換上去：寫到一半被關掉時，原本的檔案還在
        val part = File(dir, "$TOKENIZER_CONFIG.part")
        part.writeText(JsonObject(old + ("chat_template" to JsonPrimitive(template))).toString())
        try {
            Files.move(part.toPath(), config.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            part.delete()
            throw IOException("無法更新 $TOKENIZER_CONFIG", e)
        }
    }

    /**
     * 載入失敗時，從系統紀錄（logcat -v time）挑出說明原因的那幾行。GenieX 失敗後會釋放整個模型，
     * 那時 FastRPC 會寫幾十行收尾的紀錄，照時間取最後幾行的話，真正的原因就被擠掉了。
     */
    fun failureLog(lines: List<String>): List<String> = lines
        .filter { l -> FROM_GENIEX.containsMatchIn(l) && !l.contains("\tat ") && "adsprpc" !in l }
        .let { all -> all.filter { SERIOUS.containsMatchIn(it) }.takeLast(30).ifEmpty { all.takeLast(30) } }

    private val FROM_GENIEX = Regex("""\b[VDIWEF]/(GenieX|qnn|QNN)""")
    private val SERIOUS = Regex("""\b[WEF]/""")

    /** [a] 的主要版本（前兩段）比 [b] 新。 */
    private fun newer(a: String, b: String): Boolean {
        fun parts(s: String) = s.split('.').take(2).map { it.toIntOrNull() ?: 0 }
        val (x, y) = parts(a) to parts(b)
        return x[0] > y[0] || (x[0] == y[0] && x.getOrElse(1) { 0 } > y.getOrElse(1) { 0 })
    }

    /**
     * 把 zip 解到 [dir]（要是空的），一邊解一邊算 SHA-256，最後和裡面的 SHA256SUMS 核對。
     * 檔案可以直接放在 zip 裡，也可以多包一層資料夾；其他路徑一律不收。[onBytes]：已經寫了多少（位元組）；丟例外就停。
     */
    fun unzip(input: InputStream, dir: File, onBytes: (Long) -> Unit): Info {
        val sums = HashMap<String, String>()
        var written = 0L
        var folder: String? = null
        ZipInputStream(input.buffered(BUFFER)).use { zip ->
            val buf = ByteArray(BUFFER)
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val parts = entry.name.replace('\\', '/').split('/')
                val name = parts.last()
                val parent = parts.dropLast(1).joinToString("/")
                if (parts.size > 2 || name.isEmpty() || parts.any { it == ".." || it == "." } || (folder != null && folder != parent)) {
                    throw IOException("zip 裡的檔案要放在同一層，不能有別的資料夾")
                }
                folder = parent
                if (name in sums) throw IOException("zip 裡有兩個 $name")
                val md = MessageDigest.getInstance("SHA-256")
                FileOutputStream(File(dir, name)).use { out ->
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        written += n
                        onBytes(written)
                    }
                }
                sums[name] = md.digest().joinToString("") { "%02x".format(it) }
            }
        }
        if (sums.isEmpty()) throw IOException("這不是 zip 檔，或裡面是空的")
        val list = File(dir, SUMS).takeIf { it.isFile } ?: throw IOException("少了 $SUMS，沒辦法確認檔案有沒有壞")
        val want = list.readLines().mapNotNull { l -> Regex("""^([0-9a-fA-F]{64})\s+\*?(\S+)$""").find(l.trim())?.destructured }
        if (want.isEmpty()) throw IOException("$SUMS 是空的，沒辦法確認檔案有沒有壞")
        for ((hash, name) in want) {
            val got = sums[name] ?: throw IOException("少了 $name，zip 檔不完整")
            if (!got.equals(hash, ignoreCase = true)) throw IOException("$name 的內容不對，傳檔時可能壞了，請重新傳一次")
        }
        // 模型檔都要在核對的清單裡
        dir.listFiles().orEmpty().firstOrNull { it.extension == "bin" && want.none { (_, n) -> n == it.name } }
            ?.let { throw IOException("${it.name} 不在 $SUMS 裡，沒辦法確認") }
        return read(dir).also { ensureTemplate(dir) }
    }

    private const val BUFFER = 1 shl 20
}
