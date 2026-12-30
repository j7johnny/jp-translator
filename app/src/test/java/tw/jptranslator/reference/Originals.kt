package tw.jptranslator.reference

import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import tw.jptranslator.engine.ocr.paddle.Pixels
import tw.jptranslator.engine.ocr.paddle.TextBox
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.Fog
import tw.jptranslator.engine.vision.OverlayStyle
import tw.jptranslator.engine.vision.Veil

// 最佳化之前（4815791）的寫法，原封不動照抄，只改了名稱。只給測試用：
// SpeedEquivalenceTest 拿它當標準答案，確認現在的寫法算出來的每一個位元都一樣；SpeedBenchTest 拿它比速度。
// 之後如果是「故意」要改結果，這裡對應的那一份和那個比對測試就可以刪掉。

class RefOpenCC(private val open: (String) -> InputStream) {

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
            val tw = loadDicts("TWPhrases.txt", "TWVariantsPhrases.txt", "TWVariants.txt", skip = EVERYDAY)
            Chain(listOf(s2t, tw)).also { chain.set(it) }
        }.getOrNull()
    }

    private fun loadDicts(vararg files: String, skip: Set<String> = emptySet()): Dict {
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
                    if (key in skip || map.containsKey(key)) continue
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

object RefTaiwanTerms {

    /** 台灣 → 大陸（中翻日，送進本機模型前） */
    private val TO_MAINLAND = mapOf(
        "便利商店" to "便利店",
        "超商" to "便利店",
        "捷運" to "地鐵",
        "計程車" to "出租車",
        "機車" to "摩托車",
        "腳踏車" to "自行車",
        "公車" to "公交車",
        "網路" to "網絡",
        "軟體" to "軟件",
        "影片" to "視頻",
        "優格" to "酸奶",
        "冷氣" to "空調",
        "鳳梨" to "菠蘿",
        "高麗菜" to "捲心菜",
        "泡麵" to "方便麵",
        "外帶" to "打包帶走",
        "內用" to "堂食",
        "行動電源" to "充電寶",
        "隨身碟" to "U盤",
        "原子筆" to "圓珠筆",
        "洗手乳" to "洗手液",
        "藥局" to "藥店",
        "宅配" to "快遞",
        "轉乘" to "換乘",
        "訊號" to "信號",
        "簡訊" to "短信",
    )

    /** 大陸 → 台灣（日翻中，OpenCC 之後） */
    private val TO_TAIWAN = mapOf(
        "便利店" to "便利商店",
        "早上好" to "早安",
        "換乘" to "轉乘",
        "公交車" to "公車",
        "出租車" to "計程車",
        "打車" to "叫車",
        "酸奶" to "優格",
        "充電寶" to "行動電源",
        "方便麵" to "泡麵",
        "短信" to "簡訊",
        "打包帶走" to "外帶",
        "堂食" to "內用",
        "藥店" to "藥局",
        "網絡" to "網路",
        "軟件" to "軟體",
        "視頻" to "影片",
        "信號" to "訊號",
        "菠蘿" to "鳳梨",
        "質量好" to "品質好",
        // 單獨的「程序」不換（手續、登機程序），明確是軟體的才換
        // 單獨的「奔馳」不換（在草原上奔馳），明確是車的才換
        "奔馳車" to "賓士車",
        "奔馳轎車" to "賓士轎車",
        "應用程序" to "應用程式",
        "電腦程序" to "電腦程式",
        "計算機程序" to "電腦程式",
        // OpenCC 把「账」轉成「賬」，台灣寫「帳」
        "結賬" to "結帳",
        "付賬" to "付帳",
        "賬單" to "帳單",
        "賬號" to "帳號",
        "賬戶" to "帳戶",
    )

    private val maxMainland = TO_MAINLAND.keys.maxOf { it.length }
    private val maxTaiwan = TO_TAIWAN.keys.maxOf { it.length }

    fun toMainland(text: String): String = replace(text, TO_MAINLAND, maxMainland)

    fun toTaiwan(text: String): String = replace(text, TO_TAIWAN, maxTaiwan)

    /** 正向最長匹配替換。 */
    private fun replace(text: String, map: Map<String, String>, maxLen: Int): String {
        val sb = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            var len = minOf(maxLen, text.length - i)
            var hit: String? = null
            while (len >= 2) {
                hit = map[text.substring(i, i + len)]
                if (hit != null) break
                len--
            }
            if (hit != null) {
                sb.append(hit)
                i += len
            } else {
                sb.append(text[i])
                i++
            }
        }
        return sb.toString()
    }
}

