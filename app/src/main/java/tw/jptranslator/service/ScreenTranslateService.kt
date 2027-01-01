package tw.jptranslator.service

import android.app.Notification
import tw.jptranslator.core.MemoryMode
import tw.jptranslator.core.AppLog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.util.Log
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tw.jptranslator.models.UseCase
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.Heat
import tw.jptranslator.core.HeatLimits
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.translate.SoundWords
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.ScreenLive
import tw.jptranslator.engine.vision.ScreenLiveTracker
import tw.jptranslator.engine.vision.ScreenSettle
import tw.jptranslator.engine.vision.ScreenTapSession
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.SoundNotes
import tw.jptranslator.engine.vision.InkSampler
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.ui.HomeActivity

/** 螢幕翻譯服務的狀態，給 App 內的「螢幕」分頁顯示。 */
object ScreenTranslateBus {
    internal val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    internal val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    /** 螢幕上文字的語言（相機、螢幕頁右上角的「日 → 中」），服務執行中也可以改。 */
    val source = MutableStateFlow(Lang.JA)

    /** 最近一次各階段花的時間，用來判斷慢在哪裡。 */
    data class Timing(
        /** 看一次畫面（擷取、比對）花的毫秒。 */
        val lookMs: Long = 0,
        /** 文字辨識花的毫秒，以及辨識到幾塊要翻的文字。 */
        val ocrMs: Long = 0,
        val blocks: Int = 0,
        /** 最近一輪翻譯：幾塊、第一塊幾毫秒、全部幾毫秒。 */
        val translated: Int = 0,
        val firstMs: Long = 0,
        val totalMs: Long = 0,
        // ── 以下是專業模式找問題用的（設計規格 S14）──
        /** 文字辨識用哪一套引擎、在哪裡算（「PP-OCRv6 漫畫版・CPU」）；找字、讀字各花的毫秒（引擎沒有分開算就是 0）。 */
        val ocrEngine: String = "",
        val detMs: Long = 0,
        val recMs: Long = 0,
        /** 最近一次把譯文疊到螢幕上花的毫秒（排版，加上等它真的畫出來）。 */
        val drawMs: Long = 0,
        /**
         * 最近一輪是誰翻的：模型（雲端是服務和模型）、在哪裡算（CPU／NPU；雲端和跨次的紀錄是 null）、
         * 本來要用 NPU 卻在 CPU 上算的原因（沒有退回就是 null）。
         */
        val model: String = "",
        val device: String? = null,
        val fellBack: String? = null,
        /** 這次開始以來翻了幾輪。 */
        val rounds: Int = 0,
        /** 新翻、拿這一次的紀錄、拿跨次的紀錄各幾句：最近一輪（[round]）和這次開始以來（[total]）。 */
        val round: TranslationMemory.Counts = TranslationMemory.Counts(),
        val total: TranslationMemory.Counts = TranslationMemory.Counts(),
    )

    internal val _timing = MutableStateFlow(Timing())
    val timing: StateFlow<Timing> = _timing.asStateFlow()
}

/**
 * 螢幕畫面翻譯：擷取手機螢幕 → 文字辨識 → 翻譯 → 把譯文畫在其他 App 上面。
 * 譯文用原文的底色和字色直接蓋在原文上（像系統「畫圈搜尋」的翻譯）。
 *
 * 翻譯方式（設定裡的 [ScreenMode]，執行中從浮動按鈕的選單切換）：
 * - 即時翻譯：畫面一停下來就辨識一次、馬上翻，把譯文貼在原文的位置；底下的字變了就拿掉重來。
 *   畫面有沒有停下來由 [ScreenSettle] 判斷（狀態列的時間、網速不算）。
 * - 點一下翻譯：點浮動按鈕時辨識當下的畫面，翻好一句貼一句；畫面一動（捲動、換頁）就全部清掉（[ScreenTapSession]）。
 * - 按住翻譯：按住浮動按鈕時暫停在當下的畫面並翻譯，放開就回到原本的畫面。
 * - 點一下＋按住：兩種都可以用。
 */
class ScreenTranslateService : LifecycleService() {

    private val g get() = App.graph
    private val mainHandler = Handler(Looper.getMainLooper())

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null

    /** 螢幕擷取是被系統停掉的（不是使用者按停止）。 */
    private var stoppedBySystem = false
    private var capture: ScreenCapture? = null
    private var windowContext: Context? = null
    private var bubble: ScreenBubble? = null

    /** 專業模式的「顯示除錯資訊」：貼在螢幕最上緣的一行（打開了才會加到螢幕上）。 */
    private var debugBar: ScreenDebugBar? = null
    private var liveWindow: ScreenOverlayWindow? = null
    private var frozenWindow: ScreenOverlayWindow? = null
    private var translator: BlockTranslator? = null

    private var mode = ScreenMode.LIVE

    // ── 即時翻譯（live 只在 worker 這條執行緒上讀寫）──
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private val live = ScreenLive(scale = THUMB_FACTOR)
    private val tracker = live.tracker
    private val settle = live.settle

    /** 浮動按鈕上的進度（任何執行緒都可以改，主執行緒負責畫）。 */
    private val progress = MutableStateFlow(BubbleProgress())

    /** 即時翻譯這一輪要翻幾句（算進度用，只在 worker 上讀寫）。 */
    private var roundTotal = 0
    private var lastPending = 0

    /** 有新的譯文回來（提早醒來貼上去）；螢幕有新的畫面（靜止時有東西動了）。 */
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val newFrame = Channel<Unit>(Channel.CONFLATED)

    /** 狀態列的範圍（要用時才問系統，最多每秒問一次；即時翻譯在 worker、按住翻譯在主執行緒）。 */
    @Volatile
    private var statusBar: Box? = null

    @Volatile
    private var statusBarAt = 0L
    private var liveJob: Job? = null
    private var paused = false

    /** 上次更動螢幕上譯文的時間：要等它真的畫出來，下一張擷取到的畫面才會和我們的紀錄一致。 */
    @Volatile
    private var lastMutationAt = 0L

    // ── 點一下翻譯（tapSession 只在 worker 上讀寫；tapJob 在主執行緒）──
    private val tapSession = ScreenTapSession(scale = THUMB_FACTOR)
    private var tapJob: Job? = null

    /** 點一下＋按住：手指一碰到按鈕就收掉了上一次的譯文，這次放開不要又馬上翻一次。 */
    private var tapClearedByPress = false

    // ── 按住翻譯（都在主執行緒）──
    private var holdJob: Job? = null
    private var holdTimeout: Job? = null
    private var frozenBitmap: Bitmap? = null
    private var holdBlocks: List<ScreenText>? = null
    private var bubbleDown = false
    private var lastFrozenTouchAt = 0L

    // ── 手機變熱（主執行緒改，worker 也會讀 heat）──
    @Volatile
    private var heat = Heat.NORMAL

    /** 即時翻譯是因為太熱才暫停的：降溫後自動繼續。 */
    private var pausedByHeat = false

    /** 這次已經提醒過哪一級（降回不熱、過一陣子之後才會再提醒）。 */
    private var remindedHeat = Heat.NORMAL
    private val forgetReminder = Runnable { remindedHeat = Heat.NORMAL }

    @Volatile
    private var lastError: String? = null

    /** 最近一次看到直排的字是什麼時候：漫畫翻到只有狀聲詞的一頁，還是漫畫。 */
    @Volatile
    private var verticalAt = Long.MIN_VALUE / 2

    /** 現在的畫面是漫畫。 */
    private val comic: Boolean get() = SystemClock.elapsedRealtime() - verticalAt < COMIC_MS
    private var lastErrorToastAt = 0L

    // ── 找問題用的資訊（專業模式才顯示；紀錄檔照樣記）──

