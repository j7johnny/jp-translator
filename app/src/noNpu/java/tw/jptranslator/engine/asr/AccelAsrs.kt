package tw.jptranslator.engine.asr

import android.content.Context

/** 這個版本沒有打包 ONNX Runtime 的 QNN 版（-Pnpu=false）。 */
object AccelAsrs {
    fun create(context: Context): AccelAsr? = null
}