object RefImageOps {

    /** 整張影像縮成 [w]×[h]，每個顏色減 [mean] 除 [std]（顏色先除以 255）。 */
    fun resizeNormalized(src: Pixels, w: Int, h: Int, mean: FloatArray, std: FloatArray, out: FloatArray) {
        val sx = src.width.toFloat() / w
        val sy = src.height.toFloat() / h
        val plane = w * h
        // 縮小很多時，一個點取附近幾個點的平均，不然細的筆畫會斷掉
        val kx = samples(sx)
        val ky = samples(sy)
        val rgb = FloatArray(3)
        val tmp = FloatArray(3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                average(src, x * sx, y * sy, sx, sy, kx, ky, rgb, tmp)
                val i = y * w + x
                out[i] = (rgb[2] / 255f - mean[0]) / std[0]
                out[plane + i] = (rgb[1] / 255f - mean[1]) / std[1]
                out[2 * plane + i] = (rgb[0] / 255f - mean[2]) / std[2]
            }
        }
    }

    /**
     * 把 [box] 框住的那一行字裁下來、拉正，縮成 [w]×[h] 寫進 [out]（從 [offset] 開始，整面寬 [fullWidth]，
     * 右邊沒寫到的地方維持 0）。顏色換算成 -1～1。
     * [vertical]：直排，逆時針轉 90 度，讓「由上到下」變成「由左到右」。
     */
    fun cropNormalized(src: Pixels, box: TextBox, vertical: Boolean, w: Int, h: Int, fullWidth: Int, out: FloatArray, offset: Int) {
        // 框的三個角決定一個平行四邊形：p0 左上、沿上邊到 p1、沿左邊到 p3
        val ox = box.xs[0]
        val oy = box.ys[0]
        val ax = box.xs[1] - ox
        val ay = box.ys[1] - oy
        val bx = box.xs[3] - ox
        val by = box.ys[3] - oy
        val cropW = box.width
        val cropH = box.height
        val plane = fullWidth * h
        // 輸出的一格對應到原圖多大（用來決定要不要取平均）
        val stepAlong = (if (vertical) cropH else cropW) / w
        val stepAcross = (if (vertical) cropW else cropH) / h
        val kAlong = samples(stepAlong)
        val kAcross = samples(stepAcross)
        val rgb = FloatArray(3)
        val acc = FloatArray(3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                acc[0] = 0f; acc[1] = 0f; acc[2] = 0f
                for (j in 0 until kAcross) {
                    for (i in 0 until kAlong) {
                        // 在「轉正之後」的影像上的位置（0～1）
                        val along = (x + (i + 0.5f) / kAlong) / w
                        val across = (y + (j + 0.5f) / kAcross) / h
                        // 橫排：沿上邊是 along、沿左邊是 across。
                        // 直排（逆時針轉 90 度）：新的橫向是原本的由上到下，新的縱向是原本的由右到左
                        val u = if (vertical) 1f - across else along
                        val v = if (vertical) along else across
                        bilinear(src, ox + u * ax + v * bx - 0.5f, oy + u * ay + v * by - 0.5f, rgb)
                        acc[0] += rgb[0]; acc[1] += rgb[1]; acc[2] += rgb[2]
                    }
                }
                val n = (kAlong * kAcross) * 255f
                val p = offset + y * fullWidth + x
                out[p] = (acc[2] / n - 0.5f) / 0.5f
                out[plane + p] = (acc[1] / n - 0.5f) / 0.5f
                out[2 * plane + p] = (acc[0] / n - 0.5f) / 0.5f
            }
        }
    }

    /** 縮小 [step] 倍時一個方向取幾個點平均（最多 4）。 */
    private fun samples(step: Float): Int = ceil(step - 0.25f).toInt().coerceIn(1, 4)

    /** 以 (x, y) 為左上角、大小 sx×sy 的範圍裡取 kx×ky 個點的平均。[tmp] 是借用的暫存空間（每個點都配置一個太浪費）。 */
    private fun average(src: Pixels, x: Float, y: Float, sx: Float, sy: Float, kx: Int, ky: Int, out: FloatArray, tmp: FloatArray) {
        if (kx == 1 && ky == 1) {
            bilinear(src, x + sx / 2 - 0.5f, y + sy / 2 - 0.5f, out)
            return
        }
        var r = 0f
        var g = 0f
        var b = 0f
        for (j in 0 until ky) {
            for (i in 0 until kx) {
                bilinear(src, x + sx * (i + 0.5f) / kx - 0.5f, y + sy * (j + 0.5f) / ky - 0.5f, tmp)
                r += tmp[0]; g += tmp[1]; b += tmp[2]
            }
        }
        val n = (kx * ky).toFloat()
        out[0] = r / n; out[1] = g / n; out[2] = b / n
    }

    /** 影像上 (x, y)（像素座標，可以有小數）的顏色，[out] = R、G、B（0～255）。超出邊界用最邊緣的顏色。 */
    private fun bilinear(src: Pixels, x: Float, y: Float, out: FloatArray) {
        val w = src.width
        val h = src.height
        val fx = x.coerceIn(0f, (w - 1).toFloat())
        val fy = y.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt()
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val tx = fx - x0
        val ty = fy - y0
        val p00 = src.argb[y0 * w + x0]
        val p10 = src.argb[y0 * w + x1]
        val p01 = src.argb[y1 * w + x0]
        val p11 = src.argb[y1 * w + x1]
        val w00 = (1 - tx) * (1 - ty)
        val w10 = tx * (1 - ty)
        val w01 = (1 - tx) * ty
        val w11 = tx * ty
        out[0] = ((p00 shr 16) and 0xFF) * w00 + ((p10 shr 16) and 0xFF) * w10 + ((p01 shr 16) and 0xFF) * w01 + ((p11 shr 16) and 0xFF) * w11
        out[1] = ((p00 shr 8) and 0xFF) * w00 + ((p10 shr 8) and 0xFF) * w10 + ((p01 shr 8) and 0xFF) * w01 + ((p11 shr 8) and 0xFF) * w11
        out[2] = (p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 + (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11
    }
}

object RefVeil {
    /** 找最亮、最暗的時候，兩頭各略過這麼多比例的像素（雜點不算）。 */
    private const val IGNORE = 0.002f

    /**
     * [px] 是畫面上 [box] 這一塊的像素（全透明的當作不知道）。想看到的顏色是 [fog]（同一個 [box] 做的），
     * 沒有霧（純色）就是 [base]。[alpha]：視窗多不透明；完全不透明就不需要，回傳 null。
     * [cover]：完全蓋住原文，底色可以跟著變。
     */
    fun make(px: IntArray, box: Box, alpha: Float, fog: Fog?, base: Int, cover: Boolean = OverlayStyle.cover): Veil? {
        val w = box.width
        val h = box.height
        if (alpha >= 0.999f || alpha <= 0.05f || box.isEmpty || px.size < w * h) return null
        val rest = 1f - alpha
        // 這一塊裡每個顏色最暗、最亮是多少：想看到的顏色要在每一點都做得出來，才扣得乾淨
        val low = FloatArray(3)
        val high = FloatArray(3) { 255f }
        if (cover) for (k in 0..2) {
            val (dark, bright) = around(px, w * h, SHIFTS[k])
            low[k] = rest * bright
            high[k] = maxOf(255 * alpha + rest * dark, low[k])
        }
        val out = IntArray(w * h)
        val aim = FloatArray(3)
        if (fog == null) {
            for (k in 0..2) aim[k] = ((base shr SHIFTS[k]) and 0xFF).toFloat()
            reachable(aim, low, high)
            for (i in out.indices) out[i] = cancel(px[i], aim[0], aim[1], aim[2], rest)
            return Veil(box, out)
        }
        // 霧的每一格先調好，再放大（和畫圖時一樣平滑內插）
        val cells = FloatArray(fog.colors.size * 3)
        for (i in fog.colors.indices) {
            for (k in 0..2) aim[k] = ((fog.colors[i] shr SHIFTS[k]) and 0xFF).toFloat()
            reachable(aim, low, high)
            aim.copyInto(cells, i * 3)
        }
        val cols = fog.cols
        val row = FloatArray(cols * 3)
        for (y in 0 until h) {
            val gy = ((y + 0.5f) / fog.cell - 0.5f).coerceIn(0f, fog.rows - 1f)
            val y0 = gy.toInt()
            val ty = gy - y0
            val up = y0 * cols * 3
            val down = minOf(y0 + 1, fog.rows - 1) * cols * 3
            for (j in row.indices) row[j] = cells[up + j] * (1 - ty) + cells[down + j] * ty
            for (x in 0 until w) {
                val gx = ((x + 0.5f) / fog.cell - 0.5f).coerceIn(0f, cols - 1f)
                val x0 = gx.toInt()
                val t = gx - x0
                val l = x0 * 3
                val r = minOf(x0 + 1, cols - 1) * 3
                val i = y * w + x
                out[i] = cancel(
                    px[i],
                    row[l] * (1 - t) + row[r] * t, row[l + 1] * (1 - t) + row[r + 1] * t, row[l + 2] * (1 - t) + row[r + 2] * t,
                    rest,
                )
            }
        }
        return Veil(box, out)
    }

    private val SHIFTS = intArrayOf(16, 8, 0)

    /** 把想看到的顏色調到做得出來的範圍裡：太亮就三個顏色一起變暗、太暗就一起變亮，不會偏色。 */
    private fun reachable(c: FloatArray, low: FloatArray, high: FloatArray) {
        var dim = 1f
        for (k in 0..2) if (c[k] > high[k]) dim = minOf(dim, high[k] / c[k])
        for (k in 0..2) c[k] *= dim
        var lift = 0f
        for (k in 0..2) if (c[k] < low[k]) lift = maxOf(lift, (low[k] - c[k]) / (255 - c[k]))
        for (k in 0..2) c[k] = (c[k] + (255 - c[k]) * lift).coerceIn(low[k], high[k])
    }

    /** 底下是 [under] 的這一點要畫什麼，看起來才會是 ([r], [g], [b])。[rest]：底下透出來的比例。 */
    private fun cancel(under: Int, r: Float, g: Float, b: Float, rest: Float): Int {
        if ((under ushr 24) == 0) return pack(r, g, b)
        val k = 1f / (1f - rest)
        return pack(
            (r - rest * ((under shr 16) and 0xFF)) * k,
            (g - rest * ((under shr 8) and 0xFF)) * k,
            (b - rest * (under and 0xFF)) * k,
        )
    }

    private fun pack(r: Float, g: Float, b: Float): Int = (0xFF shl 24) or
        ((r + 0.5f).toInt().coerceIn(0, 255) shl 16) or ((g + 0.5f).toInt().coerceIn(0, 255) shl 8) or (b + 0.5f).toInt().coerceIn(0, 255)

    /** 最暗、最亮的值。 */
    private fun around(px: IntArray, n: Int, shift: Int): Pair<Int, Int> {
        val count = IntArray(256)
        var known = 0
        for (i in 0 until n) if ((px[i] ushr 24) != 0) {
            count[(px[i] shr shift) and 0xFF]++
            known++
        }
        if (known == 0) return 0 to 255
        val skip = (known * IGNORE).toInt()
        var dark = 0
        var seen = count[0]
        while (seen <= skip && dark < 255) seen += count[++dark]
        var bright = 255
        seen = count[255]
        while (seen <= skip && bright > 0) seen += count[--bright]
        return dark to bright
    }
}
