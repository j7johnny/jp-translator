package tw.jptranslator.engine.video

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.asr.AudioFormat
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 影片的聲音讀不出來（訊息可以直接給使用者看）。 */
class VideoAudioException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** 選用的音軌資料。 */
data class MediaAudioInfo(
    /** 長度（毫秒）；檔案沒有記載時是 0 */
    val durationMs: Long,
    val mime: String,
    val sampleRate: Int,
    val channels: Int,
    /** 音軌標示的語言（例如 jpn）；沒有標示時是 null */
    val language: String?,
)

/**
 * 把影片（或音訊檔）的音軌解碼成 16 kHz 單聲道 float，一小塊一小塊送出來，
 * 不會把整個檔案放進記憶體（兩小時的電影也只佔幾 MB）。
 *
 * 送出的第 n 個取樣對應影片時間 `startMs + n ÷ 16000` 秒：
 * 音軌比影片晚開始、或中間有空隙時會補上靜音，字幕的時間才會和畫面對得上。
 */
object VideoAudioDecoder {
    private const val OUT_RATE = AudioFormat.SAMPLE_RATE

    /** 每塊 0.5 秒。 */
    private const val CHUNK_SAMPLES = OUT_RATE / 2

    /** 解碼最多領先下游這麼多塊（之後 emit 會等），記憶體用量因此有上限。 */
    private const val BUFFERED_CHUNKS = 4

    private const val TIMEOUT_US = 10_000L


    /** 離音軌結尾還有這麼久（或全長的 3%，取大的）就沒資料了，才算「讀到一半中斷」。 */

    private const val TRUNCATED_MIN_US = 10_000_000L

    /** 從中間開始時往前多解一點，讓解碼器的狀態穩定下來，多出來的部分丟掉。 */
    private const val PRE_ROLL_US = 200_000L

    /** 時間戳記和已送出的聲音差超過這麼多才補靜音（解碼器的時間戳記多少會有誤差）。 */
    private const val GAP_TOLERANCE_US = 200_000L

    /** 檔案沒有記載長度時，單一空隙最多補這麼久的靜音。 */
    private const val MAX_GAP_UNKNOWN_DURATION_US = 600_000_000L

    /** 解碼器這麼久完全沒有動靜就放棄。 */
    private const val STALL_MS = 20_000L

    /** 檔案已經讀完，解碼器卻一直沒有回報結束：等這麼久就當作結束（有些解碼器不會送出結束記號）。 */
    private const val EOS_WAIT_MS = 3_000L

    private class Track(val index: Int, val format: MediaFormat, val mime: String, val language: String?)

