package tw.jptranslator.engine.video

import tw.jptranslator.core.Lang
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 串流式的取樣率轉換：多相 FIR（Kaiser 窗 sinc 低通），先濾掉新取樣率一半以上的頻率再降頻，
 * 不會像「移動平均＋線性內插」那樣把高頻（音樂、齒音）摺回語音的頻段。
 *
 * - 輸出和輸入的時間對齊（已補償濾波器的延遲）：第 k 個輸出對應輸入時間 k / [outRate] 秒。
 * - 輸入 N 個取樣，[process] 加上最後的 [flush] 一共輸出 ceil(N × outRate / inRate) 個。
 * - 可以分很多次餵資料，結果和一次餵完相同。
 *
 * @param attenuationDb 阻帶衰減量（dB）
 * @param transition 過渡帶寬度，以較低那個取樣率的比例表示（0.1 = 16 kHz 時 1.6 kHz，通帶到 6.4 kHz）
 */
class StreamResampler(
    val inRate: Int,
    val outRate: Int,
    attenuationDb: Double = 80.0,
    transition: Double = 0.1,
) {
    private val passthrough = inRate == outRate

    /** 內插倍數與抽取倍數（outRate / inRate 約分後的分子、分母）。 */
    private val up: Int
    private val down: Int

    /** 每個相位的係數個數（偶數）。 */
    private val taps: Int
    private val half: Int

    /** 係數表：coefs[相位 × taps + i]，已經反過來排，計算時直接和輸入做內積。 */
    private val coefs: FloatArray

    /** 還沒用完的輸入（最前面先放 taps − 1 − half 個 0，讓輸出對齊時間 0）。 */
    private var window: FloatArray
    private var length: Int

    /** 下一個輸出要用的輸入視窗起點（window 的索引）與相位。 */
    private var cursor = 0
    private var phase = 0
    private var flushed = false

    init {
        require(inRate in 1000..768_000 && outRate in 1000..768_000) { "不支援的取樣率：$inRate → $outRate" }
        val g = gcd(inRate, outRate)
        up = outRate / g
        down = inRate / g
        if (passthrough) {
            taps = 0
            half = 0
            coefs = FloatArray(0)
            window = FloatArray(0)
            length = 0
        } else {
            val low = min(inRate, outRate).toDouble()
            val transitionHz = transition * low
            // 截止頻率放在「較低取樣率的一半」往下半個過渡帶，阻帶剛好從 Nyquist 開始
            val cutoffHz = low / 2 - transitionHz / 2
            // Kaiser 窗的經驗公式：長度 ≈ (A − 7.95) / (14.36 × 過渡帶寬 ÷ 取樣率)
            val needed = ceil((attenuationDb - 7.95) * inRate / (14.36 * transitionHz)).toInt()
            taps = max(8, needed + (needed and 1))
            half = taps / 2
            require(up.toLong() * taps <= 4_000_000L) { "不支援的取樣率：$inRate → $outRate" }
            coefs = buildCoefficients(cutoffHz, kaiserBeta(attenuationDb))
            val pad = taps - 1 - half
            window = FloatArray(max(4096, taps * 4))
            length = pad
        }
    }

    private fun buildCoefficients(cutoffHz: Double, beta: Double): FloatArray {
        // 在「內插後」的取樣率（inRate × up）上設計原型濾波器，再拆成 up 個相位
        val fc = cutoffHz / (inRate.toDouble() * up)
        val halfSpan = taps.toDouble() * up / 2
        val i0Beta = besselI0(beta)
        val table = FloatArray(up * taps)
        val row = DoubleArray(taps)
        for (p in 0 until up) {
            var sum = 0.0
            for (i in 0 until taps) {
                val t = ((taps - 1 - i - half).toLong() * up + p).toDouble()
                val x = 2 * fc * t
                val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
                val r = t / halfSpan
                val win = if (r <= -1.0 || r >= 1.0) 0.0 else besselI0(beta * sqrt(1 - r * r)) / i0Beta
                row[i] = sinc * win
                sum += row[i]
            }
            // 每個相位各自正規化成總和 1：直流增益剛好是 1，相位之間也不會有音量起伏
            for (i in 0 until taps) table[p * taps + i] = (row[i] / sum).toFloat()
        }
        return table
    }

    /** 轉換 [input] 的前 [count] 個取樣，回傳這次能算出來的輸出（可能是空的）。 */
    fun process(input: FloatArray, count: Int = input.size): FloatArray {
        check(!flushed) { "flush() 之後不能再餵資料" }
        if (count <= 0) return EMPTY
        if (passthrough) return input.copyOf(count)
        append(input, count)
        return drain()
    }

    /** 餵 [count] 個靜音取樣（補音軌中間的空隙用）。 */
    fun processSilence(count: Int): FloatArray {
        check(!flushed) { "flush() 之後不能再餵資料" }
        if (count <= 0) return EMPTY
        if (passthrough) return FloatArray(count)
        ensureCapacity(length + count)
        java.util.Arrays.fill(window, length, length + count, 0f)
        length += count
        return drain()
    }

    /** 輸入結束：把濾波器裡剩下的尾巴算完。之後不能再呼叫 [process]。 */
    fun flush(): FloatArray {
        if (flushed || passthrough) {
            flushed = true
            return EMPTY
        }
        flushed = true
        ensureCapacity(length + half)
        java.util.Arrays.fill(window, length, length + half, 0f)
        length += half
        return drain()
    }

    private fun append(input: FloatArray, count: Int) {
        ensureCapacity(length + count)
        System.arraycopy(input, 0, window, length, count)
        length += count
    }

    private fun ensureCapacity(needed: Int) {
        if (needed > window.size) window = window.copyOf(max(needed, window.size * 2))
    }

    private fun drain(): FloatArray {
        val available = length - cursor - taps
        if (available < 0) return EMPTY
        // 最多能算出 floor(((available + 1) × up − 1) ÷ down) + 1 個輸出
        val out = FloatArray(((available + 1).toLong() * up / down).toInt() + 2)
        var n = 0
        val w = window
        val c = coefs
        val t = taps
        while (cursor + t <= length) {
            var acc = 0f
            val base = phase * t
            val start = cursor
            for (i in 0 until t) acc += w[start + i] * c[base + i]
            out[n++] = acc
            phase += down
            cursor += phase / up
            phase %= up
        }
        // 用過的輸入丟掉，剩下的搬到最前面
        val drop = min(cursor, length)
        if (drop > 0) {
            System.arraycopy(window, drop, window, 0, length - drop)
            length -= drop
            cursor -= drop
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    companion object {
        private val EMPTY = FloatArray(0)

        private fun gcd(a: Int, b: Int): Int {
            var x = a
            var y = b
            while (y != 0) {
                val r = x % y
                x = y
                y = r
            }
            return x
        }

        private fun kaiserBeta(attenuationDb: Double): Double = when {
            attenuationDb > 50 -> 0.1102 * (attenuationDb - 8.7)
            attenuationDb >= 21 -> 0.5842 * Math.pow(attenuationDb - 21, 0.4) + 0.07886 * (attenuationDb - 21)
            else -> 0.0
        }

        /** 第一類零階修正 Bessel 函數（級數展開）。 */
        private fun besselI0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            val q = x * x / 4
            var k = 1
            while (k < 200) {
                term *= q / (k.toDouble() * k)
                sum += term
                if (term < sum * 1e-16) break
                k++
            }
            return sum
        }
    }
}

/** 解碼器輸出的 PCM 格式。[androidEncoding] 是 android.media.AudioFormat.ENCODING_* 的數值。 */
enum class PcmEncoding(val androidEncoding: Int, val bytesPerSample: Int) {
    PCM_16(2, 2),
    PCM_8(3, 1),
    FLOAT(4, 4),
    PCM_24(21, 3),
    PCM_32(22, 4);

    companion object {
        /** 沒有標明（0）或不認得的一律當 16-bit：MediaCodec 的預設輸出就是 16-bit。 */
        fun fromAndroid(encoding: Int): PcmEncoding = entries.firstOrNull { it.androidEncoding == encoding } ?: PCM_16
    }
}

/** 多聲道混成單聲道。 */
object Downmix {
    // android.media.AudioFormat.CHANNEL_OUT_* 的位元；PCM 裡聲道的順序就是位元由低到高
    private const val FRONT_LEFT = 0x4
    private const val FRONT_RIGHT = 0x8
    private const val FRONT_CENTER = 0x10

    /**
     * 每個聲道的權重（總和 1）。
     *
     * 5.1、7.1 這類環繞聲的對白幾乎都在中置聲道，全部聲道平均的話人聲會被配樂、音效蓋過，
     * 所以有中置聲道時以它為主（中置 0.5、左右各 0.25），重低音與環繞聲道不用。
     * 其他情況（立體聲等）就取平均。
     *
     * @param channelMask 解碼器回報的聲道配置；0 代表不知道，這時 5 聲道以上假設是標準順序（左、右、中置…）
     */
    fun weights(channels: Int, channelMask: Int = 0): FloatArray {
        require(channels >= 1) { "聲道數不正確：$channels" }
        if (channels == 1) return floatArrayOf(1f)
        val maskUsable = channelMask != 0 && Integer.bitCount(channelMask) == channels
        val center: Int
        val left: Int
        val right: Int
        if (maskUsable) {
            center = indexOf(channelMask, FRONT_CENTER)
            left = indexOf(channelMask, FRONT_LEFT)
            right = indexOf(channelMask, FRONT_RIGHT)
        } else if (channelMask == 0 && channels >= 5) {
            left = 0
            right = 1
            center = 2
        } else {
            center = -1
            left = -1
            right = -1
        }
        if (center < 0) return FloatArray(channels) { 1f / channels }
        val w = FloatArray(channels)
        if (left >= 0 && right >= 0) {
            w[center] = 0.5f
            w[left] = 0.25f
            w[right] = 0.25f
        } else {
            w[center] = 1f
        }
        return w
    }

    private fun indexOf(mask: Int, bit: Int): Int =
        if (mask and bit == 0) -1 else Integer.bitCount(mask and (bit - 1))
}

/**
 * 把解碼器輸出的 PCM（各種位元深度、多聲道交錯）轉成單聲道 float（−1～1）。
 * 內部有暫存陣列，一個實例只能在一條執行緒上用。
 */
class PcmDownmixer {
    private var shorts = ShortArray(0)
    private var floats = FloatArray(0)
    private var ints = IntArray(0)
    private var bytes = ByteArray(0)

    /**
     * 讀取 [buf] 的 position 到 limit（位元組順序要由呼叫端先設成解碼器的順序，Android 上是 nativeOrder）。
     * 不足一個完整音框的尾巴會被忽略。
     */
    fun toMono(buf: ByteBuffer, encoding: PcmEncoding, channels: Int, weights: FloatArray): FloatArray {
        require(channels >= 1 && weights.size == channels) { "聲道數與權重不符" }
        val frames = buf.remaining() / (encoding.bytesPerSample * channels)
        if (frames <= 0) return FloatArray(0)
        val samples = frames * channels
        val out = FloatArray(frames)
        when (encoding) {
            PcmEncoding.PCM_16 -> {
                if (shorts.size < samples) shorts = ShortArray(samples)
                buf.asShortBuffer().get(shorts, 0, samples)
                val s = shorts
                mix(out, channels, weights, 1f / 32768f) { s[it].toFloat() }
            }
            PcmEncoding.FLOAT -> {
                if (floats.size < samples) floats = FloatArray(samples)
                buf.asFloatBuffer().get(floats, 0, samples)
                val s = floats
                mix(out, channels, weights, 1f) { s[it] }
            }
            PcmEncoding.PCM_32 -> {
                if (ints.size < samples) ints = IntArray(samples)
                buf.asIntBuffer().get(ints, 0, samples)
                val s = ints
                mix(out, channels, weights, 1f / 2147483648f) { s[it].toFloat() }
            }
            PcmEncoding.PCM_8 -> {
                if (bytes.size < samples) bytes = ByteArray(samples)
                buf.duplicate().get(bytes, 0, samples)
                val s = bytes
                // 8-bit PCM 是無號數，128 是零點
                mix(out, channels, weights, 1f / 128f) { ((s[it].toInt() and 0xFF) - 128).toFloat() }
            }
            PcmEncoding.PCM_24 -> {
                val n = samples * 3
                if (bytes.size < n) bytes = ByteArray(n)
                buf.duplicate().get(bytes, 0, n)
                val s = bytes
                val little = buf.order() == java.nio.ByteOrder.LITTLE_ENDIAN
                mix(out, channels, weights, 1f / 8388608f) {
                    val o = it * 3
                    val v = if (little) {
                        (s[o].toInt() and 0xFF) or ((s[o + 1].toInt() and 0xFF) shl 8) or (s[o + 2].toInt() shl 16)
                    } else {
                        (s[o + 2].toInt() and 0xFF) or ((s[o + 1].toInt() and 0xFF) shl 8) or (s[o].toInt() shl 16)
                    }
                    v.toFloat()
                }
            }
        }
        return out
    }

    private inline fun mix(out: FloatArray, channels: Int, weights: FloatArray, scale: Float, sample: (Int) -> Float) {
        if (channels == 1) {
            for (i in out.indices) out[i] = sanitize(sample(i) * scale)
            return
        }
        var p = 0
        for (i in out.indices) {
            var acc = 0f
            for (c in 0 until channels) acc += sample(p + c) * weights[c]
            p += channels
            out[i] = sanitize(acc * scale)
        }
    }

    /** 壞掉的檔案偶爾會解出 NaN 或無限大，會讓後面的語音偵測整個壞掉。 */
    private fun sanitize(v: Float): Float = if (v.isNaN()) 0f else v.coerceIn(-1f, 1f)
}

/** 影片有好幾條音軌（例如日文原音＋英文配音）時要用哪一條。 */
object AudioTracks {
    private val JAPANESE = listOf("ja", "jpn", "jp")
    private val CHINESE = listOf("zh", "zho", "chi", "cmn", "yue")

    /**
     * 音軌的嘗試順序（索引）：標示為 [prefer] 語言的排前面，其餘維持檔案裡的順序。
     * @param languages 每條音軌標示的語言（ISO 639 代碼，例如 jpn、ja-JP；沒標示是 null）
     */
    fun order(languages: List<String?>, prefer: Lang?): List<Int> {
        val indices = languages.indices.toList()
        if (prefer == null) return indices
        val (matching, others) = indices.partition { matches(languages[it], prefer) }
        return matching + others
    }

    fun matches(language: String?, lang: Lang): Boolean {
        val code = language?.trim()?.lowercase() ?: return false
        val tags = if (lang == Lang.JA) JAPANESE else CHINESE
        return tags.any { code == it || code.startsWith("$it-") || code.startsWith("${it}_") }
    }
}
