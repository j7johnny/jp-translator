package tw.jptranslator.engine.ocr.paddle

/**
 * 只收固定大小的辨識模型（NPU 上的模型要先指定好輸入大小）湊成一個「什麼寬度都能收」的 [OcrModel]。
 * [buckets]：寬度 → 固定成 1×3×48×寬度 的模型。每一行放進夠寬的裡面最窄的那個，右邊補 0（和原本一批裡補到最寬的做法一樣）；
 * 比最寬的還寬就用 [fallback]。
 */
class FixedShapeRec(buckets: Map<Int, OcrModel>, private val fallback: OcrModel) : OcrModel {
    private val sorted = buckets.toSortedMap()

    /** 有幾行太寬、改用 [fallback]。 */
    var tooWide = 0
        private set

    override fun run(input: FloatArray, shape: IntArray): Tensor = error("辨識模型只用 runArgmax")

    override fun runArgmax(input: FloatArray, shape: IntArray): Tensor {
        val (n, c, h, w) = shape.toList()
        val width = sorted.keys.firstOrNull { it >= w }
        if (width == null) {
            tooWide += n
            return fallback.runArgmax(input, shape)
        }
        val model = sorted.getValue(width)
        var out: FloatArray? = null
        var steps = 0
        for (i in 0 until n) {
            val one = FloatArray(c * h * width)
            for (row in 0 until c * h) System.arraycopy(input, (i * c * h + row) * w, one, row * width, w)
            val t = model.runArgmax(one, intArrayOf(1, c, h, width))
            steps = t.shape[1]
            val all = out ?: FloatArray(n * steps * 2).also { out = it }
            System.arraycopy(t.data, 0, all, i * steps * 2, steps * 2)
        }
        return Tensor(intArrayOf(n, steps, 2), out ?: FloatArray(0))
    }

    /** 只關掉固定大小的那些；[fallback] 是別人的。 */
    override fun close() = sorted.values.forEach { it.close() }
}
