package tw.jptranslator.engine.ocr

import android.graphics.Rect
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import tw.jptranslator.core.Lang
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 照片裡的一塊文字。座標是送進辨識的影像上的像素座標（已考慮旋轉）。 */
data class OcrBlock(
    val text: String,
    val box: Rect,
    val lineBoxes: List<Rect>,
    /** 這塊文字是否需要翻譯（純數字、英數代號就不用） */
    val translatable: Boolean,
)

/**
 * 離線文字辨識（Google ML Kit，模型已內建在 App 裡，不需要網路）。
 * 日文模型也認得漢字與英數，在日本幾乎都用它；把中文翻成日文時才用中文模型。
 */
class OcrEngine {

    private val japanese by lazy { TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()) }
    private val chinese by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }

    suspend fun recognize(image: InputImage, source: Lang): List<OcrBlock> {
        val client = if (source == Lang.ZH) chinese else japanese
        val result = client.process(image).await()
        return toBlocks(result)
    }

    private fun toBlocks(text: Text): List<OcrBlock> = text.textBlocks.mapNotNull { block ->
        val box = block.boundingBox ?: return@mapNotNull null
        val lines = block.lines.map { it.text.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return@mapNotNull null
        val joined = joinLines(lines)
        OcrBlock(
            text = joined,
            box = box,
            lineBoxes = block.lines.mapNotNull { it.boundingBox },
            translatable = CJK.containsMatchIn(joined) || joined.count { it.isLetter() } >= 3,
        )
    }

    companion object {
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
