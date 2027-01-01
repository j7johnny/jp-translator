package tw.jptranslator.ui.camera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.Heat
import tw.jptranslator.core.Lang
import tw.jptranslator.core.MemoryMode
import tw.jptranslator.engine.cloud.SignPhoto
import tw.jptranslator.engine.cloud.SignResult
import tw.jptranslator.engine.cloud.cloudConfig
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.engine.translate.TranslationInfo
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.InkSampler
import tw.jptranslator.engine.vision.LiveTextTracker
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.OverlayItem
import tw.jptranslator.service.OverlayRenderer
import tw.jptranslator.service.ScreenTranslateBus
import java.io.ByteArrayOutputStream

data class CloudPhoto(
    val result: SignResult,
    /** 送給雲端的影像大小（結果的座標以此為準） */
    val width: Int,
    val height: Int,
    /** 每一項原文在照片上的樣子（和 [SignResult.items] 一一對應），疊圖用；沒取到的是 null。 */
    val inks: List<TextInk?> = emptyList(),
)

data class CameraUi(
    /** 照片上文字的語言（日→中 或 中→日） */
    val source: Lang = Lang.JA,
    val frozen: Bitmap? = null,
    /** 「按住翻譯」模式下正按著按鈕：畫面暫停中，放開就回到即時畫面 */
    val holding: Boolean = false,
    /** 即時模式：畫面上追蹤中的每一塊字（位置會跟著畫面更新）。 */
    val liveItems: List<LiveTextTracker.Item> = emptyList(),
    /** 即時模式：每一塊字原本的樣子（底色、字色、大小、直排、霧），和 [liveItems] 一一對應。 */
    val liveInks: List<TextInk?> = emptyList(),
    val frozenBlocks: List<OcrBlock> = emptyList(),
    /** 照片上每一塊字原本的樣子，和 [frozenBlocks] 一一對應（用 [photoInks] 取）。 */
    val frozenInks: List<TextInk?> = emptyList(),
    val translations: Map<String, String> = emptyMap(),
    val analyzing: Boolean = false,
    val cloud: CloudPhoto? = null,
    val cloudBusy: Boolean = false,
    val cloudProgress: Int = 0,
    val message: String? = null,
    /** 正在把這張照片和譯文存成圖片。 */
    val saving: Boolean = false,
    /** 剛存好的那張圖（畫面拿去顯示「已存到相簿」和「查看」，顯示後呼叫 consumeSaved）。 */
    val savedPhoto: Uri? = null,
)

/**
 * 雲端精翻的方向：送給雲端的提示目前固定是這個語言翻成另一個（見 engine/cloud 的 SignPhoto），不跟這一頁選的方向走。
 * 清單的字形、放大後朗讀用的語言要照這個，不然會用錯語言的語音去念。
 */
internal val CLOUD_PHOTO_FROM = Lang.JA

/**
 * 現在畫面上要疊的譯文（影像座標）。即時、定格、雲端精翻過都從這裡拿，
 * 畫面上畫的和「存成圖片」存的是同一份，存出來的才會和看到的一樣。
 */
internal fun CameraUi.overlayBlocks(): List<OverlayBlock> {
    val photo = frozen ?: return liveOverlayBlocks(liveItems, liveInks, translations)
    val cloud = cloud
    if (cloud == null) {
        return frozenBlocks.mapIndexedNotNull { i, b -> overlayBlock(b.box.toBox(), b.text, translations[b.text], frozenInks.getOrNull(i)) }
    }
    val sx = photo.width.toFloat() / cloud.width
    val sy = photo.height.toFloat() / cloud.height
    return cloud.result.items.mapIndexed { i, it ->
        OverlayBlock(cloudBox(it.x1, it.y1, it.x2, it.y2, sx, sy), it.translation, it.original, cloud.inks.getOrNull(i), number = i + 1)
    }
}

