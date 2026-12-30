package tw.jptranslator.engine.ocr.paddle

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 辨識到的一行字（直排時是一欄）。 */
class OcrLine(val text: String, val box: TextBox, val confidence: Float, val vertical: Boolean)

/**
 * 每個 PP-OCR 模型自己的設定（模型作者建議的值）。
 * [detMaxSide]：偵測前把影像縮到較長邊不超過多少。
 * [stripBudget]：很長的圖（長寬比超過 2，例如手機螢幕、條漫）改用「3:4 的頁面在 [detMaxSide] 時的像素量」，
 * 不然整張縮到長邊 [detMaxSide] 字會太小。
 * [thresh]、[boxThresh]、[unclip]：偵測後處理（見 [DbBoxes.find]）。
 */
data class PaddleParams(
    val detMaxSide: Int = 1600,
    val stripBudget: Boolean = false,
    val thresh: Float = 0.2f,
    val boxThresh: Float = 0.45f,
    val unclip: Float = 1.4f,
) {
    companion object {
        /** PaddlePaddle 官方的 PP-OCRv6 small（數字來自模型附的 inference.yml）。 */
        val STOCK = PaddleParams()

        /** Kellenok 的 PP-OCRv6_manga（數字來自模型說明：thresh 0.15、box_thresh 0.25、unclip 1.5、長邊 960）。 */
        val MANGA = PaddleParams(detMaxSide = 960, stripBudget = true, thresh = 0.15f, boxThresh = 0.25f, unclip = 1.5f)
    }
}

/**
 * PP-OCR（PaddleOCR 的偵測＋辨識模型）的整個流程，純 Kotlin：
 * 影像 → 偵測模型 → 文字框 → 每個框裁下來（直排的轉成橫的）→ 辨識模型 → 文字。
 *
 * 前處理、後處理照 PaddleOCR 官方的做法（模型附的 inference.yml 與 RapidOCR 的實作）。
 * 直排文字（漫畫對話框）它會一欄一欄框出來、轉 90 度再讀，不會像以前把相鄰的欄橫著讀。
 */
