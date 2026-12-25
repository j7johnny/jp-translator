package tw.jptranslator

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import tw.jptranslator.engine.audio.FireRedVad
import tw.jptranslator.engine.audio.SpeechCutter
import tw.jptranslator.engine.ocr.OrtNative
import tw.jptranslator.engine.ocr.paddle.OrtModel
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * 用內建的 FireRedVAD 模型跑真的聲音（選用）：-PocrLab=<資料夾>，裡面有電腦版的 native/libocr-jni.so，
 * 和 vad/<名稱>.f32（16 kHz float）、vad/<名稱>.prob（Python 用 kaldi-native-fbank 算出來的機率）。
 */
class FireRedVadTest {
    private fun floats(f: File): FloatArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(b.remaining()).also { b.get(it) }
    }

    @Test
    fun matchesPythonAndKeepsSpeechInNoise() = runBlocking {
        val lab = System.getProperty("ocrLab")?.let { File(it, "vad") }
        assumeTrue("沒有指定 -PocrLab，略過", lab?.isDirectory == true)
        OrtNative.load(File(lab!!.parentFile, "native/libocr-jni.so").absolutePath)
        val waves = lab.listFiles { f -> f.extension == "f32" }!!.sortedBy { it.name }
        assertTrue(waves.isNotEmpty())
        FireRedVad(OrtModel(File("src/main/assets/firered_vad.onnx").absolutePath, 1)).use { vad ->
            for (w in waves) {
                val x = floats(w)
                val want = floats(File(w.path.removeSuffix("f32") + "prob"))
                val t0 = System.nanoTime()
                val got = (0 until x.size step vad.window).flatMap {
                    vad.probabilities(x.copyOfRange(it, minOf(x.size, it + vad.window))).asList().let { p -> p.dropLast(2) }
                }
                val ms = (System.nanoTime() - t0) / 1_000_000
                assertEquals(want.size, got.size)
                val worst = got.indices.maxOf { abs(got[it] - want[it]) }
                val mean = got.indices.sumOf { abs(got[it] - want[it]).toDouble() } / got.size
                val spans = ArrayList<String>()
                SpeechCutter(vad, FireRedVad.GATE).cut(flow { emit(x) }) { start, s, _ ->
                    if (s != null) spans += "%.1f–%.1f".format(start / 16000.0, (start + s.size) / 16000.0)
                }
                println("${w.name}：${x.size / 16000} 秒算了 $ms 毫秒，最大差 $worst，平均差 $mean，${spans.size} 段 $spans")
                assertTrue("平均差 $mean", mean < 0.005)
                assertTrue(spans.size > 5)
            }
        }
    }
}