    /** 這一輪是誰翻的：優先記剛翻出來的那一句（從紀錄拿的不一定有運算位置）。一輪結束時寫進 [ScreenTranslateBus.Timing]。 */
    @Volatile
    private var roundInfo: TranslationInfo? = null

    /** 上一輪結束時，這次開始以來新翻、拿紀錄各幾句（相減就是這一輪的）。 */
    private var countsBefore = TranslationMemory.Counts()

    /** 上次把辨識失敗記進紀錄檔的時間：即時翻譯每一輪都會再試，同一個原因不要洗版。 */
    @Volatile
    private var lastOcrErrorLogAt = 0L

    /** 看畫面、辨識失敗時留在螢幕頁上的那一句；下一次成功就收掉。 */
    @Volatile
    private var lookError: String? = null

    private val maskPaint = Paint().apply { color = Color.rgb(128, 128, 128) }

    override fun onCreate() {
        super.onCreate()
        App.graph.leave.holds.begin("螢幕翻譯")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (capture != null) return START_NOT_STICKY

        ScreenTranslateBus._status.value = ""
        // 上一次留下來的速度、句數不算在這一次裡
        ScreenTranslateBus._timing.value = ScreenTranslateBus.Timing()
        countsBefore = TranslationMemory.Counts()
        roundInfo = null
        ensureChannel(this)
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } catch (e: Exception) {
            return fail("無法啟動螢幕翻譯：${e.message}", e)
        }
        // 影片轉字幕處理中：其他功能先停用
        (VideoSubtitleBus.busyMessage() ?: App.graph.npuCheck.busyMessage())?.let { return fail(it) }
        if (!AndroidSettings.canDrawOverlays(this)) {
            return fail("需要先開啟「顯示在其他 App 上層」權限，才能把譯文顯示在螢幕上")
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = data?.let { runCatching { mpm.getMediaProjection(resultCode, it) }.getOrNull() }
            ?: return fail("沒有取得螢幕擷取授權")
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                // 鎖定螢幕、或開始了另一個螢幕擷取時，系統會把我們的擷取停掉
                stoppedBySystem = true
                AppLog.w("螢幕", "系統結束了螢幕擷取（鎖定螢幕、或開始了其他螢幕擷取）")
                ScreenTranslateBus._status.value =
                    "螢幕翻譯已停止：系統結束了螢幕擷取（鎖定螢幕、或開始其他螢幕擷取時會這樣）。需要時請再開始一次。"
                stopSelf()
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                // 視窗的大小可能晚一點才更新，稍後再檢查一次
                reconfigure()
                mainHandler.postDelayed(::reconfigure, 500)
            }
        }
        p.registerCallback(callback, mainHandler)
        projectionCallback = callback
        projection = p

        // 服務本身不是畫面元件，拿到的螢幕大小不一定會跟著旋轉更新；用專門給浮動視窗用的 Context
        val wc = runCatching {
            val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            createWindowContext(display, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        }.getOrDefault(this)
        windowContext = wc

        val cap = ScreenCapture(p)
        cap.onNewFrame = { newFrame.trySend(Unit) }
        try {
            val size = screenSize()
            cap.start(size.width(), size.height(), wc.resources.configuration.densityDpi)
        } catch (e: Exception) {
            cap.close()
            return fail("無法擷取螢幕畫面：${e.message}", e)
        }
        capture = cap

        val tr = BlockTranslator(
            lifecycleScope,
            source = ScreenTranslateBus.source.value,
            parallel = {
                val p = g.translator.blockParallel(UseCase.SCREEN, ScreenTranslateBus.source.value)
                // 手機變熱：同時少翻幾句
                if (heat != Heat.NORMAL) minOf(p, HOT_PARALLEL) else p
            },
            onError = { msg ->
                lastError = msg
                ScreenTranslateBus._status.value = msg
                showLiveError(msg)
            },
            forget = { g.settings.current.memoryMode == MemoryMode.OFF },
        ) { text, from ->
            // 翻譯失敗的完整原因 TranslationService 已經記進紀錄檔了（畫面上顯示的就是同一句話），這裡不用再記一次
            val t = g.translator.translate(text, from, from.other, purpose = Purpose.SCREEN, useCase = UseCase.SCREEN, comic = comic)
            // 這一句是誰翻的、在哪裡算、新翻還是拿紀錄
            translator?.note(text, t.info)
            t.info?.let { info -> if (!info.origin.remembered || roundInfo == null) roundInfo = info }
            t.text
        }
        translator = tr

        liveWindow = ScreenOverlayWindow(wc, passThrough = true)
        frozenWindow = ScreenOverlayWindow(wc, passThrough = false) { onFrozenTouched() }
        val b = ScreenBubble(
            wc,
            onPress = ::onBubblePressed,
            onHoldStart = { bubbleDown = true; startHold() },
            onHoldEnd = { bubbleDown = false; endHold() },
            onTap = ::onBubbleTapped,
            // 設定一改，下面觀察 screenMode 的地方就會套用新的方式
            onModeChosen = { m -> g.settings.update { it.copy(screenMode = m) } },
            onClose = { stopSelf() },
            onDebugToggle = { g.settings.update { it.copy(screenDebugLine = !it.screenDebugLine) } },
        )
        b.setStyle(BubbleStyle.from(g.settings.current))
        if (!b.show()) {
            // 拖曳提示的那層可能已經加上去了
            b.remove()
            return fail("無法顯示浮動按鈕，請確認已開啟「顯示在其他 App 上層」權限")
        }
        bubble = b

        ScreenTranslateBus._running.value = true
        // 「記住翻過的句子」：螢幕翻譯的這一次使用從按開始到按停止
        g.memory.begin(UseCase.SCREEN)
        sessionOpen = true
        AppLog.i("螢幕", "開始・${g.settings.current.screenMode.label}・${ScreenTranslateBus.source.value.label} → ${ScreenTranslateBus.source.value.other.label}・紀錄：${g.settings.current.memoryMode.label}")
        g.prepare(UseCase.SCREEN)
        lifecycleScope.launch { progress.collect { bubble?.setProgress(it) } }
        showBubbleHint()

        lifecycleScope.launch {
            g.settings.state.map { it.screenMode }.distinctUntilChanged().collect { applyMode(it) }
        }
        // 手機變熱：即時翻譯放慢、很熱就先暫停，並提醒可以結束
        lifecycleScope.launch { g.thermal.heat.collect { onHeat(it) } }
        // 很熱時自己按了繼續、結果燙到上限：一定要停
        lifecycleScope.launch { g.thermal.over.collect { if (it) onHeat(Heat.HOT) } }
        // 名詞表改了：螢幕上的譯文都用新的名詞表重翻
        lifecycleScope.launch {
            g.glossary.version.drop(1).collect {
                tr.reset()
                endHold()
                stopTap()
                restartLive()
            }
        }
        // 浮動按鈕的大小、靠邊的方式、底座：設定一改就套用
        lifecycleScope.launch {
            g.settings.state.map { BubbleStyle.from(it) }.distinctUntilChanged().collect { bubble?.setStyle(it) }
        }
        // 專業模式：選單多一項「顯示除錯資訊」，打開了就在螢幕最上緣多一行。簡易模式（或關掉除錯資訊）兩個都沒有
        debugBar = ScreenDebugBar(wc)
        lifecycleScope.launch {
            g.settings.state.map { if (it.showDebug) it.screenDebugLine else null }.distinctUntilChanged().collect { on ->
                bubble?.setDebug(on)
                if (on == true) {
                    debugBar?.setText(ScreenDebug.line(ScreenTranslateBus.timing.value))
                    debugBar?.show()
                } else {
                    debugBar?.hide()
                }
            }
        }
        lifecycleScope.launch { ScreenTranslateBus.timing.collect { debugBar?.setText(ScreenDebug.line(it)) } }
        // PP-OCR 出了問題、改用內建的：說一聲（不然只有設定頁看得到）
        lifecycleScope.launch {
            g.ocr.paddleError.collect { reason ->
                if (reason != null) Toast.makeText(this@ScreenTranslateService, "螢幕翻譯：PP-OCR 這次不能用，改用內建的 ML Kit（$reason）", Toast.LENGTH_LONG).show()
            }
        }
        lifecycleScope.launch {
            ScreenTranslateBus.source.collect { lang ->
                if (lang != tr.source) {
                    tr.setSource(lang)
                    endHold()
                    stopTap()
                    restartLive()
                }
            }
        }
        lifecycleScope.launch {
            tr.translations.collect {
                wake.trySend(Unit)
                // 又翻得出來了：把之前的錯誤訊息收掉
                if (lastError != null && it.isNotEmpty()) {
                    lastError = null
                    updateStatus()
                }
                if (frozenBitmap != null) renderHold()
            }
        }
        lifecycleScope.launch {
            tr.lastRound.collect { r ->
                if (r != null) {
                    // 這一輪新翻、拿紀錄各幾句：這次開始以來的數字減掉上一輪結束時的
                    val total = g.memory.counts(UseCase.SCREEN)
                    val before = countsBefore
                    countsBefore = total
                    val round = TranslationMemory.Counts(
                        (total.fresh - before.fresh).coerceAtLeast(0),
                        (total.session - before.session).coerceAtLeast(0),
                        (total.kept - before.kept).coerceAtLeast(0),
                    )
                    val info = roundInfo
                    roundInfo = null
                    val t = ScreenTranslateBus._timing.updateAndGet {
                        it.copy(
                            translated = r.count, firstMs = r.firstMs, totalMs = r.totalMs,
                            model = info?.model ?: it.model,
                            device = if (info != null) info.device else it.device,
                            fellBack = if (info != null) info.fellBack else it.fellBack,
                            rounds = it.rounds + 1, round = round, total = total,
                        )
                    }
                    // 每一輪記一行（沒有原文和譯文）：之後覺得慢，回頭看得出慢在哪一步
                    AppLog.i("螢幕", ScreenDebug.roundLog(mode, t))
                }
            }
        }
        return START_NOT_STICKY
    }

    /** 前幾次開始時說一下浮動按鈕怎麼用（換方式、結束都收在選單裡）。 */
    private fun showBubbleHint() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val shown = prefs.getInt(KEY_BUBBLE_HINTS_V2, 0)
        if (shown >= BUBBLE_HINTS) return
        prefs.edit().putInt(KEY_BUBBLE_HINTS_V2, shown + 1).apply()
        // 這時還沒套用設定裡的翻譯方式，直接看設定
        val open = if (g.settings.current.screenMode.holds) "把「譯」從邊上往內拉出來再放開" else "長按「譯」、或從邊上往內拉出來再放開"
        Toast.makeText(this, "浮動按鈕：${open}，叫出選單換翻譯方式或結束", Toast.LENGTH_LONG).show()
    }

    /** 即時翻譯、點一下翻譯時畫面上沒有地方顯示錯誤，用系統的短訊息提示（不要一直跳）。 */
    private fun showLiveError(message: String) {
        // 按住翻譯的錯誤會顯示在暫停的畫面上
        if (frozenBitmap != null || paused || mode == ScreenMode.HOLD) return
        val now = SystemClock.uptimeMillis()
        if (now - lastErrorToastAt < ERROR_TOAST_GAP_MS) return
        lastErrorToastAt = now
        Toast.makeText(this, "螢幕翻譯：$message", Toast.LENGTH_SHORT).show()
    }

    /** 開始失敗：原因留在螢幕頁上；使用者這時可能已經回到別的 App，所以也跳一則短訊息。 */
    private fun fail(message: String, error: Throwable? = null): Int {
        // 螢幕頁會顯示同一句話；專業模式可以從那裡展開看完整原因
        AppLog.e("螢幕", "沒有開始：$message", error, user = message, where = "階段：啟動螢幕翻譯")
        ScreenTranslateBus._status.value = message
        Toast.makeText(this, "螢幕翻譯：$message", Toast.LENGTH_LONG).show()
        stopSelf()
        return START_NOT_STICKY
    }

    private fun screenSize(): Rect =
        (windowContext ?: this).getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    // ── 模式切換 ───────────────────────────────────────────────

    private fun applyMode(m: ScreenMode) {
        mode = m
        bubbleDown = false
        endHold()
        stopTap()
        paused = false
        pausedByHeat = false
        bubble?.setMode(m)
        bubble?.setPaused(false)
        if (m == ScreenMode.LIVE) startLive() else stopLive()
        updateStatus()
        // 換成即時翻譯時手機正熱：照樣先暫停
        if (heat == Heat.HOT) onHeat(heat)
    }

    /** 手機的溫度狀態變了。 */
    private fun onHeat(h: Heat) {
        heat = h
        if (h == Heat.HOT && mode == ScreenMode.LIVE && !paused) {
            // 很熱：即時翻譯先暫停（點一下浮動按鈕可以馬上繼續）
            paused = true
            pausedByHeat = true
            bubble?.setPaused(true)
            stopLive()
            updateStatus()
        } else if (h != Heat.HOT && pausedByHeat) {
            // 降溫了：自動繼續
            pausedByHeat = false
            if (mode == ScreenMode.LIVE && paused) {
                paused = false
                bubble?.setPaused(false)
                startLive()
                updateStatus()
            }
        }
        // 降回不熱、過一陣子之後再變熱，才再提醒一次（不要忽冷忽熱就一直跳）
        mainHandler.removeCallbacks(forgetReminder)
        if (h == Heat.NORMAL) {
            mainHandler.postDelayed(forgetReminder, REMIND_AGAIN_MS)
            return
        }
        if (!g.settings.current.heatReminder || h <= remindedHeat) return
        remindedHeat = h
        val live = mode == ScreenMode.LIVE
        val title: String
        val body: String
        if (h == Heat.WARM) {
            title = "手機有點熱"
            body = (if (live) "即時翻譯放慢了一點。" else "") + "不用的時候可以先結束螢幕翻譯，讓手機降溫。"
        } else {
            title = "手機很熱"
            body = (if (live) "即時翻譯先暫停了，降溫後會自動繼續。" else "") + "建議先結束螢幕翻譯，讓手機降溫。"
        }
        bubble?.showNotice(title, body, "結束螢幕翻譯") { stopSelf() }
    }

    /** 手指一碰到浮動按鈕。 */
    private fun onBubblePressed() {
        tapClearedByPress = false
        // 點一下＋按住：上一次點一下的譯文先收掉。之後可能是按住（暫停的畫面上不能有它們，
        // 按下到開始暫停之間正好讓它從螢幕上消失）、點一下（本來就是要收起來）、或拖曳按鈕
        if (mode == ScreenMode.TAP_HOLD && tapJob != null) {
            stopTap()
            tapClearedByPress = true
        }
    }

    /** 點一下浮動按鈕。 */
    private fun onBubbleTapped() {
        when {
            mode == ScreenMode.LIVE -> togglePause()
            mode.taps -> when {
                // 點一下＋按住：手指碰到按鈕時已經收起來了，這次就是要收起來
                tapClearedByPress -> {}
                // 點一下翻譯：沒在翻就翻目前的畫面，翻著的話收起來
                tapJob != null -> stopTap()
                else -> startTap()
            }
        }
        tapClearedByPress = false
    }

    private fun togglePause() {
        if (mode != ScreenMode.LIVE) return
        if (paused && g.thermal.over.value) {
            // 電池已經到上限：不能硬要繼續，降溫後會自動開始
            pausedByHeat = true
            updateStatus()
            bubble?.showNotice("手機太燙了", "電池超過 ${HeatLimits.MAX_C.toInt()}°C 時不能繼續即時翻譯，降溫後會自動開始。", "結束螢幕翻譯") { stopSelf() }
            return
        }
        // 自己按了：不管是不是因為太熱暫停的，都照使用者的意思
        pausedByHeat = false
        paused = !paused
        bubble?.setPaused(paused)
        if (paused) stopLive() else startLive()
        updateStatus()
    }

    private fun updateStatus() {
        ScreenTranslateBus._status.value = when (mode) {
            ScreenMode.LIVE ->
                if (paused && pausedByHeat) "即時翻譯已暫停：手機很熱，降溫後會自動繼續（點一下浮動按鈕可以馬上繼續）"
                else if (paused) "即時翻譯已暫停，點一下浮動按鈕繼續"
                else "即時翻譯中：螢幕上的文字會自動翻譯，點一下浮動按鈕「譯」可以暫停"
            ScreenMode.TAP -> "點一下浮動按鈕「譯」：翻譯目前的畫面，畫面一動就收起來"
            ScreenMode.HOLD -> "按住浮動按鈕「譯」：暫停畫面並翻譯；放開就回到原本的畫面"
            ScreenMode.TAP_HOLD -> "點一下浮動按鈕「譯」翻譯目前的畫面；按住則暫停畫面看譯文"
        }
    }

    /** 螢幕旋轉或大小改變：換成新的尺寸擷取，舊畫面上的譯文都不適用了。 */
    private fun reconfigure() {
        val cap = capture ?: return
        val size = screenSize()
        if (size.width() == cap.width && size.height() == cap.height) return
        endHold()
        stopTap()
        // 狀態列的位置也要重新問（直向、橫向不一樣）
        statusBarAt = 0L
        cap.resize(size.width(), size.height(), (windowContext ?: this).resources.configuration.densityDpi)
        bubble?.keepOnScreen()
        restartLive()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 視窗的大小可能晚一點才更新，馬上檢查一次、稍後再檢查一次
        reconfigure()
        mainHandler.postDelayed(::reconfigure, 500)
    }

    // ── 即時翻譯 ───────────────────────────────────────────────

    private fun startLive() {
        if (liveJob != null || capture == null) return
        // 蓋在上面的視窗等有譯文要顯示時才加上去（見 pushLive）
        // 重新開始（換方向、旋轉之後）：狀態列重新問一次
        statusBarAt = 0L
        liveJob = lifecycleScope.launch(worker) {
            live.reset()
            roundTotal = 0
            lastPending = 0
            liveLoop()
        }
    }

    private fun stopLive() {
        liveJob?.cancel()
        liveJob = null
        hideOverlay()
        translator?.want(emptyList())
        progress.value = BubbleProgress()
    }

    /** 收起螢幕上的譯文（主執行緒）。 */
    private fun hideOverlay() {
        val win = liveWindow ?: return
        if (win.attached) lastMutationAt = SystemClock.uptimeMillis()
        win.hide()
    }

    private fun restartLive() {
        if (liveJob == null) return
        stopLive()
        startLive()
    }

    private suspend fun liveLoop() {
        val cap = capture ?: return
        val tr = translator ?: return
        var lastSeq = -1L
        var lastLook = 0L
        var lastRetry = SystemClock.uptimeMillis()
        while (currentCoroutineContext().isActive) {
            // 畫面剛動過、可能快停下來：常常看；什麼都沒動：等到有新的畫面（或久久看一次）。
            // 有新的譯文回來時提早醒來貼上去
            // 手機變熱：看畫面的間隔拉長
            val slow = if (heat != Heat.NORMAL) HOT_SLOWDOWN else 1
            val wait = settle.nextLookIn(SystemClock.uptimeMillis(), FAST_LOOK_MS * slow, SLOW_LOOK_MS * slow, LIVE_INTERVAL_MS * slow)
            if (wait >= LIVE_INTERVAL_MS * slow) {
                // 先清掉舊的通知；上次看完之後已經有新畫面的話就不用等
                newFrame.tryReceive()
                if (cap.seq == lastSeq) {
                    withTimeoutOrNull(wait) {
                        select {
                            wake.onReceive {}
                            newFrame.onReceive {}
                        }
                    }
                }
            } else {
                withTimeoutOrNull(wait) { wake.receive() }
            }

            try {
                // 翻好的馬上貼上去：螢幕從上次看過之後都沒變的話，不用等下一次看畫面
                if (cap.seq == lastSeq && tracker.place(tr.translations.value, SystemClock.uptimeMillis())) pushLive()

                (MIN_GAP_MS * slow - (SystemClock.uptimeMillis() - lastLook)).let { if (it > 0) delay(it) }
                // 我們自己剛改過螢幕上的譯文：等它真的畫到螢幕上，才不會把自己的譯文當成原文
                (SETTLE_MS - (SystemClock.uptimeMillis() - lastMutationAt)).let { if (it > 0) delay(it) }
                lastLook = SystemClock.uptimeMillis()
                val looked = look(cap, tr.source, lastSeq)
                lastSeq = looked.seq

                // 翻譯失敗的（例如網路斷了一下）隔一段時間自動再試
                if (lastLook - lastRetry > RETRY_FAILED_MS) {
                    lastRetry = lastLook
                    if (tr.failedTexts.isNotEmpty()) tr.retryFailed()
                }
                val translations = tr.translations.value
                // 辨識要花一段時間：途中畫面又變了的話，等著貼的字還沒和新的畫面比對過，等下一次看完畫面再貼
                val canPlace = !looked.stale || cap.seq == looked.seq
                if (canPlace && tracker.place(translations, SystemClock.uptimeMillis())) pushLive()
                // 這一輪途中被暫停或關閉：不要再排新的翻譯
                publish({ liveJob }, tracker.wanted(translations, tr.failedTexts), liveProgress(translations, tr.failedTexts))
                clearLookError()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "即時翻譯這一輪失敗", e)
                logOcrError("即時翻譯出了問題：${e.message}（會自動再試）", e, tr.source, stage = "看畫面、文字辨識")
            }
        }
    }

    /**
     * 看一次畫面的結果。[seq] 是比對過的畫面編號（[ScreenCapture.seq]）；
     * [stale]：這次辨識了，花了一段時間，途中可能又有新畫面還沒比對過。
     */
    private class Looked(val seq: Long, val stale: Boolean)

    /** 看一次畫面：有新畫面就和上一張比、檢查貼上去的譯文底下有沒有變；畫面停下來了就辨識一次。 */
    private suspend fun look(cap: ScreenCapture, source: Lang, lastSeq: Long): Looked {
        val now = SystemClock.uptimeMillis()
        // 正在拖曳浮動按鈕、選單開著：畫面上有我們自己的提示，等收起來再看
        if (bubble?.busy(now) == true) return Looked(lastSeq, stale = false)
        val t0 = SystemClock.elapsedRealtime()
        val extra = ownBoxes()
        val ignore = extra + listOfNotNull(statusBarBox(cap))
        val seq = cap.seq
        var frame: Bitmap? = null
        if (seq != lastSeq) {
            val f = cap.snapshot() ?: return Looked(lastSeq, stale = true)
            val (thumb, thumbWidth) = thumbnail(f)
            val removed = live.onFrame(thumb, thumbWidth, ignore, now) { box -> crop(f, box) }
            if (removed.isNotEmpty()) {
                // 譯文底下的字換了：拿掉。這張畫面上還蓋著那些譯文，不能拿來辨識，等下一張
                f.recycle()
                live.refresh(now)
                pushLive()
                return Looked(seq, stale = false)
            }
            frame = f
        }
        // 上次辨識之後底下又變了的字不要了；那時還在動、之後停下來的字可以翻了
        live.refresh(now)

        val why = settle.decide(now)
        if (why == ScreenSettle.Why.NONE) {
            frame?.recycle()
            return Looked(seq, stale = false)
        }
        if (frame == null) {
            // 畫面一直沒有新的影像（靜止）：拿目前這張來辨識
            frame = cap.snapshot() ?: return Looked(seq, stale = false)
            if (cap.seq != seq) {
                // 剛好又動了：這張還沒比對過，下一輪再說
                frame.recycle()
                return Looked(seq, stale = false)
            }
        }
        // 自己的譯文、浮動按鈕、狀態列塗掉，辨識時才不會讀到
        val masked = tracker.masks(ignore)
        mask(frame, masked)
        // 畫面停下來的辨識才在按鈕上轉圈；一直在動的畫面偶爾檢查一下，不用每次都轉
        if (why == ScreenSettle.Why.SETTLED) progress.update { it.copy(ocr = true) }
        val width = frame.width
        val height = frame.height
        val t1 = SystemClock.elapsedRealtime()
        val blocks = try {
            g.ocr.recognize(frame, source, UseCase.SCREEN, g.settings.current.mergeVertical)
        } catch (e: CancellationException) {
            // 辨識途中被取消：ML Kit 可能還在讀這張圖，不回收，交給 GC
            throw e
        } catch (e: Throwable) {
            frame.recycle()
            progress.update { it.copy(ocr = false) }
            // 辨識失敗：隔一下再試，不要馬上又重來
            live.onOcrFailed(now)
            throw e
        } finally {
            if (!currentCoroutineContext().isActive) progress.value = BubbleProgress()
        }
        val texts = blocks.filter { wantsTranslation(it, source) }
            .map { ScreenText(drawBox(it.box, width, height), it.text, inkOf(frame, it, masked, live = true)) }
            .let { sounds(frame, it, blocks, masked, source, tracker.shown) }
        frame.recycle()
        progress.update { it.copy(ocr = false) }
        val t2 = SystemClock.elapsedRealtime()
        noteOcr(lookMs = t1 - t0, ocrMs = t2 - t1, blocks = texts.size)
        live.onOcr(now, why, texts, extra)
        return Looked(seq, stale = true)
    }

    /**
     * 浮動按鈕上的進度：這一輪要翻幾句、翻好幾句。畫面上等著翻的字從沒有變成有，就是新的一輪；
     * 途中又出現新的字就加進這一輪（只要大概知道還要多久就好）。
     */
    private fun liveProgress(translations: Map<String, String>, failed: Set<String>): BubbleProgress {
        val pending = tracker.candidates.asSequence().filter { it.note == null }.map { it.text }
            .filter { it !in translations && it !in failed }.distinct().count()
        if (pending == 0) roundTotal = 0 else if (pending > lastPending) roundTotal += pending - lastPending
        lastPending = pending
        return BubbleProgress(done = roundTotal - pending, total = roundTotal)
    }

    /**
     * 狀態列（時間、網速、電量一直在變，也不用翻）：顯示中的話回傳它的範圍。
     * 全螢幕的遊戲、影片把狀態列藏起來時是 null，畫面最上面的字照樣翻。
     */
    private fun statusBarBox(cap: ScreenCapture): Box? {
        val now = SystemClock.uptimeMillis()
        if (now - statusBarAt < STATUS_BAR_CHECK_MS) return statusBar
        statusBarAt = now
        val top = runCatching {
            val wc = windowContext ?: this
            wc.getSystemService(WindowManager::class.java).currentWindowMetrics
                .windowInsets.getInsets(WindowInsets.Type.statusBars()).top
        }.getOrDefault(0)
        // 保險：狀態列不會超過畫面高度的十分之一
        statusBar = if (top <= 0 || cap.width <= 0) null else Box(0, 0, cap.width, minOf(top, cap.height / 10))
        return statusBar
    }

    /** 把即時翻譯目前該顯示的譯文畫到螢幕上。 */
    private suspend fun pushLive() = pushOverlay(tracker.shown) { liveJob }

    /**
     * 把 [shown] 畫到螢幕上（即時翻譯、點一下翻譯共用一個視窗）。
     * [owner] 回傳現在負責畫的工作：已經換人（被停掉、換了方式）的話就不畫。
     */
    private suspend fun pushOverlay(shown: List<ScreenLiveTracker.Shown>, owner: () -> Job?) {
        val items = shown.map { if (it.note) OverlayItem(it.box.toRect(), it.translation, it.ink, note = true) else OverlayItem(it.source.toRect(), it.translation, it.ink) }
        val me = currentCoroutineContext()[Job]
        val added = withContext(Dispatchers.Main) {
            val win = liveWindow ?: return@withContext false
            if (me == null || owner() !== me || !me.isActive) return@withContext false
            val wasAttached = win.attached
            // 沒有譯文要顯示時把視窗整個拿掉：只要有別的 App 的視窗蓋在上面，
            // 有些 App 的付款、確認按鈕會基於安全考量不接受點擊
            if (items.isEmpty()) win.hide() else if (win.show()) timedDraw(win) { win.view.setContent(null, items) }
            win.attached && !wasAttached
        }
        // 視窗剛加上去時，第一次畫出來比較慢，多等一下
        lastMutationAt = SystemClock.uptimeMillis() + if (added) ATTACH_EXTRA_SETTLE_MS else 0L
    }

    /**
     * 排要翻的字、更新按鈕上的進度。在主執行緒上確認 [owner] 還是這個工作才做：
     * 被暫停、收起來之後，不會又把字排進去翻、或留下舊的進度。
     */
    private suspend fun publish(owner: () -> Job?, wanted: List<String>, p: BubbleProgress) {
        val me = currentCoroutineContext()[Job] ?: return
        withContext(Dispatchers.Main) {
            if (owner() === me && me.isActive) {
                translator?.want(wanted)
                progress.value = p
            }
        }
    }

    // ── 點一下翻譯 ─────────────────────────────────────────────

    /** 翻譯目前的畫面（主執行緒）。 */
    private fun startTap() {
        if (!mode.taps || tapJob != null || capture == null || frozenBitmap != null) return
        reconfigure()
        progress.value = BubbleProgress(ocr = true)
        tapJob = lifecycleScope.launch(worker) {
            try {
                tapLoop()
            } finally {
                val me = currentCoroutineContext()[Job]
                // 自己結束的（沒有字、辨識失敗）：讓下一次點一下可以重新開始
                withContext(Dispatchers.Main + NonCancellable) {
                    if (tapJob === me) {
                        tapJob = null
                        progress.value = BubbleProgress()
                    }
                }
            }
        }
    }

    /** 收起點一下翻譯的譯文（主執行緒）。 */
    private fun stopTap() {
        val job = tapJob ?: return
        tapJob = null
        job.cancel()
        hideOverlay()
        translator?.want(emptyList())
        progress.value = BubbleProgress()
    }

    /**
     * 點一下翻譯的一次：辨識當下的畫面，全部拿去翻，翻好一句貼一句；
     * 之後每一張新畫面都比一下，畫面動了（捲動、換頁、換 App）就全部清掉，這次結束。
     */
    private suspend fun tapLoop() {
        val cap = capture ?: return
        val tr = translator ?: return
        val source = tr.source
        val session = tapSession
        session.clear()
        // 剛收起上一次的譯文：等它真的從螢幕上消失，才不會把自己的譯文當成原文
        (SETTLE_MS - (SystemClock.uptimeMillis() - lastMutationAt)).let { if (it > 0) delay(it) }
        // 選單、拖曳的提示也一樣（最多等一下下）
        withTimeoutOrNull(BUSY_WAIT_MAX_MS) { while (bubble?.busy() == true) delay(BUSY_POLL_MS) }
        // 先記下畫面編號再擷取：擷取途中來的新畫面之後一定會再比一次
        var seq = cap.seq
        val frame = cap.snapshot()
        if (frame == null) {
            toast("還沒有取得螢幕畫面，請稍後再點一次")
            return
        }
        val (thumb, thumbWidth) = thumbnail(frame)
        val extra = ownBoxes()
        val ignore = extra + listOfNotNull(statusBarBox(cap))
        mask(frame, ignore)
        val t1 = SystemClock.elapsedRealtime()
        val blocks = try {
            g.ocr.recognize(frame, source, UseCase.SCREEN, g.settings.current.mergeVertical, thorough = true)
        } catch (e: CancellationException) {
            // 辨識途中被收起來：ML Kit 可能還在讀這張圖，不回收，交給 GC
            throw e
        } catch (e: Throwable) {
            frame.recycle()
            Log.w(TAG, "點一下翻譯：文字辨識失敗", e)
            val message = "文字辨識失敗：${e.message}"
            logOcrError(message, e, source, always = true)
            toast(message)
            return
        }
        val texts = blocks.filter { wantsTranslation(it, source) }
            .map { ScreenText(drawBox(it.box, frame.width, frame.height), it.text, inkOf(frame, it, ignore, live = true)) }
            .let { sounds(frame, it, blocks, ignore, source, tracker.shown) }
        frame.recycle()
        // 點一下翻譯沒有「看畫面」這一步（不用等畫面停下來）
        noteOcr(lookMs = 0, ocrMs = SystemClock.elapsedRealtime() - t1, blocks = texts.size)
        currentCoroutineContext().ensureActive()
        session.start(thumb, thumbWidth, texts, extra)
        val tracker = session.tracker
        if (tracker.candidates.isEmpty()) {
            toast("沒有找到可以翻譯的文字")
            return
        }
        tr.retryFailed()
        var lastRetry = SystemClock.uptimeMillis()
        var placedAny = false
        while (currentCoroutineContext().isActive) {
            // 正在拖曳浮動按鈕、選單開著：畫面上有我們自己的提示、暗下來的底，等收起來再比
            if (cap.seq != seq && bubble?.busy() == true) {
                delay(BUSY_POLL_MS)
                continue
            }
            // 有新的畫面（包括辨識途中就變了的）：先比一下，畫面動了就全部收起來，等下一次點
            if (cap.seq != seq) {
                // 剛貼上去的譯文要真的畫到螢幕上，擷取到的畫面才會和我們的紀錄一致
                (SETTLE_MS - (SystemClock.uptimeMillis() - lastMutationAt)).let { if (it > 0) delay(it) }
                seq = cap.seq
                val f = cap.snapshot()
                if (f != null) {
                    val (t, w) = thumbnail(f)
                    val change = try {
                        session.onFrame(t, w, ownBoxes() + listOfNotNull(statusBarBox(cap)), SystemClock.uptimeMillis()) { box -> crop(f, box) }
                    } finally {
                        f.recycle()
                    }
                    when (change) {
                        ScreenTapSession.Change.ALL -> {
                            pushOverlay(emptyList()) { tapJob }
                            publish({ tapJob }, emptyList(), BubbleProgress())
                            return
                        }
                        ScreenTapSession.Change.SOME -> pushOverlay(tracker.shown) { tapJob }
                        ScreenTapSession.Change.NONE -> {}
                    }
                }
            }

            val translations = tr.translations.value
            if (tracker.place(translations, SystemClock.uptimeMillis())) {
                pushOverlay(tracker.shown) { tapJob }
                placedAny = true
            }
            if (tracker.shown.isEmpty() && tracker.candidates.isEmpty()) {
                // 什麼都沒有要顯示了（譯文和原文一樣、或那幾塊字都變了）：這次結束，下一次點一下重新翻
                pushOverlay(emptyList()) { tapJob }
                publish({ tapJob }, emptyList(), BubbleProgress())
                if (!placedAny) toast("這個畫面上的字不用翻譯")
                return
            }
            val pending = tracker.candidates.asSequence().filter { it.note == null }.map { it.text }
                .filter { it !in translations && it !in tr.failedTexts }.distinct().count()
            publish(
                { tapJob },
                tracker.wanted(translations, tr.failedTexts),
                if (pending == 0) BubbleProgress() else BubbleProgress(done = (session.total - pending).coerceAtLeast(0), total = session.total),
            )

            // 等新的譯文、或新的畫面
            newFrame.tryReceive()
            if (cap.seq == seq) {
                withTimeoutOrNull(LIVE_INTERVAL_MS) {
                    select {
                        wake.onReceive {}
                        newFrame.onReceive {}
                    }
                }
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastRetry > RETRY_FAILED_MS) {
                lastRetry = now
                if (tr.failedTexts.isNotEmpty()) tr.retryFailed()
            }
        }
    }

    private suspend fun toast(message: String) = withContext(Dispatchers.Main) {
        Toast.makeText(this@ScreenTranslateService, "螢幕翻譯：$message", Toast.LENGTH_SHORT).show()
    }

    // ── 按住翻譯 ───────────────────────────────────────────────

    private fun startHold() {
        if (!mode.holds || frozenBitmap != null) return
        // 點一下翻譯的譯文還在的話先收掉（暫停的畫面上不要有它們）
        stopTap()
        reconfigure()
        val cap = capture ?: return
        val tr = translator ?: return
        val win = frozenWindow ?: return
        val frame = cap.snapshot()
        if (frame == null) {
            Toast.makeText(this, "還沒有取得螢幕畫面，請稍後再按一次", Toast.LENGTH_SHORT).show()
            return
        }
        // 辨識用另一份複本，現在就複製好：放開按鈕時顯示用的那張會馬上回收，背景的辨識不能再碰它。
        // 複本上把浮動按鈕遮掉，免得按鈕上的字也被當成畫面上的文字。
        val forOcr = runCatching { frame.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
        if (forOcr == null) {
            frame.recycle()
            return
        }
        val masked = ownBoxes() + listOfNotNull(capture?.let { statusBarBox(it) })
        mask(forOcr, masked)

        frozenBitmap = frame
        holdBlocks = null
        lastError = null
        win.view.setContent(frame, emptyList(), "辨識文字中…")
        if (!win.show()) {
            forOcr.recycle()
            endHold()
            return
        }
        // 保險：萬一沒有收到「放開」的事件，過一段時間自動回到原本的畫面（不管辨識有沒有完成）
        holdTimeout = lifecycleScope.launch {
            delay(HOLD_MAX_MS)
            endHold()
        }
        val source = tr.source
        holdJob = lifecycleScope.launch {
            try {
                val blocks = withContext(Dispatchers.Default) {
                    try {
                        val t1 = SystemClock.elapsedRealtime()
                        val found = g.ocr.recognize(forOcr, source, UseCase.SCREEN, g.settings.current.mergeVertical, thorough = true)
                        // 原文的底色和字色，趁複本還在時取
                        found.filter { wantsTranslation(it, source) }
                            .map { ScreenText(drawBox(it.box, forOcr.width, forOcr.height), it.text, inkOf(forOcr, it, masked)) }
                            .let { sounds(forOcr, it, found, masked, source, emptyList()) }
                            .also {
                                forOcr.recycle()
                                noteOcr(lookMs = 0, ocrMs = SystemClock.elapsedRealtime() - t1, blocks = it.size)
                            }
                    } catch (e: CancellationException) {
                        // 辨識途中放開了按鈕：ML Kit 可能還在讀這張圖，不回收，交給 GC
                        throw e
                    } catch (e: Throwable) {
                        forOcr.recycle()
                        throw e
                    }
                }
                if (frozenBitmap !== frame) return@launch
                // 由上而下、由左而右翻譯
                val sorted = blocks.sortedWith(compareBy({ it.box.top / 40 }, { it.box.left }))
                holdBlocks = sorted
                // 之前翻譯失敗的文字，這次按下去要再試
                tr.retryFailed()
                tr.want(sorted.filter { it.note == null }.map { it.text })
                renderHold()
                // 按著的時候，翻譯失敗的隔一段時間自動再試
                while (true) {
                    delay(RETRY_FAILED_MS)
                    if (tr.failedTexts.isNotEmpty()) {
                        lastError = null
                        tr.retryFailed()
                        renderHold()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 已經放開（或換了一張畫面）：這次的結果不要了
                if (frozenBitmap !== frame) return@launch
                holdBlocks = emptyList()
                val message = "文字辨識失敗：${e.message}"
                logOcrError(message, e, source, always = true)
                lastError = message
                renderHold()
            }
        }
    }

    private fun renderHold() {
        val frame = frozenBitmap ?: return
        val blocks = holdBlocks
        val translations = translator?.translations?.value.orEmpty()
        val done = blocks.orEmpty().filter { it.note != null || it.text in translations }
        // 譯文和原文一樣（沒有翻的狀聲詞、本來就是中文）：留著原本的字，不蓋一塊一樣的上去
        val items = done.mapNotNull { b ->
            val t = b.note ?: translations.getValue(b.text)
            if (t.trim() == b.text.trim()) null else OverlayItem(b.box.toRect(), t, b.ink, note = b.note != null)
        }
        val error = lastError
        val hint = when {
            blocks == null -> "辨識文字中…"
            blocks.isEmpty() -> error ?: "沒有找到可以翻譯的文字"
            done.size == blocks.size -> "翻譯完成，放開按鈕回到畫面"
            error != null -> "已翻譯 ${done.size}/${blocks.size}（$error）"
            else -> "翻譯中 ${done.size}/${blocks.size}…"
        }
        val win = frozenWindow ?: return
        // 還沒有譯文時只是把暫停的畫面和提示畫上去，不算疊圖
        if (items.isEmpty()) win.view.setContent(frame, items, hint) else timedDraw(win) { win.view.setContent(frame, items, hint) }
    }

    /**
     * 暫停畫面正常是放開按鈕時關掉。保險：萬一沒收到「放開」，點一下畫面也能關；
     * 如果系統還認為按鈕被按著（可能是另一隻手指碰到畫面，也可能是漏掉了放開的事件），連點兩下才關。
     */
    private fun onFrozenTouched() {
        val now = SystemClock.uptimeMillis()
        if (!bubbleDown || now - lastFrozenTouchAt < DOUBLE_TAP_MS) {
            bubbleDown = false
            endHold()
        }
        lastFrozenTouchAt = now
    }

    private fun endHold() {
        holdJob?.cancel()
        holdJob = null
        holdTimeout?.cancel()
        holdTimeout = null
        val frame = frozenBitmap ?: return
        frozenBitmap = null
        holdBlocks = null
        frozenWindow?.hide()
        frame.recycle()
        translator?.want(emptyList())
    }

    // ── 找問題用的資訊 ─────────────────────────────────────────

    /** 記下這一次辨識花的時間、用哪一套引擎（任何執行緒）。 */
    private fun noteOcr(lookMs: Long, ocrMs: Long, blocks: Int) {
        // 辨識引擎自己記的最近一次：哪一套、在哪裡算、找字和讀字各多久
        val o = g.ocr.lastTiming.value
        ScreenTranslateBus._timing.update {
            it.copy(
                lookMs = lookMs, ocrMs = ocrMs, blocks = blocks,
                ocrEngine = o?.engine ?: it.ocrEngine, detMs = o?.detMs ?: 0, recMs = o?.recMs ?: 0,
            )
        }
        clearLookError()
    }

    /**
     * 把譯文疊到螢幕上（[draw] 裡呼叫 setContent），順便量花了多久（主執行緒）。
     * 先記排版的時間；等這一格真的畫出來，再改成包含畫的時間——從翻好到看得到，就是這麼久。
     */
    private fun timedDraw(win: ScreenOverlayWindow, draw: () -> Unit) {
        val t0 = SystemClock.elapsedRealtime()
        draw()
        ScreenTranslateBus._timing.update { it.copy(drawMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1)) }
        if (!win.attached) return
        runCatching {
            win.view.viewTreeObserver.registerFrameCommitCallback {
                val ms = SystemClock.elapsedRealtime() - t0
                // 視窗被收起來、很久之後才又畫的不算
                if (ms < DRAW_MAX_MS) ScreenTranslateBus._timing.update { it.copy(drawMs = ms.coerceAtLeast(1)) }
            }
        }
    }

    /**
     * 看畫面、文字辨識失敗（[message] 是給使用者看的那一句）：記進紀錄檔，並留在螢幕頁上——
     * 專業模式可以從那裡展開看完整原因。下一次成功時由 [clearLookError] 收掉。可以從任何執行緒呼叫。
     * 即時翻譯每一輪都會再試，除非 [always]，同樣的事隔一段時間才再記一次。
     */
    private fun logOcrError(message: String, error: Throwable, source: Lang, always: Boolean = false, stage: String = "文字辨識") {
        val now = SystemClock.uptimeMillis()
        if (!always && now - lastOcrErrorLogAt < ERROR_LOG_GAP_MS) return
        lastOcrErrorLogAt = now
        val engine = runCatching { g.ocr.active(UseCase.SCREEN).name }.getOrDefault("")
        AppLog.e(
            "螢幕", message, error, user = message,
            where = "階段：$stage（${mode.label}，${source.label}）\n模型：$engine",
        )
        lookError = message
        ScreenTranslateBus._status.value = message
    }

    /** 又看得到、辨識得出來了：把螢幕頁上那一句失敗收掉，換回平常的說明。可以從任何執行緒呼叫。 */
    private fun clearLookError() {
        if (lookError == null) return
        mainHandler.post {
            val shown = lookError ?: return@post
            lookError = null
            // 這段時間裡換成別的訊息了（例如翻譯失敗）就不要動它
            if (ScreenTranslateBus._status.value == shown && capture != null) updateStatus()
        }
    }

    // ── 影像處理的小工具 ─────────────────────────────────────────

    /**
     * 漫畫（有直排的字）裡畫在圖上的狀聲詞：不蓋掉，旁邊放小字，見 [SoundNotes]。
     * [shown]：已經貼在這張畫面上的譯文（按住翻譯在別的執行緒辨識，不能去讀 tracker）。
     */
    private fun sounds(frame: Bitmap, texts: List<ScreenText>, blocks: List<OcrBlock>, masked: List<Box>, source: Lang, shown: List<ScreenLiveTracker.Shown>): List<ScreenText> {
        if (texts.any { it.ink?.vertical == true } || shown.any { it.ink?.vertical == true }) verticalAt = SystemClock.elapsedRealtime()
        if (!comic || source != Lang.JA) return texts
        val others = blocks.filter { !wantsTranslation(it, source) }.map { Box(it.box.left, it.box.top, it.box.right, it.box.bottom) }
        val dialogue = shown.filter { !it.note && !SoundWords.isShortKana(it.text) }.map { it.ink?.size ?: 0 }
        return SoundNotes.apply(frame, texts, masked + others, NOTE_DP * resources.displayMetrics.density, dialogue)
    }

    /** 這塊文字要不要翻：要有日文或中文字（英數、時間、電量之類的不翻）。 */
    private fun wantsTranslation(block: OcrBlock, source: Lang): Boolean {
        if (!block.translatable) return false
        return when (source) {
            Lang.JA -> JA_OR_HAN.containsMatchIn(block.text)
            else -> HAN.containsMatchIn(block.text)
        }
    }

    /** 譯文實際畫出來的框：太小的字放大一點才看得到，並限制在畫面裡。 */
    private fun drawBox(r: Rect, width: Int, height: Int): Box =
        Box(r.left, r.top, maxOf(r.right, r.left + MIN_BOX_W), maxOf(r.bottom, r.top + MIN_BOX_H))
            .clip(width, height)

    /** [live]：要畫在底下還能點的那個視窗上（即時、點一下），視窗不是完全不透明。 */
    private fun inkOf(frame: Bitmap, block: OcrBlock, masked: List<Box>, live: Boolean = false): TextInk? =
        InkSampler.sample(frame, block, masked, if (live) liveWindow?.windowAlpha ?: 0.8f else 1f)

    /** 我們自己畫在螢幕上的東西：浮動按鈕、提醒卡片（辨識、比對畫面時都要避開）。 */
    private fun ownBoxes(): List<Box> = listOfNotNull(
        bubbleBox(),
        bubble?.noticeBounds?.let { Box(it.left, it.top, it.right, it.bottom).inflate(6) },
        // 除錯資訊那一行也是我們自己的字，而且每一輪都在變
        debugBar?.bounds()?.let { Box(it.left, it.top, it.right, it.bottom).inflate(6) },
    )

    private fun bubbleBox(): Box? =
        bubble?.bounds?.takeIf { !it.isEmpty }?.let { Box(it.left, it.top, it.right, it.bottom).inflate(6) }

    /** 取出畫面上某一塊的像素（大塊的只取四分之一，省記憶體）。 */
    private fun crop(frame: Bitmap, box: Box): IntArray {
        val c = box.clip(frame.width, frame.height)
        if (c.isEmpty) return IntArray(0)
        val w = c.width
        val h = c.height
        val px = IntArray(w * h)
        frame.getPixels(px, 0, w, c.left, c.top, w, h)
        if (px.size <= MAX_REF_PIXELS) return px
        val sw = (w + 1) / 2
        val sh = (h + 1) / 2
        val out = IntArray(sw * sh)
        for (y in 0 until sh) {
            val row = y * 2 * w
            for (x in 0 until sw) out[y * sw + x] = px[row + x * 2]
        }
        return out
    }

    /** 整張畫面的縮圖（每 [THUMB_FACTOR] 個像素取一個）。 */
    private fun thumbnail(frame: Bitmap): Pair<IntArray, Int> {
        val w = (frame.width / THUMB_FACTOR).coerceAtLeast(1)
        val h = (frame.height / THUMB_FACTOR).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(frame, w, h, false)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== frame) small.recycle()
        return px to w
    }

    /** 把我們自己蓋住的地方塗掉，辨識時才不會讀到自己的譯文。 */
    private fun mask(frame: Bitmap, boxes: List<Box>) {
        if (boxes.isEmpty()) return
        val canvas = Canvas(frame)
        for (b in boxes) {
            canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), maskPaint)
        }
    }

    private fun Box.toRect() = Rect(left, top, right, bottom)

    // ── 服務的生命週期 ───────────────────────────────────────────

    /** 已經叫過 memory.begin（還沒 end）。 */
    private var sessionOpen = false

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        liveJob?.cancel()
        liveJob = null
        tapJob?.cancel()
        tapJob = null
        endHold()
        liveWindow?.hide()
        frozenWindow?.hide()
        bubble?.remove()
        bubble = null
        debugBar?.hide()
        debugBar = null
        capture?.close()
        capture = null
        // 先取消通知，我們自己停止擷取時才不會被當成「被系統停掉」
        projectionCallback?.let { cb -> runCatching { projection?.unregisterCallback(cb) } }
        projectionCallback = null
        runCatching { projection?.stop() }
        projection = null
        ScreenTranslateBus._running.value = false
        if (sessionOpen) {
            sessionOpen = false
            val c = App.graph.memory.counts(UseCase.SCREEN)
            App.graph.memory.end(UseCase.SCREEN)
            AppLog.i("螢幕", "停止${if (stoppedBySystem) "（被系統結束）" else ""}・${c.label()}")
        }
        // 正常執行過才清掉說明文字；啟動失敗、被系統停掉的原因要留在畫面上給使用者看
        if (translator != null && !stoppedBySystem) ScreenTranslateBus._status.value = ""
        App.graph.leave.holds.end("螢幕翻譯")
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 10, Intent(this, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_TAB, "screen"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 11, Intent(this, ScreenTranslateService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(OverlayPalette.PRIMARY)
            .setContentTitle("螢幕翻譯已開啟")
            .setContentText("用畫面上的浮動按鈕「譯」操作；把它往內拉出來（或長按）叫出選單可以結束，或按這裡的「停止」")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .build()
    }

    companion object {
        private const val TAG = "ScreenTranslate"
        const val ACTION_START = "tw.jptranslator.screen.START"
        const val ACTION_STOP = "tw.jptranslator.screen.STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"
        private const val CHANNEL_ID = "screen-translate"
        private const val NOTIFICATION_ID = 2003

        /**
         * 即時翻譯多久看一次螢幕：畫面剛動過、可能快停了的時候 [FAST_LOOK_MS]；
         * 只剩一直在動的地方（動態背景）[SLOW_LOOK_MS]；靜止時等新的畫面，最久 [LIVE_INTERVAL_MS]。
         */
        private const val FAST_LOOK_MS = 120L
        private const val SLOW_LOOK_MS = 400L
        private const val LIVE_INTERVAL_MS = 700L
        private const val MIN_GAP_MS = 100L

        /** 手機有點熱時看畫面的間隔拉長幾倍、同時最多翻幾句；降回不熱多久之後才會再提醒。 */
        private const val HOT_SLOWDOWN = 2
        private const val HOT_PARALLEL = 2
        private const val REMIND_AGAIN_MS = 5 * 60_000L
        private const val BUSY_POLL_MS = 100L
        private const val BUSY_WAIT_MAX_MS = 1500L
        private const val STATUS_BAR_CHECK_MS = 1000L

        /** 改動螢幕上的譯文後，等多久才相信擷取到的畫面已經包含這次改動。 */
        private const val SETTLE_MS = 200L
        private const val ATTACH_EXTRA_SETTLE_MS = 200L

        /** 按住翻譯最久暫停多久（保險用）。 */
        private const val HOLD_MAX_MS = 3 * 60_000L
        private const val DOUBLE_TAP_MS = 600L

        /** 翻譯失敗的文字隔多久自動再試。 */
        private const val RETRY_FAILED_MS = 8_000L

        /** 前幾次開始螢幕翻譯時提示浮動按鈕的用法。 */
        private const val PREFS = "screen-translate"
        private const val KEY_BUBBLE_HINTS_V2 = "bubbleHints3"
        private const val BUBBLE_HINTS = 3
        private const val ERROR_TOAST_GAP_MS = 20_000L

        /** 同樣的辨識失敗隔多久才再記進紀錄檔一次。 */
        private const val ERROR_LOG_GAP_MS = 30_000L

        /** 疊圖從排版到畫出來，超過這麼久就不是在量同一次了。 */
        private const val DRAW_MAX_MS = 2_000L
        private const val THUMB_FACTOR = 4
        private const val MAX_REF_PIXELS = 160_000
        private const val MIN_BOX_W = 24
        private const val MIN_BOX_H = 16

        /** 看到直排的字之後，這段時間都當作在看漫畫。 */
        private const val COMIC_MS = 30_000L

        /** 狀聲詞旁邊的小字多大。 */
        private const val NOTE_DP = 11f

        private val HAN = Regex("\\p{IsHan}")
        private val JA_OR_HAN = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}]")

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenTranslateService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ScreenTranslateService::class.java).setAction(ACTION_STOP))
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "螢幕翻譯", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
    }
}
