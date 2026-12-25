package tw.jptranslator.engine.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.os.Build
import android.util.Log
import tw.jptranslator.BuildConfig
import tw.jptranslator.engine.ocr.paddle.BestOnly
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

    override val version: String by lazy {
        // 系統更新可能換掉 NPU 的驅動程式，所以也算進去
        val system = Integer.toHexString(Build.FINGERPRINT.hashCode())
        "${runCatching { env.version }.getOrDefault("x")}-${BuildConfig.VERSION_CODE}-$system"
    }

    private fun options(strict: Boolean): OrtSession.SessionOptions {
        val libDir = context.applicationInfo.nativeLibraryDir
        android.system.Os.setenv(
            "ADSP_LIBRARY_PATH",
            listOf(libDir, "/vendor/lib/rfsa/adsp", "/vendor/dsp/cdsp", "/system/lib/rfsa/adsp", "/dsp").joinToString(";"), true,
        )
        return OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            if (strict) addConfigEntry("session.disable_cpu_ep_fallback", "1")
            addQnn(
                mapOf(
                    "backend_path" to "$libDir/libQnnHtp.so",
                    "htp_performance_mode" to "burst",
                    "enable_htp_fp16_precision" to "1",
                    "htp_graph_finalization_optimization_mode" to "3",
                ),
            )
        }
    }

    override fun openSaved(saved: File): OcrModel {
        val session = options(strict = true).use { env.createSession(saved.path, it) }
        return Model(env, session, session.inputNames.first())
    }

    /** 只輸出選中的字的讀字模型（好幾種寬度都從這個檔案編譯）；改不了就用原本的，只是慢一點。 */
    private fun bestOnly(model: File): File = try {
        val f = File(context.cacheDir, "ocr-best-${model.length()}-${model.lastModified()}.onnx")
        if (!f.isFile) {
            context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("ocr-best-") }.forEach { it.delete() }
            BestOnly.convert(model, f)
        }
        f
    } catch (e: Exception) {
        Log.w("NpuOcr", "讀字模型改不了輸出，用原本的", e)
        model
    }

    override fun open(model: File, shape: IntArray, strict: Boolean, saveTo: File?, bestOnly: Boolean): OcrModel =
        open(if (bestOnly) bestOnly(model) else model, shape, strict, saveTo)

    private fun open(model: File, shape: IntArray, strict: Boolean, saveTo: File?): OcrModel {
        // 每個模型幫「可以變的大小」取的名字不一樣：先用 CPU 打開一次，看輸入的各維叫什麼
        val (input, names) = OrtSession.SessionOptions().use { o ->
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            env.createSession(model.path, o).use { s ->
                val (name, node) = s.inputInfo.entries.first()
                name to (node.info as TensorInfo).dimensionNames
            }
        }
        val session = options(strict).use { o ->
            names.forEachIndexed { i, n -> if (!n.isNullOrEmpty()) o.setSymbolicDimensionValue(n, shape[i].toLong()) }
            if (saveTo != null) {
                o.addConfigEntry("ep.context_enable", "1")
                o.addConfigEntry("ep.context_file_path", saveTo.path)
            }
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
                    // 讀字的輸出有好幾 MB：ONNX Runtime 已經複製過一次了，不用再複製
                    val data = if (buf.hasArray() && buf.arrayOffset() == 0 && buf.array().size == buf.remaining()) buf.array()
                    else FloatArray(buf.remaining()).also(buf::get)
                    Tensor(IntArray(t.info.shape.size) { t.info.shape[it].toInt() }, data)
                }
            }

        private val picksItself = BestOnly.INDEX in session.outputNames

        override fun runArgmax(input: FloatArray, shape: IntArray): Tensor {
            if (picksItself) return runPicked(input, shape)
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

        /** NPU 上已經選好了：把「選哪個字」和「機率」排成 [runArgmax] 的樣子。 */
        private fun runPicked(input: FloatArray, shape: IntArray): Tensor =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), LongArray(shape.size) { shape[it].toLong() }).use { x ->
                session.run(mapOf(this.input to x)).use { r ->
                    val index = r.get(BestOnly.INDEX).get() as OnnxTensor
                    val which = index.longBuffer
                    val prob = (r.get(BestOnly.PROB).get() as OnnxTensor).floatBuffer
                    val out = FloatArray(which.remaining() * 2) { if (it % 2 == 0) which.get(it / 2).toFloat() else prob.get(it / 2) }
                    Tensor(IntArray(index.info.shape.size) { index.info.shape[it].toInt() } + 2, out)
                }
            }

        override fun close() = session.close()
    }
}
