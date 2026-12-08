package tw.jptranslator.engine.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import java.io.IOException
import tw.jptranslator.engine.asr.AudioFormat as Asr

/** 麥克風與「手機正在播放的聲音」兩種音源，一律輸出 16 kHz 單聲道 float。 */
object AudioSources {

    private const val CHUNK_MS = 100

    /** 麥克風。VOICE_RECOGNITION 音源會關掉自動增益，適合語音辨識。 */
    @SuppressLint("MissingPermission")
    fun microphone(): Flow<FloatArray> = flow {
        val rate = Asr.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            rate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, rate * 2 / 2),
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IOException("無法開啟麥克風，請確認已允許麥克風權限")
        }
        try {
            record.startRecording()
            val buf = ShortArray(rate * CHUNK_MS / 1000)
            while (currentCoroutineContext().isActive) {
                val n = record.read(buf, 0, buf.size)
                if (n < 0) throw IOException("麥克風讀取失敗（$n）")
                if (n > 0) emit(toFloat(buf, n, 1))
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * 擷取其他 App 正在播放的聲音（Android 10 以上的 AudioPlaybackCapture）。
     * 注意：有些 App（例如部分影音串流）會禁止被擷取，那種情況只會收到靜音。
     */
    @SuppressLint("MissingPermission")
    fun playback(projection: MediaProjection): Flow<FloatArray> = flow {
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        // 先試直接要 16 kHz 單聲道；不支援時改用 48 kHz 立體聲再自己轉
        val attempts = listOf(
            Triple(Asr.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, 1),
            Triple(48000, AudioFormat.CHANNEL_IN_STEREO, 2),
            Triple(44100, AudioFormat.CHANNEL_IN_STEREO, 2),
        )
        var record: AudioRecord? = null
        var rate = 0
        var channels = 1
        for ((r, mask, ch) in attempts) {
            val minBuf = AudioRecord.getMinBufferSize(r, mask, AudioFormat.ENCODING_PCM_16BIT)
            if (minBuf <= 0) continue
            val candidate = runCatching {
                AudioRecord.Builder()
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(r)
                            .setChannelMask(mask)
                            .build(),
                    )
                    .setBufferSizeInBytes(maxOf(minBuf, r * ch * 2 / 2))
                    .setAudioPlaybackCaptureConfig(capture)
                    .build()
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                record = candidate
                rate = r
                channels = ch
                break
            }
            candidate?.release()
        }
        val rec = record ?: throw IOException("無法擷取手機播放的聲音")
        val resampler = if (rate != Asr.SAMPLE_RATE) Resampler(rate, Asr.SAMPLE_RATE) else null
        try {
            rec.startRecording()
            val buf = ShortArray(rate * channels * CHUNK_MS / 1000)
            while (currentCoroutineContext().isActive) {
                val n = rec.read(buf, 0, buf.size)
                if (n < 0) throw IOException("擷取聲音失敗（$n）")
                if (n == 0) continue
                val mono = toFloat(buf, n, channels)
                emit(resampler?.process(mono) ?: mono)
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
    }.flowOn(Dispatchers.IO)

    /** 16-bit PCM 轉 float，多聲道取平均。 */
    private fun toFloat(buf: ShortArray, n: Int, channels: Int): FloatArray {
        if (channels == 1) return FloatArray(n) { buf[it] / 32768f }
        val frames = n / channels
        return FloatArray(frames) { i ->
            var sum = 0f
            for (c in 0 until channels) sum += buf[i * channels + c]
            sum / channels / 32768f
        }
    }

    /** 音量（RMS），畫音量條用。 */
    fun rms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) sum += s * s
        return kotlin.math.sqrt(sum / samples.size).toFloat()
    }
}

/**
 * 簡單的降頻器：先做移動平均當低通濾波，再線性內插。對語音辨識已足夠。
 */
class Resampler(private val from: Int, private val to: Int) {
    private val ratio = from.toDouble() / to
    private val taps = kotlin.math.max(1, kotlin.math.round(ratio).toInt())
    private var history = FloatArray(0)
    private var pos = 0.0

    fun process(input: FloatArray): FloatArray {
        // 低通：taps 點移動平均（連同上一段的尾巴）
        val joined = history + input
        val filtered = FloatArray(input.size)
        for (i in input.indices) {
            var sum = 0f
            val end = history.size + i
            for (k in 0 until taps) {
                val idx = end - k
                sum += if (idx >= 0) joined[idx] else 0f
            }
            filtered[i] = sum / taps
        }
        history = if (input.size >= taps) input.copyOfRange(input.size - taps, input.size) else joined.takeLast(taps).toFloatArray()

        val out = ArrayList<Float>((input.size / ratio).toInt() + 2)
        while (pos < filtered.size - 1) {
            val i = pos.toInt()
            val frac = (pos - i).toFloat()
            out.add(filtered[i] * (1 - frac) + filtered[i + 1] * frac)
            pos += ratio
        }
        pos -= filtered.size
        if (pos < 0) pos = 0.0
        return out.toFloatArray()
    }
}
