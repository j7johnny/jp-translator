package tw.jptranslator.engine.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import tw.jptranslator.engine.ocr.paddle.OcrModel
import tw.jptranslator.engine.ocr.paddle.Tensor
import java.io.File
import java.nio.FloatBuffer

/** ONNX Runtime 的 QNN 版（NPU：HTP，fp16）跑 PP-OCR。設定和 QnnSenseVoice 相同。 */
object AccelOcrs {
    fun create(context: Context): AccelOcr? = QnnOcr(context)
}

private class QnnOcr(private val context: Context) : AccelOcr {
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    override fun open(model: File, shape: IntArray, strict: Boolean): OcrModel {
        // 每個模型幫「可以變的大小」取的名字不一樣：先用 CPU 打開一次，看輸入的各維叫什麼
        val (input, names) = OrtSession.SessionOptions().use { o ->
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            env.createSession(model.path, o).use { s ->
                val (name, node) = s.inputInfo.entries.first()
                name to (node.info as TensorInfo).dimensionNames
            }
        }
        val libDir = context.applicationInfo.nativeLibraryDir
        android.system.Os.setenv(
            "ADSP_LIBRARY_PATH",
            listOf(libDir, "/vendor/lib/rfsa/adsp", "/vendor/dsp/cdsp", "/system/lib/rfsa/adsp", "/dsp").joinToString(";"), true,
        )
        val session = OrtSession.SessionOptions().use { o ->
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            names.forEachIndexed { i, n -> if (!n.isNullOrEmpty()) o.setSymbolicDimensionValue(n, shape[i].toLong()) }
            if (strict) o.addConfigEntry("session.disable_cpu_ep_fallback", "1")
            o.addQnn(
                mapOf(
                    "backend_path" to "$libDir/libQnnHtp.so",
                    "htp_performance_mode" to "burst",
                    "enable_htp_fp16_precision" to "1",
                    "htp_graph_finalization_optimization_mode" to "3",
                ),
            )
            env.createSession(model.path, o)
        }
        return Model(env, session, input)
    }

    private class Model(private val env: OrtEnvironment, private val session: OrtSession, private val input: String) : OcrModel {
        override fun run(input: FloatArray, shape: IntArray): Tensor =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), LongArray(shape.size) { shape[it].toLong() }).use { x ->
                session.run(mapOf(this.input to x)).use { r ->
                    val t = r[0] as OnnxTensor
                    val buf = t.floatBuffer
                    Tensor(IntArray(t.info.shape.size) { t.info.shape[it].toInt() }, FloatArray(buf.remaining()).also(buf::get))
                }
            }

        override fun runArgmax(input: FloatArray, shape: IntArray): Tensor {
            val t = run(input, shape)
            val classes = t.shape.last()
            val rows = t.data.size / classes
            val out = FloatArray(rows * 2)
            for (r in 0 until rows) {
                var best = 0
                val base = r * classes
                for (k in 1 until classes) if (t.data[base + k] > t.data[base + best]) best = k
                out[r * 2] = best.toFloat()
                out[r * 2 + 1] = t.data[base + best]
            }
            return Tensor(t.shape.dropLast(1).toIntArray() + 2, out)
        }

        override fun close() = session.close()
    }
}
