package tw.jptranslator.core

import android.content.res.AssetManager
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference

/**
 * 簡體 → 台灣正體（含台灣用語），等同 OpenCC 的 s2twp 設定。
 *
 * 用途：
 * - 小型本地模型偶爾會混進簡體字或大陸用語（软件、出租车），輸出前統一轉成台灣用法。
 * - SenseVoice 等語音模型辨識中文時輸出簡體字，顯示前轉成繁體。
 *
 * 只轉「中文」文字，日文不要經過這裡（日文漢字會被誤轉）。
 * 字典來自 OpenCC（Apache-2.0），放在 assets/opencc/。
 */
class OpenCC(private val open: (String) -> InputStream) {

    constructor(assets: AssetManager) : this({ name -> assets.open("opencc/$name") })

    private class Dict(val map: HashMap<String, String>, val maxLen: Int)

    private class Chain(val stages: List<Dict>)

    private val chain = AtomicReference<Chain?>(null)

    /** 在背景執行緒預先載入字典（約 1 MB 文字檔，載入約 0.3 秒）。 */
    fun warmUp() {
        ensureLoaded()
    }

    fun s2twp(text: String): String {
        if (text.isEmpty()) return text
        val c = ensureLoaded() ?: return text
        var out = text
        for (stage in c.stages) out = convert(out, stage)
        return out
    }

    @Synchronized
    private fun ensureLoaded(): Chain? {
        chain.get()?.let { return it }
        return runCatching {
            // 第 1 階段：簡 → 繁（詞組優先，其次單字）
            val s2t = loadDicts("STPhrases.txt", "STCharacters.txt")
            // 第 2 階段：台灣用語與台灣異體字
            val tw = loadDicts("TWPhrases.txt", "TWVariantsPhrases.txt", "TWVariants.txt")
            Chain(listOf(s2t, tw)).also { chain.set(it) }
        }.getOrNull()
    }

    private fun loadDicts(vararg files: String): Dict {
        val map = HashMap<String, String>(65536)
        var maxLen = 1
        // 前面的檔案優先（詞組字典放在單字字典前面）
        for (file in files) {
            open(file).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val key = line.substring(0, tab)
                    if (map.containsKey(key)) continue
                    // 一個字可能有多個候選，取第一個（最常用）
                    val values = line.substring(tab + 1)
                    val space = values.indexOf(' ')
                    map[key] = if (space > 0) values.substring(0, space) else values
                    if (key.length > maxLen) maxLen = key.length
                }
            }
        }
        return Dict(map, maxLen)
    }

    /** 正向最長匹配。 */
    private fun convert(text: String, dict: Dict): String {
        val sb = StringBuilder(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            var matched = false
            var len = minOf(dict.maxLen, n - i)
            while (len > 0) {
                val value = dict.map[text.substring(i, i + len)]
                if (value != null) {
                    sb.append(value)
                    i += len
                    matched = true
                    break
                }
                len--
            }
            if (!matched) {
                sb.append(text[i])
                i++
            }
        }
        return sb.toString()
    }
}