/** 「譯文 N 句」的 N：定格是照片上要翻的有幾塊，即時是畫面上已經有譯文的有幾塊。 */
internal fun CameraUi.sentenceCount(): Int {
    val cloud = cloud
    return when {
        cloud != null -> cloud.result.items.size
        frozen != null -> frozenBlocks.count { it.translatable }
        else -> liveItems.count { it.translation(translations) != null }
    }
}

/** 狀態晶片要看的數字。 */
internal fun CameraUi.progress(): CameraProgress {
    if (frozen != null) {
        val total = frozenBlocks.count { it.translatable }
        // 雲端精翻過：畫面上是雲端的結果，本機有沒有翻完不重要了
        val done = if (cloud != null) total else frozenBlocks.count { it.translatable && it.text in translations }
        return CameraProgress(frozen = true, holding = holding, analyzing = analyzing, cloudBusy = cloudBusy, cloudFound = cloudProgress, total = total, done = done)
    }
    val done = liveItems.count { it.translation(translations) != null }
    return CameraProgress(
        analyzing = analyzing,
        total = liveItems.count { it.stable || it.translation(translations) != null },
        done = done,
        seen = liveItems.isNotEmpty(),
    )
}

/** 照片上每一塊字原本的樣子（疊圖要照它畫）。要看整塊的像素，在背景執行緒呼叫。 */
internal fun photoInks(photo: Bitmap, blocks: List<OcrBlock>): List<TextInk?> = blocks.map { InkSampler.sample(photo, it) }

internal fun OverlayBlock.toItem() = OverlayItem(Rect(box.left, box.top, box.right, box.bottom), label, ink)

private fun Rect.toBox() = Box(left, top, right, bottom)

class CameraViewModel(app: Application) : AndroidViewModel(app) {
    private val g = App.graph

    private val _ui = MutableStateFlow(
        // 相機和螢幕翻譯共用同一個翻譯方向
        CameraUi(source = ScreenTranslateBus.source.value),
    )
    val ui: StateFlow<CameraUi> = _ui.asStateFlow()

    /** 畫面上的文字排隊翻譯（幾塊一起翻）。 */
    private val blocks: BlockTranslator = BlockTranslator(
        viewModelScope,
        source = _ui.value.source,
        parallel = { g.translator.blockParallel(UseCase.CAMERA, ScreenTranslateBus.source.value) },
        onError = { msg -> _ui.update { it.copy(message = msg) } },
        forget = { g.settings.current.memoryMode == MemoryMode.OFF },
    ) { text, from ->
        val t = g.translator.translate(text, from, from.other, purpose = Purpose.SIGN, useCase = UseCase.CAMERA, useCache = true)
        // 專業模式的除錯資訊：這一句是誰翻的、在哪裡算、花多久、新翻還是拿紀錄
        noteInfo(text, t.info)
        t.text
    }

    /** 即時模式：把前後幾張畫面辨識到的字對起來（辨識結果稍微不同也當成同一塊）。 */
    private val tracker = LiveTextTracker()
    @Volatile private var liveBusy = false

    /** 上一格即時畫面每一塊字的樣子：這一格沒看到的那幾塊沿用它（見 [carryInks]）。一次只有一格在辨識，所以只有一條執行緒會碰。 */
    @Volatile private var lastLive: List<Pair<LiveTextTracker.Item, TextInk?>> = emptyList()

    /** 即時辨識上一次失敗的原因：同樣的錯不要每一格都記一行。 */
    private var lastLiveError: String? = null

    private val _debug = MutableStateFlow(CameraDebug())

    /** 專業模式顯示的除錯資訊（S14）。和 [ui] 分開：它變了不用重畫譯文。 */
    internal val debug: StateFlow<CameraDebug> = _debug.asStateFlow()

    /** 「這一次使用」什麼時候開始、結束（S13）：畫面把分頁、前景背景的事件丟給它。 */
    internal val session = CameraSession(onEnter = ::enter, onLeave = ::leave)

    private fun noteInfo(text: String, info: TranslationInfo?) {
        if (info == null) return
        blocks.note(text, info)
        _debug.update { it.copy(translator = info.where) }
    }

