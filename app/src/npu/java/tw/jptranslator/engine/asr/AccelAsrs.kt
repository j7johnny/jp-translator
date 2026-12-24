package tw.jptranslator.engine.asr

import android.content.Context

/** NPU／GPU 上的 SenseVoice：ONNX Runtime 的 QNN 版（見 [QnnSenseVoice]）。 */
object AccelAsrs {
    fun create(context: Context): AccelAsr? = QnnSenseVoice(context)
}
