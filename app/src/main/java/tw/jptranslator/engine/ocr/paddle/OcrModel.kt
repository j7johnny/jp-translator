package tw.jptranslator.engine.ocr.paddle

import tw.jptranslator.engine.ocr.OrtNative

/** 一張影像：ARGB 像素，一列一列由上到下。 */
class Pixels(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width > 0 && height > 0 && argb.size >= width * height) { "影像大小不對：${width}x$height，像素 ${argb.size}" }
    }
}

/** 模型的輸出：[shape] 形狀的浮點數。 */
class Tensor(val shape: IntArray, val data: FloatArray)

/** 一個載入好的模型。影像怎麼變成數字、數字怎麼變回文字都在外面做，這裡只管「算」。 */
interface OcrModel : AutoCloseable {
    fun run(input: FloatArray, shape: IntArray): Tensor

    /** 只要最後一維的最大值：回傳的形狀是原本去掉最後一維再加上 2（位置、機率）。 */
    fun runArgmax(input: FloatArray, shape: IntArray): Tensor

    /** 讀字的模型一次最好放幾行；1 是一行一行來，每行不用補到一樣寬。 */
    val rowsPerRun: Int get() = 8
}

/** 用 ONNX Runtime 執行的模型（手機上、電腦上的測試都用這個）。 */
class OrtModel(path: String, threads: Int) : OcrModel {
    private var handle: Long = OrtNative.nativeCreate(path, threads)

    override fun run(input: FloatArray, shape: IntArray): Tensor = call(input, shape, false)

    override fun runArgmax(input: FloatArray, shape: IntArray): Tensor {
        val t = call(input, shape, true)
        return Tensor(t.shape + 2, t.data)
    }

    @Synchronized
    private fun call(input: FloatArray, shape: IntArray, argmax: Boolean): Tensor {
        check(handle != 0L) { "模型已經關閉" }
        val outShape = LongArray(9)
        val data = OrtNative.nativeRun(handle, input, LongArray(shape.size) { shape[it].toLong() }, outShape, argmax)
            ?: error("文字辨識模型沒有回傳結果")
        val rank = outShape[0].toInt()
        return Tensor(IntArray(rank) { outShape[it + 1].toInt() }, data)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            OrtNative.nativeClose(handle)
            handle = 0L
        }
    }
}