    /** [original] 這一塊譯文自己的除錯資訊（點開放大時顯示在下面）；沒有就是 null。 */
    internal fun sentenceInfo(original: String): String? = blocks.info(original)?.line()

    /** 畫面量到的疊圖時間：把 [count] 塊譯文排好、畫上去花了 [ms] 毫秒。 */
    internal fun reportOverlay(ms: Float, count: Int) {
        _debug.update { it.copy(overlayMs = ms, overlayCount = count) }
    }

    /** 上次因為手機變熱提醒的時間和程度（不要忽冷忽熱就一直跳）。 */
    private var heatNoticeAt = 0L
    private var heatNoticeLevel = Heat.NORMAL
    private var cloudJob: Job? = null
    private var analyzeJob: Job? = null

    init {
        viewModelScope.launch {
            blocks.translations.collect { t -> _ui.update { it.copy(translations = t) } }
        }
        // 停在一張照片上時切出去，多半還會回來看：晚一點才收掉 App（見 LeaveWatch）
        viewModelScope.launch {
            _ui.map { it.frozen != null && !it.holding }.distinctUntilChanged().collect { g.photoOpen = it }
        }
        // 螢幕翻譯那邊換了方向：這裡跟著改
        viewModelScope.launch {
            ScreenTranslateBus.source.collect { setSource(it) }
        }
        // PP-OCR 出了問題、改用內建的：在畫面上說一聲（不然只有設定頁看得到）
        viewModelScope.launch {
            g.ocr.paddleError.collect { reason ->
                if (reason == null) return@collect
                AppLog.w("相機", "文字辨識模型這次不能用，改用內建的", reason)
                // 簡易模式不出現模型名稱；專業模式才寫是哪一個、去哪裡再試
                val text = if (g.settings.current.proMode) {
                    "PP-OCR 這次不能用，改用內建的 ML Kit（$reason）。可以到模型庫再試一次"
                } else {
                    "文字辨識模型這次不能用，先改用內建的（$reason）。直排的字可能比較不準"
                }
                _ui.update { it.copy(message = text) }
            }
        }
        // 每翻完一輪：更新除錯資訊，紀錄檔記一行（時間和句數，不含文字）。不是每一格畫面都記
        viewModelScope.launch {
            blocks.lastRound.collect { round ->
                if (round == null) return@collect
                val d = _debug.updateAndGet { it.copy(round = round, counts = g.memory.counts(UseCase.CAMERA)) }
                AppLog.i("相機", d.logLine())
            }
        }
        // 手機變熱：即時翻譯放慢（看 liveIntervalMs）、很熱就先暫停（看 wantsLiveFrame），並提醒一次
        viewModelScope.launch {
            g.thermal.heat.collect { h -> onHeat(h) }
        }
        // 名詞表改了：畫面上的譯文都用新的名詞表重翻
        viewModelScope.launch {
            g.glossary.version.drop(1).collect { blocks.reset() }
        }
        // 「即時／按住」也可能是在螢幕翻譯的浮動按鈕上切換的，所以用觀察的，不只看這一頁的按鈕
        viewModelScope.launch {
            g.settings.state.map { it.holdToTranslate }.distinctUntilChanged().drop(1).collect { onHoldModeChanged() }
        }
    }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    fun consumeSaved() = _ui.update { it.copy(savedPhoto = null) }

    /** 相機的「這一次使用」正在進行（見 [enter]、[leave]）。 */
    private var inSession = false

    /** 進入相機分頁：「記住翻過的句子」的這一次使用從這裡開始。 */
    fun enter() {
        if (inSession) return
        inSession = true
        g.memory.begin(UseCase.CAMERA)
        _debug.update { it.copy(counts = g.memory.counts(UseCase.CAMERA)) }
        AppLog.i("相機", "進入・${_ui.value.source.label} → ${_ui.value.source.other.label}・紀錄：${g.settings.current.memoryMode.label}")
    }

