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
     * [bestOnly]：只會用 [OcrModel.runArgmax]（讀字的模型），選最大的那一步也放到 NPU 上做，不用把整份分數傳回來。
     */
    fun open(model: File, shape: IntArray, strict: Boolean, saveTo: File? = null, bestOnly: Boolean = false): OcrModel

    /** 開 [open] 存好的檔案（不用再編譯）。 */
    fun openSaved(saved: File): OcrModel

    companion object {
        /**
         * NPU 那一端的程式中斷了（QNN 的錯誤 1007）：不是這個模型或檔案的錯，過一下可能就好，
         * 但同一個時候 NPU 上其他的東西也會一起失效。
         */
        fun interrupted(t: Throwable): Boolean =
            generateSequence(t) { it.cause }.take(5).any { e -> INTERRUPTED.containsMatchIn(e.message.orEmpty()) }

        private val INTERRUPTED = Regex("""(?i)(error|code|err)\D{0,12}\b1007\b""")
    }
}
