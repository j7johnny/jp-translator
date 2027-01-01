package tw.jptranslator.service

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.BatteryManager
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.video.SavedSubtitle
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.SubtitleExporter
import tw.jptranslator.engine.video.SubtitleKind
import tw.jptranslator.engine.video.SubtitleLayout
import tw.jptranslator.engine.video.HeatGovernor
import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.engine.video.HeatReading
import tw.jptranslator.engine.video.HeatState
import tw.jptranslator.engine.video.PauseReason
import tw.jptranslator.engine.video.SubtitlePaths
import tw.jptranslator.engine.video.VideoAudioDecoder
import tw.jptranslator.engine.video.VideoFailure
import tw.jptranslator.engine.video.JobImport
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobException
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.VideoJobStore
import tw.jptranslator.engine.video.VideoLog
import tw.jptranslator.engine.video.VideoSubtitleRunner
import tw.jptranslator.engine.video.failureNow
import tw.jptranslator.engine.video.failureWhere
import tw.jptranslator.engine.video.heated
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.ui.HomeActivity
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 分享、開啟 App 私有空間裡的字幕檔用（只開放 files/subtitles/，而且要逐次授權）。 */
class SubtitleFileProvider : FileProvider()

/**
 * 「影片 → 字幕檔」的工作清單與狀態，給畫面顯示。
 *
 * 清單存在 App 私有空間，重開 App 後完成的工作還在；上次沒做完的會變成「失敗（可以繼續）」。
 * 第一次讀取 [jobs] 時會從磁碟載入清單（一個小 JSON 檔）。
 * 要新增、取消、繼續、刪除工作，用 [VideoSubtitleService] 的同名函式。
 */
object VideoSubtitleBus {
    internal val store: VideoJobStore by lazy {
        VideoJobStore(File(App.graph.app.filesDir, "subtitles"))
    }

    /** 所有工作（舊 → 新）。每個 [VideoJob] 都是完整的快照：階段、進度、預覽、存檔位置、錯誤訊息。 */
    val jobs: StateFlow<List<VideoJob>> get() = store.jobs

    internal val _running = MutableStateFlow(false)

    /**
     * 背景服務是不是正在處理工作（暫停時不算）。處理時其他翻譯功能一律停用：
     * 辨識已經佔滿 CPU、翻譯佔著 NPU，再同時做別的只會更燙，模型也會互相卸載、重新載入。
     */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** 正在處理影片時，其他功能要顯示的說明；沒有在處理時是 null。 */
    fun busyMessage(): String? = if (_running.value) BUSY_MESSAGE else null

    const val BUSY_MESSAGE = "影片轉字幕處理中，其他功能先停用。到「更多 → 影片轉字幕」按「暫停」就能使用"

    /** 工作的紀錄：寫進 App 的紀錄檔，也留在工作自己身上（見 [VideoLog]）。 */
    internal val log: VideoLog by lazy { VideoLog(store) }

    fun job(jobId: String): VideoJob? = store.get(jobId)

    /** 正在執行的工作 → 它的協程（取消用）。 */
    internal val activeWork = ConcurrentHashMap<String, Job>()
}

/**
 * 把手機裡的影片離線轉成繁體中文字幕檔（.srt）：一次處理一部，其餘排隊。
 *
 * 處理一部長片可能要幾十分鐘到幾小時，所以用前景服務加上 CPU 喚醒鎖，
 * 螢幕關掉、切到別的 App 都會繼續；通知上有進度和「取消」。佇列空了就自己結束。
 *
 * 前景服務的類型用 specialUse：mediaProcessing、dataSync 在 Android 15 以上每 24 小時最多跑 6 小時，
 * 排了好幾部長片時會被系統中途停掉。
 */
class VideoSubtitleService : LifecycleService() {

    private var worker: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastStartId = 0

    /** 通知上次顯示的內容，沒變就不用重發。 */
    private var shownKey = ""

    /** 工作上一次有實際進展的時間（讀到聲音、辨識或翻好一句）；太久沒動靜就當作卡住了。 */
    @Volatile
    private var lastAlive = 0L

    /** 上次檢查電量的時間。 */
    @Volatile
    private var batteryCheckedAt = 0L

    /** 溫度控制：手機變熱時在每一小段工作之間休息，太熱就停到降溫。用到才建立：安全模式時讀不到設定。 */
    private val heat by lazy {
        HeatGovernor(
            read = ::readHeat,
            now = SystemClock::elapsedRealtime,
            sleep = { delay(it) },
            onState = ::showHeat,
            limits = { App.graph.settings.current.heatLimits },
        )
    }
    private val recognizeLane = HeatGovernor.Lane()
    private val translateLane = HeatGovernor.Lane()

