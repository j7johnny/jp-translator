package tw.jptranslator.service

import android.app.Notification
import tw.jptranslator.core.AppLog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import android.provider.Settings as AndroidSettings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.models.UseCase
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.audio.AudioSources
import tw.jptranslator.engine.audio.SpeechEvent
import tw.jptranslator.engine.audio.VadTuning
import tw.jptranslator.engine.early.EarlyTranslator
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.ui.MainActivity

/** 一行字幕。 */
data class SubtitleLine(
    val id: Long,
    val from: Lang,
    val source: String,
    val translation: String,
    val done: Boolean,
    val error: Boolean = false,
)

enum class SubtitleSource(val label: String) {
    PLAYBACK("手機播放的聲音"),
    MIC("麥克風（周遭廣播、電視）"),
}

/** 字幕服務的狀態，給 App 內的字幕頁顯示。 */
object SubtitleBus {
    internal val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    internal val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    internal val _partial = MutableStateFlow("")
    val partial: StateFlow<String> = _partial.asStateFlow()

    internal val _lines = MutableStateFlow<List<SubtitleLine>>(emptyList())
    val lines: StateFlow<List<SubtitleLine>> = _lines.asStateFlow()

    fun clear() {
        _lines.value = emptyList()
    }
}

/**
 * 即時字幕：擷取手機播放的聲音（或麥克風）→ 語音辨識 → 翻譯 → 浮動字幕視窗。
 */
class SubtitleService : LifecycleService() {

    private var projection: MediaProjection? = null
    private var overlay: SubtitleOverlay? = null
    private var pipelineJob: Job? = null
    private var nextId = System.currentTimeMillis()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP || intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (pipelineJob != null) return START_NOT_STICKY

        val source = SubtitleSource.entries.getOrNull(intent.getIntExtra(EXTRA_SOURCE, 0)) ?: SubtitleSource.PLAYBACK
        val lang = Lang.fromCode(intent.getStringExtra(EXTRA_LANG))

