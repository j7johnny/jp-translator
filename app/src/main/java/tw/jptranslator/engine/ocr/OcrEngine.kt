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
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.TextGroup
import tw.jptranslator.engine.vision.TextLayout
import tw.jptranslator.engine.vision.TextLine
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

    /**
     * [mergeVertical]：把直排文字（漫畫對話框）緊鄰的欄合併成一塊再翻譯；只對日文有意義。
     */
    suspend fun recognize(image: InputImage, source: Lang, mergeVertical: Boolean = true): List<OcrBlock> {
        val client = if (source == Lang.ZH) chinese else japanese
        val result = client.process(image).await()
        return toBlocks(result, mergeVertical && source == Lang.JA)
    }

    private fun toBlocks(text: Text, mergeVertical: Boolean): List<OcrBlock> {
        val groups = text.textBlocks.mapNotNull { block ->
            val lines = block.lines.mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                val t = line.text.trim()
                if (t.isEmpty()) null else TextLine(t, Box(box.left, box.top, box.right, box.bottom))
            }
            if (lines.isEmpty()) null else TextGroup(lines)
        }
        return TextLayout.arrange(groups, mergeVertical).map { group ->
            val joined = joinLines(group.lines.map { it.text })
            OcrBlock(
                text = joined,
                box = group.box.let { Rect(it.left, it.top, it.right, it.bottom) },
                lineBoxes = group.lines.map { Rect(it.box.left, it.box.top, it.box.right, it.box.bottom) },
                translatable = CJK.containsMatchIn(joined) || joined.count { it.isLetter() } >= 3,
            )
        }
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