    override fun onCreate() {
        super.onCreate()
        App.hold("影片、文件")
        // 每秒看一次要不要更新通知；每 10 分鐘把喚醒鎖續期。
        // 工作太久沒有進展（讀不到影片、模型沒有回應）就整個停下來，不會一直佔著 CPU 不讓手機休眠
        lifecycleScope.launch {
            var seconds = 0
            while (true) {
                delay(1000)
                if (worker?.isActive == true) {
                    if (SystemClock.elapsedRealtime() - lastAlive > STALL_LIMIT_MS) {
                        abortStalled()
                        continue
                    }
                    updateProgressNotification()
                    // 電量的量表：十秒看一次就夠
                    if (seconds % BATTERY_SHOW_SECONDS == 0) showBattery()
                    if (++seconds % WAKE_LOCK_RENEW_SECONDS == 0) acquireWakeLock()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        lastStartId = startId

        // 安全模式時按了留在通知列的「繼續」「取消」：工作清單讀不到，什麼都不做。
        // 「繼續」是用前景服務送來的，一定要先呼叫 startForeground 才能結束，否則系統會讓 App 當掉
        if (!App.ready) {
            ensureChannels(this)
            runCatching {
                val notification = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle("背景處理").build()
                ServiceCompat.startForeground(
                    this, NOTIFICATION_ID, notification,
                    if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST,
                )
            }
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_CANCEL) {
            // 通知上的「取消」是用一般的 startService 送來的，不需要（也不一定能）變成前景服務
            val jobId = intent.getStringExtra(EXTRA_JOB_ID)
            if (jobId != null) cancel(jobId) else cancelAll()
            if (worker?.isActive != true) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PAUSE) {
            pause()
            if (worker?.isActive != true) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        // 「已暫停」通知上的「繼續」
        if (intent?.action == ACTION_RESUME) requeuePaused()

        // 其餘都是「開始處理佇列」：用 startForegroundService 啟動的服務必須馬上呼叫 startForeground
        ensureChannels(this)
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildProgressNotification(currentJob()),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST,
            )
        } catch (e: Exception) {
            // 例如 App 不在前景時系統不允許啟動前景服務
            Log.w(TAG, "無法成為前景服務：${e.message}")
            if (worker?.isActive != true) {
                failQueued("無法啟動背景服務（${e.javaClass.simpleName}），請打開 App 再按「重試」", e)
                stopSelf()
            }
            return START_NOT_STICKY
        }
        App.graph.warmUp()
        if (worker?.isActive != true) startWorker()
        return START_NOT_STICKY
    }

    /** 依序處理排隊中的工作，直到沒有為止。 */
    private fun startWorker() {
        acquireWakeLock()
        // 先標成處理中（其他功能從這時起不能開始），再把正在跑的停掉
        VideoSubtitleBus._running.value = true
        stopOtherFeatures()
        runCatching { getSystemService(NotificationManager::class.java).cancel(PAUSED_NOTIFICATION_ID) }
        lastAlive = SystemClock.elapsedRealtime()
        AppLog.i(VideoLog.TAG, "開始處理：排隊中 ${store.jobs.value.count { it.phase == VideoJobPhase.QUEUED }} 部")
        worker = lifecycleScope.launch(Dispatchers.Default) {
            val runner = VideoSubtitleRunner(
                applicationContext, store, App.graph,
                alive = { lastAlive = SystemClock.elapsedRealtime() },
                pace = ::pace,
            )
            // 影片用的 NPU 供電模式和平常不同：載入翻譯模型之前先換好
            App.graph.fitNpuPower()
            while (true) {
                val next = store.jobs.value.firstOrNull { it.phase == VideoJobPhase.QUEUED } ?: break
                // 電量太低就不開始了：排隊中的全部暫停，充電後再繼續
                val low = lowBatteryMessage()
                if (low != null) {
                    pauseQueued(low, PauseReason.BATTERY)
                    continue
                }
                // NPU 卡住、要重新開啟 App 才能翻：排隊中的先暫停，不要一部一部跟著失敗；接著做時會一起繼續
                if (App.graph.videoBlocked(next)) {
                    store.update(next.id, save = true) {
                        if (it.phase == VideoJobPhase.QUEUED) it.copy(phase = VideoJobPhase.PAUSED, pauseReason = PauseReason.RESTART) else it
                    }
                    log.w(next.id, "暫停：NPU 沒有回應，要重新開啟 App 才能翻")
                    continue
                }
                lastAlive = SystemClock.elapsedRealtime()
                val id = next.id
                val work = launch(start = CoroutineStart.LAZY) {
                    try {
                        runner.run(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // run() 自己會處理一般的錯誤；這裡擋住其餘的，免得一個工作出事連後面排隊的都不做了
                        Log.e(TAG, "工作 $id 異常結束", e)
                        markStopped(id, VideoJobPhase.FAILED, "發生未預期的錯誤（${e.javaClass.simpleName}）", e)
                    }
                }
                // 先登記協程再把工作標成處理中：之後任何時候按取消都找得到它
                VideoSubtitleBus.activeWork[id] = work
                val claimed = store.update(id, save = true) {
                    if (it.phase == VideoJobPhase.QUEUED) {
                        it.copy(
                            phase = VideoJobPhase.RECOGNIZING, error = null, note = null, etaMs = null, finishedAt = null,
                            failure = null, pauseReason = null,
                            // 量表從現在的狀況開始（上一部留下的不算）
                            heat = null, heatLevel = null, batteryC = null, batteryPercent = null, charging = null,
                        )
                    } else {
                        it
                    }
                }
                try {
                    if (claimed?.phase == VideoJobPhase.RECOGNIZING) {
                        // 已經在發熱的手機，一開始就要看得到（溫度沒變的話不會另外通知）
                        showHeat(heat.state)
                        showBattery()
                        work.start()
                        work.join()
                    } else {
                        work.cancel() // 剛好在這之前被取消或刪除了
                    }
                } finally {
                    VideoSubtitleBus.activeWork.remove(id, work)
                }
                // 協程還沒開始跑就被取消的話，沒有人會更新狀態
                markStopped(id, VideoJobPhase.CANCELLED, VideoSubtitleRunner.CANCELLED_MESSAGE)
                store.get(id)?.let { notifyFinished(it) }
            }
            // 收尾放在主執行緒，和 onStartCommand 不會同時執行：
            // 這段期間剛好有新工作加進來也不會漏掉
            withContext(Dispatchers.Main) { onQueueDrained() }
        }
    }

    /** 處理影片時不能同時用的功能：正在跑的先停掉。 */
    private fun stopOtherFeatures() {
        val stopped = ArrayList<String>()
        if (ScreenTranslateBus.running.value) {
            runCatching { ScreenTranslateService.stop(this) }
            stopped += "螢幕翻譯"
        }
        if (SubtitleBus.running.value) {
            runCatching { SubtitleService.stop(this) }
            stopped += "即時字幕"
        }
        // 測速、實驗、自我測試也會用到同樣的模型
        App.graph.benchmark.cancel()
        App.graph.experiments.cancel()
        App.graph.selfTest.cancel()
        if (stopped.isNotEmpty()) {
            Toast.makeText(this, "開始處理影片，已停止${stopped.joinToString("、")}", Toast.LENGTH_LONG).show()
        }
    }

    private fun onQueueDrained() {
        worker = null
        if (store.jobs.value.any { it.phase == VideoJobPhase.QUEUED }) {
            startWorker()
            return
        }
        AppLog.i(VideoLog.TAG, "佇列做完，背景服務結束")
        // 卡住的那一部有自己的通知，從那裡就能一起繼續
        store.jobs.value.firstOrNull { it.phase == VideoJobPhase.PAUSED && !App.graph.videoBlocked(it) }?.let(::notifyPaused)
        VideoSubtitleBus._running.value = false
        releaseWakeLock()
        store.persist()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        shownKey = ""
        // 用最後收到的 startId：如果這時已經有新的啟動要求在路上，服務不會被停掉，接著會收到 onStartCommand
        stopSelfResult(lastStartId)
    }

    /** 工作卡住了：標成失敗（可以繼續）、放掉喚醒鎖、結束服務。卡住的那條執行緒管不了，但至少手機可以休眠。 */
    private fun abortStalled() {
        Log.w(TAG, "超過 ${STALL_LIMIT_MS / 60_000} 分鐘沒有進展，停止處理")
        val stuck = store.jobs.value.firstOrNull { it.phase.running }
        // 先記下原因再取消：取消時工作自己也會收尾，先寫的才算數
        if (stuck != null) markStopped(stuck.id, VideoJobPhase.FAILED, STALLED_MESSAGE)
        worker?.cancel()
        worker = null
        VideoSubtitleBus.activeWork.clear()
        stuck?.let { store.get(it.id) }?.let { notifyFinished(it) }
        failQueued("前一部影片卡住了，所以先全部停下來。按「重試」可以再試")
        VideoSubtitleBus._running.value = false
        releaseWakeLock()
        store.persist()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        shownKey = ""
        stopSelf()
    }

    /** 電量太低而且沒在充電時，回傳要給使用者看的說明；可以繼續處理時是 null。 */
    private fun lowBatteryMessage(): String? {
        val (level, charging) = readBattery()
        return if (tooLow(level, charging)) "電量剩 $level%，先停下來了。充電後按「繼續」會從停下的地方接著做" else null
    }

    /** 電量（百分比）和是不是在充電；讀不到的是 null。 */
    private fun readBattery(): Pair<Int?, Boolean?> {
        val battery = getSystemService(BatteryManager::class.java) ?: return null to null
        val level = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrDefault(-1)
        return level.takeIf { it in 0..100 } to runCatching { battery.isCharging }.getOrNull()
    }

    /** 把現在的電量寫到正在處理的工作上（電量的量表）。 */
    private fun showBattery() {
        val id = store.jobs.value.firstOrNull { it.phase.running }?.id ?: return
        val (level, charging) = readBattery()
        store.update(id) {
            val changed = it.phase.running && (level != null && level != it.batteryPercent || charging != null && charging != it.charging)
            if (changed) it.copy(batteryPercent = level ?: it.batteryPercent, charging = charging ?: it.charging) else it
        }
    }

    /**
     * 每做完一小段工作就會來這裡：手機變熱就休息（越熱休息越久，太熱就停到降溫），電量太低就停下這個工作。
     * 長片一跑好幾個小時，不能把主力機操壞。
     */
    private suspend fun pace(jobId: String, work: VideoSubtitleRunner.Work, workMs: Long) {
        val lane = if (work == VideoSubtitleRunner.Work.RECOGNIZE) recognizeLane else translateLane
        // 休息、等降溫都不算卡住
        val rest = heat.rest(lane, workMs) { lastAlive = SystemClock.elapsedRealtime() }
        if (rest.ms > 0) {
            val recognizing = work == VideoSubtitleRunner.Work.RECOGNIZE
            store.update(jobId) {
                // 辨識和翻譯同時跑時只算辨識那邊的，不重複算
                val counts = it.phase == VideoJobPhase.TRANSLATING || recognizing
                val stats = if (counts) it.stats.rested(rest.ms, rest.stopped) else it.stats
                it.copy(
                    restMs = if (counts) it.restMs + rest.ms else it.restMs,
                    // 辨識的速度要扣掉它自己休息的時間
                    stats = if (recognizing) stats.copy(recognizeRestMs = stats.recognizeRestMs + rest.ms) else stats,
                )
            }
        }
        val now = SystemClock.elapsedRealtime()
        if (now - batteryCheckedAt < BATTERY_CHECK_MS) return
        batteryCheckedAt = now
        // 不是出錯：停在「已暫停」，充電後接著做
        lowBatteryMessage()?.let { throw VideoJobException(it, pause = PauseReason.BATTERY) }
    }

    private fun batteryIntent(): Intent? =
        runCatching { registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }.getOrNull()

    private fun readHeat(): HeatReading {
        val power = getSystemService(PowerManager::class.java)
        val tenths = batteryIntent()?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        return HeatReading(
            batteryC = if (tenths > 0) tenths / 10f else null,
            status = runCatching { power.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE),
            headroom = runCatching { power.getThermalHeadroom(0) }.getOrNull()?.takeIf { it > 0 },
        )
    }

    /** 溫度狀況變了：寫到正在處理的工作上（量表、放慢和暫停的次數），等級變了就記一筆。 */
    private fun showHeat(state: HeatState) {
        val charging = runCatching { getSystemService(BatteryManager::class.java).isCharging }.getOrDefault(false)
        val text = heatText(state, charging)
        val id = store.jobs.value.firstOrNull { it.phase.running }?.id ?: return
        var from: HeatLevel? = null
        store.update(id) {
            if (!it.phase.running) {
                from = null
                return@update it
            }
            from = it.heatLevel ?: HeatLevel.COOL
            it.heated(state, text)
        }
        val before = from ?: return
        val line = heatLogText(before, state) ?: return
        if (state.level == HeatLevel.COOL || state.level < before) log.i(id, line) else log.w(id, line)
    }

    /** 把處理中的工作停下來（卡住了、服務被關掉、沒料到的錯誤）。失敗的要記下停在哪裡和完整的原因。 */
    private fun markStopped(jobId: String, phase: VideoJobPhase, message: String, error: Throwable? = null) {
        var before: VideoJob? = null
        store.update(jobId, save = true) {
            if (it.phase.running) {
                before = it
                it.copy(
                    phase = phase, error = message, etaMs = null, heat = null,
                    failure = if (phase == VideoJobPhase.FAILED) it.failureNow() else null,
                    finishedAt = System.currentTimeMillis(),
                )
            } else {
                before = null
                it
            }
        }
        val job = before ?: return
        if (phase == VideoJobPhase.FAILED) {
            log.e(jobId, "失敗：$message", error, user = message, where = job.failureWhere(job.failureNow()))
        } else {
            log.i(jobId, "已取消")
        }
    }

    /** 排隊中的全部標成失敗（背景服務啟動不了、前一部卡住了）。 */
    private fun failQueued(message: String, error: Throwable? = null) = failQueued(store, log, message, error)

    /** 排隊中的全部暫停（電量太低）：不是出錯，之後按「繼續」接著做。 */
    private fun pauseQueued(message: String, reason: PauseReason) {
        for (job in store.jobs.value) {
            var changed = false
            store.update(job.id, save = true) {
                changed = it.phase == VideoJobPhase.QUEUED
                if (changed) it.copy(phase = VideoJobPhase.PAUSED, error = message, pauseReason = reason, etaMs = null) else it
            }
            if (changed) log.w(job.id, "暫停：$message")
        }
    }

    override fun onDestroy() {
        if (!App.ready) {
            super.onDestroy()
            return
        }
        // 被系統或使用者停掉：取消進行中的工作（會被標成「已取消」，進度有存檔，可以繼續）
        worker?.cancel()
        worker = null
        for (job in store.jobs.value) {
            if (job.phase.running) markStopped(job.id, VideoJobPhase.CANCELLED, VideoSubtitleRunner.CANCELLED_MESSAGE)
        }
        VideoSubtitleBus._running.value = false
        releaseWakeLock()
        store.persist()
        App.release("影片、文件")
        super.onDestroy()
    }

    // ── 喚醒鎖 ──────────────────────────────────────────────────

    private fun acquireWakeLock() {
        val lock = wakeLock ?: run {
            val pm = getSystemService(PowerManager::class.java) ?: return
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jptranslator:video-subtitles").apply {
                // 不計次：重複 acquire 只是把期限往後延
                setReferenceCounted(false)
                wakeLock = this
            }
        }
        runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
    }

    // ── 通知 ────────────────────────────────────────────────────

    private fun currentJob(): VideoJob? {
        val jobs = store.jobs.value
        return jobs.firstOrNull { it.phase.running } ?: jobs.firstOrNull { it.phase == VideoJobPhase.QUEUED }
    }

    private fun updateProgressNotification() {
        val job = currentJob() ?: return
        val waiting = store.jobs.value.count { it.phase == VideoJobPhase.QUEUED && it.id != job.id }
        val key = "${job.id}|${job.phase}|${(job.progress * 100).toInt()}|${job.etaMs?.div(60_000)}|$waiting|${job.displayName}|${job.heat}|${job.translatedCues / 10}"
        if (key == shownKey) return
        shownKey = key
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildProgressNotification(job))
        }
    }

