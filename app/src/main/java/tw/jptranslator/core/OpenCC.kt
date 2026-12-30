package tw.jptranslator.core

import android.content.res.AssetManager
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference

/**
 * 簡體 → 台灣正體（含台灣用語），等同 OpenCC 的 s2twp 設定。
 *
 * 用途：
 * - 小型本機模型偶爾會混進簡體字或大陸用語（软件、出租车），輸出前統一轉成台灣用法。
 * - SenseVoice 等語音模型辨識中文時輸出簡體字，顯示前轉成繁體。
 *
 * 只轉「中文」文字，日文不要經過這裡（日文漢字會被誤轉）。
 * 字典來自 OpenCC（Apache-2.0），放在 assets/opencc/。
 */
class OpenCC(private val open: (String) -> InputStream) {

    constructor(assets: AssetManager) : this({ name -> assets.open("opencc/$name") })

    /**
     * [longest]：以某個字開頭的詞最長有幾個字（0 = 沒有這種詞）。
     * 字典裡最長的詞有一百多字，但幾乎每個字開頭的詞都只有幾個字：照開頭的字決定從多長開始試，
     * 不用每個位置都從最長的試起，結果一樣。
     */
    private class Dict(val map: HashMap<String, String>, val longest: ShortArray)

    private class Chain(val stages: List<Dict>)

    private val chain = AtomicReference<Chain?>(null)

    /** 在背景執行緒預先載入字典（約 1 MB 文字檔，載入約 0.3 秒）。 */
    fun warmUp() {
        ensureLoaded()
    }

    fun s2twp(text: String): String {
        if (text.isEmpty()) return text
        val c = chain.get() ?: ensureLoaded() ?: return text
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
            val tw = loadDicts("TWPhrases.txt", "TWVariantsPhrases.txt", "TWVariants.txt", skip = EVERYDAY)
            Chain(listOf(s2t, tw)).also { chain.set(it) }
        }.getOrNull()
    }

    private fun loadDicts(vararg files: String, skip: Set<String> = emptySet()): Dict {
        val map = HashMap<String, String>(65536)
        val longest = ShortArray(65536)
        // 前面的檔案優先（詞組字典放在單字字典前面）
        for (file in files) {
            open(file).bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val key = line.substring(0, tab)
                    if (key in skip || map.containsKey(key)) continue
                    // 一個字可能有多個候選，取第一個（最常用）
                    val values = line.substring(tab + 1)
                    val space = values.indexOf(' ')
                    map[key] = if (space > 0) values.substring(0, space) else values
                    val head = key[0].code
                    if (key.length > longest[head]) longest[head] = key.length.toShort()
                }
            }
        }
        return Dict(map, longest)
    }

    /** 正向最長匹配。 */
    private fun convert(text: String, dict: Dict): String {
        val sb = StringBuilder(text.length)
        var i = 0
        val n = text.length
        while (i < n) {
            var matched = false
            var len = minOf(dict.longest[text[i].code].toInt(), n - i)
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

    companion object {
        /**
         * 不照字典換的詞。TWPhrases 是給電腦文件用的，拿來轉日常對話會改錯意思；它也不斷詞，會把兩個詞的頭尾湊成一個詞。
         * 更長的詞（例如「面向對象」「比特幣」「集成電路」）字典裡另外有，照樣會換。
         */
        private val EVERYDAY: Set<String> = (
            // 台灣平常就這樣說，換成電腦用語反而錯：類型→型別、結婚對象→物件、菜單→選單、售票窗口→視窗
            "類型 對象 菜單 窗口 消息 支持 運行 保存 添加 社區 文件 項目 設備 高級 低級 高端 打開 查看 觸摸 掛斷 刷新 默認 " +
                "循環 局部 全局 連接 程序 進程 聲明 發佈 壁紙 拋出 呼出 溢出 隊列 綁定 擴展 權限 實例 參數 指針 腳本 性能 分區 " +
                "交互 萬象 歐拉 奔馳 用戶 視圖 函數 組件 " +
                // 會切錯詞的：其「實時」間、室「內置」物櫃、座「位圖」、地「圖標」示、明「顯存」在、我「的士」兵、體「內存」在
                "實時 在線 內置 外置 內存 位圖 圖標 光標 顯存 顯卡 聲卡 的士 全角 半角 免提 導入 導出 界面 接口 集成 字段 字符 字節 " +
                "信道 比特 數組 重裝 進制 加載 數據報 重載"
            ).split(' ').toSet()
    }
}
