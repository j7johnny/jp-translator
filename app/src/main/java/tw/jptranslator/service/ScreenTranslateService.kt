package tw.jptranslator.service

import android.app.Notification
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tw.jptranslator.models.UseCase
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.ScreenLive
import tw.jptranslator.engine.vision.ScreenSettle
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.ui.MainActivity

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
    )

    internal val _timing = MutableStateFlow(Timing())
    val timing: StateFlow<Timing> = _timing.asStateFlow()
}

/**
 * 螢幕畫面翻譯：擷取手機螢幕 → 文字辨識 → 翻譯 → 把譯文畫在其他 App 上面。
 *
 * 兩種方式（設定裡的 holdToTranslate，執行中可以切換）：
 * - 即時翻譯：畫面一停下來就辨識一次、馬上翻，把譯文貼在原文的位置；底下的字變了就拿掉重來。
 *   畫面有沒有停下來由 [ScreenSettle] 判斷（狀態列的時間、網速不算）。
 * - 按住翻譯：按住浮動按鈕時暫停在當下的畫面並翻譯，放開就回到原本的畫面。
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
    private var liveWindow: ScreenOverlayWindow? = null
    private var frozenWindow: ScreenOverlayWindow? = null
    private var translator: BlockTranslator? = null

    private var holdMode = false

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

    // ── 按住翻譯（都在主執行緒）──
    private var holdJob: Job? = null
    private var holdTimeout: Job? = null
    private var frozenBitmap: Bitmap? = null
    private var holdBlocks: List<OcrBlock>? = null
    private var bubbleDown = false
    private var lastFrozenTouchAt = 0L

    @Volatile
    private var lastError: String? = null
    private var lastErrorToastAt = 0L

    private val maskPaint = Paint().apply { color = Color.rgb(128, 128, 128) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (capture != null) return START_NOT_STICKY

        ScreenTranslateBus._status.value = ""
        ensureChannel(this)
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } catch (e: Exception) {
            return fail("無法啟動螢幕翻譯：${e.message}")
        }
        if (!AndroidSettings.canDrawOverlays(this)) {
            return fail("需要先開啟「顯示在其他應用程式上層」權限，才能把譯文顯示在螢幕上")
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
            return fail("無法擷取螢幕畫面：${e.message}")
        }
        capture = cap

        val tr = BlockTranslator(
            lifecycleScope,
            source = ScreenTranslateBus.source.value,
            parallel = { g.translator.blockParallel(UseCase.SCREEN, ScreenTranslateBus.source.value) },
            onError = { msg ->
                lastError = msg
                ScreenTranslateBus._status.value = msg
                showLiveError(msg)
            },
        ) { text, from ->
            g.translator.translate(text, from, from.other, purpose = Purpose.SCREEN, useCase = UseCase.SCREEN).text
        }
        translator = tr

        liveWindow = ScreenOverlayWindow(wc, passThrough = true)
        frozenWindow = ScreenOverlayWindow(wc, passThrough = false) { onFrozenTouched() }
        val b = ScreenBubble(
            wc,
            onHoldStart = { bubbleDown = true; startHold() },
            onHoldEnd = { bubbleDown = false; endHold() },
            onTap = ::togglePause,
            // 設定一改，下面觀察 holdToTranslate 的地方就會套用新模式
            onSwitchMode = { g.settings.update { it.copy(holdToTranslate = !it.holdToTranslate) } },
            onClose = { stopSelf() },
        )
        if (!b.show()) return fail("無法顯示浮動按鈕，請確認已開啟「顯示在其他應用程式上層」權限")
        bubble = b

        ScreenTranslateBus._running.value = true
        g.prepare(UseCase.SCREEN)
        lifecycleScope.launch { progress.collect { bubble?.setProgress(it) } }
        showBubbleHint()

        lifecycleScope.launch {
            g.settings.state.map { it.holdToTranslate }.distinctUntilChanged().collect { applyMode(it) }
        }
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
                    ScreenTranslateBus._timing.update {
                        it.copy(translated = r.count, firstMs = r.firstMs, totalMs = r.totalMs)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** 前幾次開始時說一下浮動按鈕怎麼用（換方式、結束都藏在拖曳裡了）。 */
    private fun showBubbleHint() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val shown = prefs.getInt(KEY_BUBBLE_HINTS, 0)
        if (shown >= BUBBLE_HINTS) return
        prefs.edit().putInt(KEY_BUBBLE_HINTS, shown + 1).apply()
        Toast.makeText(this, "浮動按鈕「譯」：拖曳到下方可以換翻譯方式或結束，放開會靠邊", Toast.LENGTH_LONG).show()
    }

    /** 即時翻譯時畫面上沒有地方顯示錯誤，用系統的短訊息提示（不要一直跳）。 */
    private fun showLiveError(message: String) {
        if (holdMode || paused) return
        val now = SystemClock.uptimeMillis()
        if (now - lastErrorToastAt < ERROR_TOAST_GAP_MS) return
        lastErrorToastAt = now
        Toast.makeText(this, "螢幕翻譯：$message", Toast.LENGTH_SHORT).show()
    }

    /** 開始失敗：原因留在螢幕頁上；使用者這時可能已經回到別的 App，所以也跳一則短訊息。 */
    private fun fail(message: String): Int {
        ScreenTranslateBus._status.value = message
        Toast.makeText(this, "螢幕翻譯：$message", Toast.LENGTH_LONG).show()
        stopSelf()
        return START_NOT_STICKY
    }

    private fun screenSize(): Rect =
        (windowContext ?: this).getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    // ── 模式切換 ───────────────────────────────────────────────

    private fun applyMode(hold: Boolean) {
        holdMode = hold
        bubbleDown = false
        endHold()
        paused = false
        bubble?.setMode(hold)
        bubble?.setPaused(false)
        if (hold) stopLive() else startLive()
        updateStatus()
    }

    private fun togglePause() {
        if (holdMode) return
        paused = !paused
        bubble?.setPaused(paused)
        if (paused) stopLive() else startLive()
        updateStatus()
    }

    private fun updateStatus() {
        ScreenTranslateBus._status.value = when {
            holdMode -> "按住浮動按鈕「譯」：暫停畫面並翻譯；放開就回到原本的畫面"
            paused -> "即時翻譯已暫停，點一下浮動按鈕繼續"
            else -> "即時翻譯中：螢幕上的文字會自動翻譯，點一下浮動按鈕「譯」可以暫停"
        }
    }

    /** 螢幕旋轉或大小改變：換成新的尺寸擷取，舊畫面上的譯文都不適用了。 */
    private fun reconfigure() {
        val cap = capture ?: return
        val size = screenSize()
        if (size.width() == cap.width && size.height() == cap.height) return
        endHold()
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
        liveWindow?.hide()
        translator?.want(emptyList())
        progress.value = BubbleProgress()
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
            val wait = settle.nextLookIn(SystemClock.uptimeMillis(), FAST_LOOK_MS, SLOW_LOOK_MS, LIVE_INTERVAL_MS)
            if (wait >= LIVE_INTERVAL_MS) {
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

                (MIN_GAP_MS - (SystemClock.uptimeMillis() - lastLook)).let { if (it > 0) delay(it) }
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
                currentCoroutineContext().ensureActive()
                tr.want(tracker.wanted(translations, tr.failedTexts))
                progress.value = liveProgress(translations, tr.failedTexts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "即時翻譯這一輪失敗", e)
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
        val t0 = SystemClock.elapsedRealtime()
        val extra = listOfNotNull(bubbleBox())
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
        mask(frame, tracker.masks(ignore))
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
        frame.recycle()
        progress.update { it.copy(ocr = false) }
        val texts = blocks.filter { wantsTranslation(it, source) }
            .map { ScreenText(drawBox(it.box, width, height), it.text) }
        val t2 = SystemClock.elapsedRealtime()
        ScreenTranslateBus._timing.update { it.copy(lookMs = t1 - t0, ocrMs = t2 - t1, blocks = texts.size) }
        live.onOcr(now, why, texts, extra)
        return Looked(seq, stale = true)
    }

    /**
     * 浮動按鈕上的進度：這一輪要翻幾句、翻好幾句。畫面上等著翻的字從沒有變成有，就是新的一輪；
     * 途中又出現新的字就加進這一輪（只要大概知道還要多久就好）。
     */
    private fun liveProgress(translations: Map<String, String>, failed: Set<String>): BubbleProgress {
        val pending = tracker.candidates.asSequence().map { it.text }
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

    /** 把目前該顯示的譯文畫到螢幕上。 */
    private suspend fun pushLive() {
        val items = tracker.shown.map { OverlayItem(it.box.toRect(), it.translation) }
        val added = withContext(Dispatchers.Main) {
            val win = liveWindow ?: return@withContext false
            if (liveJob?.isActive != true) return@withContext false
            val wasAttached = win.attached
            // 沒有譯文要顯示時把視窗整個拿掉：只要有別的 App 的視窗蓋在上面，
            // 有些 App 的付款、確認按鈕會基於安全考量不接受點擊
            if (items.isEmpty()) win.hide() else if (win.show()) win.view.setContent(null, items)
            win.attached && !wasAttached
        }
        // 視窗剛加上去時，第一次畫出來比較慢，多等一下
        lastMutationAt = SystemClock.uptimeMillis() + if (added) ATTACH_EXTRA_SETTLE_MS else 0L
    }

    // ── 按住翻譯 ───────────────────────────────────────────────

    private fun startHold() {
        if (!holdMode || frozenBitmap != null) return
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
        mask(forOcr, listOfNotNull(bubbleBox(), capture?.let { statusBarBox(it) }))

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
                        g.ocr.recognize(forOcr, source, UseCase.SCREEN, g.settings.current.mergeVertical, thorough = true).also { forOcr.recycle() }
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
                val sorted = blocks.filter { wantsTranslation(it, source) }
                    .sortedWith(compareBy({ it.box.top / 40 }, { it.box.left }))
                holdBlocks = sorted
                // 之前翻譯失敗的文字，這次按下去要再試
                tr.retryFailed()
                tr.want(sorted.map { it.text })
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
                lastError = "文字辨識失敗：${e.message}"
                renderHold()
            }
        }
    }

    private fun renderHold() {
        val frame = frozenBitmap ?: return
        val blocks = holdBlocks
        val translations = translator?.translations?.value.orEmpty()
        val items = blocks.orEmpty().mapNotNull { b ->
            translations[b.text]?.let { OverlayItem(drawBox(b.box, frame.width, frame.height).toRect(), it) }
        }
        val error = lastError
        val hint = when {
            blocks == null -> "辨識文字中…"
            blocks.isEmpty() -> error ?: "沒有找到可以翻譯的文字"
            items.size == blocks.size -> "翻譯完成，放開按鈕回到畫面"
            error != null -> "已翻譯 ${items.size}/${blocks.size}（$error）"
            else -> "翻譯中 ${items.size}/${blocks.size}…"
        }
        frozenWindow?.view?.setContent(frame, items, hint)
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

    // ── 影像處理的小工具 ─────────────────────────────────────────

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

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        liveJob?.cancel()
        liveJob = null
        endHold()
        liveWindow?.hide()
        frozenWindow?.hide()
        bubble?.remove()
        bubble = null
        capture?.close()
        capture = null
        // 先取消通知，我們自己停止擷取時才不會被當成「被系統停掉」
        projectionCallback?.let { cb -> runCatching { projection?.unregisterCallback(cb) } }
        projectionCallback = null
        runCatching { projection?.stop() }
        projection = null
        ScreenTranslateBus._running.value = false
        // 正常執行過才清掉說明文字；啟動失敗、被系統停掉的原因要留在畫面上給使用者看
        if (translator != null && !stoppedBySystem) ScreenTranslateBus._status.value = ""
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 10, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "screen"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 11, Intent(this, ScreenTranslateService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("螢幕翻譯已開啟")
            .setContentText("用畫面上的浮動按鈕「譯」操作；把它拖到下方的 ✕、或按這裡的「停止」關閉")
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
        private const val KEY_BUBBLE_HINTS = "bubbleHints"
        private const val BUBBLE_HINTS = 3
        private const val ERROR_TOAST_GAP_MS = 20_000L
        private const val THUMB_FACTOR = 4
        private const val MAX_REF_PIXELS = 160_000
        private const val MIN_BOX_W = 24
        private const val MIN_BOX_H = 16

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