    /**
     * 離開相機分頁（切到別的分頁、App 退到背景）：這一次使用結束，記憶體裡的紀錄清空。
     * 從相簿選照片、系統的權限視窗不算離開（由 [session] 判斷，不會叫到這裡）。
     */
    fun leave() {
        if (!inSession) return
        inSession = false
        val c = g.memory.counts(UseCase.CAMERA)
        g.memory.end(UseCase.CAMERA)
        // 跨次保留時畫面上的譯文留著也沒關係（本來就會從紀錄拿）；其餘兩種要清掉，回來才會重翻
        if (g.settings.current.memoryMode != MemoryMode.KEEP && _ui.value.frozen == null) {
            blocks.forgetAll()
            tracker.reset()
            lastLive = emptyList()
            _ui.update { it.copy(translations = emptyMap(), liveItems = emptyList(), liveInks = emptyList()) }
        }
        _debug.update { it.copy(counts = c) }
        AppLog.i("相機", "離開・${c.label()}")
    }

    override fun onCleared() {
        leave()
        g.photoOpen = false
        super.onCleared()
    }

    fun setSource(lang: Lang) {
        if (lang == _ui.value.source) return
        blocks.setSource(lang)
        // 螢幕翻譯（另一個服務）也跟著換方向
        ScreenTranslateBus.source.value = lang
        tracker.reset()
        lastLive = emptyList()
        _ui.update { it.copy(source = lang, translations = emptyMap(), liveItems = emptyList(), liveInks = emptyList(), cloud = null) }
        _ui.value.frozen?.let { analyzeFrozen(it) }
    }

    /** 切換「即時翻譯／按住翻譯」。 */
    fun setHoldToTranslate(on: Boolean) {
        if (g.settings.current.holdToTranslate != on) g.settings.update { it.copy(holdToTranslate = on) }
    }

    private fun onHoldModeChanged() {
        if (_ui.value.holding) unfreeze()
        // 換模式：把即時模式貼在畫面上的譯文清掉
        tracker.reset()
        lastLive = emptyList()
        if (_ui.value.frozen == null) blocks.want(emptyList())
        _ui.update { it.copy(liveItems = emptyList(), liveInks = emptyList()) }
    }

    /**
     * 即時模式現在要不要新的一張畫面（上一張還在辨識、或畫面暫停中就不用，省得白抓一張）。
     * 手機很熱時先暫停即時翻譯（按快門、按住翻譯照樣可以用）。
     */
    fun wantsLiveFrame(): Boolean =
        !liveBusy && _ui.value.frozen == null && !g.settings.current.holdToTranslate && g.thermal.heat.value != Heat.HOT

    /** 即時模式：隔多久再取下一張畫面（辨識本身的時間另計）。手機有點熱時拉長。 */
    fun liveIntervalMs(): Long {
        val base = _ui.value.let { LiveTextTracker.nextIntervalMs(it.liveItems, it.translations) }
        return if (g.thermal.heat.value != Heat.NORMAL) maxOf(base * HOT_SLOWDOWN, HOT_MIN_INTERVAL_MS) else base
    }

    /** 手機的溫度狀態變了：即時翻譯時提醒一次（設定可以關掉）。 */
    private fun onHeat(h: Heat) {
        if (h == Heat.NORMAL || !g.settings.current.heatReminder || g.settings.current.holdToTranslate) return
        val now = SystemClock.uptimeMillis()
        // 同一級的提醒隔一陣子才再跳；變得更熱就馬上說
        if (h <= heatNoticeLevel && now - heatNoticeAt < HEAT_NOTICE_GAP_MS) return
        heatNoticeLevel = h
        heatNoticeAt = now
        val text = if (h == Heat.HOT) {
            "手機很熱，即時翻譯先暫停，降溫後會自動繼續。拍照、按住翻譯照樣可以用"
        } else {
            "手機有點熱，即時翻譯放慢了一點。不用時先離開相機可以降溫"
        }
        _ui.update { it.copy(message = text) }
    }

