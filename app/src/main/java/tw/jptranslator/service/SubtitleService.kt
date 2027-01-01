package tw.jptranslator.service

import android.app.Notification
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
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.ContextLine
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.asr.AsrResult
import tw.jptranslator.engine.audio.AudioSources
import tw.jptranslator.engine.audio.SpeechEvent
import tw.jptranslator.engine.audio.VadTuning
import tw.jptranslator.engine.early.EarlyTranslator
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.models.AsrArch
import tw.jptranslator.models.Hardware
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.HomeActivity

/** 一行字幕。[trace]：這一句的除錯資訊（翻好或沒翻成之後才有；專業模式才顯示）。 */
@kotlinx.serialization.Serializable
data class SubtitleLine(
    val id: Long,
    val from: Lang,
    val source: String,
    val translation: String,
    val done: Boolean,
    val error: Boolean = false,
    val trace: SubtitleTrace? = null,
)

enum class SubtitleSource(val label: String) {
    PLAYBACK("手機播放的聲音"),
    MIC("麥克風"),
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

    internal val _source = MutableStateFlow<SubtitleSource?>(null)

    /** 執行中實際在聽的來源（中途可能從手機播放的聲音改成麥克風）；沒在執行是 null。 */
    val source: StateFlow<SubtitleSource?> = _source.asStateFlow()

    internal val _silent = MutableStateFlow(false)

    /** 聽的是手機播放的聲音，而且已經連續 10 秒收不到任何聲音（見 [SilenceWatch]）：提醒可以改用麥克風。 */
    val silent: StateFlow<Boolean> = _silent.asStateFlow()

    fun clear() {
        _lines.value = emptyList()
    }
}

/**
 * 即時字幕：擷取手機播放的聲音（或麥克風）→ 語音辨識 → 翻譯 → 浮動字幕視窗。
 *
 * 聽手機播放的聲音時順便看音量：有版權保護的 App（Netflix、Disney+…）不讓擷取，系統只會給靜音。
 * 連續 10 秒沒有任何聲音就在浮動字幕上提醒，按〔改用麥克風〕直接在這裡換來源（[switchToMic]），不用回 App。
 */
class SubtitleService : LifecycleService() {

    private var projection: MediaProjection? = null
    private var overlay: SubtitleOverlay? = null
    private var pipelineJob: Job? = null
    private var nextId = System.currentTimeMillis()

    /** 現在在聽的來源、語言（null 是自動判斷）。 */
    private var source = SubtitleSource.PLAYBACK
    private var lang: Lang? = null

    /** 這一次使用聽到第幾句（紀錄檔用）。 */
    private var heardCount = 0

    private val silence = SilenceWatch()

    override fun onCreate() {
        super.onCreate()
        App.hold("即時字幕")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_USE_MIC) {
            // 沒在執行時收到（剛好按在停止之後）：沒有東西可以換，直接結束
            if (pipelineJob != null) switchToMic() else stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP || intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (pipelineJob != null) return START_NOT_STICKY

        source = SubtitleSource.entries.getOrNull(intent.getIntExtra(EXTRA_SOURCE, 0)) ?: SubtitleSource.PLAYBACK
        lang = Lang.fromCode(intent.getStringExtra(EXTRA_LANG))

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
            return fail("沒辦法開始字幕：${e.message ?: "系統不讓字幕在背景執行"}。請回到 App 再按一次開始。", e)
        }
        // 影片轉字幕處理中：其他功能先停用
        (VideoSubtitleBus.busyMessage() ?: App.graph.npuCheck.busyMessage())?.let { return fail(it) }
        App.graph.prepare(UseCase.LIVE_SUBTITLE)

