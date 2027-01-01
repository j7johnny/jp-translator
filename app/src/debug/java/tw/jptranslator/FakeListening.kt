package tw.jptranslator

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.asr.AsrResult
import tw.jptranslator.engine.audio.SpeechEvent
import tw.jptranslator.service.SubtitleService
import java.io.File

/**
 * 只有偵錯版，而且 files/fake-listening 存在時才有作用（scripts/leave-test.py 放的）：即時字幕照樣開麥克風收音，
 * 但不辨識，每 10 秒當作聽到一句。模擬器跑不動語音辨識（手機用的 libonnxruntime.so 在它的 ARM 轉譯上一載入就當掉），
 * 但要測的是字幕在背景執行時 App 會不會被收掉，其他部分（前景服務、浮動字幕、翻譯）都是真的。
 */
class FakeListening : ContentProvider() {
    override fun onCreate(): Boolean {
        if (File(context!!.filesDir, "fake-listening").exists()) SubtitleService.listenInstead = ::listen
        return true
    }

    private fun listen(audio: Flow<FloatArray>): Flow<SpeechEvent> = flow {
        var samples = 0L
        var n = 0
        audio.collect { chunk ->
            samples += chunk.size
            if (samples >= 160_000) {
                samples = 0
                emit(SpeechEvent.Final(AsrResult("${++n}番線に電車が来ます", Lang.JA, "測試", 10), 10_000))
            }
        }
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0
}
