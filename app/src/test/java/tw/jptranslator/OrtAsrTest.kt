package tw.jptranslator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.asr.AsrEngine
import tw.jptranslator.engine.asr.AsrTimes
import tw.jptranslator.engine.asr.AsrVocab
import tw.jptranslator.engine.asr.OrtAsr
import tw.jptranslator.engine.experiment.Experiments
import tw.jptranslator.engine.ocr.OrtNative
import tw.jptranslator.models.AsrArch
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.UseCase
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 直接用 ONNX Runtime 跑的語音模型（Haas v1.5、Cohere 2.0 nano）。真的跑模型要 -PocrLab=<資料夾>，裡面有
 * 電腦版的 native/libocr-jni.so（建置方式見 PaddleOcrTest，要加上 asr_ort_jni.cpp）和 asr/<模型 id>/ 的模型檔。
 */
class OrtAsrTest {

    @Test
    fun vocabTurnsTokensIntoText() {
        val v = AsrVocab.fromJson("""["<unk>","<0xE3>","<0x81>","<0x82>","▁","は","い","<|ja|>","▁OK","<s>"]""")
        assertEquals("はい", v.text(intArrayOf(4, 5, 6)))
        // 位元組拼成一個字；拼不成的、控制符號、超出範圍的都不寫
        assertEquals("あい", v.text(intArrayOf(9, 7, 1, 2, 3, 6, 0, 999)))
        assertEquals("い", v.text(intArrayOf(1, 2, 6)))
        assertEquals("はい OK", v.text(intArrayOf(5, 6, 8)))
        assertEquals("", v.text(IntArray(0)))
    }

    @Test
    fun coherePromptAsksForTheLanguage() {
        val v = AsrVocab.fromTokensTxt("<|nospeech|> 1\n▁ 2\n<|startofcontext|> 5\n<|startoftranscript|> 4\n<|pnc|> 3\n<|verbatim|> 6\n<|ja|> 7\n<|zh|> 8\n")
        assertArrayEquals(intArrayOf(2, 5, 4, 3, 6, 7), v.coherePrompt(Lang.JA))
        assertArrayEquals(intArrayOf(2, 5, 4, 3, 6, 8), v.coherePrompt(Lang.ZH))
    }

    @Test
    fun halfWidthMarksBecomeFullWidthAfterCjk() {
        assertEquals("本当？やめて！", AsrEngine.fullWidthMarks("本当?やめて!", Lang.JA))
        assertEquals("はい、そう", AsrEngine.fullWidthMarks("はい,そう", Lang.JA))
        assertEquals("昨天是 Monday, 今天，對", AsrEngine.fullWidthMarks("昨天是 Monday, 今天,對", Lang.ZH))
        assertEquals("1,000円", AsrEngine.fullWidthMarks("1,000円", Lang.JA))
    }

    @Test
    fun timesAreKeptPerModelAndUseCase() {
        val file = File.createTempFile("asr-times", ".json").apply { delete() }
        try {
            val t = AsrTimes(file)
            t.loaded("a", UseCase.LIVE_SUBTITLE, 800)
            t.sentence("a", UseCase.LIVE_SUBTITLE, 4_000, 200)
            t.sentence("a", UseCase.LIVE_SUBTITLE, 6_000, 300)
            t.preview("a", UseCase.LIVE_SUBTITLE, 100)
            t.sentence("a", UseCase.CONVERSATION, 1_000, 50)
            t.heard("", UseCase.CONVERSATION, System.nanoTime()) // 雲端：不記
            t.save()
            val back = AsrTimes(file).all.value
            assertEquals(2, back.size)
            val live = back.first { it.useCase == UseCase.LIVE_SUBTITLE }
            assertEquals(0.05, live.perSecond, 1e-9)
            assertEquals(300, live.slowestMs)
            assertEquals(800, live.loadMs)
            assertTrue(t.report { "模型" }.contains("模型（即時字幕）：2 句"))
            t.clear()
            assertTrue(AsrTimes(file).all.value.isEmpty())
        } finally {
            file.delete()
        }
    }

    /** 壞掉的紀錄檔不能讓 App 打不開。 */
    @Test
    fun brokenTimesFileIsIgnored() {
        val file = File.createTempFile("asr-times", ".json").apply { writeText("{壞掉") }
        try {
            assertTrue(AsrTimes(file).all.value.isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test
    fun oldVersionsAreLeftOutOfTheCopiedReport() {
        val new = "旅日翻譯 1.9.0-beta8 實驗：語音辨識速度\n12-26"
        val old = "旅日翻譯 1.9.0-beta2 實驗：效能提示有沒有用\n12-25"
        assertEquals("1.9.0-beta2", Experiments.versionOf(old))
        // 2.0 預覽版叫「離線蒟蒻」，現在叫「翻譯飯糰」：三種名字存下來的結果都要認得
        assertEquals("2.0.0-preview4", Experiments.versionOf("離線蒟蒻 2.0.0-preview4 實驗：語音辨識速度\n12-28"))
        assertEquals("2.0.0", Experiments.versionOf("翻譯飯糰 2.0.0 實驗：語音辨識速度\n12-29"))
        assertEquals(null, Experiments.versionOf("壞掉的檔案"))
        assertEquals(listOf(new), Experiments.currentOnly(listOf(old, new, ""), "1.9.0-beta8"))
    }

    private fun speech(name: String): FloatArray {
        val b = File("src/main/assets/asr_test_$name.wav").readBytes()
        assertEquals("data", String(b, 36, 4))
        val pcm = ByteBuffer.wrap(b, 44, b.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }
    }

    @Test
    fun realModelsReadTheTestRecording() {
        val lab = System.getProperty("ocrLab")?.let { File(it, "asr") }
        assumeTrue("沒有指定 -PocrLab（或裡面沒有 asr），略過", lab?.isDirectory == true)
        OrtNative.load(File(lab!!.parentFile, "native/libocr-jni.so").absolutePath)
        for (id in listOf("haas-ja-v1.5", "cohere-transcribe-2-nano")) {
            val spec = ModelCatalog.asr.first { it.id == id }
            // 模型目錄寫的檔案就是需要的全部檔案
            for (f in spec.files) assertEquals(f.path, f.size, File(lab, "$id/${f.path}").length())
            OrtAsr.load(spec.asrArch!!, 4) { File(lab, "$id/$it") }.use { asr ->
                val middle = asr.transcribe(speech("middle"), Lang.JA)
                println("$id：$middle")
                assertTrue(middle, "アメリカで英語を" in middle && "勉強しました" in middle)
                assertTrue("弁当" in asr.transcribe(speech("long"), Lang.JA))
                // 沒有聲音、太短的聲音：什麼都不寫，也不能出錯
                assertEquals("", asr.transcribe(FloatArray(16_000), Lang.JA))
                assertEquals("", asr.transcribe(FloatArray(100), Lang.JA))
                assertEquals("", asr.transcribe(FloatArray(0), Lang.JA))
            }
        }
        // 檔案壞掉：丟例外，不能閃退
        val bad = File.createTempFile("bad", ".onnx").apply { writeText("x") }
        try {
            assertTrue(runCatching { OrtAsr.load(AsrArch.HAAS_V15, 1) { if (it.endsWith(".onnx")) bad else File(lab, "haas-ja-v1.5/$it") } }.isFailure)
        } finally {
            bad.delete()
        }
    }
}
