package tw.jptranslator.engine.audio

import android.content.Context
import tw.jptranslator.engine.ocr.OrtNative
import tw.jptranslator.engine.ocr.paddle.OcrModel
import tw.jptranslator.engine.ocr.paddle.OrtModel
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * FireRedVAD（小紅書，Apache-2.0，2.5 MB，內建）：有音樂、噪音時也抓得到人聲。
 * 要一次看一大段聲音（前後文），所以給影片轉字幕用；即時的用法還是 Silero。
 */
class FireRedVad(private val model: OcrModel) : SpeechModel {
    override val hop = Fbank.SHIFT
    override val window = 30 * 16_000

    override fun probabilities(samples: FloatArray): FloatArray {
        val out = FloatArray((samples.size + hop - 1) / hop)
        val frames = Fbank.frames(samples.size)
        if (frames == 0) return out
        val features = Fbank.compute(samples)
        for (i in features.indices) {
            val bin = i % Fbank.BINS
            features[i] = (features[i] - MEAN[bin]) * SCALE[bin]
        }
        val p = model.run(features, intArrayOf(1, frames, Fbank.BINS)).data
        // 最後不滿一個分析窗的一兩格，照前一格算
        for (i in out.indices) out[i] = p[min(i, min(frames, p.size) - 1)]
        return out
    }

    override fun close() = model.close()

    companion object {
        /** 電腦上試過的門檻：漏掉的句子最少，多送去辨識的背景聲也還可以接受。 */
        val GATE = GateConfig(on = 0.2f, off = 0.12f, padSec = 0.15f)
        private const val ASSET = "firered_vad.onnx"

        /** ONNX Runtime 要從檔案載入，第一次用先從 APK 複製出來。 */
        fun create(context: Context): FireRedVad {
            val file = File(context.noBackupFilesDir, ASSET)
            context.assets.open(ASSET).use { input ->
                val bytes = input.readBytes()
                if (file.length() != bytes.size.toLong()) {
                    val tmp = File(file.path + ".tmp")
                    tmp.writeBytes(bytes)
                    check(tmp.renameTo(file)) { "無法寫入 ${file.name}" }
                }
            }
            OrtNative.load()
            return FireRedVad(OrtModel(file.path, threads = 1))
        }

        // 特徵的平均與標準差倒數（模型附的 cmvn）
        private val MEAN = floatArrayOf(
        10.42295f, 10.86210f, 11.76454f, 12.49016f, 13.25983f, 13.89594f, 14.36494f, 14.59395f, 14.74972f, 14.66831f,
        14.73080f, 14.77505f, 14.98905f, 15.17801f, 15.25352f, 15.32864f, 15.33402f, 15.28864f, 15.42766f, 15.24627f,
        15.09257f, 15.29042f, 15.07575f, 15.18677f, 15.08867f, 15.17080f, 15.07018f, 15.15079f, 15.10853f, 15.11535f,
        15.14128f, 15.13183f, 15.14520f, 15.19152f, 15.23548f, 15.30637f, 15.37302f, 15.41639f, 15.45986f, 15.39143f,
        15.46358f, 15.39966f, 15.46291f, 15.44163f, 15.48497f, 15.55240f, 15.63809f, 15.70549f, 15.76701f, 15.85512f,
        15.86727f, 15.89154f, 15.92315f, 15.97838f, 16.01480f, 16.04868f, 16.08203f, 16.09680f, 16.09374f, 16.07248f,
        16.07551f, 16.02227f, 15.97676f, 15.89786f, 15.81274f, 15.71121f, 15.60420f, 15.55352f, 15.51025f, 15.46002f,
        15.41568f, 15.37603f, 15.32835f, 15.29537f, 15.18547f, 15.01705f, 14.90508f, 14.62381f, 14.13809f, 13.31387f,
        )
        private val SCALE = floatArrayOf(
        0.24950f, 0.23563f, 0.23145f, 0.23322f, 0.23183f, 0.22853f, 0.22435f, 0.21899f, 0.21832f, 0.22083f,
        0.22297f, 0.22288f, 0.22235f, 0.22101f, 0.21994f, 0.22005f, 0.22070f, 0.22151f, 0.22237f, 0.22305f,
        0.22335f, 0.22439f, 0.22548f, 0.22690f, 0.22823f, 0.22931f, 0.23047f, 0.23084f, 0.23143f, 0.23221f,
        0.23258f, 0.23362f, 0.23437f, 0.23508f, 0.23578f, 0.23589f, 0.23602f, 0.23664f, 0.23750f, 0.23798f,
        0.23899f, 0.23975f, 0.24031f, 0.24098f, 0.24143f, 0.24135f, 0.24080f, 0.24047f, 0.23996f, 0.23952f,
        0.23948f, 0.23937f, 0.23929f, 0.23902f, 0.23858f, 0.23815f, 0.23805f, 0.23824f, 0.23860f, 0.23915f,
        0.23923f, 0.23938f, 0.23973f, 0.23961f, 0.24029f, 0.24062f, 0.24068f, 0.24096f, 0.24044f, 0.24022f,
        0.23973f, 0.23872f, 0.23744f, 0.23620f, 0.23337f, 0.22680f, 0.22578f, 0.22504f, 0.22631f, 0.22899f,
        )
    }
}