    /** 點通知打開 App，停在那一種工具的頁面（[kind] 不知道就是影片轉字幕）。 */
    private fun openAppIntent(requestCode: Int, kind: JobKind? = null): PendingIntent = PendingIntent.getActivity(
        this,
        requestCode,
        Intent(this, HomeActivity::class.java)
            .putExtra(HomeActivity.EXTRA_TAB, tabKey(kind ?: JobKind.VIDEO))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** 打開 App 並接著處理 [jobId]。 */
    private fun continueIntent(requestCode: Int, jobId: String): PendingIntent = PendingIntent.getActivity(
        this,
        requestCode,
        HomeActivity.continueVideo(Intent(this, HomeActivity::class.java), jobId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun pauseIntent(): PendingIntent = PendingIntent.getService(
        this, 3, Intent(this, VideoSubtitleService::class.java).setAction(ACTION_PAUSE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** 暫停後留一則通知，可以直接從那裡繼續。 */
    private fun notifyPaused(job: VideoJob) {
        val waiting = store.jobs.value.count { it.phase == VideoJobPhase.PAUSED } - 1
        // 用大模型的可能要先重新開啟 App（暫停時去用了相機、螢幕翻譯），只有從畫面上才做得到
        val resume = if (App.graph.mayNeedRestart(job)) continueIntent(4, job.id) else PendingIntent.getForegroundService(
            this, 4, Intent(this, VideoSubtitleService::class.java).setAction(ACTION_RESUME),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(OverlayPalette.PRIMARY)
            .setContentTitle("${kindNotice(job.kind)}已暫停：${job.displayName}")
            .setContentText(
                (if (job.pauseReason == PauseReason.BATTERY) "電量太低，充電後再繼續。" else "") +
                    "做到 ${(job.overallProgress * 100).toInt()}%，會從這裡接著做" + if (waiting > 0) "・還有 $waiting 個" else "",
            )
            .setProgress(100, (job.overallProgress * 100).toInt(), false)
            .setContentIntent(openAppIntent(5, job.kind))
            .addAction(0, "繼續", resume)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(PAUSED_NOTIFICATION_ID, notification) }
    }

    private fun cancelIntent(requestCode: Int, jobId: String?): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, VideoSubtitleService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_JOB_ID, jobId),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun buildProgressNotification(job: VideoJob?): Notification {
        val waiting = store.jobs.value.count { it.phase == VideoJobPhase.QUEUED && it.id != job?.id }
        val builder = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(OverlayPalette.PRIMARY)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent(0, job?.kind))
        if (job == null) {
            return builder.setContentTitle("背景處理").setContentText("準備中…").setProgress(0, 0, true).build()
        }
        val percent = (job.progress * 100).toInt()
        val text = buildString {
            val reading = job.phase == VideoJobPhase.RECOGNIZING && job.kind.imported
            append(if (reading) "讀取檔案" else job.phase.label)
            when (job.phase.takeIf { !reading }) {
                VideoJobPhase.RECOGNIZING -> {
                    if (job.durationMs > 0) append(" $percent%") else append("（已辨識 ${job.recognizedCount} 段）")
                    if (job.translatedCues > 0) append("・已翻 ${job.translatedCues} 句")
                }
                VideoJobPhase.TRANSLATING -> append(" ${job.translatedCues}／${job.totalCues} 句")
                else -> {}
            }
            job.etaMs?.let { append("・").append(formatRemaining(it)) }
            if (waiting > 0) append("・還有 $waiting 個在排隊")
            job.heat?.let { append("\n").append(it) }
        }
        val indeterminate = job.phase == VideoJobPhase.QUEUED || job.phase == VideoJobPhase.SAVING ||
            (job.phase == VideoJobPhase.RECOGNIZING && job.durationMs <= 0)
        builder
            .setContentTitle("${kindNotice(job.kind)}：${job.displayName}")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setProgress(100, percent, indeterminate)
            .addAction(0, "暫停", pauseIntent())
            .addAction(0, "取消", cancelIntent(1, job.id))
        if (waiting > 0) builder.addAction(0, "全部取消", cancelIntent(2, null))
        return builder.build()
    }

    /** 工作結束時另外發一則通知（使用者通常放著跑，做別的事去了）。 */
    private fun notifyFinished(job: VideoJob) {
        val (title, text) = when (job.phase) {
            VideoJobPhase.DONE -> {
                val where = job.outputs.firstNotNullOfOrNull { it.exportedPath } ?: "已存在 App 裡"
                val failed = if (job.failedCues > 0) "（${job.failedCues} 句翻譯失敗，以原文顯示）" else ""
                "${kindNotice(job.kind)}完成：${job.displayName}" to "$where$failed"
            }
            VideoJobPhase.FAILED -> "${kindNotice(job.kind)}失敗：${job.displayName}" to (job.error ?: "發生錯誤")
            else -> return // 使用者自己取消的不用通知
        }
        val stuck = job.phase == VideoJobPhase.FAILED && App.graph.needsRestart(job)
        val requestCode = finishedNotificationId(job.id)
        val notification = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(OverlayPalette.PRIMARY)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(if (stuck) continueIntent(requestCode, job.id) else openAppIntent(requestCode, job.kind))
            .apply { if (stuck) addAction(0, "重新開啟並接著翻", continueIntent(requestCode, job.id)) }
            .build()
        runCatching {
            getSystemService(NotificationManager::class.java).notify(finishedNotificationId(job.id), notification)
        }
    }

    companion object {
        private const val TAG = "VideoSubtitleService"
        const val ACTION_RUN = "tw.jptranslator.video.RUN"
        const val ACTION_CANCEL = "tw.jptranslator.video.CANCEL"
        const val ACTION_PAUSE = "tw.jptranslator.video.PAUSE"
        const val ACTION_RESUME = "tw.jptranslator.video.RESUME"
        const val EXTRA_JOB_ID = "jobId"

        /** 點通知時打開主畫面的哪個分頁（[HomeActivity.EXTRA_TAB]）；影片字幕的畫面放在別的分頁時改這裡。 */
        const val NOTIFICATION_TAB = "video"

        /** 通知要打開哪一頁（外殼照這個字把「更多」裡的那一頁推進去）。 */
        fun tabKey(kind: JobKind): String = when (kind) {
            JobKind.VIDEO -> NOTIFICATION_TAB
            JobKind.SUBTITLE -> "tool-subtitle"
            JobKind.RECORDING -> "tool-recording"
            JobKind.DOCUMENT -> "tool-document"
        }

        /** [tabKey] 反過來；不是工具的頁面是 null。 */
        fun kindOfTab(key: String?): JobKind? = JobKind.entries.firstOrNull { tabKey(it) == key }

        private const val CHANNEL_PROGRESS = "video_subtitles"
        private const val CHANNEL_DONE = "video_subtitles_done"
        private const val NOTIFICATION_ID = 2004
        private const val PAUSED_NOTIFICATION_ID = 2005
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60_000L
        private const val WAKE_LOCK_RENEW_SECONDS = 600

        /** 這麼久完全沒有進展就當作卡住了。辨識或翻譯一句再慢也只要幾十秒。 */
        private const val STALL_LIMIT_MS = 5 * 60_000L

        /** 挑完一句之後等這麼久沒有再挑，才重新匯出字幕檔。 */
        private const val EXPORT_DELAY_MS = 1500L
        private const val STALLED_MESSAGE = "超過 5 分鐘沒有進展，已經停下來（可能讀不到影片，或模型沒有回應）。按「重試」會從停下的地方再試"

        private const val BATTERY_CHECK_MS = 15_000L
        private const val BATTERY_SHOW_SECONDS = 10

        /** 電量低於這個百分比而且沒在充電，就先停下來。 */
        const val LOW_BATTERY_PERCENT = 15

        private val store get() = VideoSubtitleBus.store
        private val log get() = VideoSubtitleBus.log

        /** 電量太低、該停下來了：低於 [LOW_BATTERY_PERCENT]% 而且沒在充電（讀不到的當作不用停）。 */
        internal fun tooLow(level: Int?, charging: Boolean?): Boolean =
            level != null && level in 1 until LOW_BATTERY_PERCENT && charging == false

        /** 溫度等級從 [from] 變成 [to] 時記在紀錄裡的那一行；沒變是 null。 */
        internal fun heatLogText(from: HeatLevel, to: HeatState): String? {
            if (from == to.level) return null
            val temp = to.batteryC?.let { "（電池 ${"%.1f".format(it)}°C）" }.orEmpty()
            return when (to.level) {
                HeatLevel.COOL -> "溫度降下來了，恢復全速$temp"
                HeatLevel.WARM -> if (from > HeatLevel.WARM) "降溫了一些，稍微放慢$temp" else "有點熱，稍微放慢$temp"
                HeatLevel.HOT -> if (from == HeatLevel.STOP) "降溫了，用一半的速度繼續$temp" else "偏熱，翻一下停一下來降溫$temp"
                HeatLevel.STOP -> "太熱，暫停降溫$temp"
            }
        }

        private fun failQueued(store: VideoJobStore, log: VideoLog, message: String, error: Throwable? = null) {
            for (job in store.jobs.value) {
                var changed = false
                store.update(job.id, save = true) {
                    changed = it.phase == VideoJobPhase.QUEUED
                    if (changed) {
                        it.copy(
                            phase = VideoJobPhase.FAILED, error = message,
                            failure = VideoFailure(VideoJobPhase.QUEUED), finishedAt = System.currentTimeMillis(),
                        )
                    } else {
                        it
                    }
                }
                if (changed) log.e(job.id, "失敗：$message", error, user = message, where = "階段：還沒開始（排隊中）")
            }
        }

        /**
         * 加入一部影片（或音訊檔）到佇列，並啟動背景服務。要在 App 畫面開著時呼叫。
         *
         * @param uri 檔案選擇器給的 content Uri。請用 ACTION_OPEN_DOCUMENT（OpenDocument）選檔：
         *   這裡會保留長期讀取權限，App 被關掉後工作才有辦法繼續；其他來源的 Uri 只能在這次開著 App 時處理。
         * @return 工作 id
         */
        fun enqueue(context: Context, uri: Uri, options: VideoJobOptions = VideoJobOptions(), kind: JobKind = JobKind.VIDEO): String {
            val app = context.applicationContext
            runCatching {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val id = UUID.randomUUID().toString()
            store.add(
                VideoJob(
                    id = id,
                    uri = uri.toString(),
                    displayName = fallbackName(uri),
                    options = options,
                    createdAt = System.currentTimeMillis(),
                    kind = kind,
                ),
            )
            log.i(id, "加入：${options.sourceLang?.label ?: "自動判斷"}・${options.outputMode.name}" + (options.asrModelId?.let { "・語音模型 $it" } ?: ""))
            // 檔名和長度在背景查，查到就更新（排隊中的工作也看得到正確的名稱）
            App.graph.work("影片、文件") {
                SubtitleExporter(app).displayName(uri)?.let { name -> store.update(id) { it.copy(displayName = name) } }
                // 字幕檔、文件沒有聲音可以量長度
                if (kind.imported) return@work
                runCatching { VideoAudioDecoder.probe(app, uri, options.sourceLang) }.onSuccess { info ->
                    store.update(id, save = true) { if (it.durationMs == 0L) it.copy(durationMs = info.durationMs) else it }
                }
            }
            start(app)
            return id
        }

        /** 取消一個排隊中或處理中的工作。已經辨識、翻譯好的部分會保留，之後可以 [resume]。 */
        fun cancel(jobId: String) {
            var queued = false
            store.update(jobId, save = true) {
                queued = it.phase == VideoJobPhase.QUEUED
                if (queued) {
                    it.copy(phase = VideoJobPhase.CANCELLED, error = VideoSubtitleRunner.CANCELLED_MESSAGE, etaMs = null, finishedAt = System.currentTimeMillis())
                } else {
                    it
                }
            }
            if (queued) log.i(jobId, "已取消（還沒輪到）")
            // 正在跑的：取消它的協程，狀態由執行的那一邊改成「已取消」
            VideoSubtitleBus.activeWork[jobId]?.cancel()
        }

        /**
         * 暫停：正在處理的和排隊的都停下來，模型不再運算，其他翻譯功能可以用了。
         * 已經辨識、翻譯好的都有存檔，App 關掉也還在，之後 [resume] 從停下來的地方接著做。
         */
        fun pause() {
            for (job in store.jobs.value) {
                var changed = false
                store.update(job.id, save = true) {
                    changed = it.phase.active
                    if (changed) {
                        it.copy(phase = VideoJobPhase.PAUSED, error = null, etaMs = null, heat = null, pauseReason = PauseReason.USER)
                    } else {
                        it
                    }
                }
                if (changed) log.i(job.id, "暫停：使用者按的")
            }
            // 狀態先改好再取消：執行的那一邊收尾時看到不是處理中，就不會改成「已取消」
            for (work in VideoSubtitleBus.activeWork.values) work.cancel()
        }

        /**
         * 有工作要從乾淨的狀態開始（見 AppGraph.needsRestart）：把排隊的都先停成「已暫停」，重新開啟 App 後自動接著做。
         * 正在處理別的影片時不會打斷它。
         * @return true：App 等一下就會重新開啟，現在不要開始
         */
        private fun restartFirst(context: Context): Boolean {
            if (VideoSubtitleBus.running.value) return false
            // 只是供電模式換不過去的話不是非重開不可：從通知按「繼續」時 App 不在前面，重開不了，就照原本的模式翻
            val shown = ActivityManager.RunningAppProcessInfo().also { runCatching { ActivityManager.getMyMemoryState(it) } }
                .importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            val job = store.jobs.value.firstOrNull {
                it.phase == VideoJobPhase.QUEUED && (App.graph.needsRestart(it) || (shown && App.graph.npuPowerStuck(it)))
            } ?: return false
            // 重新開啟之後就讀不到的影片（沒有長期讀取權限）：只能就這樣試
            val readable = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
            if (store.jobs.value.any { it.phase == VideoJobPhase.QUEUED && it.uri !in readable }) return false
            restarting = true
            Toast.makeText(context, "先重新開啟 App，再接著處理影片", Toast.LENGTH_SHORT).show()
            App.graph.scope.launch(Dispatchers.Main) {
                if (ScreenTranslateBus.running.value) runCatching { ScreenTranslateService.stop(context) }
                if (SubtitleBus.running.value) runCatching { SubtitleService.stop(context) }
                // 同時選的其他影片這時也都加進清單了
                delay(500)
                withTimeoutOrNull(2_000) { while (ScreenTranslateBus.running.value || SubtitleBus.running.value) delay(50) }
                pause()
                withContext(Dispatchers.IO) { store.flush() }
                App.graph.restartApp(continueVideo = job.id)
                // 走到這裡代表沒有重新開啟成功：停在「已暫停」，可以再按一次
                restarting = false
            }
            return true
        }

        private fun requeuePaused() {
            for (job in store.jobs.value) {
                store.update(job.id, save = true) {
                    if (it.phase == VideoJobPhase.PAUSED) {
                        it.copy(phase = VideoJobPhase.QUEUED, error = null, finishedAt = null, pauseReason = null, failure = null)
                    } else {
                        it
                    }
                }
            }
        }

        /** 溫度狀況的說明（工作卡片和通知上）；沒什麼好說的時候是 null。 */
        internal fun heatText(state: HeatState, charging: Boolean): String? {
            val temp = state.batteryC?.let { "電池 ${"%.1f".format(it)}°C" }
            val action = when (state.level) {
                HeatLevel.COOL -> null
                HeatLevel.WARM -> "有點熱，稍微放慢"
                HeatLevel.HOT -> "偏熱，翻一下停一下來降溫"
                HeatLevel.STOP -> "太熱，先停下來降溫，會自動繼續"
            }
            val hint = if (charging && state.level >= HeatLevel.HOT) "（邊充電比較熱，可以先拔掉）" else ""
            return listOfNotNull(temp, action).joinToString("・").ifBlank { null }?.plus(hint)
        }

        /** 取消所有排隊中與處理中的工作。 */
        fun cancelAll() {
            for (job in store.jobs.value) if (job.phase.active) cancel(job.id)
        }

        /**
         * 接著做失敗、取消或被中斷的工作（從存檔的地方繼續，不會從頭來）。
         * 對「完成但有幾句翻譯失敗」的工作，會只重翻失敗的那幾句再重新存檔。
         * 也就是「重試」。要在 App 畫面開著時呼叫。
         * @param restarted App 剛為了這個工作重新開啟過：不要再重新開啟一次
         * @param withPaused 已暫停的其他工作也一起繼續（從通知來的、重新開啟 App 之後）
         * @return 有沒有排進佇列（[VideoJob.canResume] 為 false 的工作不會）
         */
        fun resume(context: Context, jobId: String, restarted: Boolean = false, withPaused: Boolean = false): Boolean {
            val wasPaused = store.get(jobId)?.phase == VideoJobPhase.PAUSED
            val was = store.get(jobId)?.phase
            val job = store.update(jobId, save = true) {
                if (it.canResume) {
                    it.copy(phase = VideoJobPhase.QUEUED, error = null, etaMs = null, finishedAt = null, pauseReason = null, failure = null)
                } else {
                    it
                }
            }
            if (job?.phase != VideoJobPhase.QUEUED) return false
            log.i(jobId, if (was == VideoJobPhase.DONE) "重翻失敗的句子" else "接著做（原本${was?.label ?: ""}）")
            runCatching { context.getSystemService(NotificationManager::class.java).cancel(finishedNotificationId(jobId)) }
            // 暫停時是全部一起停的，繼續也一起（NPU 卡住時排在後面的也停著）
            if (wasPaused || withPaused || App.graph.videoBlocked(job)) requeuePaused()
            start(context.applicationContext, restarted)
            return true
        }

        /**
         * 換一個翻譯模型重翻，語音不用重新辨識（見 [VideoJobStore.retranslate]）。工作要先停下來。
         * 全部重翻時，做好之前原本的字幕檔照樣可以用。要在 App 畫面開著時呼叫。
         */
        fun retranslate(
            context: Context,
            jobId: String,
            llmModelId: String?,
            llmDevice: LlmDevice?,
            all: Boolean,
            /** 做不到時要說的話怎麼顯示（畫面上用下方的訊息條）；沒給就用系統的浮動訊息 */
            say: ((String) -> Unit)? = null,
            /** 用雲端服務翻（這時 [llmModelId] 是 null） */
            cloud: Boolean = false,
        ) {
            val app = context.applicationContext
            val work = VideoSubtitleBus.activeWork[jobId]
            App.graph.work("影片、文件") {
                // 剛按暫停：等它真的停下來，免得還在寫舊的譯文
                work?.join()
                val ok = runCatching { store.retranslate(jobId, llmModelId, llmDevice, all, cloud) }
                    .onFailure { Log.w(TAG, "不能重翻", it) }.getOrNull() != null
                if (ok) log.i(jobId, "換模型重翻：${llmModelId ?: if (cloud) "雲端" else "照設定"}${llmDevice?.let { "・$it" }.orEmpty()}・" + if (all) "全部重翻" else "只翻剩下的")
                withContext(Dispatchers.Main) {
                    if (ok) start(app) else tell(app, say, "現在不能換模型，請先暫停再試")
                }
            }
        }

        /** 換回以前翻的那一份；整部翻完的馬上重新存成字幕檔，沒翻完的停在「已暫停」。 */
        fun useVersion(context: Context, jobId: String, versionId: Int, say: ((String) -> Unit)? = null) {
            val app = context.applicationContext
            val work = VideoSubtitleBus.activeWork[jobId]
            App.graph.work("影片、文件") {
                work?.join()
                val job = runCatching { store.useVersion(jobId, versionId) }.onFailure { Log.w(TAG, "不能換回", it) }.getOrNull()
                if (job != null) log.i(jobId, "換成另一份譯文：${job.translatorName}")
                if (job?.phase == VideoJobPhase.DONE) runCatching { reexport(app, jobId) }.onFailure { Log.w(TAG, "重新匯出失敗", it) }
                withContext(Dispatchers.Main) {
                    val message = when (job?.phase) {
                        null -> "現在不能換，請先暫停再試"
                        VideoJobPhase.DONE -> "已換成「${job.translatorName}」這一份，字幕檔也更新了"
                        else -> "已換成「${job.translatorName}」這一份，還沒翻完，按「繼續」接著翻"
                    }
                    tell(app, say, message)
                }
            }
        }

        /** 等著重新匯出字幕檔的工作（連續挑好幾句時只在最後匯出一次）。 */
        private val pendingExport = ConcurrentHashMap<String, Job>()

        /**
         * 這幾句改用別份的譯文（[picks]：字幕序號 → 哪一份），見 [VideoJobStore.pick]。工作要先停下來。
         * 完成的工作，停手一下之後字幕檔會跟著更新。第一次挑的時候，原本那一份會另外留著。
         */
        fun pick(context: Context, jobId: String, picks: Map<Int, Int>, say: ((String) -> Unit)? = null) {
            val app = context.applicationContext
            val work = VideoSubtitleBus.activeWork[jobId]
            App.graph.work("影片、文件") {
                work?.join()
                val before = store.get(jobId)
                val result = runCatching { store.pick(jobId, picks) }.onFailure { Log.w(TAG, "不能挑", it) }.getOrNull()
                val message = when {
                    result == null -> "現在不能換，請先暫停再試"
                    result.second == 0 -> "那一份沒有翻好這${if (picks.size > 1) "幾" else "一"}句，沒有換"
                    before?.mixBase == null -> "開始自己挑了。原本的「${result.first.mixBase}」另外留了一份，隨時可以換回去"
                    picks.size > 1 -> "換了 ${result.second} 句" + if (result.second < picks.size) "，另外 ${picks.size - result.second} 句那一份沒有翻好" else ""
                    else -> null
                }
                if (result != null && result.second > 0) {
                    log.i(jobId, "自己挑：${result.second} 句改用別份的譯文")
                    if (result.first.phase == VideoJobPhase.DONE) exportSoon(app, jobId)
                }
                if (message != null) withContext(Dispatchers.Main) { tell(app, say, message) }
            }
        }

        private fun exportSoon(app: Context, jobId: String) {
            pendingExport.remove(jobId)?.cancel()
            pendingExport[jobId] = App.graph.work("影片、文件") {
                delay(EXPORT_DELAY_MS)
                runCatching { reexport(app, jobId) }.onFailure { Log.w(TAG, "重新匯出失敗", it) }
            }
        }

        /**
         * 這幾句（字幕序號）另外請別的模型重翻，其他句子不動（見 [VideoJobStore.redo]）。工作要先停下來。要在 App 畫面開著時呼叫。
         * [cloud]：用雲端服務翻（這時 [llmModelId] 是 null）。
         */
        fun redo(
            context: Context,
            jobId: String,
            indices: Set<Int>,
            llmModelId: String?,
            llmDevice: LlmDevice?,
            cloud: Boolean = false,
            say: ((String) -> Unit)? = null,
        ) {
            val app = context.applicationContext
            val work = VideoSubtitleBus.activeWork[jobId]
            App.graph.work("影片、文件") {
                work?.join()
                pendingExport.remove(jobId)?.cancel()
                val ok = runCatching { store.redo(jobId, indices, llmModelId, llmDevice, cloud) }
                    .onFailure { Log.w(TAG, "不能重翻", it) }.getOrNull() != null
                if (ok) log.i(jobId, "請別的模型重翻 ${indices.size} 句：${llmModelId ?: if (cloud) "雲端" else "照設定"}${llmDevice?.let { "・$it" }.orEmpty()}")
                withContext(Dispatchers.Main) {
                    if (ok) start(app) else tell(app, say, "現在不能重翻，請先暫停再試")
                }
            }
        }

        /** [say] 有給就交給畫面顯示，沒有就用系統的浮動訊息。 */
        private fun tell(context: Context, say: ((String) -> Unit)?, message: String) {
            if (say != null) say(message) else Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }

        /**
         * 把工作從清單拿掉，並刪除它在 App 私有空間的檔案（中斷點、字幕檔）。處理中的會先取消。
         * 已經匯出到影片旁邊或下載資料夾的字幕檔是使用者的檔案，不會刪。
         */
        fun remove(context: Context, jobId: String) {
            val app = context.applicationContext
            val job = store.get(jobId) ?: return
            val work = VideoSubtitleBus.activeWork[jobId]
            cancel(jobId)
            App.graph.work("影片、文件") {
                // 等它真的停下來再刪，免得刪完又被寫回來
                work?.join()
                store.remove(jobId)
                runCatching {
                    val nm = app.getSystemService(NotificationManager::class.java)
                    nm.cancel(finishedNotificationId(jobId))
                    if (store.jobs.value.none { it.phase == VideoJobPhase.PAUSED }) nm.cancel(PAUSED_NOTIFICATION_ID)
                }
                // 沒有其他工作用到這個檔案了：歸還長期讀取權限
                if (store.jobs.value.none { it.uri == job.uri }) {
                    runCatching {
                        app.contentResolver.releasePersistableUriPermission(Uri.parse(job.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
            }
        }

        /**
         * 用已完成工作的結果重新產生並匯出字幕檔，不用重新辨識、翻譯（例如檔案被刪掉了，或想換輸出方式）。
         * @param mode 換一種輸出方式；null = 維持原本的
         * @return 更新後的工作（[VideoJob.outputs] 是新的存檔位置）；工作還沒完成時回傳 null
         */
        suspend fun reexport(context: Context, jobId: String, mode: SrtMode? = null, docTarget: String? = null): VideoJob? =
            VideoSubtitleRunner(context.applicationContext, store, App.graph).reexport(jobId, mode, docTarget)

        /** 另外多存一個檔（見 [VideoSubtitleRunner.exportExtra]）。 */
        suspend fun exportExtra(context: Context, jobId: String, mode: SrtMode, docTarget: String? = null, srt: Boolean = false): List<SavedSubtitle>? =
            VideoSubtitleRunner(context.applicationContext, store, App.graph).exportExtra(jobId, mode, docTarget, srt)

        /**
         * 把字幕檔另存到使用者選的位置（ACTION_CREATE_DOCUMENT 回傳的 Uri，建議檔名用 [SavedSubtitle.fileName]）。
         * 想把字幕放在任何資料夾（例如 DCIM 裡的影片旁邊）時，這是一定可行的做法。
         * @param fileName 要存哪一個（[SavedSubtitle.fileName]）
         */
        suspend fun saveCopyTo(context: Context, jobId: String, destination: Uri, fileName: String): Boolean =
            VideoSubtitleRunner(context.applicationContext, store, App.graph).saveCopyTo(jobId, destination, fileName)

        /** 照選的組合匯出字幕檔，見 [VideoSubtitleRunner.export]。 */
        suspend fun export(context: Context, jobId: String, layout: SubtitleLayout, replace: Boolean): List<SavedSubtitle>? =
            VideoSubtitleRunner(context.applicationContext, store, App.graph).export(jobId, layout, replace)

        suspend fun deleteExport(context: Context, jobId: String, fileName: String) =
            VideoSubtitleRunner(context.applicationContext, store, App.graph).deleteExport(jobId, fileName)

        /**
         * 分享字幕檔的 Intent（已包成選擇器）；工作沒有字幕檔時回傳 null。
         * @param fileName 只分享這一個；null = 影片旁邊的那一份（可能是兩個檔），不含另外多存的
         */
        fun shareIntent(context: Context, jobId: String, fileName: String? = null): Intent? {
            val outputs = store.get(jobId)?.outputs.orEmpty().filter { if (fileName == null) !it.extra else it.fileName == fileName }
            val uris = outputs.mapNotNull { privateUri(context, it) }
            if (uris.isEmpty()) return null
            val send = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            send.type = outputs.map { JobImport.mime(it.fileName) }.distinct().singleOrNull() ?: "*/*"
            send.clipData = clipOf(context, uris)
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            return Intent.createChooser(send, "分享").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        /**
         * 用其他 App 打開字幕檔看內容的 Intent（已包成選擇器）；沒有字幕檔時回傳 null。
         * 用純文字的類型開啟，一般的文字檢視、編輯 App 都能開。
         * @param kind 兩個檔的模式下要開哪一個；null = 第一個（中文）
         */
        fun openIntent(context: Context, jobId: String, kind: SubtitleKind? = null): Intent? {
            val output = store.get(jobId)?.outputs?.firstOrNull { kind == null || it.kind == kind } ?: return null
            val uri = privateUri(context, output) ?: output.exportedUri?.let(Uri::parse) ?: return null
            val view = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "text/plain")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            view.clipData = clipOf(context, listOf(uri))
            return Intent.createChooser(view, "開啟字幕檔").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        /**
         * 用播放器打開原本的影片的 Intent。字幕存在影片旁邊（[SavedSubtitle.nextToVideo]）時，
         * 多數播放器會自動載入同名的字幕。
         */
        fun openVideoIntent(context: Context, jobId: String): Intent? {
            val job = store.get(jobId) ?: return null
            val uri = Uri.parse(job.uri)
            val type = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: "video/*"
            return Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, type)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        /** 通知標題的開頭。 */
        internal fun kindNotice(kind: JobKind): String = when (kind) {
            JobKind.VIDEO -> "影片字幕"
            JobKind.SUBTITLE -> "字幕檔翻譯"
            JobKind.RECORDING -> "逐字稿"
            JobKind.DOCUMENT -> "文件翻譯"
        }

        /** 用其他 App 打開做好的那個檔（翻好的文件、逐字稿）；還沒有是 null。 */
        fun openOutputIntent(context: Context, jobId: String): Intent? {
            val output = store.get(jobId)?.outputs?.firstOrNull { !it.extra } ?: return null
            val uri = privateUri(context, output) ?: return null
            val view = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, JobImport.mime(output.fileName))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            view.clipData = clipOf(context, listOf(uri))
            return Intent.createChooser(view, "打開").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        /** 可以給這個語言用的已下載語音模型（給「這個工作要用哪個模型」的選單；null = 自動判斷中日文）。 */
        fun asrModelChoices(lang: Lang?): List<ModelSpec> =
            App.graph.models.installedModels(ModelKind.ASR).filter { VideoSubtitleRunner.supportsLanguage(it, lang) }

        @Volatile
        private var restarting = false

        private fun start(context: Context, restarted: Boolean = false) {
            if (restarting || (!restarted && restartFirst(context))) return
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, VideoSubtitleService::class.java).setAction(ACTION_RUN),
                )
            } catch (e: Exception) {
                // App 不在前景時系統不允許啟動前景服務；服務如果本來就在跑，新工作還是會被處理
                Log.w(TAG, "無法啟動字幕服務：${e.message}")
                if (!VideoSubtitleBus.running.value) failQueued(store, log, "無法啟動背景服務，請打開 App 再按「重試」", e)
            }
        }

        /** 還沒查到檔名之前先顯示的名稱。 */
        private fun fallbackName(uri: Uri): String {
            val last = uri.lastPathSegment.orEmpty().substringAfterLast('/').substringAfterLast(':')
            return if (last.contains('.') && last.length <= 200) last else "影片"
        }

        private fun privateUri(context: Context, output: SavedSubtitle): Uri? {
            val file = File(output.privatePath)
            if (!file.isFile) return null
            // authority 和 AndroidManifest.xml 裡 SubtitleFileProvider 的一致
            return runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.subtitles", file, output.fileName)
            }.getOrNull()
        }

        private fun clipOf(context: Context, uris: List<Uri>): ClipData {
            val clip = ClipData.newUri(context.contentResolver, "字幕", uris[0])
            for (uri in uris.drop(1)) clip.addItem(ClipData.Item(uri))
            return clip
        }

        private fun finishedNotificationId(jobId: String): Int = 3000 + (jobId.hashCode() and 0xFFFF)

        private fun formatRemaining(ms: Long): String {
            val minutes = (ms + 59_999) / 60_000
            return when {
                minutes >= 60 -> "剩下約 ${minutes / 60} 小時 ${minutes % 60} 分"
                else -> "剩下約 $minutes 分鐘"
            }
        }

        private fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_PROGRESS, "影片字幕：處理進度", NotificationManager.IMPORTANCE_LOW),
                )
            }
            if (nm.getNotificationChannel(CHANNEL_DONE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_DONE, "影片字幕：完成通知", NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
        }
    }
}