    /** 只讀取音軌資料（長度等），不解碼。 */
    fun probe(context: Context, uri: Uri, preferLang: Lang? = null): MediaAudioInfo {
        val extractor = MediaExtractor()
        try {
            open(extractor, context, uri)
            val track = orderedTracks(extractor, preferLang).firstOrNull()
                ?: throw VideoAudioException("這個檔案沒有音軌，無法產生字幕")
            return describe(extractor, track)
        } catch (e: VideoAudioException) {
            throw e
        } catch (e: Exception) {
            throw VideoAudioException("無法讀取這個檔案（${e.javaClass.simpleName}）", e)
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * @param startMs 從影片的這個時間開始（中斷後繼續時用）
     * @param preferLang 有好幾條音軌時，優先選標示為這個語言的那一條
     * @param onInfo 選好音軌後呼叫一次（在背景執行緒上）
     */
    fun decode(
        context: Context,
        uri: Uri,
        startMs: Long = 0,
        preferLang: Lang? = null,
        onTruncated: (atMs: Long) -> Unit = {},
        onInfo: (MediaAudioInfo) -> Unit = {},
    ): Flow<FloatArray> = flow {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            open(extractor, context, uri)
            val tracks = orderedTracks(extractor, preferLang)
            if (tracks.isEmpty()) throw VideoAudioException("這個檔案沒有音軌，無法產生字幕")
            // 第一條手機能解碼的音軌（有些影片的第一條是手機不支援的格式，例如 DTS）
            var chosen: Track? = null
            for (track in tracks) {
                codec = startDecoder(track)
                if (codec != null) {
                    chosen = track
                    break
                }
            }
            val track = chosen ?: throw VideoAudioException(
                "這支手機無法解碼這個檔案的聲音（${tracks.joinToString("、") { it.mime.removePrefix("audio/") }}）",
            )
            val info = describe(extractor, track)
            onInfo(info)
            extractor.selectTrack(track.index)
            val startUs = max(0L, startMs) * 1000
            if (startUs > 0) extractor.seekTo(max(0L, startUs - PRE_ROLL_US), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            pump(extractor, codec!!, track.format, startUs, info.durationMs * 1000, trackDurationUs(track.format), onTruncated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: VideoAudioException) {
            throw e
        } catch (e: Exception) {
            throw VideoAudioException("解碼聲音時發生錯誤（${e.javaClass.simpleName}：${e.message}）", e)
        } finally {
            // 不論正常結束、失敗或被取消，都要把解碼器和檔案釋放掉
            codec?.let { c ->
                runCatching { c.stop() }
                runCatching { c.release() }
            }
            runCatching { extractor.release() }
        }
    }.buffer(BUFFERED_CHUNKS).flowOn(Dispatchers.IO)

    private fun open(extractor: MediaExtractor, context: Context, uri: Uri) {
        try {
            extractor.setDataSource(context, uri, null)
        } catch (e: SecurityException) {
            throw VideoAudioException("沒有讀取這個檔案的權限，請重新選擇影片", e)
        } catch (e: FileNotFoundException) {
            throw VideoAudioException("找不到這個檔案，可能已經被移動或刪除，請重新選擇影片", e)
        } catch (e: Exception) {
            throw VideoAudioException("無法讀取這個檔案（不支援的格式，或檔案已經不在了）", e)
        }
    }

    private fun orderedTracks(extractor: MediaExtractor, preferLang: Lang?): List<Track> {
        val tracks = ArrayList<Track>()
        for (i in 0 until extractor.trackCount) {
            val format = runCatching { extractor.getTrackFormat(i) }.getOrNull() ?: continue
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (!mime.startsWith("audio/")) continue
            val language = if (format.containsKey(MediaFormat.KEY_LANGUAGE)) format.getString(MediaFormat.KEY_LANGUAGE) else null
            tracks += Track(i, format, mime, language)
        }
        val order = AudioTracks.order(tracks.map { it.language }, preferLang)
        return order.map { tracks[it] }
    }

    /** 音軌自己記載的長度（微秒）；沒有記載時是 0。 */
    private fun trackDurationUs(format: MediaFormat): Long =
        if (format.containsKey(MediaFormat.KEY_DURATION)) runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L) else 0L

    private fun describe(extractor: MediaExtractor, track: Track): MediaAudioInfo {
        fun int(key: String) = if (track.format.containsKey(key)) runCatching { track.format.getInteger(key) }.getOrDefault(0) else 0
        fun durationOf(format: MediaFormat) =
            if (format.containsKey(MediaFormat.KEY_DURATION)) runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L) else 0L
        var durationUs = durationOf(track.format)
        if (durationUs <= 0) {
            // 音軌沒有記載長度：用其他軌（例如影像）的長度
            for (i in 0 until extractor.trackCount) {
                val f = runCatching { extractor.getTrackFormat(i) }.getOrNull() ?: continue
                durationUs = max(durationUs, durationOf(f))
            }
        }
        return MediaAudioInfo(
            durationMs = max(0L, durationUs) / 1000,
            mime = track.mime,
            sampleRate = int(MediaFormat.KEY_SAMPLE_RATE),
            channels = int(MediaFormat.KEY_CHANNEL_COUNT),
            language = track.language?.takeIf { it.isNotBlank() && it != "und" && it != "```" },
        )
    }

    /** 建立並啟動解碼器；這條音軌的格式手機不支援時回傳 null。 */
    private fun startDecoder(track: Track): MediaCodec? {
        val names = ArrayList<String?>()
        runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(track.format) }
            .getOrNull()?.let { names += it }
        // 找不到指名的解碼器時，讓系統依格式種類挑預設的
        names += null
        for (name in names) {
            var codec: MediaCodec? = null
            try {
                codec = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType(track.mime)
                codec.configure(track.format, null, null, 0)
                codec.start()
                return codec
            } catch (e: Exception) {
                runCatching { codec?.release() }
            }
        }
        return null
    }