/** Kaldi 的 log-mel 特徵（25 毫秒一窗、10 毫秒一格、80 維），和 kaldi-native-fbank 的預設值相同。 */
internal object Fbank {
    const val BINS = 80
    const val SHIFT = 160
    private const val LENGTH = 400
    private const val FFT = 512
    private const val RATE = 16_000
    private const val LOW_HZ = 20f

    private val povey = FloatArray(LENGTH) { (0.5 - 0.5 * cos(2 * PI * it / (LENGTH - 1))).pow(0.85).toFloat() }
    private val cosTable = FloatArray(FFT / 2) { cos(2 * PI * it / FFT).toFloat() }
    private val sinTable = FloatArray(FFT / 2) { sin(2 * PI * it / FFT).toFloat() }

    private fun mel(hz: Float) = 1127f * ln(1f + hz / 700f)

    /** 每一維的三角濾波器：從第幾個頻率開始、各乘多少。 */
    private val filters: Array<Pair<Int, FloatArray>> = run {
        val low = mel(LOW_HZ)
        val step = (mel(RATE / 2f) - low) / (BINS + 1)
        Array(BINS) { b ->
            val left = low + b * step
            val center = left + step
            val right = center + step
            var first = -1
            val w = ArrayList<Float>()
            for (i in 0 until FFT / 2) {
                val m = mel(i * RATE.toFloat() / FFT)
                if (m <= left || m >= right) continue
                if (first < 0) first = i
                w += if (m <= center) (m - left) / (center - left) else (right - m) / (right - center)
            }
            max(first, 0) to w.toFloatArray()
        }
    }

    fun frames(samples: Int): Int = if (samples < LENGTH) 0 else 1 + (samples - LENGTH) / SHIFT

    /** 一格一格排在一起：第 t 格第 b 維在 t × [BINS] ＋ b。 */
    fun compute(samples: FloatArray): FloatArray {
        val n = frames(samples.size)
        val out = FloatArray(n * BINS)
        val re = FloatArray(FFT)
        val im = FloatArray(FFT)
        for (t in 0 until n) {
            var mean = 0f
            for (i in 0 until LENGTH) {
                re[i] = samples[t * SHIFT + i] * 32768f
                mean += re[i]
            }
            mean /= LENGTH
            for (i in 0 until LENGTH) re[i] -= mean
            for (i in LENGTH - 1 downTo 1) re[i] = (re[i] - 0.97f * re[i - 1]) * povey[i]
            re[0] = (re[0] - 0.97f * re[0]) * povey[0]
            java.util.Arrays.fill(re, LENGTH, FFT, 0f)
            java.util.Arrays.fill(im, 0f)
            fft(re, im)
            for (b in 0 until BINS) {
                val (first, w) = filters[b]
                var e = 0f
                for (k in w.indices) {
                    val r = re[first + k]
                    val j = im[first + k]
                    e += w[k] * (r * r + j * j)
                }
                out[t * BINS + b] = ln(max(e, 1.1920929e-7f))
            }
        }
        return out
    }

    /** 就地計算的 radix-2 FFT。 */
    private fun fft(re: FloatArray, im: FloatArray) {
        var j = 0
        for (i in 1 until FFT) {
            var bit = FFT shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val r = re[i]; re[i] = re[j]; re[j] = r
                val m = im[i]; im[i] = im[j]; im[j] = m
            }
        }
        var size = 2
        while (size <= FFT) {
            val half = size / 2
            val step = FFT / size
            for (block in 0 until FFT step size) {
                for (k in 0 until half) {
                    val c = cosTable[k * step]
                    val s = sinTable[k * step]
                    val a = block + k
                    val b = a + half
                    val r = re[b] * c + im[b] * s
                    val m = im[b] * c - re[b] * s
                    re[b] = re[a] - r
                    im[b] = im[a] - m
                    re[a] += r
                    im[a] += m
                }
            }
            size *= 2
        }
    }
}
