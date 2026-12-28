package tw.jptranslator.ui.camera

import android.app.Application
import tw.jptranslator.core.MemoryMode
import tw.jptranslator.core.AppLog
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.models.UseCase
import tw.jptranslator.App
import tw.jptranslator.core.Heat
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.cloud.SignPhoto
import tw.jptranslator.engine.cloud.SignResult
import tw.jptranslator.engine.cloud.cloudConfig
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.translate.BlockTranslator
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.LiveTextTracker
import tw.jptranslator.engine.vision.ScreenText
import tw.jptranslator.engine.translate.Purpose
import tw.jptranslator.service.ScreenTranslateBus
import java.io.ByteArrayOutputStream

data class CloudPhoto(
    val result: SignResult,
    /** 送給雲端的影像大小（結果的座標以此為準） */
    val width: Int,
    val height: Int,
)

data class CameraUi(
    /** 照片上文字的語言（日→中 或 中→日） */
    val source: Lang = Lang.JA,
    val frozen: Bitmap? = null,
    /** 「按住翻譯」模式下正按著按鈕：畫面暫停中，放開就回到即時畫面 */
    val holding: Boolean = false,
    /** 即時模式：畫面上追蹤中的每一塊字（位置會跟著畫面更新）。 */
    val liveItems: List<LiveTextTracker.Item> = emptyList(),
    val frozenBlocks: List<OcrBlock> = emptyList(),
    val translations: Map<String, String> = emptyMap(),
    val analyzing: Boolean = false,
    val cloud: CloudPhoto? = null,
    val cloudBusy: Boolean = false,
    val cloudProgress: Int = 0,
    val message: String? = null,
)

class CameraViewModel(app: Application) : AndroidViewModel(app) {
    private val g = App.graph

    private val _ui = MutableStateFlow(
        // 相機和螢幕翻譯共用同一個翻譯方向
        CameraUi(source = ScreenTranslateBus.source.value),
    )
    val ui: StateFlow<CameraUi> = _ui.asStateFlow()

    /** 畫面上的文字排隊翻譯（幾塊一起翻）。 */
    private val blocks = BlockTranslator(
        viewModelScope,
        source = _ui.value.source,
        parallel = { g.translator.blockParallel(UseCase.CAMERA, ScreenTranslateBus.source.value) },
        onError = { msg -> _ui.update { it.copy(message = msg) } },
        forget = { g.settings.current.memoryMode == MemoryMode.OFF },
    ) { text, from ->
        g.translator.translate(text, from, from.other, purpose = Purpose.SIGN, useCase = UseCase.CAMERA, useCache = true).text
    }
    /** 即時模式：把前後幾張畫面辨識到的字對起來（辨識結果稍微不同也當成同一塊）。 */
    private val tracker = LiveTextTracker()
    @Volatile private var liveBusy = false

    /** 上次因為手機變熱提醒的時間和程度（不要忽冷忽熱就一直跳）。 */
    private var heatNoticeAt = 0L
    private var heatNoticeLevel = Heat.NORMAL
    private var cloudJob: Job? = null
    private var analyzeJob: Job? = null

