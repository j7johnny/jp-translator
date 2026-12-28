package tw.jptranslator.engine.audio

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「錄音轉逐字稿」的錄音：用麥克風錄成 .m4a，存在手機的「Recordings/離線蒟蒻」——
 * 錄音本身也留著（之後想重聽、換模型重新辨識都還在），在檔案管理員、錄音 App 裡都看得到。
 *
 * 只在畫面開著的時候錄：App 退到背景後 Android 會把麥克風關掉，所以畫面要離開時由呼叫的人先 [stop]。
 */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var fd: ParcelFileDescriptor? = null
    private var uri: Uri? = null

    val recording: Boolean get() = recorder != null

    /** 開始錄。開不起來（麥克風被別的 App 佔著、沒有空間…）會丟例外。 */
    fun start() {
        check(recorder == null) { "已經在錄了" }
        val resolver = context.contentResolver
        val name = "錄音 " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date()) + ".m4a"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, DIR)
            // 錄完之前其他 App 看不到這個檔
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val target = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("沒辦法在手機裡建立錄音檔")
        try {
            val file = resolver.openFileDescriptor(target, "w") ?: error("沒辦法寫入錄音檔")
            fd = file
            recorder = MediaRecorder(context).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                // 人說話用單聲道就夠了；一小時大約 40 MB
                setAudioChannels(1)
                setAudioSamplingRate(44_100)
                setAudioEncodingBitRate(96_000)
                setOutputFile(file.fileDescriptor)
                prepare()
                start()
            }
            uri = target
        } catch (e: Exception) {
            release()
            runCatching { resolver.delete(target, null, null) }
            throw e
        }
    }

    /** 現在的音量 0～1（給音量條）；沒在錄是 0。 */
    fun level(): Float = runCatching { (recorder?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f).coerceIn(0f, 1f)

    /**
     * 停止。[keep] 是 false 就把錄到一半的丟掉。
     * @return 錄好的檔；丟掉了、或錄得太短存不起來是 null
     */
    fun stop(keep: Boolean): Uri? {
        val target = uri
        // 剛開始就停的話 MediaRecorder.stop() 會丟例外（沒有任何聲音資料），這時檔案是壞的
        val ok = runCatching { recorder?.stop() }.onFailure { Log.w(TAG, "停止錄音失敗：${it.message}") }.isSuccess
        release()
        uri = null
        if (target == null) return null
        val resolver = context.contentResolver
        if (!keep || !ok) {
            runCatching { resolver.delete(target, null, null) }
            return null
        }
        runCatching { resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) }
        return target
    }

    private fun release() {
        runCatching { recorder?.release() }
        recorder = null
        runCatching { fd?.close() }
        fd = null
    }

    companion object {
        private const val TAG = "VoiceRecorder"
        const val DIR = "Recordings/離線蒟蒻/"
    }
}