class PaddleOcr(
    private val det: OcrModel,
    private val rec: OcrModel,
    /** 辨識模型的字表（不含開頭的空白符號和結尾的空格）。 */
    private val keys: List<String>,
    val params: PaddleParams = PaddleParams.STOCK,
) {
    /** 各階段花的時間（毫秒），給「慢在哪裡」的顯示用。 */
    class Timing(val detMs: Long, val recMs: Long, val boxes: Int)

    @Volatile
    var lastTiming: Timing? = null
        private set

    /** [maxLines]：最多讀幾行（大的優先），見 [MAX_LINES]。 */
    fun recognize(image: Pixels, maxSide: Int = params.detMaxSide, maxLines: Int = MAX_LINES): List<OcrLine> {
        val t0 = System.nanoTime()
        val boxes = detect(image, maxSide)
        val t1 = System.nanoTime()
        val lines = read(image, boxes, maxLines)
        lastTiming = Timing((t1 - t0) / 1_000_000, (System.nanoTime() - t1) / 1_000_000, boxes.size)
        return lines
    }

    // ── 偵測 ────────────────────────────────────────────────────

    fun detect(image: Pixels, maxSide: Int = params.detMaxSide): List<TextBox> {
        val (w, h) = detSize(image.width, image.height, maxSide, params.stripBudget)
        val input = FloatArray(3 * w * h)
        ImageOps.resizeNormalized(image, w, h, DET_MEAN, DET_STD, input)
        val out = det.run(input, intArrayOf(1, 3, h, w))
        // 輸出是 [1, 1, h, w]
        val oh = out.shape[out.shape.size - 2]
        val ow = out.shape[out.shape.size - 1]
        return DbBoxes.find(
            out.data, ow, oh,
            scaleX = image.width.toFloat() / ow, scaleY = image.height.toFloat() / oh,
            imageWidth = image.width, imageHeight = image.height,
            thresh = params.thresh, boxThresh = params.boxThresh, unclip = params.unclip,
        )
    }

    // ── 辨識 ────────────────────────────────────────────────────

    fun read(image: Pixels, boxes: List<TextBox>, maxLines: Int = MAX_LINES): List<OcrLine> {
        class Item(val box: TextBox, val vertical: Boolean, val ratio: Float)

        val items = boxes.mapNotNull { b ->
            val w = b.width
            val h = b.height
            if (w < 2f || h < 2f) return@mapNotNull null
            // 又高又窄的框是直排：轉 90 度（逆時針）變成橫的再讀，模型就是這樣訓練的
            val vertical = h >= w * VERTICAL_RATIO
            Item(b, vertical, if (vertical) h / w else w / h)
        }
            // 整頁密密麻麻的字（報紙、說明書）會有幾百行，全部讀完要很久：只讀比較大的
            .sortedByDescending { it.box.width * it.box.height }
            .take(maxLines)
            .sortedBy { it.ratio }

        val out = ArrayList<OcrLine>(items.size)
        var from = 0
        while (from < items.size) {
            val rows = rec.rowsPerRun
            val batch = items.subList(from, min(items.size, from + rows))
            from += batch.size
            // 這一批裡最寬的決定輸入的寬度；比較窄的右邊補 0（一行一行來時，補多少由模型自己決定）
            val minRatio = if (rows == 1) 1f else REC_MIN_WIDTH.toFloat() / REC_HEIGHT
            val maxRatio = max(minRatio, batch.maxOf { it.ratio })
            val width = min(REC_MAX_WIDTH, ceil(REC_HEIGHT * maxRatio).toInt())
            val plane = REC_HEIGHT * width
            val input = FloatArray(batch.size * 3 * plane)
            for ((i, item) in batch.withIndex()) {
                val w = min(width, max(1, ceil(REC_HEIGHT * item.ratio).toInt()))
                ImageOps.cropNormalized(image, item.box, item.vertical, w, REC_HEIGHT, width, input, i * 3 * plane)
            }
            val result = rec.runArgmax(input, intArrayOf(batch.size, 3, REC_HEIGHT, width))
            val steps = result.shape[1]
            for ((i, item) in batch.withIndex()) {
                val (text, confidence) = Ctc.decode(result.data, i * steps * 2, steps, keys)
                if (text.isNotBlank() && confidence >= REC_MIN_CONFIDENCE) {
                    out += OcrLine(text.trim(), item.box, confidence, item.vertical)
                }
            }
        }
        // 由上到下、由左到右（和辨識的順序無關，呼叫端通常還會再整理）
        return out.sortedWith(compareBy({ it.box.top }, { it.box.left }))
    }

    companion object {
        // 以下的數字來自模型附的 inference.yml（PP-OCRv6_small_det / _rec；manga 版相同）
        private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)

        private const val REC_HEIGHT = 48
        private const val REC_MIN_WIDTH = 320
        private const val REC_MAX_WIDTH = 2400
        private const val REC_MIN_CONFIDENCE = 0.5f

        /** 即時模式一張畫面最多讀幾行（大的優先）：要快，太小的字先不管。 */
        const val MAX_LINES = 120

        /** 拍下來的照片、暫停的畫面最多讀幾行：可以慢一點，盡量把小字也讀完。 */
        const val MAX_LINES_THOROUGH = 500
        private const val VERTICAL_RATIO = 1.5f

        /**
         * 偵測用的影像大小：照比例縮到較長邊不超過 [maxSide]（不放大），寬高取 32 的倍數（模型的要求）。
         * [stripBudget] 時，長寬比超過 2 的圖改成「像素量和 3:4、長邊 [maxSide] 的頁面一樣」。
         */
        fun detSize(width: Int, height: Int, maxSide: Int, stripBudget: Boolean = false): Pair<Int, Int> {
            val long = max(width, height).toFloat()
            val short = min(width, height).toFloat()
            val scale = if (stripBudget && long > short * 2) {
                min(1f, kotlin.math.sqrt(0.75f * maxSide * maxSide / (long * short)))
            } else {
                min(1f, maxSide.toFloat() / long)
            }
            fun fit(v: Int) = max(32, ((v * scale) / 32f).roundToInt() * 32)
            return fit(width) to fit(height)
        }
    }
}

/** 辨識模型輸出的解碼（CTC）：連續重複的算一個，空白符號（0）跳過。 */
object Ctc {
    /**
     * [pairs] 從 [offset] 開始是 [steps] 組「位置、機率」。位置 0 是空白符號，1 起對應 [keys]，
     * 再多一個是空格。回傳文字和平均機率。
     */
    fun decode(pairs: FloatArray, offset: Int, steps: Int, keys: List<String>): Pair<String, Float> {
        val sb = StringBuilder()
        var sum = 0f
        var count = 0
        var previous = 0
        for (t in 0 until steps) {
            val index = pairs[offset + t * 2].toInt()
            if (index != 0 && index != previous) {
                when {
                    index - 1 < keys.size -> sb.append(keys[index - 1])
                    index - 1 == keys.size -> sb.append(' ')
                }
                sum += pairs[offset + t * 2 + 1]
                count++
            }
            previous = index
        }
        return sb.toString() to if (count == 0) 0f else sum / count
    }
}

