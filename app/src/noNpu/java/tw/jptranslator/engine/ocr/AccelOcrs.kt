package tw.jptranslator.engine.ocr

import android.content.Context

/** 這個版本沒有打包 ONNX Runtime 的 QNN 版（-Pnpu=false）。 */
object AccelOcrs {
    fun create(context: Context): AccelOcr? = null
}
