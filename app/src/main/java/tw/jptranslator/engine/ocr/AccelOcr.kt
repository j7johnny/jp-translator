package tw.jptranslator.engine.ocr

import tw.jptranslator.engine.ocr.paddle.OcrModel
import java.io.File

/** 在 NPU 上跑文字辨識模型（實作在 src/npu）。NPU 上的模型輸入大小是固定的，要先編譯。 */
interface AccelOcr {
    /** 編譯好的存檔要和這個一樣才能用（推論程式、App 或手機系統更新後要重新編譯）。 */
    val version: String

    /**
     * 把 [model] 的輸入固定成 [shape]、在 NPU 上編譯好。失敗丟例外。
     * [strict]：整個模型都要在 NPU 上，有任何一部分放不上去就算失敗；false 時放不上去的部分用 CPU 算。
     * [saveTo]：順便把編譯結果存到這個檔案（旁邊還會有另一個檔案，所以要給它自己的資料夾），之後用 [openSaved] 開。
     */
    fun open(model: File, shape: IntArray, strict: Boolean, saveTo: File? = null): OcrModel

    /** 開 [open] 存好的檔案（不用再編譯）。 */
    fun openSaved(saved: File): OcrModel
}