/** 影像的縮放與裁切，直接寫成模型要的浮點數（BGR、一個顏色一整面）。 */
object ImageOps {

    /** 整張影像縮成 [w]×[h]，每個顏色減 [mean] 除 [std]（顏色先除以 255）。 */
    fun resizeNormalized(src: Pixels, w: Int, h: Int, mean: FloatArray, std: FloatArray, out: FloatArray) {
        val sx = src.width.toFloat() / w
        val sy = src.height.toFloat() / h
        val plane = w * h
        // 縮小很多時，一個點取附近幾個點的平均，不然細的筆畫會斷掉
        val kx = samples(sx)
        val ky = samples(sy)
        // 每一欄、每一列要看原圖的哪兩個像素、各佔多少，整張圖都一樣：先算好，不用每個點重算
        val cols = Axis(w, kx, sx, src.width)
        val rows = Axis(h, ky, sy, src.height)
        val argb = src.argb
        val n = (kx * ky).toFloat()
        val (m0, m1, m2) = mean
        val (s0, s1, s2) = std
        for (y in 0 until h) {
            for (x in 0 until w) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (j in y * ky until (y + 1) * ky) {
                    val up = rows.near[j] * src.width
                    val down = rows.far[j] * src.width
                    val ty = rows.part[j]
                    for (i in x * kx until (x + 1) * kx) {
                        val x0 = cols.near[i]
                        val x1 = cols.far[i]
                        val tx = cols.part[i]
                        val p00 = argb[up + x0]
                        val p10 = argb[up + x1]
                        val p01 = argb[down + x0]
                        val p11 = argb[down + x1]
                        val w00 = (1 - tx) * (1 - ty)
                        val w10 = tx * (1 - ty)
                        val w01 = (1 - tx) * ty
                        val w11 = tx * ty
                        r += ((p00 shr 16) and 0xFF) * w00 + ((p10 shr 16) and 0xFF) * w10 + ((p01 shr 16) and 0xFF) * w01 + ((p11 shr 16) and 0xFF) * w11
                        g += ((p00 shr 8) and 0xFF) * w00 + ((p10 shr 8) and 0xFF) * w10 + ((p01 shr 8) and 0xFF) * w01 + ((p11 shr 8) and 0xFF) * w11
                        b += (p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 + (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11
                    }
                }
                val i = y * w + x
                out[i] = (b / n / 255f - m0) / s0
                out[plane + i] = (g / n / 255f - m1) / s1
                out[2 * plane + i] = (r / n / 255f - m2) / s2
            }
        }
    }

    /**
     * 縮放時一個方向的取樣位置：輸出 [size] 格、每格取 [k] 個點，原圖這個方向有 [limit] 個像素。
     * 第 (格 × k ＋ 第幾個) 個點落在原圖的 [near]、[far] 兩個像素之間，[part] 是靠近 [far] 的比例。超出邊界用最邊緣的。
     */
    private class Axis(size: Int, k: Int, step: Float, limit: Int) {
        val near = IntArray(size * k)
        val far = IntArray(size * k)
        val part = FloatArray(size * k)

        init {
            for (p in 0 until size) for (i in 0 until k) {
                val at = (p * step + step * (i + 0.5f) / k - 0.5f).coerceIn(0f, (limit - 1).toFloat())
                val q = p * k + i
                near[q] = at.toInt()
                far[q] = min(limit - 1, near[q] + 1)
                part[q] = at - near[q]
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
        // 框裡的位置（0～1）換算到原圖：u 沿上邊、v 沿左邊。
        // 橫排：u 看第幾欄、v 看第幾列。直排（逆時針轉 90 度）：新的橫向是原本的由上到下，新的縱向是原本的由右到左。
        // 只看欄的部分先算好，不用每個點重算
        val colX = FloatArray(w * kAlong)
        val colY = FloatArray(w * kAlong)
        for (x in 0 until w) for (i in 0 until kAlong) {
            val along = (x + (i + 0.5f) / kAlong) / w
            val q = x * kAlong + i
            colX[q] = if (vertical) along * bx else ox + along * ax
            colY[q] = if (vertical) along * by else oy + along * ay
        }
        val argb = src.argb
        val sw = src.width
        val lastX = src.width - 1
        val lastY = src.height - 1
        val n = (kAlong * kAcross) * 255f
        val rowX = FloatArray(kAcross)
        val rowY = FloatArray(kAcross)
        for (y in 0 until h) {
            for (j in 0 until kAcross) {
                val across = (y + (j + 0.5f) / kAcross) / h
                rowX[j] = if (vertical) ox + (1f - across) * ax else across * bx
                rowY[j] = if (vertical) oy + (1f - across) * ay else across * by
            }
            for (x in 0 until w) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (j in 0 until kAcross) {
                    val px = rowX[j]
                    val py = rowY[j]
                    for (i in x * kAlong until (x + 1) * kAlong) {
                        val fx = (colX[i] + px - 0.5f).coerceIn(0f, lastX.toFloat())
                        val fy = (colY[i] + py - 0.5f).coerceIn(0f, lastY.toFloat())
                        val x0 = fx.toInt()
                        val y0 = fy.toInt()
                        val x1 = min(lastX, x0 + 1)
                        val y1 = min(lastY, y0 + 1)
                        val tx = fx - x0
                        val ty = fy - y0
                        val p00 = argb[y0 * sw + x0]
                        val p10 = argb[y0 * sw + x1]
                        val p01 = argb[y1 * sw + x0]
                        val p11 = argb[y1 * sw + x1]
                        val w00 = (1 - tx) * (1 - ty)
                        val w10 = tx * (1 - ty)
                        val w01 = (1 - tx) * ty
                        val w11 = tx * ty
                        r += ((p00 shr 16) and 0xFF) * w00 + ((p10 shr 16) and 0xFF) * w10 + ((p01 shr 16) and 0xFF) * w01 + ((p11 shr 16) and 0xFF) * w11
                        g += ((p00 shr 8) and 0xFF) * w00 + ((p10 shr 8) and 0xFF) * w10 + ((p01 shr 8) and 0xFF) * w01 + ((p11 shr 8) and 0xFF) * w11
                        b += (p00 and 0xFF) * w00 + (p10 and 0xFF) * w10 + (p01 and 0xFF) * w01 + (p11 and 0xFF) * w11
                    }
                }
                val p = offset + y * fullWidth + x
                out[p] = (b / n - 0.5f) / 0.5f
                out[plane + p] = (g / n - 0.5f) / 0.5f
                out[2 * plane + p] = (r / n - 0.5f) / 0.5f
            }
        }
    }

    /** 縮小 [step] 倍時一個方向取幾個點平均（最多 4）。 */
    private fun samples(step: Float): Int = ceil(step - 0.25f).toInt().coerceIn(1, 4)

}

/** 辨識模型的字表：寫在模型附的 inference.yml 裡（PostProcess → character_dict），或是一行一個字的 .txt。 */
object PaddleKeys {
    /** 依檔名決定格式：.txt 是一行一個字，其他當作 inference.yml。 */
    fun load(fileName: String, content: String): List<String> =
        if (fileName.endsWith(".txt")) parseLines(content) else parse(content)

    /**
     * 一行一個字。只去掉換行，行裡的空白（全形空白、一般空格）都是字表裡的字；
     * 檔案最後的空行不算。
     */
    fun parseLines(content: String): List<String> {
        val lines = content.split('\n').map { it.removeSuffix("\r") }
        return if (lines.lastOrNull()?.isEmpty() == true) lines.dropLast(1) else lines
    }

    /**
     * 從 inference.yml 的內容取出字表。只認這個檔案實際用到的寫法：
     * 一行一個字，「- 字」或加單引號的「- '字'」（單引號本身寫成 ''''）。
     */
    fun parse(yaml: String): List<String> {
        val out = ArrayList<String>(20000)
        var inside = false
        for (raw in yaml.lineSequence()) {
            val line = raw.trimEnd('\r')
            if (!inside) {
                if (line.trim() == "character_dict:") inside = true
                continue
            }
            // 只去掉一般的空格：字表裡有「全形空白」這個字，不能當成空白去掉（少一個字，後面全部會錯位）
            val item = line.trimStart(' ')
            if (!item.startsWith("-")) {
                // 字表結束（下一個欄位，或檔案結尾前的空行）
                if (item.isEmpty()) continue else break
            }
            var value = item.substring(1).removePrefix(" ").trimEnd(' ')
            if (value.length >= 2 && value.startsWith("'") && value.endsWith("'")) {
                value = value.substring(1, value.length - 1).replace("''", "'")
            } else if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
            }
            if (value.isNotEmpty()) out += value
        }
        return out
    }
}