        SubtitleBus._status.value = ""
        ensureChannel(this)
        val type = if (source == SubtitleSource.PLAYBACK) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(source), type)
        } catch (e: Exception) {
            return fail("無法啟動字幕服務：${e.message}")
        }
        // 影片轉字幕處理中：其他功能先停用
        VideoSubtitleBus.busyMessage()?.let { return fail(it) }
        App.graph.prepare(UseCase.LIVE_SUBTITLE)

        val audio: Flow<FloatArray> = if (source == SubtitleSource.PLAYBACK) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val p = data?.let { runCatching { mpm.getMediaProjection(resultCode, it) }.getOrNull() }
            if (p == null) return fail("沒有取得螢幕錄製授權，無法擷取聲音")
            p.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopSelf()
                    }
                },
                Handler(Looper.getMainLooper()),
            )
            projection = p
            AudioSources.playback(p)
        } else {
            AudioSources.microphone()
        }

        if (AndroidSettings.canDrawOverlays(this)) {
            overlay = SubtitleOverlay(this, App.graph.settings.current) { stopSelf() }.also {
                it.show()
                if (source == SubtitleSource.MIC) it.setTexts("", "字幕已開啟，正在聽周遭的聲音…")
            }
        }

        SubtitleBus._running.value = true
        SubtitleBus._status.value = "正在聽${source.label}…"
        // 「記住翻過的句子」：字幕的這一次使用從按開始到按停止
        App.graph.memory.begin(UseCase.LIVE_SUBTITLE)
        sessionOpen = true
        AppLog.i("字幕", "開始・${source.label}・${lang?.label ?: "自動判斷"}・紀錄：${App.graph.settings.current.memoryMode.label}")
        pipelineJob = lifecycleScope.launch { runPipeline(audio, lang) }
        return START_NOT_STICKY
    }

    /** 開始失敗：原因留在字幕頁上；使用者這時可能已經回到別的 App，所以也跳一則短訊息。 */
    private fun fail(message: String): Int {
        SubtitleBus._status.value = message
        Toast.makeText(this, "即時字幕：$message", Toast.LENGTH_LONG).show()
        stopSelf()
        return START_NOT_STICKY
    }

    private suspend fun runPipeline(audio: Flow<FloatArray>, lang: Lang?) {
        val g = App.graph
        val queue = Channel<Heard>(Channel.UNLIMITED)
        val firstId = nextId // 上次停下來時沒翻完的字幕可能還留著，不算
        // 停頓時先翻：猜對就直接用，猜錯就丟掉
        val early = EarlyTranslator(lifecycleScope, g.earlyStats) { r, ticket, onPartial ->
            withContext(Dispatchers.Default) {
                g.translator.translate(r.text, r.from, Lang.ZH, r.context, Purpose.SUBTITLE, UseCase.LIVE_SUBTITLE, early = ticket, onPartial = onPartial)
            }
        }
        fun contextLines(before: Long) = SubtitleBus.lines.value.filter { it.done && !it.error && it.id < before }.takeLast(2)
            .map { ContextLine(it.from, it.source, it.translation) }

        // 翻譯跟不上時，把排隊中的幾句合併成一次翻譯，字幕才不會越來越落後
        val translatorJob = lifecycleScope.launch {
            for (first in queue) {
                val batch = mutableListOf(first)
                while (true) batch += queue.tryReceive().getOrNull() ?: break
                val from = batch.first().ev.result.lang
                val text = batch.joinToString(if (from == Lang.JA || from == Lang.ZH) "" else " ") { it.ev.result.text }
                val id = nextId++
                if (from == Lang.ZH) {
                    // 本來就是中文，直接顯示
                    batch.forEach { it.ahead?.cancel() }
                    upsert(SubtitleLine(id, from, text, text, done = true))
                    continue
                }
                upsert(SubtitleLine(id, from, text, "", done = false))
                val context = contextLines(id)
                val show = { partial: String -> upsert(SubtitleLine(id, from, text, partial, done = false)) }
                try {
                    // 內容和上下文完全一樣（也沒有和別句合併）才用提前翻的
                    val want = EarlyTranslator.Request(text, from, context)
                    val ahead = batch.firstNotNullOfOrNull { h -> h.ahead?.takeIf { it.request == want } }
                    batch.forEach { if (it.ahead !== ahead) it.ahead?.cancel() }
                    val done = try {
                        ahead?.use(first.ev.endedAt, first.ev.result.decodeMs, show)
                    } finally {
                        ahead?.cancel()
                    }
                    val t = done ?: withContext(Dispatchers.Default) {
                        g.translator.translate(text, from, Lang.ZH, context, Purpose.SUBTITLE, UseCase.LIVE_SUBTITLE, onPartial = show)
                    }
                    upsert(SubtitleLine(id, from, text, t.text, done = true))
                    g.asr.times.translated(first.ev.result.modelId, UseCase.LIVE_SUBTITLE, first.ev.endedAt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    upsert(SubtitleLine(id, from, text, "（${e.message ?: "翻譯失敗"}）", done = true, error = true))
                }
            }
        }

        try {
            g.speech.run(audio, VadTuning.SUBTITLE, UseCase.LIVE_SUBTITLE) { lang }.collect { ev ->
                when (ev) {
                    is SpeechEvent.Partial -> {
                        SubtitleBus._partial.value = ev.text
                        val last = SubtitleBus.lines.value.lastOrNull()
                        overlay?.setTexts(ev.text, last?.translation ?: "")
                    }
                    is SpeechEvent.Early -> {
                        // 前面還有字幕沒翻完時不提前翻（上下文還不完整，也會搶資源）
                        val r = ev.result
                        if (r.lang != Lang.ZH && SubtitleBus.lines.value.none { !it.done && it.id >= firstId } && g.translator.canTranslateEarly(UseCase.LIVE_SUBTITLE, r.lang)) {
                            early.begin(ev.id, EarlyTranslator.Request(r.text, r.lang, contextLines(nextId)))
                        }
                    }
                    is SpeechEvent.EarlyDropped -> early.drop(ev.id)
                    is SpeechEvent.Final -> {
                        SubtitleBus._partial.value = ""
                        queue.send(Heard(ev, early.take(ev.earlyId)))
                    }
                    is SpeechEvent.Error -> SubtitleBus._status.value = ev.message
                    else -> {}
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SubtitleBus._status.value = "字幕停止：${e.message}"
        } finally {
            queue.close()
            early.cancel()
            translatorJob.cancel()
            // 排隊中、還沒翻的提前翻譯也停掉
            while (true) (queue.tryReceive().getOrNull() ?: break).ahead?.cancel()
        }
        stopSelf()
    }

    /** 聽到的一句，和提前翻好（或正在翻）的譯文。 */
    private class Heard(val ev: SpeechEvent.Final, val ahead: EarlyTranslator.Work?)

    private fun upsert(line: SubtitleLine) {
        SubtitleBus._lines.update { list ->
            val i = list.indexOfFirst { it.id == line.id }
            val updated = if (i >= 0) list.toMutableList().also { it[i] = line } else list + line
            if (updated.size > 300) updated.takeLast(300) else updated
        }
        lifecycleScope.launch(Dispatchers.Main) {
            val text = if (line.translation.isEmpty() && !line.done) "…" else line.translation
            overlay?.setTexts(line.source, text)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.layoutForScreen()
    }

    /** 已經叫過 memory.begin（還沒 end）。 */
    private var sessionOpen = false

    override fun onDestroy() {
        pipelineJob?.cancel()
        overlay?.remove()
        overlay = null
        projection?.stop()
        projection = null
        SubtitleBus._running.value = false
        SubtitleBus._partial.value = ""
        if (sessionOpen) {
            sessionOpen = false
            val c = App.graph.memory.counts(UseCase.LIVE_SUBTITLE)
            App.graph.memory.end(UseCase.LIVE_SUBTITLE)
            AppLog.i("字幕", "停止・${c.label()}")
        }
        // 正常聆聽中停止的就清掉說明；停止的原因（例如沒有授權、模型載入失敗）要留在畫面上給使用者看
        if (SubtitleBus._status.value.startsWith("正在聽")) SubtitleBus._status.value = ""
        super.onDestroy()
    }

    private fun buildNotification(source: SubtitleSource): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "subtitles"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SubtitleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(OverlayPalette.PRIMARY)
            .setContentTitle("字幕翻譯中")
            .setContentText("來源：${source.label}")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .build()
    }

    companion object {
        const val ACTION_START = "tw.jptranslator.subtitles.START"
        const val ACTION_STOP = "tw.jptranslator.subtitles.STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_LANG = "lang"
        private const val CHANNEL_ID = "subtitles"
        private const val NOTIFICATION_ID = 2002

        fun start(context: Context, source: SubtitleSource, lang: Lang?, resultCode: Int = 0, data: Intent? = null) {
            val intent = Intent(context, SubtitleService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_SOURCE, source.ordinal)
                .putExtra(EXTRA_LANG, lang?.code)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, SubtitleService::class.java).setAction(ACTION_STOP))
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "即時字幕", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
    }
}