        val audio: Flow<FloatArray> = if (source == SubtitleSource.PLAYBACK) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val p = data?.let { runCatching { mpm.getMediaProjection(resultCode, it) }.getOrNull() }
            if (p == null) return fail("沒有取得擷取的許可，收不到手機播放的聲音。請再按一次開始，或改用麥克風。")
            p.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        // 改用麥克風時是我們自己停掉擷取的（那時 projection 已經清掉），不是使用者要結束字幕
                        if (projection === p) stopSelf()
                    }
                },
                Handler(Looper.getMainLooper()),
            )
            projection = p
            AudioSources.playback(p)
        } else {
            AudioSources.microphone()
        }

        val g = App.graph
        if (AndroidSettings.canDrawOverlays(this)) {
            overlay = SubtitleOverlay(
                this,
                SubtitleLook.of(g.settings.current),
                SubtitleOverlay.Actions(
                    onClose = { stopSelf() },
                    onUseMic = { switchToMic() },
                    onShowOriginal = { on -> g.settings.update { it.copy(subtitleShowOriginal = on) } },
                    onDebugLine = { on -> g.settings.update { it.copy(subtitleDebugLine = on) } },
                ),
            ).also { it.show(listeningText(source)) }
        }
        // 字幕顯示中改了樣式（或開關專業模式）：浮動字幕馬上跟著變
        lifecycleScope.launch {
            g.settings.state.map(SubtitleLook::of).distinctUntilChanged().collect { overlay?.setLook(it) }
        }
        // 聲音的事件整個沒來（擷取卡住）時，也要發現「收不到聲音」：每秒看一次
        lifecycleScope.launch {
            while (isActive) {
                delay(1000)
                checkSilence()
            }
        }

        heardCount = 0
        SubtitleBus._running.value = true
        SubtitleBus._source.value = source
        SubtitleBus._silent.value = false
        SubtitleBus._status.value = "正在聽${source.label}…"
        // 「記住翻過的句子」：字幕的這一次使用從按開始到按停止
        g.memory.begin(UseCase.LIVE_SUBTITLE)
        sessionOpen = true
        AppLog.i("字幕", "開始・${source.label}・${lang?.label ?: "自動判斷"}・紀錄：${g.settings.current.memoryMode.label}")
        pipelineJob = lifecycleScope.launch { runPipeline(audio) }
        return START_NOT_STICKY
    }

    private fun listeningText(source: SubtitleSource) =
        if (source == SubtitleSource.MIC) "字幕已開啟，正在聽周遭的聲音…" else "字幕已開啟，正在聽手機播放的聲音…"

    /** 開始失敗：原因留在字幕頁上；使用者這時可能已經回到別的 App，所以也跳一則短訊息。 */
    private fun fail(message: String, error: Throwable? = null): Int {
        SubtitleBus._status.value = message
        AppLog.e("字幕", "開始失敗", error, user = message, where = "階段：開始即時字幕\n來源：${source.label}")
        Toast.makeText(this, "即時字幕：$message", Toast.LENGTH_LONG).show()
        stopSelf()
        return START_NOT_STICKY
    }

    /**
     * 聽手機播放的聲音聽到一半，改用麥克風（浮動字幕或字幕頁上的〔改用麥克風〕）。
     * 這不算結束：記住翻過的句子、已經出來的字幕都留著，只換聲音從哪裡來。
     */
    private fun switchToMic() {
        if (source == SubtitleSource.MIC) return
        // 用麥克風要換一種前景服務。系統不讓換（例如不允許在背景開始用麥克風）時維持原狀，請使用者回 App 改
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(SubtitleSource.MIC), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } catch (e: Exception) {
            val message = "沒辦法直接改用麥克風。請回到 App 按停止，改選「麥克風」再開始。"
            AppLog.e("字幕", "改用麥克風失敗", e, user = message, where = "階段：切換聲音來源（手機播放的聲音 → 麥克風）")
            SubtitleBus._status.value = message
            overlay?.setSilentHint(false)
            overlay?.setTexts("", message)
            return
        }
        AppLog.i("字幕", "切換來源：手機播放的聲音 → 麥克風（已經 ${silence.quietMs(SystemClock.elapsedRealtime()) / 1000} 秒沒有聲音）")
        val old = pipelineJob
        val p = projection
        projection = null
        source = SubtitleSource.MIC
        silence.stop()
        SubtitleBus._source.value = source
        SubtitleBus._silent.value = false
        SubtitleBus._partial.value = ""
        SubtitleBus._status.value = "正在聽${source.label}…"
        // 下次開始（包含快速設定方塊）也用麥克風：使用者已經知道這個 App 要用麥克風
        App.graph.settings.update { it.copy(subtitleUseMic = true) }
        overlay?.setSilentHint(false)
        overlay?.setTexts("", "已改用麥克風。請把聲音從手機喇叭放出來（戴耳機會聽不到）…")
        pipelineJob = lifecycleScope.launch {
            try {
                // 先等原本的擷取收乾淨再停掉螢幕擷取：反過來的話，擷取會先報錯，被當成字幕出錯而整個停止
                old?.cancelAndJoin()
            } finally {
                p?.stop()
            }
            runPipeline(AudioSources.microphone())
        }
    }

    /** 「收不到聲音」的狀態變了就更新提示（浮動字幕和字幕頁都看 [SubtitleBus.silent]）。 */
    private fun checkSilence() {
        val now = SystemClock.elapsedRealtime()
        val silent = source == SubtitleSource.PLAYBACK && pipelineJob != null && silence.silent(now)
        if (silent == SubtitleBus._silent.value) return
        SubtitleBus._silent.value = silent
        overlay?.setSilentHint(silent)
        if (silent) {
            AppLog.w("字幕", "收不到聲音：${source.label}已經 ${silence.quietMs(now) / 1000} 秒完全沒有聲音，提醒可以改用麥克風")
        } else {
            AppLog.i("字幕", "又收到聲音了，收起提醒")
        }
    }

    private suspend fun runPipeline(audio: Flow<FloatArray>) {
        val g = App.graph
        val lang = lang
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
            // 合併時遇到另一種語言的那一句，留給下一輪
            var held: Heard? = null
            while (true) {
                val first = held ?: queue.receiveCatching().getOrNull() ?: break
                held = null
                val batch = mutableListOf(first)
                while (held == null) {
                    val next = queue.tryReceive().getOrNull() ?: break
                    // 中文和日文混在一起的話，整批會被當成同一種語言（日文沒翻，或中文被拿去翻）
                    if (next.ev.result.lang == first.ev.result.lang) batch += next else held = next
                }
                val from = batch.first().ev.result.lang
                val text = batch.joinToString(if (from == Lang.JA || from == Lang.ZH) "" else " ") { it.ev.result.text }
                val id = nextId++
                heardCount += batch.size
                val number = heardCount
                val asr = asrLabel(first.ev.result)
                val asrMs = batch.sumOf { it.ev.result.decodeMs }

                /** 這一句的除錯資訊；延遲從（最早那一句）判斷說完算到現在。 */
                fun trace(info: TranslationInfo?, failed: Boolean = false, errorId: Long? = null) = SubtitleTrace(
                    asr = asr,
                    asrMs = asrMs,
                    info = info,
                    delayMs = (System.nanoTime() - first.ev.endedAt) / 1_000_000,
                    merged = batch.size,
                    failed = failed,
                    errorId = errorId,
                )
                if (from == Lang.ZH) {
                    // 本來就是中文，直接顯示
                    batch.forEach { it.ahead?.cancel() }
                    val tr = trace(null)
                    upsert(SubtitleLine(id, from, text, text, done = true, trace = tr))
                    AppLog.i("字幕", "第 $number 句｜${source.label}｜${tr.line()}｜原文 ${AppLog.text(text)}")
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
                    val tr = trace(t.info)
                    upsert(SubtitleLine(id, from, text, t.text, done = true, trace = tr))
                    g.asr.times.translated(first.ev.result.modelId, UseCase.LIVE_SUBTITLE, first.ev.endedAt)
                    AppLog.i(
                        "字幕",
                        "第 $number 句｜${source.label}｜${tr.line()}" + (if (done != null) "｜停頓時先翻的" else "") +
                            "｜原文 ${AppLog.text(text)}｜譯文 ${AppLog.text(t.text)}",
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 這一句沒翻成：原文照樣顯示，下一句照常翻
                    val shown = "（這一句沒翻成：${e.message ?: "翻譯模型沒有回應"}）"
                    val logged = AppLog.e(
                        "字幕", "第 $number 句翻譯失敗", e, user = shown,
                        where = "階段：翻譯（即時字幕第 $number 句，${AppLog.text(text)}）\n" +
                            "語音：$asr｜辨識 ${TranslationInfo.seconds(asrMs)}\n" +
                            "翻譯模型：${g.translator.localModel(UseCase.LIVE_SUBTITLE, from)?.name ?: "沒有本機模型"}\n" +
                            "來源：${source.label}",
                    )
                    upsert(SubtitleLine(id, from, text, shown, done = true, error = true, trace = trace(null, failed = true, errorId = logged.id)))
                }
            }
        }

        silence.start(SystemClock.elapsedRealtime())
        try {
            (listenInstead?.invoke(audio) ?: g.speech.run(audio, VadTuning.SUBTITLE, UseCase.LIVE_SUBTITLE) { lang }).collect { ev ->
                when (ev) {
                    is SpeechEvent.Level -> if (source == SubtitleSource.PLAYBACK) {
                        // 一有聲音就收起提醒，不等每秒一次的檢查
                        val silent = silence.onLevel(ev.rms, SystemClock.elapsedRealtime())
                        if (silent != SubtitleBus._silent.value) checkSilence()
                    }
                    is SpeechEvent.Partial -> {
                        SubtitleBus._partial.value = ev.text
                        val last = SubtitleBus.lines.value.lastOrNull()
                        overlay?.setTexts(ev.text, last?.translation ?: "", last?.trace?.line())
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
                        // 上一句辨識失敗的訊息不用一直留著：又聽得懂了
                        if (!SubtitleBus._status.value.startsWith(LISTENING)) SubtitleBus._status.value = "正在聽${source.label}…"
                        queue.send(Heard(ev, early.take(ev.earlyId)))
                    }
                    is SpeechEvent.Error -> {
                        val message = "有一句沒聽懂：${ev.message}"
                        SubtitleBus._status.value = message
                        AppLog.e(
                            "字幕", "語音辨識失敗", user = message,
                            where = "階段：語音辨識（即時字幕）\n" +
                                "語音模型：${g.asr.modelFor(lang, UseCase.LIVE_SUBTITLE)?.name ?: "沒有本機模型"}\n" +
                                "來源：${source.label}\n原因：${ev.message}",
                        )
                    }
                    else -> {}
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val message = "字幕停了：${e.message ?: "聲音來源中斷"}。可以再按一次開始。"
            SubtitleBus._status.value = message
            AppLog.e(
                "字幕", "字幕中斷", e, user = message,
                where = "階段：收音與語音辨識（即時字幕）\n來源：${source.label}\n語言：${lang?.label ?: "自動判斷"}",
            )
        } finally {
            queue.close()
            early.cancel()
            translatorJob.cancel()
            // 排隊中、還沒翻的提前翻譯也停掉
            while (true) (queue.tryReceive().getOrNull() ?: break).ahead?.cancel()
        }
        stopSelf()
    }

    /** 「Haas-ja v1.5・CPU」：哪個語音模型、在哪裡算。雲端辨識沒有模型 id，直接用它自己的標籤（「雲端・模型」）。 */
    private fun asrLabel(r: AsrResult): String {
        val spec = App.graph.models.spec(r.modelId.ifBlank { null }) ?: return r.engineLabel
        val device = when (spec.asrArch) {
            AsrArch.SYSTEM, AsrArch.MLKIT -> Hardware.SERVICE.label
            AsrArch.SENSE_VOICE_ACCEL -> App.graph.asr.accelUsed?.label ?: Hardware.NPU.label
            else -> Hardware.CPU.label
        }
        return "${spec.shortName}・$device"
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
            overlay?.setTexts(line.source, text, line.trace?.line())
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
        pipelineJob = null
        overlay?.remove()
        overlay = null
        // 先清掉再停：擷取停止的通知回來時（見 onStartCommand 的 Callback）就不會再叫一次 stopSelf
        val p = projection
        projection = null
        p?.stop()
        silence.stop()
        SubtitleBus._running.value = false
        SubtitleBus._source.value = null
        SubtitleBus._silent.value = false
        SubtitleBus._partial.value = ""
        if (sessionOpen) {
            sessionOpen = false
            val c = App.graph.memory.counts(UseCase.LIVE_SUBTITLE)
            App.graph.memory.end(UseCase.LIVE_SUBTITLE)
            AppLog.i("字幕", "停止・聽到 $heardCount 句・${c.label()}")
        }
        // 正常聆聽中停止的就清掉說明；停止的原因（例如沒有授權、模型載入失敗）要留在畫面上給使用者看
        if (SubtitleBus._status.value.startsWith(LISTENING)) SubtitleBus._status.value = ""
        App.release("即時字幕")
        super.onDestroy()
    }

    private fun buildNotification(source: SubtitleSource): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_TAB, "subtitles"),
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

        /** 執行中把來源從手機播放的聲音改成麥克風。 */
        const val ACTION_USE_MIC = "tw.jptranslator.subtitles.USE_MIC"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_LANG = "lang"
        private const val CHANNEL_ID = "subtitles"
        private const val NOTIFICATION_ID = 2002

        /** 代替語音辨識；只有模擬器測試會設（偵錯版的 FakeListening）。 */
        internal var listenInstead: ((Flow<FloatArray>) -> Flow<SpeechEvent>)? = null

        /** 正常聆聽中的狀態文字都用這個開頭（字幕頁用它分辨「在聽」和「出錯的原因」）。 */
        const val LISTENING = "正在聽"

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

        /** 字幕頁上的〔改用麥克風〕（和浮動字幕上那一顆做同一件事）。 */
        fun useMic(context: Context) {
            runCatching { context.startService(Intent(context, SubtitleService::class.java).setAction(ACTION_USE_MIC)) }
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
