package tw.jptranslator.engine.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tw.jptranslator.core.Lang
import tw.jptranslator.core.NativeGuard
import tw.jptranslator.engine.ocr.paddle.OcrModel
import tw.jptranslator.engine.ocr.paddle.OrtModel
import tw.jptranslator.engine.ocr.paddle.PaddleKeys
import tw.jptranslator.engine.ocr.paddle.PaddleLayout
import tw.jptranslator.engine.ocr.paddle.PaddleParams
import tw.jptranslator.engine.ocr.paddle.PaddleOcr
import tw.jptranslator.engine.ocr.paddle.Pixels
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.LooseLine
import tw.jptranslator.engine.vision.TextGroup
import tw.jptranslator.engine.vision.TextLayout
import tw.jptranslator.engine.vision.TextLine
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.ModelChooser
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/** 照片裡的一塊文字。座標是送進辨識的影像上的像素座標（已考慮旋轉）。 */
data class OcrBlock(
    val text: String,
    val box: Rect,
    val lineBoxes: List<Rect>,
    /** 這塊文字是否需要翻譯（純數字、英數代號就不用） */
    val translatable: Boolean,
)

/** 最近一次文字辨識花的時間，給「慢在哪裡」的顯示用。 */
data class OcrTiming(
    /** 用哪一套引擎、在哪裡算，例如「PP-OCRv6 漫畫版・NPU」。 */
    val engine: String,
    val totalMs: Long,
    val detMs: Long = 0,
    val recMs: Long = 0,
    val lines: Int = 0,
)

/**
 * 離線文字辨識。有兩套引擎，在「設定 → 文字辨識」選：
 * - Google ML Kit：內建在 App 裡，很快，橫排的字很準；直排的漫畫對話框常把相鄰的欄橫著讀。
 * - PP-OCRv6：要另外下載，一欄一欄框出來再讀，直排準很多。
 *
 * PP-OCRv6 載入或執行失敗時，這次開 App 就改回 ML Kit（原因放在 [paddleError]），不會讓翻譯整個停擺。
 */