    /** 即時模式：處理一張預覽畫面（座標與預覽畫面相同）。忙碌時直接丟掉這張。 */
    fun processLiveFrame(frame: Bitmap) {
        if (liveBusy || _ui.value.frozen != null || g.settings.current.holdToTranslate) {
            frame.recycle()
            return
        }
        liveBusy = true
        viewModelScope.launch(Dispatchers.Default) {
            var cancelled = false
            try {
                val found = g.ocr.recognize(frame, _ui.value.source, UseCase.CAMERA, g.settings.current.mergeVertical)
                val timing = g.ocr.lastTiming.value
                if (_ui.value.frozen != null || g.settings.current.holdToTranslate) return@launch
                // 連續兩張都看到（位置差不多、文字大部分相同）才翻譯，避免鏡頭晃動時一直翻到辨識錯的字
                val wanted = found.filter { it.translatable }
                tracker.update(wanted.map { ScreenText(it.box.toBox(), it.text) })
                blocks.want(tracker.wanted(blocks.translations.value, blocks.failedTexts))
                val items = tracker.items()
                // 原文的樣子從辨識用的這一格畫面取（每一輪辨識取一次，不是每畫一格都取）：只取已經確認、會畫出來的那幾塊
                val byBox = wanted.associateBy { it.box.toBox() }
                val inks = carryInks(items, lastLive) { item ->
                    if (item.stable) byBox[item.box]?.let { InkSampler.sample(frame, it) } else null
                }
                lastLive = items.zip(inks)
                _ui.update { if (it.frozen != null) it else it.copy(liveItems = items, liveInks = inks) }
                _debug.update { it.copy(ocr = timing) }
                lastLiveError = null
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (e: Throwable) {
                // 下一格會再試；同樣的錯只記一次
                val why = e.message ?: e.javaClass.simpleName
                if (why != lastLiveError) {
                    lastLiveError = why
                    AppLog.e("相機", "即時辨識失敗：$why", e, where = "階段：辨識（即時）\n畫面：${frame.width}×${frame.height}")
                }
            } finally {
                // 取消時辨識可能還在別的執行緒讀這張圖：不能收掉，留給系統回收
                if (!cancelled) frame.recycle()
                liveBusy = false
            }
        }
    }

    /** 拍下目前畫面（或從相簿選的照片），完整辨識並翻譯所有文字。 */
    fun freeze(bitmap: Bitmap) {
        // 還在讀的相簿照片不要了：讀好時會蓋掉這一張
        loadJob?.cancel()
        // 舊照片不手動 recycle：辨識或雲端精翻可能還在用它，交給 GC 回收
        cloudJob?.cancel()
        _ui.update {
            it.copy(frozen = bitmap, holding = false, frozenBlocks = emptyList(), frozenInks = emptyList(), liveItems = emptyList(), liveInks = emptyList(), cloud = null)
        }
        analyzeFrozen(bitmap)
    }

    /** 「按住翻譯」：按下按鈕，暫停在目前的畫面並開始翻譯。 */
    fun holdStart(bitmap: Bitmap?) {
        if (bitmap == null || _ui.value.frozen != null) return
        loadJob?.cancel()
        cloudJob?.cancel()
        _ui.update {
            it.copy(frozen = bitmap, holding = true, frozenBlocks = emptyList(), frozenInks = emptyList(), liveItems = emptyList(), liveInks = emptyList(), cloud = null)
        }
        analyzeFrozen(bitmap)
    }

    /** 「按住翻譯」：放開按鈕，回到即時畫面。 */
    fun holdEnd() {
        if (_ui.value.holding) unfreeze()
    }

    /** 第幾次辨識定格的照片。同一張照片換了語言也算新的一次：舊的結果都不要了。 */
    @Volatile
    private var analyzeTurn = 0

    private fun analyzeFrozen(bitmap: Bitmap) {
        val turn = ++analyzeTurn
        // 已經放開按鈕、換了照片或語言：這次的結果不要了
        fun current(s: CameraUi) = analyzeTurn == turn && s.frozen === bitmap
        _ui.update { it.copy(analyzing = true) }
        analyzeJob?.cancel()
        analyzeJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val found = g.ocr.recognize(bitmap, _ui.value.source, UseCase.CAMERA, g.settings.current.mergeVertical, thorough = true)
                val timing = g.ocr.lastTiming.value
                // 由上而下、由左而右排好，清單比較好讀
                val sorted = found.sortedWith(compareBy({ it.box.top / 40 }, { it.box.left }))
                // 定格用完整的這張照片取原文的樣子（底色、字色、霧），譯文照它疊上去
                val inks = photoInks(bitmap, sorted)
                _debug.update { it.copy(ocr = timing) }
                AppLog.i("相機", "定格・${bitmap.width}×${bitmap.height}・辨識到 ${sorted.size} 塊（要翻 ${sorted.count { it.translatable }} 塊）" + (timing?.let { "・${TranslationInfo.seconds(it.totalMs)}・${it.engine}" } ?: ""))
                _ui.update {
                    if (!current(it)) return@update it
                    it.copy(
                        frozenBlocks = sorted,
                        frozenInks = inks,
                        analyzing = false,
                        // 按住翻譯時直接在畫面上提示，不跳訊息
                        message = if (sorted.isEmpty() && !it.holding) "沒有找到文字，可以靠近一點再拍，或用「雲端精翻」" else null,
                    )
                }
                if (current(_ui.value)) blocks.want(sorted.filter { it.translatable }.map { it.text })
            } catch (e: CancellationException) {
                _ui.update { if (current(it)) it.copy(analyzing = false) else it }
                throw e
            } catch (e: Throwable) {
                val msg = "文字辨識失敗：${e.message ?: "原因不明"}。可以再拍一次試試"
                AppLog.e("相機", "定格辨識失敗", e, user = msg, where = "階段：辨識（定格）\n照片：${bitmap.width}×${bitmap.height}")
                _ui.update { if (current(it)) it.copy(analyzing = false, message = msg) else it }
            }
        }
    }

    private var loadJob: Job? = null

    fun loadImage(uri: Uri) {
        // 又選了一張：前一張不要了，不然比較慢讀好的舊照片會蓋掉新的
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    val src = ImageDecoder.createSource(getApplication<Application>().contentResolver, uri)
                    ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        val w = info.size.width
                        val h = info.size.height
                        val scale = minOf(1f, 2400f / maxOf(w, h))
                        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                }.getOrNull()
            }
            if (bmp == null) {
                _ui.update { it.copy(message = "無法開啟這張照片") }
            } else {
                loadJob = null // 讀好了：freeze() 只取消別的
                freeze(bmp)
            }
        }
    }

    fun unfreeze() {
        cloudJob?.cancel()
        analyzeJob?.cancel()
        _ui.update {
            it.copy(frozen = null, holding = false, frozenBlocks = emptyList(), frozenInks = emptyList(), analyzing = false, cloud = null, cloudBusy = false)
        }
        blocks.want(emptyList())
        tracker.reset()
        lastLive = emptyList()
    }

    /** 把照片送給雲端 AI：一次完成辨識、翻譯與補充說明（菜單、告示特別好用）。 */
    fun cloudTranslate() {
        val bitmap = _ui.value.frozen ?: return
        val s = g.settings.current
        if (!s.cloudReady) {
            _ui.update { it.copy(message = "雲端精翻需要你自己的 API 金鑰，還沒有設定") }
            return
        }
        val cfg = s.cloudConfig()
        cloudJob?.cancel()
        _ui.update { it.copy(cloudBusy = true, cloudProgress = 0) }
        cloudJob = viewModelScope.launch {
            // 送出去的大小（只是算數字）；失敗時紀錄檔也要寫，所以放在 try 外面
            val (w, h) = SignPhoto.targetSize(bitmap.width, bitmap.height)
            try {
                val b64 = withContext(Dispatchers.Default) {
                    val scaled = if (w != bitmap.width || h != bitmap.height) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    if (scaled != bitmap) scaled.recycle()
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                }
                val result = g.cloud.translateImage(cfg, b64, w, h) { n ->
                    _ui.update { it.copy(cloudProgress = n) }
                }
                val tw = if (s.forceTaiwanChinese) {
                    result.copy(
                        scene = g.openCC.s2twp(result.scene),
                        summary = g.openCC.s2twp(result.summary),
                        items = result.items.map { it.copy(translation = g.openCC.s2twp(it.translation), note = g.openCC.s2twp(it.note)) },
                    )
                } else {
                    result
                }
                // 雲端回來的是每一項的框：到照片上那個位置取原文的樣子，譯文才能照同一套畫法疊上去
                val inks = withContext(Dispatchers.Default) {
                    val sx = bitmap.width.toFloat() / w
                    val sy = bitmap.height.toFloat() / h
                    tw.items.map { item ->
                        val b = cloudBox(item.x1, item.y1, item.x2, item.y2, sx, sy)
                        InkSampler.sample(bitmap, OcrBlock(item.original, Rect(b.left, b.top, b.right, b.bottom), emptyList(), true))
                    }
                }
                AppLog.i("相機", "雲端精翻完成・${tw.items.size} 句・${s.cloudProvider.shortName}")
                _ui.update { if (it.frozen === bitmap) it.copy(cloud = CloudPhoto(tw, w, h, inks), cloudBusy = false) else it.copy(cloudBusy = false) }
            } catch (e: CancellationException) {
                _ui.update { it.copy(cloudBusy = false) }
                throw e
            } catch (e: Throwable) {
                val msg = e.message ?: "雲端翻譯失敗"
                AppLog.e("相機", "雲端精翻失敗", e, user = msg, where = "階段：雲端精翻\n服務：${s.cloudProvider.shortName}\n照片：${w}×$h")
                _ui.update { it.copy(cloudBusy = false, message = msg) }
            }
        }
    }

    fun retryFailed() = blocks.retryFailed()

    /**
     * 存成圖片：把定格的這張照片和畫面上疊好的譯文合成一張，存到相簿的「Pictures／App 名稱」（不需要權限）。
     * 存的就是看到的那一張——同一組譯文、同一套畫法、同一個 [dp]（一個 dp 等於照片上幾個像素，由畫面照顯示的倍率算）；
     * 雲端精翻過就是精翻後的。原圖不另外存。合成和寫檔都在背景做。
     */
    fun savePhoto(dp: Float) {
        val now = _ui.value
        val photo = now.frozen ?: return
        if (now.saving || now.holding) return
        val items = now.overlayBlocks().map { it.toItem() }
        val app = getApplication<Application>()
        val album = app.getString(R.string.app_name)
        _ui.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                val t0 = SystemClock.elapsedRealtime()
                val uri = withContext(Dispatchers.Default) {
                    val image = OverlayRenderer.flatten(photo, items, dp)
                    try {
                        withContext(Dispatchers.IO) { PhotoSaver.save(app, image, savedPhotoName(album, System.currentTimeMillis()), album) }
                    } finally {
                        image.recycle()
                    }
                }
                AppLog.i("相機", "存成圖片・${photo.width}×${photo.height}・${items.size} 塊譯文・${TranslationInfo.seconds(SystemClock.elapsedRealtime() - t0)}")
                _ui.update { it.copy(saving = false, savedPhoto = uri) }
            } catch (e: CancellationException) {
                _ui.update { it.copy(saving = false) }
                throw e
            } catch (e: Throwable) {
                // OutOfMemoryError 也接：照片很大時複製一份可能放不下，不能讓 App 整個關掉
                val msg = "沒辦法存成圖片：${e.message ?: "原因不明"}。可以再按一次試試"
                AppLog.e("相機", "存成圖片失敗", e, user = msg, where = "階段：存成圖片\n照片：${photo.width}×${photo.height}・${items.size} 塊譯文")
                _ui.update { it.copy(saving = false, message = msg) }
            }
        }
    }

    private companion object {
        /** 手機有點熱時，即時翻譯取畫面的間隔拉長幾倍、最少隔多久；同一級的提醒隔多久才再跳。 */
        const val HOT_SLOWDOWN = 2
        const val HOT_MIN_INTERVAL_MS = 1200L
        const val HEAT_NOTICE_GAP_MS = 5 * 60_000L
    }
}
