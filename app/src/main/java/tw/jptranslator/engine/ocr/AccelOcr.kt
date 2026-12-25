package tw.jptranslator.engine.ocr

import tw.jptranslator.engine.ocr.paddle.OcrModel
import java.io.File

/** 在 NPU 上跑文字辨識模型（實驗，實作在 src/npu）。 */
interface AccelOcr {
    /**
     * 把 [model] 的輸入固定成 [shape]、在 NPU 上編譯好。失敗丟例外。
     * [strict]：整個模型都要在 NPU 上，有任何一部分放不上去就算失敗；false 時放不上去的部分用 CPU 算。
     */
    fun open(model: File, shape: IntArray, strict: Boolean): OcrModel
}
