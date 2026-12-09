package tw.jptranslator.ui.camera

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.cloud.SignPhoto
import tw.jptranslator.engine.cloud.SignResult
import tw.jptranslator.engine.cloud.cloudConfig
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.translate.Purpose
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
    val liveBlocks: List<OcrBlock> = emptyList(),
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

    private val _ui = MutableStateFlow(CameraUi())
    val ui: StateFlow<CameraUi> = _ui.asStateFlow()

    /** 目前畫面上需要翻譯的文字（依重要程度排序）。 */
    private val wanted = MutableStateFlow<List<String>>(emptyList())
    private val failed = HashSet<String>()
    private var previousTexts: Set<String> = emptySet()
    @Volatile private var liveBusy = false
    private var cloudJob: Job? = null
    private var analyzeJob: Job? = null

    init {
        // 翻譯工作：一次翻一塊，翻完再看畫面上還有什麼沒翻
        viewModelScope.launch {
            while (true) {
                val next = nextWanted() ?: run {
                    wanted.first { list -> list.any { needsTranslation(it) } }
                    null
                } ?: continue
                val src = _ui.value.source
                try {
                    val t = g.translator.translate(next, src, src.other, purpose = Purpose.SIGN, useCache = true)
                    _ui.update { it.copy(translations = it.translations + (next to t.text)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    failed += next
                    _ui.update { it.copy(message = e.message) }
                }
            }
        }
    }

    private fun needsTranslation(text: String) = text !in _ui.value.translations && text !in failed

    private fun nextWanted(): String? = wanted.value.firstOrNull { needsTranslation(it) }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    fun setSource(lang: Lang) {
        if (lang == _ui.value.source) return
        failed.clear()
        previousTexts = emptySet()
        _ui.update { it.copy(source = lang, translations = emptyMap(), liveBlocks = emptyList(), cloud = null) }
        _ui.value.frozen?.let { analyzeFrozen(it) }
    }

    /** 即時模式：處理一張預覽畫面（座標與預覽畫面相同）。忙碌時直接丟掉這張。 */
    fun processLiveFrame(frame: Bitmap) {
        if (liveBusy || _ui.value.frozen != null) {
            frame.recycle()
            return
        }
        liveBusy = true
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val blocks = g.ocr.recognize(InputImage.fromBitmap(frame, 0), _ui.value.source)
                if (_ui.value.frozen != null) return@launch
                // 連續兩張都看到一樣的文字才翻譯，避免鏡頭晃動時一直翻到辨識錯的字
                val texts = blocks.map { it.text }.toSet()
                val stable = blocks.filter { it.translatable && it.text in previousTexts }
                previousTexts = texts
                wanted.value = stable.sortedByDescending { it.box.width() * it.box.height() }.take(10).map { it.text }
                _ui.update { it.copy(liveBlocks = blocks) }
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
        _ui.update { it.copy(frozen = bitmap, frozenBlocks = emptyList(), liveBlocks = emptyList(), cloud = null) }
        analyzeFrozen(bitmap)
    }

    private fun analyzeFrozen(bitmap: Bitmap) {
        _ui.update { it.copy(analyzing = true) }
        analyzeJob?.cancel()
        analyzeJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val blocks = g.ocr.recognize(InputImage.fromBitmap(bitmap, 0), _ui.value.source)
                // 由上而下、由左而右排好，清單比較好讀
                val sorted = blocks.sortedWith(compareBy({ it.box.top / 40 }, { it.box.left }))
                _ui.update {
                    it.copy(
                        frozenBlocks = sorted,
                        analyzing = false,
                        message = if (sorted.isEmpty()) "沒有找到文字，可以靠近一點再拍，或用「雲端精翻」" else null,
                    )
                }
                wanted.value = sorted.filter { it.translatable }.map { it.text }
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
        _ui.update { it.copy(frozen = null, frozenBlocks = emptyList(), cloud = null, cloudBusy = false) }
        wanted.value = emptyList()
        previousTexts = emptySet()
    }

    /** 把照片送給雲端 AI：一次完成辨識、翻譯與補充說明（菜單、告示特別好用）。 */
    fun cloudTranslate() {
        val bitmap = _ui.value.frozen ?: return
        val s = g.settings.current
        if (!s.cloudReady) {
            _ui.update { it.copy(message = "請先到「設定」選擇雲端服務並輸入 API Key，才能使用雲端精翻") }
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

    fun retryFailed() {
        failed.clear()
        // StateFlow 遇到相同內容不會通知，先清空再放回去，翻譯工作才會醒來重試
        val current = wanted.value
        wanted.value = emptyList()
        wanted.value = current
    }
}
