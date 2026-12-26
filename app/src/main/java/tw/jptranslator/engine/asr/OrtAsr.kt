package tw.jptranslator.engine.asr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.ocr.OrtNative
import tw.jptranslator.models.AsrArch
import java.io.Closeable
import java.io.File

/** JNI 介面（實作在 src/main/cpp/asr_ort_jni.cpp，和文字辨識同一個函式庫 libocr-jni.so）。 */
internal object OrtAsrNative {
    /** [kind]：0 = Haas v1.5、1 = Cohere 2.0。失敗丟 IllegalStateException。 */
    external fun nativeCreate(kind: Int, paths: Array<String>, threads: Int): Long
    external fun nativeClose(handle: Long)

    /** 16 kHz 單聲道的聲音 → token。[prompt]：Haas 是模式，Cohere 是整串提示。 */
    external fun nativeRun(handle: Long, samples: FloatArray, prompt: IntArray): IntArray?
}

/**
 * sherpa-onnx 還不支援的語音模型，直接用 ONNX Runtime 執行：Haas-ja v1.5、Cohere Transcribe 2.0 nano。
 * 特徵、encoder、解碼都在 C++；這裡把 token 換成文字。只能在一條執行緒上用。
 */
class OrtAsr private constructor(private var handle: Long, private val vocab: AsrVocab, private val cohere: Boolean) : Closeable {

    fun transcribe(samples: FloatArray, lang: Lang): String {
        check(handle != 0L) { "語音模型已經關閉" }
        val prompt = if (cohere) vocab.coherePrompt(lang) else intArrayOf(VERBATIM)
        return vocab.text(OrtAsrNative.nativeRun(handle, samples, prompt) ?: IntArray(0))
    }

    override fun close() {
        val h = handle
        handle = 0
        if (h != 0L) OrtAsrNative.nativeClose(h)
    }

    companion object {
        /** Haas v1.5 的模式：照說的逐字寫。 */
        private const val VERBATIM = 0

        /** [file]：模型裡的檔案在哪裡。 */
        fun load(arch: AsrArch, threads: Int, file: (String) -> File): OrtAsr {
            OrtNative.load()
            val cohere = arch == AsrArch.COHERE_V2
            val vocab = if (cohere) AsrVocab.fromTokensTxt(file("tokens.txt").readText()) else AsrVocab.fromJson(file("vocab.json").readText())
            val nets = if (cohere) listOf("cohere-encoder.int8.onnx", "cohere-decoder.int8.onnx")
            else listOf("encoder.onnx", "decoder_step.onnx", "decoder_joint.onnx")
            val handle = OrtAsrNative.nativeCreate(if (cohere) 1 else 0, nets.map { file(it).path }.toTypedArray(), threads)
            return OrtAsr(handle, vocab, cohere)
        }
    }
}

/** token 編號 ↔ 文字（SentencePiece 的詞表）。 */
class AsrVocab(private val pieces: List<String>) {

    /** Cohere 2.0 的提示：標點、逐字、指定語言。 */
    fun coherePrompt(lang: Lang): IntArray =
        listOf(WORD_START, "<|startofcontext|>", "<|startoftranscript|>", "<|pnc|>", "<|verbatim|>", "<|${lang.code}|>")
            .map { p -> pieces.indexOf(p).also { check(it >= 0) { "詞表裡沒有 $p" } } }
            .toIntArray()

    /** 「▁」是空白，連續的「<0xNN>」是一個字的 UTF-8 位元組，控制符號不寫出來。 */
    fun text(tokens: IntArray): String {
        val out = StringBuilder()
        val bytes = java.io.ByteArrayOutputStream()
        fun flush() {
            // 拼不成字的位元組丟掉，不要在字幕裡出現「�」
            out.append(bytes.toByteArray().toString(Charsets.UTF_8).replace("\uFFFD", ""))
            bytes.reset()
        }
        for (t in tokens) {
            val piece = pieces.getOrNull(t) ?: continue
            val byte = BYTE.matchEntire(piece)
            if (byte != null) {
                bytes.write(byte.groupValues[1].toInt(16))
                continue
            }
            flush()
            if (piece in CONTROL || piece.startsWith("<|") && piece.endsWith("|>")) continue
            out.append(piece.replace(WORD_START, " "))
        }
        flush()
        return out.toString().trim()
    }

    companion object {
        private const val WORD_START = "▁"
        private val BYTE = Regex("<0x([0-9A-Fa-f]{2})>")
        private val CONTROL = setOf("<unk>", "<s>", "</s>", "<pad>")

        /** Haas 的 vocab.json：字串陣列。 */
        fun fromJson(json: String) = AsrVocab(Json.parseToJsonElement(json).jsonArray.map { it.jsonPrimitive.content })

        /** sherpa-onnx 的 tokens.txt：一行一個「符號 編號」，照編號排好。 */
        fun fromTokensTxt(text: String): AsrVocab {
            val pieces = ArrayList<String>()
            for (line in text.split('\n')) {
                val cut = line.trimEnd('\r').lastIndexOf(' ')
                if (cut < 0) continue
                val id = line.trimEnd('\r').substring(cut + 1).toIntOrNull() ?: continue
                while (pieces.size <= id) pieces.add("")
                pieces[id] = line.substring(0, cut)
            }
            return AsrVocab(pieces)
        }
    }
}