    /** 解碼器目前的輸出格式。 */
    private class OutputFormat(val rate: Int, val channels: Int, val encoding: PcmEncoding, val weights: FloatArray)

    private fun outputFormat(format: MediaFormat, fallback: MediaFormat): OutputFormat {
        fun int(key: String, default: Int): Int = when {
            format.containsKey(key) -> runCatching { format.getInteger(key) }.getOrDefault(default)
            fallback.containsKey(key) -> runCatching { fallback.getInteger(key) }.getOrDefault(default)
            else -> default
        }
        val rate = int(MediaFormat.KEY_SAMPLE_RATE, 48_000)
        val channels = int(MediaFormat.KEY_CHANNEL_COUNT, 1).coerceAtLeast(1)
        // 沒有標明就是 16-bit
        val encoding = PcmEncoding.fromAndroid(
            if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) runCatching { format.getInteger(MediaFormat.KEY_PCM_ENCODING) }.getOrDefault(0) else 0,
        )
        val mask = if (format.containsKey(MediaFormat.KEY_CHANNEL_MASK)) runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_MASK) }.getOrDefault(0) else 0
        if (rate !in 1000..768_000) throw VideoAudioException("不支援的取樣率：$rate Hz")
        return OutputFormat(rate, channels, encoding, Downmix.weights(channels, mask))
    }

    /** 把零散的輸出湊成固定大小的一塊再送出去。 */
    private class Chunker(private val collector: FlowCollector<FloatArray>) {
        private var chunk = FloatArray(CHUNK_SAMPLES)
        private var filled = 0

        suspend fun add(samples: FloatArray) {
            var off = 0
            while (off < samples.size) {
                val n = min(chunk.size - filled, samples.size - off)
                System.arraycopy(samples, off, chunk, filled, n)
                filled += n
                off += n
                if (filled == chunk.size) {
                    collector.emit(chunk)
                    chunk = FloatArray(CHUNK_SAMPLES)
                    filled = 0
                }
            }
        }

        suspend fun finish() {
            if (filled > 0) collector.emit(chunk.copyOf(filled))
            filled = 0
        }
    }

    private suspend fun FlowCollector<FloatArray>.pump(
        extractor: MediaExtractor,
        codec: MediaCodec,
        trackFormat: MediaFormat,
        startUs: Long,
        durationUs: Long,
        audioDurationUs: Long,
        onTruncated: (atMs: Long) -> Unit,
    ) {
        val out = Chunker(this)

        /** 最後讀到的那一筆聲音資料的時間（微秒）。 */
        var lastSampleUs = -1L
        val mixer = PcmDownmixer()
        val bufferInfo = MediaCodec.BufferInfo()
        var format = outputFormat(codec.outputFormat, trackFormat)
        var resampler = StreamResampler(format.rate, OUT_RATE)

        /** 已經送進轉換器的聲音到影片的哪個時間（微秒）。 */
        var timelineUs = startUs.toDouble()

        /** 開頭對齊做完了沒（丟掉起點之前的聲音、或補上開頭的空白）。 */
        var aligned = false

        /** 不靠時間戳記、單純數取樣數估計的時間；解碼器的時間戳記不可信時改用它。 */
        var countedUs = Double.NaN
        var timestampsTrusted = true

        suspend fun addSilence(gapUs: Double) {
            val limitUs = if (durationUs > 0) durationUs - timelineUs else MAX_GAP_UNKNOWN_DURATION_US.toDouble()
            var frames = (min(gapUs, limitUs) * format.rate / 1e6).roundToLong()
            while (frames > 0) {
                currentCoroutineContext().ensureActive()
                val n = min(frames, format.rate.toLong()).toInt()
                out.add(resampler.processSilence(n))
                timelineUs += n * 1e6 / format.rate
                frames -= n
            }
        }

        var inputDone = false
        var outputDone = false
        var lastActivity = SystemClock.elapsedRealtime()

        while (!outputDone) {
            currentCoroutineContext().ensureActive()
            var active = false

            if (!inputDone) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    val input = codec.getInputBuffer(index) ?: throw VideoAudioException("解碼器沒有提供輸入緩衝區")
                    val size = extractor.readSampleData(input, 0)
                    if (size < 0) {
                        // 系統把「讀取失敗」和「檔案結束」都回報成沒有資料了。
                        // 離音軌記載的結尾還很遠就沒資料，多半是檔案不完整、或儲存空間中途讀不到
                        if (lastSampleUs >= 0 && audioDurationUs > 0 &&
                            audioDurationUs - lastSampleUs > max(TRUNCATED_MIN_US, audioDurationUs / 33)
                        ) {
                            onTruncated(lastSampleUs / 1000)
                        }
                        codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val timeUs = extractor.sampleTime
                        lastSampleUs = max(lastSampleUs, timeUs)
                        if (countedUs.isNaN()) countedUs = timeUs.toDouble()
                        codec.queueInputBuffer(index, 0, size, timeUs, 0)
                        extractor.advance()
                    }
                    active = true
                }
            }

            // 把已經解好的都拿出來；輸入送完之後才需要等輸出
            while (true) {
                val index = codec.dequeueOutputBuffer(bufferInfo, if (inputDone) TIMEOUT_US else 0L)
                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) break
                active = true
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val next = outputFormat(codec.outputFormat, trackFormat)
                    if (next.rate != format.rate) {
                        // 取樣率變了：把舊轉換器裡剩下的送完，再換新的
                        out.add(resampler.flush())
                        resampler = StreamResampler(next.rate, OUT_RATE)
                    }
                    format = next
                    continue
                }
                if (index < 0) continue // INFO_OUTPUT_BUFFERS_CHANGED（舊版才有），不用處理

                val flags = bufferInfo.flags
                val ptsUs = bufferInfo.presentationTimeUs
                var mono: FloatArray? = null
                if (bufferInfo.size > 0 && flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null) {
                        buffer.position(bufferInfo.offset)
                        buffer.limit(bufferInfo.offset + bufferInfo.size)
                        // ByteBuffer 預設是大端序，解碼器給的 PCM 是手機本身的位元組順序
                        buffer.order(ByteOrder.nativeOrder())
                        mono = mixer.toMono(buffer, format.encoding, format.channels, format.weights)
                    }
                }
                // 先把緩衝區還給解碼器再送資料：送出去時可能要等下游，不能一直佔著
                codec.releaseOutputBuffer(index, false)

                if (mono != null && mono.isNotEmpty()) {
                    val frameUs = 1e6 / format.rate
                    val lengthUs = mono.size * frameUs
                    if (countedUs.isNaN()) countedUs = ptsUs.toDouble()
                    var timeUs = if (timestampsTrusted) ptsUs.toDouble() else countedUs
                    // 照取樣數算早就超過起點了，時間戳記卻說還沒到：這個解碼器的時間戳記不能用
                    if (timestampsTrusted && !aligned && timeUs + lengthUs <= startUs && countedUs > startUs + 5_000_000) {
                        timestampsTrusted = false
                        timeUs = countedUs
                    }
                    countedUs += lengthUs

                    var samples: FloatArray = mono
                    if (!aligned) {
                        if (timeUs + lengthUs <= startUs) {
                            samples = FloatArray(0) // 整塊都在起點之前
                        } else {
                            if (timeUs < startUs) {
                                val drop = ((startUs - timeUs) / frameUs).roundToInt().coerceIn(0, mono.size)
                                samples = mono.copyOfRange(drop, mono.size)
                            } else if (timeUs > startUs) {
                                addSilence(timeUs - startUs)
                            }
                            aligned = true
                        }
                    } else if (timestampsTrusted && timeUs - timelineUs > GAP_TOLERANCE_US) {
                        addSilence(timeUs - timelineUs)
                    }
                    if (samples.isNotEmpty()) {
                        out.add(resampler.process(samples))
                        timelineUs += samples.size * frameUs
                    }
                }

                if (flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    outputDone = true
                    break
                }
            }

            val now = SystemClock.elapsedRealtime()
            if (active) {
                lastActivity = now
            } else if (inputDone && now - lastActivity > EOS_WAIT_MS) {
                // 聲音都解完了，只是沒等到結束記號：不要讓整個工作在最後一刻失敗
                break
            } else if (now - lastActivity > STALL_MS) {
                throw VideoAudioException("解碼器沒有回應，無法繼續解碼這個檔案")
            }
        }
        out.add(resampler.flush())
        out.finish()
    }
}