    init {
        viewModelScope.launch {
            blocks.translations.collect { t -> _ui.update { it.copy(translations = t) } }
        }
        // 螢幕翻譯那邊換了方向：這裡跟著改
        viewModelScope.launch {
            ScreenTranslateBus.source.collect { setSource(it) }
        }
        // PP-OCR 出了問題、改用內建的：在畫面上說一聲（不然只有設定頁看得到）
        viewModelScope.launch {
            g.ocr.paddleError.collect { reason ->
                if (reason != null) _ui.update { it.copy(message = "PP-OCR 這次不能用，改用內建的 ML Kit（$reason）。可以到「設定 → 模型」再試一次") }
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

    /** 相機的「這一次使用」正在進行（見 [enter]、[leave]）。 */
    private var inSession = false

    /** 進入相機分頁：「記住翻過的句子」的這一次使用從這裡開始。 */
    fun enter() {
        if (inSession) return
        inSession = true
        g.memory.begin(UseCase.CAMERA)
        AppLog.i("相機", "進入・${_ui.value.source.label} → ${_ui.value.source.other.label}・紀錄：${g.settings.current.memoryMode.label}")
    }

    /**
     * 離開相機分頁（切到別的分頁、App 退到背景）：這一次使用結束，記憶體裡的紀錄清空。
     * 從相簿選照片、系統的權限視窗不算離開（由畫面判斷，不會叫到這裡）。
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
            _ui.update { it.copy(translations = emptyMap(), liveItems = emptyList()) }
        }
        AppLog.i("相機", "離開・${c.label()}")
    }

    override fun onCleared() {
        leave()
        super.onCleared()
    }

    fun setSource(lang: Lang) {
        if (lang == _ui.value.source) return
        blocks.setSource(lang)
        // 螢幕翻譯（另一個服務）也跟著換方向
        ScreenTranslateBus.source.value = lang
        tracker.reset()
        _ui.update { it.copy(source = lang, translations = emptyMap(), liveItems = emptyList(), cloud = null) }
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
        if (_ui.value.frozen == null) blocks.want(emptyList())
        _ui.update { it.copy(liveItems = emptyList()) }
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
        val now = android.os.SystemClock.uptimeMillis()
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
            try {
                val found = g.ocr.recognize(frame, _ui.value.source, UseCase.CAMERA, g.settings.current.mergeVertical)
                if (_ui.value.frozen != null || g.settings.current.holdToTranslate) return@launch
                // 連續兩張都看到（位置差不多、文字大部分相同）才翻譯，避免鏡頭晃動時一直翻到辨識錯的字
                tracker.update(
                    found.filter { it.translatable }
                        .map { ScreenText(Box(it.box.left, it.box.top, it.box.right, it.box.bottom), it.text) },
                )
                blocks.want(tracker.wanted(blocks.translations.value, blocks.failedTexts))
                val items = tracker.items()
                _ui.update { it.copy(liveItems = items) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            } finally {
                frame.recycle()
                liveBusy = false
            }
        }
    }

    /** 拍下目前畫面（或從相簿選的照片），完整辨識並翻譯所有文字。 */
    fun freeze(bitmap: Bitmap) {
        // 舊照片不手動 recycle：辨識或雲端精翻可能還在用它，交給 GC 回收
        cloudJob?.cancel()
        _ui.update {
            it.copy(frozen = bitmap, holding = false, frozenBlocks = emptyList(), liveItems = emptyList(), cloud = null)
        }
        analyzeFrozen(bitmap)
    }

    /** 「按住翻譯」：按下按鈕，暫停在目前的畫面並開始翻譯。 */
    fun holdStart(bitmap: Bitmap?) {
        if (bitmap == null || _ui.value.frozen != null) return
        cloudJob?.cancel()
        _ui.update {
            it.copy(frozen = bitmap, holding = true, frozenBlocks = emptyList(), liveItems = emptyList(), cloud = null)
        }
        analyzeFrozen(bitmap)
    }

    /** 「按住翻譯」：放開按鈕，回到即時畫面。 */
    fun holdEnd() {
        if (_ui.value.holding) unfreeze()
    }

    private fun analyzeFrozen(bitmap: Bitmap) {
        _ui.update { it.copy(analyzing = true) }
        analyzeJob?.cancel()
        analyzeJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val found = g.ocr.recognize(bitmap, _ui.value.source, UseCase.CAMERA, g.settings.current.mergeVertical, thorough = true)
                // 由上而下、由左而右排好，清單比較好讀
                val sorted = found.sortedWith(compareBy({ it.box.top / 40 }, { it.box.left }))
                _ui.update {
                    // 已經放開按鈕（或換了照片）：這次的結果不要了
                    if (it.frozen !== bitmap) return@update it
                    it.copy(
                        frozenBlocks = sorted,
                        analyzing = false,
                        // 按住翻譯時直接在畫面上提示，不跳訊息
                        message = if (sorted.isEmpty() && !it.holding) "沒有找到文字，可以靠近一點再拍，或用「雲端精翻」" else null,
                    )
                }
                if (_ui.value.frozen === bitmap) blocks.want(sorted.filter { it.translatable }.map { it.text })
            } catch (e: CancellationException) {
                _ui.update { it.copy(analyzing = false) }
                throw e
            } catch (e: Throwable) {
                _ui.update { it.copy(analyzing = false, message = "文字辨識失敗：${e.message}") }
            }
        }
    }

    fun loadImage(uri: Uri) {
        viewModelScope.launch {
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
                freeze(bmp)
            }
        }
    }

    fun unfreeze() {
        cloudJob?.cancel()
        analyzeJob?.cancel()
        _ui.update {
            it.copy(frozen = null, holding = false, frozenBlocks = emptyList(), analyzing = false, cloud = null, cloudBusy = false)
        }
        blocks.want(emptyList())
        tracker.reset()
    }

    /** 把照片送給雲端 AI：一次完成辨識、翻譯與補充說明（菜單、告示特別好用）。 */
    fun cloudTranslate() {
        val bitmap = _ui.value.frozen ?: return
        val s = g.settings.current
        if (!s.cloudReady) {
            _ui.update { it.copy(message = "請先到「設定 → 翻譯引擎」設定雲端服務，才能使用雲端精翻") }
            return
        }
        val cfg = s.cloudConfig()
        cloudJob?.cancel()
        _ui.update { it.copy(cloudBusy = true, cloudProgress = 0) }
        cloudJob = viewModelScope.launch {
            try {
                val (w, h) = SignPhoto.targetSize(bitmap.width, bitmap.height)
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
                _ui.update { it.copy(cloud = CloudPhoto(tw, w, h), cloudBusy = false) }
            } catch (e: CancellationException) {
                _ui.update { it.copy(cloudBusy = false) }
                throw e
            } catch (e: Throwable) {
                _ui.update { it.copy(cloudBusy = false, message = e.message ?: "雲端翻譯失敗") }
            }
        }
    }

    fun retryFailed() = blocks.retryFailed()

    private companion object {
        /** 手機有點熱時，即時翻譯取畫面的間隔拉長幾倍、最少隔多久；同一級的提醒隔多久才再跳。 */
        const val HOT_SLOWDOWN = 2
        const val HOT_MIN_INTERVAL_MS = 1200L
        const val HEAT_NOTICE_GAP_MS = 5 * 60_000L
    }
}