class OcrEngine(
    private val models: ModelManager,
    private val chooser: ModelChooser,
    /** 放到 NPU 上算；沒有打包 NPU 的版本是 null。 */
    val npu: NpuOcr? = null,
) {

    private val japanese by lazy { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) }
    private val chinese by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }

    private class Loaded(val specId: String, val det: OcrModel, val rec: OcrModel, val ocr: PaddleOcr, val npu: NpuOcr.Attached?)

    private val paddleLock = Mutex()

    @Volatile
    private var paddle: Loaded? = null

    private val _paddleError = MutableStateFlow<String?>(null)

    /** PP-OCR 這次開 App 不能用的原因；null 是正常（或還沒用過）。 */
    val paddleError: StateFlow<String?> = _paddleError.asStateFlow()

    private val _lastTiming = MutableStateFlow<OcrTiming?>(null)
    val lastTiming: StateFlow<OcrTiming?> = _lastTiming.asStateFlow()

    init {
        // 上次 App 被關掉時正在跑 PP-OCR：這次先用內建的，避免一用相機就又閃退。
        // 只停用這一次、不改設定：即時模式幾乎隨時都在辨識，App 因為別的原因被關掉（翻譯模型出錯、記憶體不足）
        // 也會算到這裡來，所以讓使用者按「再試一次」就能恢復。
        // 正在 NPU 上算的話，只停用 NPU，照樣用 PP-OCR（CPU）。
        if (NativeGuard.interrupted.any { NPU_STEP in it }) {
            npu?.disable("上次 App 意外關閉時正在用 NPU 做這件事，這次先用 CPU。不確定是不是它造成的，可以再試一次")
        } else if (NativeGuard.interrupted.any { OCR_STEP in it }) {
            Log.w(TAG, "上次在文字辨識時被關閉，這次先用內建的 ML Kit")
            _paddleError.value = "上次 App 意外關閉時正在用它，這次先改用內建的。不確定是不是它造成的，可以再試一次"
        }
    }

    /** [useCase] 會用的 PP-OCR 模型；選到的是內建的、或這次已經失敗過，就是 null。 */
    private fun paddleSpec(useCase: UseCase): ModelSpec? {
        if (_paddleError.value != null) return null
        return chooser.choose(useCase, ModelSlot.OCR).spec?.takeIf { !it.bundled }
    }

    /** [useCase] 實際會用哪一套引擎（顯示用）。 */
    fun active(useCase: UseCase): ModelSpec = paddleSpec(useCase) ?: ModelCatalog.ocr.first { it.bundled }

    /** [spec] 可以放到 NPU 上算：只有在手機的 NPU 上實測過的漫畫版。 */
    fun npuFor(spec: ModelSpec): Boolean = npu != null && spec.id == ModelCatalog.OCR_MANGA

    /** 要開始用相機或螢幕翻譯了：先把模型載好（包含上次編譯好的 NPU 版）。 */
    suspend fun prepare(useCase: UseCase) {
        val spec = paddleSpec(useCase) ?: return
        try {
            paddleLock.withLock { withContext(Dispatchers.Default) { ensurePaddle(spec) } }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // 真的要用的時候會再試一次，那時才記下原因
            Log.w(TAG, "預先載入 PP-OCR 失敗", t)
        }
    }

    /** 使用者重新選了引擎：之前的失敗紀錄清掉，再給它一次機會。 */
    fun retryPaddle() {
        _paddleError.value = null
    }

    /**
     * 辨識 [bitmap] 上的文字。
     * [mergeVertical]：把直排文字（漫畫對話框）緊鄰的欄合併成一塊再翻譯；只對日文有意義。
     * [thorough]：拍下來的照片、暫停的畫面，可以多花一點時間把小字也讀完；即時模式不用（要快）。
     */
    suspend fun recognize(
        bitmap: Bitmap,
        source: Lang,
        useCase: UseCase,
        mergeVertical: Boolean = true,
        thorough: Boolean = false,
    ): List<OcrBlock> {
        val merge = mergeVertical && source == Lang.JA
        val spec = paddleSpec(useCase)
        // 已經改用內建的了：把 PP-OCR 佔的記憶體放掉
        if (spec == null && paddle != null) release()
        spec?.let {
            // 先把像素複製出來：之後呼叫端回收這張圖也沒關係。這一步出錯（圖已經被回收）不是引擎的問題，照常往外丟
            val pixels = toPixels(bitmap)
            try {
                return recognizePaddle(spec, pixels, merge, if (thorough) PaddleOcr.MAX_LINES_THOROUGH else PaddleOcr.MAX_LINES)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // 包含 Error（找不到原生函式庫、記憶體不足）：記下原因，這次改用內建的
                Log.e(TAG, "PP-OCR 失敗，改用 ML Kit", t)
                _paddleError.value = t.message ?: t.javaClass.simpleName
                // 等其他正在進行的辨識結束再放掉模型（release 會排隊）
                release()
            }
        }
        val start = System.nanoTime()
        val client = if (source == Lang.ZH) chinese else japanese
        val result = client.process(InputImage.fromBitmap(bitmap, 0)).await()
        val blocks = toBlocks(result, merge)
        _lastTiming.value = OcrTiming(ModelCatalog.ocr.first().shortName, (System.nanoTime() - start) / 1_000_000, lines = blocks.size)
        return blocks
    }

    /**
     * ML Kit 自己會分塊，但行距大一點的內文（網頁、文章）常常一行一塊：一行一行分開翻，句子是斷的。
     * 所以它分好的塊照用（同一塊的幾行一定在一起），另外再把看起來是同一段折行的幾塊合起來，和 PP-OCR 那條路一樣。
     */
    private fun toBlocks(text: Text, mergeVertical: Boolean): List<OcrBlock> {
        val lines = ArrayList<LooseLine>()
        text.textBlocks.forEachIndexed { n, block ->
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                val t = line.text.trim()
                if (t.isEmpty()) continue
                val box = Box(r.left, r.top, r.right, r.bottom)
                if (box.isEmpty) continue
                lines += LooseLine(t, box, TextLayout.isColumn(TextLine(t, box)), minOf(box.width, box.height), id = lines.size, block = n)
            }
        }
        return TextLayout.arrangeLoose(lines, mergeVertical).map(::toBlock)
    }

    // ── PP-OCR ──────────────────────────────────────────────────

    private suspend fun recognizePaddle(spec: ModelSpec, pixels: Pixels, merge: Boolean, maxLines: Int): List<OcrBlock> =
        paddleLock.withLock {
            withContext(Dispatchers.Default) {
                val start = System.nanoTime()
                val loaded = ensurePaddle(spec)
                val onNpu = loaded.npu?.ready == true
                loaded.npu?.beginPage()
                val lines = NativeGuard.step(OCR_SLOT, "${if (onNpu) NPU_STEP else OCR_STEP}（${spec.shortName}）") {
                    loaded.ocr.recognize(pixels, maxLines = maxLines)
                }
                val blocks = PaddleLayout.arrange(lines, merge).mapNotNull { toBlock(it, pixels.width, pixels.height) }
                val t = loaded.ocr.lastTiming
                _lastTiming.value = OcrTiming("${spec.shortName}・${loaded.npu?.where() ?: "CPU"}", (System.nanoTime() - start) / 1_000_000, t?.detMs ?: 0, t?.recMs ?: 0, lines.size)
                blocks
            }
        }

    /** 一個 PP-OCR 模型的檔案、字表和設定。 */
    class PaddleFiles(val det: File, val rec: File, val keys: List<String>, val params: PaddleParams)

    fun files(spec: ModelSpec): PaddleFiles {
        fun file(path: String) = models.fileOf(spec, spec.files.first { it.path == path })
        val keysFile = spec.files.first { it.path == ModelCatalog.OCR_KEYS || it.path == ModelCatalog.OCR_KEYS_TXT }
        val keys = PaddleKeys.load(keysFile.path, models.fileOf(spec, keysFile).readText())
        check(keys.size > 1000) { "字表讀不到（${keys.size} 個字）" }
        val params = if (spec.id == ModelCatalog.OCR_MANGA) PaddleParams.MANGA else PaddleParams.STOCK
        return PaddleFiles(file(ModelCatalog.OCR_DET), file(ModelCatalog.OCR_REC), keys, params)
    }

    private fun ensurePaddle(spec: ModelSpec): Loaded {
        paddle?.let { if (it.specId == spec.id) return it }
        releasePaddle()
        return NativeGuard.step(OCR_SLOT, "載入${OCR_STEP}模型（${spec.shortName}）") {
            OrtNative.load()
            val f = files(spec)
            val det = OrtModel(f.det.path, THREADS)
            val rec = try {
                OrtModel(f.rec.path, THREADS)
            } catch (t: Throwable) {
                det.close()
                throw t
            }
            val onNpu = npu?.takeIf { npuFor(spec) && it.usable }?.attach(spec.id, f.det, f.rec, det, rec)
            Loaded(spec.id, det, rec, PaddleOcr(onNpu?.det ?: det, onNpu?.rec ?: rec, f.keys, f.params), onNpu).also {
                paddle = it
                Log.i(TAG, "已載入 ${spec.shortName}（ONNX Runtime ${OrtNative.nativeVersion()}，字表 ${f.keys.size} 字）")
            }
        }
    }

    private fun releasePaddle() {
        paddle?.let {
            it.npu?.let { n -> npu?.detach(n) }
            runCatching { it.det.close() }
            runCatching { it.rec.close() }
        }
        paddle = null
    }

    /** 釋放 PP-OCR 佔的記憶體（模型被刪掉、或改用內建的時候）。 */
    suspend fun release() = paddleLock.withLock { releasePaddle() }

    private fun toPixels(bitmap: Bitmap): Pixels {
        // 硬體點陣圖讀不到像素，先複製一份
        val soft = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        try {
            val px = IntArray(soft.width * soft.height)
            soft.getPixels(px, 0, soft.width, 0, 0, soft.width, soft.height)
            return Pixels(soft.width, soft.height, px)
        } finally {
            if (soft !== bitmap) soft.recycle()
        }
    }

    /** PP-OCR 的一塊 → 外框是各行在影像上真正位置的聯集。 */
    private fun toBlock(block: PaddleLayout.Block, width: Int, height: Int): OcrBlock? {
        val boxes = block.lines.map {
            Box(it.box.left.toInt(), it.box.top.toInt(), it.box.right.roundToInt(), it.box.bottom.roundToInt()).clip(width, height)
        }.filter { !it.isEmpty }
        if (boxes.isEmpty()) return null
        val joined = joinLines(block.lines.map { it.text })
        return OcrBlock(
            text = joined,
            box = Rect(boxes.minOf { it.left }, boxes.minOf { it.top }, boxes.maxOf { it.right }, boxes.maxOf { it.bottom }),
            lineBoxes = boxes.map { Rect(it.left, it.top, it.right, it.bottom) },
            translatable = CJK.containsMatchIn(joined) || joined.count { it.isLetter() } >= 3,
        )
    }

    private fun toBlock(group: TextGroup): OcrBlock {
        val joined = joinLines(group.lines.map { it.text })
        return OcrBlock(
            text = joined,
            box = group.box.let { Rect(it.left, it.top, it.right, it.bottom) },
            lineBoxes = group.lines.map { Rect(it.box.left, it.box.top, it.box.right, it.box.bottom) },
            translatable = CJK.containsMatchIn(joined) || joined.count { it.isLetter() } >= 3,
        )
    }

    companion object {
        private const val TAG = "OcrEngine"

        private const val OCR_SLOT = "ocr"

        /** 寫進「正在執行的原生步驟」的名稱；下次開 App 用它認出上次是不是當在這裡。 */
        const val OCR_STEP = "文字辨識"

        /** 同上，正在 NPU 上算。不能包含 [OCR_STEP] 或翻譯的 LocalLlm.NPU_MARK：不然下次連 CPU 版、NPU 翻譯都會被停用。 */
        const val NPU_STEP = "讀畫面文字・NPU"

        /** PP-OCR 用幾條執行緒。翻譯模型同時也在跑，開太多會互搶。 */
        const val THREADS = 4

        private val CJK = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}]")

        /** 日文、中文換行不用加空白；英文才要。 */
        fun joinLines(lines: List<String>): String {
            val sb = StringBuilder()
            for (line in lines) {
                if (sb.isNotEmpty()) {
                    val prev = sb.last()
                    val next = line.first()
                    if (prev.code < 0x3000 && next.code < 0x3000) sb.append(' ')
                }
                sb.append(line)
            }
            return sb.toString()
        }
    }
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
