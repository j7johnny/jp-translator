package tw.jptranslator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.AsrTextFilter
import tw.jptranslator.engine.video.AudioTracks
import tw.jptranslator.engine.video.CueBuilder
import tw.jptranslator.engine.video.CueConfig
import tw.jptranslator.engine.video.Downmix
import tw.jptranslator.engine.video.PcmDownmixer
import tw.jptranslator.engine.video.PcmEncoding
import tw.jptranslator.engine.video.PreviewLine
import tw.jptranslator.engine.video.RecognitionState
import tw.jptranslator.engine.video.RecognizedSegment
import tw.jptranslator.engine.video.SavedSubtitle
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.SrtWriter
import tw.jptranslator.engine.video.StreamResampler
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.SubtitleKind
import tw.jptranslator.engine.video.SubtitlePaths
import tw.jptranslator.engine.video.TranslatedLine
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobOptions
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.VideoJobStore
import tw.jptranslator.engine.video.VideoLocation
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/** 影片轉字幕裡不需要 Android 的邏輯：SRT 格式、斷句、取樣率轉換、檔名與路徑、工作存檔。 */
class VideoSubtitleTest {

    // ── SRT ─────────────────────────────────────────────────────

    @Test
    fun srtTimestampFormat() {
        assertEquals("00:00:00,000", SrtWriter.timestamp(0))
        assertEquals("00:00:01,005", SrtWriter.timestamp(1005))
        assertEquals("00:59:59,999", SrtWriter.timestamp(3_599_999))
        assertEquals("01:00:00,000", SrtWriter.timestamp(3_600_000))
        assertEquals("02:03:04,050", SrtWriter.timestamp(2 * 3_600_000L + 3 * 60_000 + 4_050))
        assertEquals("100:00:00,001", SrtWriter.timestamp(360_000_001))
        // 負的時間當成 0
        assertEquals("00:00:00,000", SrtWriter.timestamp(-5))
    }

    private val sampleCues = listOf(
        SubtitleCue(1, 1000, 2500, "こんにちは。", "ja", "你好。"),
        SubtitleCue(2, 3000, 4000, "ありがとう", "ja", "", failed = true),
        SubtitleCue(3, 5000, 6000, "你好嗎", "zh", "你好嗎"),
    )

    @Test
    fun srtChineseOnlyUsesSourceWhenTranslationFailed() {
        val srt = SrtWriter.render(sampleCues, SubtitleKind.ZH)
        assertEquals(
            "1\r\n00:00:01,000 --> 00:00:02,500\r\n你好。\r\n\r\n" +
                "2\r\n00:00:03,000 --> 00:00:04,000\r\nありがとう\r\n\r\n" +
                "3\r\n00:00:05,000 --> 00:00:06,000\r\n你好嗎\r\n\r\n",
            srt,
        )
    }

    @Test
    fun srtBilingualPutsChineseAboveOriginal() {
        val srt = SrtWriter.render(sampleCues, SubtitleKind.BILINGUAL)
        assertTrue(srt.startsWith("1\r\n00:00:01,000 --> 00:00:02,500\r\n你好。\r\nこんにちは。\r\n\r\n"))
        // 沒有譯文、或譯文和原文一樣時只印一次
        assertTrue(srt.contains("2\r\n00:00:03,000 --> 00:00:04,000\r\nありがとう\r\n\r\n3\r\n"))
        assertTrue(srt.endsWith("3\r\n00:00:05,000 --> 00:00:06,000\r\n你好嗎\r\n\r\n"))
    }

    @Test
    fun srtSkipsEmptyCuesAndNeverLeavesBlankLinesInside() {
        val cues = listOf(
            SubtitleCue(1, 0, 1000, "  ", "ja", " "),
            SubtitleCue(2, 2000, 2000, "一行目\n\n二行目", "ja", "第一行\n\n第二行"),
        )
        val srt = SrtWriter.render(cues, SubtitleKind.ZH)
        // 空的那句略過，序號重新從 1 開始；結束時間一定晚於開始時間
        assertEquals("1\r\n00:00:02,000 --> 00:00:02,001\r\n第一行\r\n第二行\r\n\r\n", srt)
        assertEquals("", SrtWriter.render(emptyList(), SubtitleKind.ZH))
    }

    @Test
    fun srtFilesPerMode() {
        val zh = SrtWriter.files("第1話", sampleCues, SrtMode.ZH_ONLY)
        assertEquals(listOf("第1話.srt"), zh.map { it.fileName })
        assertEquals(SubtitleKind.ZH, zh.single().kind)

        val both = SrtWriter.files("第1話", sampleCues, SrtMode.BILINGUAL)
        assertEquals(listOf("第1話.srt"), both.map { it.fileName })
        assertTrue(both.single().content.contains("你好。\r\nこんにちは。"))

        val two = SrtWriter.files("第1話", sampleCues, SrtMode.TWO_FILES, Lang.JA)
        assertEquals(listOf("第1話.zh-TW.srt", "第1話.ja.srt"), two.map { it.fileName })
        assertEquals(listOf(SubtitleKind.ZH, SubtitleKind.SOURCE), two.map { it.kind })
        assertTrue(two[1].content.contains("こんにちは。"))
        assertFalse(two[1].content.contains("你好。"))
    }

    // ── 斷句 ────────────────────────────────────────────────────

    private fun assertWellFormed(cues: List<SubtitleCue>) {
        cues.forEachIndexed { i, c ->
            assertEquals(i + 1, c.index)
            assertTrue("第 ${c.index} 句的結束時間沒有晚於開始時間", c.endMs > c.startMs)
            if (i > 0) assertTrue("第 ${c.index} 句和上一句重疊", c.startMs >= cues[i - 1].endMs)
        }
    }

    @Test
    fun shortSegmentStaysOneCue() {
        val cues = CueBuilder.build(listOf(RecognizedSegment(1000, 3000, "はい。そうですね。", "ja")))
        assertEquals(1, cues.size)
        assertEquals("はい。そうですね。", cues[0].source)
        assertEquals(1000, cues[0].startMs)
        // 後面沒有別的字幕：多留 200 毫秒
        assertEquals(3200, cues[0].endMs)
        assertEquals("ja", cues[0].lang)
    }

    @Test
    fun longTextSplitsAtSentencePunctuationWithProportionalTime() {
        // 60 個字、三句各 20 個字，一共 9 秒
        val a = "あ".repeat(19) + "。"
        val b = "い".repeat(19) + "！"
        val c = "う".repeat(19) + "？"
        val cues = CueBuilder.build(
            listOf(RecognizedSegment(10_000, 19_000, a + b + c, "ja")),
            CueConfig(maxChars = 25, lingerMs = 0),
        )
        assertEquals(listOf(a, b, c), cues.map { it.source })
        assertEquals(listOf(10_000L, 13_000L, 16_000L), cues.map { it.startMs })
        assertEquals(listOf(13_000L, 16_000L, 19_000L), cues.map { it.endMs })
        assertWellFormed(cues)
    }

    @Test
    fun shortSentencesArePackedTogetherUpToTheLimit() {
        val text = "はい。" + "そうです。" + "あ".repeat(30) + "。" + "ええ。"
        val cues = CueBuilder.build(listOf(RecognizedSegment(0, 8000, text, "ja")), CueConfig(maxChars = 32))
        // 前兩句短的併成一句；第三句自己就接近上限
        assertEquals("はい。そうです。", cues[0].source)
        assertEquals("あ".repeat(30) + "。ええ。", cues[1].source)
        assertWellFormed(cues)
        assertEquals(text, cues.joinToString("") { it.source })
    }

    @Test
    fun closingQuoteStaysWithItsSentenceAndNumbersAreNotSplit() {
        val text = "「" + "あ".repeat(20) + "！」と" + "い".repeat(20) + "、1,000円です。"
        val cues = CueBuilder.build(listOf(RecognizedSegment(0, 6000, text, "ja")), CueConfig(maxChars = 30))
        assertEquals("「" + "あ".repeat(20) + "！」", cues[0].source)
        assertTrue(cues.any { it.source.endsWith("1,000円です。") })
        assertEquals(text, cues.joinToString("") { it.source })
        assertWellFormed(cues)
    }

    @Test
    fun longSentenceFallsBackToCommasThenHardSplit() {
        val withCommas = "あ".repeat(30) + "、" + "い".repeat(30) + "、" + "う".repeat(30)
        val cues = CueBuilder.build(listOf(RecognizedSegment(0, 9000, withCommas, "ja")))
        assertEquals(3, cues.size)
        assertEquals("あ".repeat(30) + "、", cues[0].source)

        // 完全沒有標點的 100 個字：平均切開，每句不超過上限
        val noPunctuation = "か".repeat(100)
        val hard = CueBuilder.build(listOf(RecognizedSegment(0, 10_000, noPunctuation, "ja")))
        assertTrue(hard.size >= 3)
        assertTrue(hard.all { it.source.length <= 40 })
        assertEquals(noPunctuation, hard.joinToString("") { it.source })
        assertWellFormed(hard)
    }

    @Test
    fun cueDurationIsCappedAndShortCuesAreExtendedWithoutOverlap() {
        val cues = CueBuilder.build(
            listOf(
                // 短短一句卻佔了 12 秒（例如背景有音樂）：最多顯示 7 秒
                RecognizedSegment(0, 12_000, "はい", "ja"),
                // 只有 0.2 秒：往後延到 0.8 秒
                RecognizedSegment(20_000, 20_200, "え？", "ja"),
                // 太短、後面又緊接著另一段話：只延到下一句開始之前，不夠的往前補（不讓下一句晚出現）
                RecognizedSegment(30_000, 30_300, "あ", "ja"),
                RecognizedSegment(30_400, 33_000, "そうなんですか", "ja"),
            ),
        )
        assertEquals(4, cues.size)
        assertEquals(7000, cues[0].endMs - cues[0].startMs)
        assertEquals(20_000, cues[1].startMs)
        assertEquals(20_800, cues[1].endMs)
        assertEquals(29_600, cues[2].startMs)
        assertEquals(30_400, cues[2].endMs)
        assertEquals(30_400, cues[3].startMs)
        assertWellFormed(cues)
    }

    @Test
    fun longTextMayStayLongerThanTheCap() {
        // 70 個字沒有句號但有逗號……拆開後每句都短；整段不拆的情況用一句 60 字、9 秒的話測
        val text = "あ".repeat(38)
        val cues = CueBuilder.build(listOf(RecognizedSegment(0, 6000, text, "ja")), CueConfig(maxCueMs = 3000, readMsPerChar = 130))
        // 38 個字至少要 4.94 秒才讀得完，可以超過 3 秒的上限
        assertEquals(1, cues.size)
        assertEquals(38 * 130L, cues[0].endMs - cues[0].startMs)
    }

    @Test
    fun overlappingAndUnsortedSegmentsBecomeOrderedCues() {
        val cues = CueBuilder.build(
            listOf(
                RecognizedSegment(5000, 7000, "二番目です", "ja"),
                RecognizedSegment(1000, 5500, "最初です", "ja"),
                RecognizedSegment(7000, 7000, "三番目", "zh"),
                RecognizedSegment(8000, 9000, "  。  ", "ja"),
            ),
        )
        assertEquals(listOf("最初です", "二番目です", "三番目"), cues.map { it.source })
        assertEquals("zh", cues[2].lang)
        assertWellFormed(cues)
        assertTrue(CueBuilder.build(emptyList()).isEmpty())
    }

    @Test
    fun asrGarbageIsDropped() {
        assertEquals("", AsrTextFilter.clean("（音楽）"))
        assertEquals("", AsrTextFilter.clean("♪〜"))
        assertEquals("", AsrTextFilter.clean(" 。 "))
        assertEquals("こんにちは", AsrTextFilter.clean("[拍手] こんにちは ♪"))
        // 不是聲音說明的括號要留著
        assertEquals("彼は（たぶん）来ます", AsrTextFilter.clean("彼は（たぶん）来ます"))
        // 模型卡住時的重複
        assertEquals("はい、はい、", AsrTextFilter.clean("はい、はい、はい、はい、はい、はい、"))
        assertEquals("100000円", AsrTextFilter.clean("100000円"))
        // 一秒的聲音不可能有 60 個字
        val sixtyChars = (0 until 60).joinToString("") { ('一' + it).toString() }
        assertEquals("", AsrTextFilter.clean(sixtyChars, durationMs = 1000))
        assertEquals(sixtyChars, AsrTextFilter.clean(sixtyChars, durationMs = 8000))
        assertEquals("ご視聴ありがとうございました", AsrTextFilter.clean("ご視聴ありがとうございました", durationMs = 1500))
    }

    @Test
    fun madeUpWhisperTextIsDropped() {
        assertEquals("アーダウォーさんの登場です!", AsrTextFilter.clean("アーダウォーさんの登場です!".repeat(8)))
        assertEquals("短い掛け声は 2 回", "もう一回！もう一回！", AsrTextFilter.clean("もう一回！もう一回！"))
        assertEquals("", AsrTextFilter.clean("BGM", 3000))
        assertEquals("", AsrTextFilter.clean("※この動画の字幕は視聴者によって作成されました。", 3000))
        // 客套話：長度合理就當成真的有人說
        val thanks = "ご視聴ありがとうございました。"
        assertEquals("", AsrTextFilter.clean(thanks, 600))
        assertEquals("", AsrTextFilter.clean(thanks, 9000))
        assertEquals(thanks, AsrTextFilter.clean(thanks, 2000))
        assertEquals("", AsrTextFilter.clean("チャンネル登録お願いいたします", 9000))
        // 整句才算，夾在別的話裡的不動
        val real = "ご視聴ありがとうございました、次は天気です"
        assertEquals(real, AsrTextFilter.clean(real, 9000))
        assertEquals("BGMが大きい", AsrTextFilter.clean("BGMが大きい", 2000))
    }

    // ── 取樣率轉換 ──────────────────────────────────────────────

    private fun sine(freq: Double, rate: Int, samples: Int, amplitude: Double = 0.5) =
        FloatArray(samples) { (amplitude * sin(2 * PI * freq * it / rate)).toFloat() }

    private fun rms(a: FloatArray, from: Int = 0, to: Int = a.size): Double {
        var sum = 0.0
        for (i in from until to) sum += a[i].toDouble() * a[i]
        return sqrt(sum / (to - from))
    }

    private fun resampleAll(input: FloatArray, from: Int, to: Int, chunk: Int = input.size): FloatArray {
        val r = StreamResampler(from, to)
        val parts = ArrayList<FloatArray>()
        var off = 0
        while (off < input.size) {
            val n = minOf(chunk, input.size - off)
            parts += r.process(input.copyOfRange(off, off + n))
            off += n
        }
        parts += r.flush()
        val out = FloatArray(parts.sumOf { it.size })
        var p = 0
        for (part in parts) {
            System.arraycopy(part, 0, out, p, part.size)
            p += part.size
        }
        return out
    }

    @Test
    fun resamplerKeepsOneKilohertzToneAlignedAndExactLength() {
        for (rate in listOf(48_000, 44_100, 32_000, 22_050, 8_000)) {
            val out = resampleAll(sine(1000.0, rate, rate), rate, 16_000)
            assertEquals("$rate Hz 的一秒應該剛好變成 16000 個取樣", 16_000, out.size)
            // 中間的部分（避開頭尾的濾波器邊緣）要和直接以 16 kHz 取樣的 1 kHz 正弦波幾乎一樣
            val ideal = sine(1000.0, 16_000, 16_000)
            var worst = 0.0
            for (i in 400 until 15_600) worst = maxOf(worst, abs(out[i] - ideal[i]).toDouble())
            assertTrue("$rate Hz：誤差 $worst 太大", worst < 0.002)
        }
    }

    @Test
    fun resamplerRemovesContentAboveNewNyquist() {
        // 10 kHz、12 kHz、20 kHz 在 16 kHz 取樣下都會摺回語音頻段，必須先濾掉
        for (freq in listOf(10_000.0, 12_000.0, 20_000.0)) {
            val out = resampleAll(sine(freq, 48_000, 48_000), 48_000, 16_000)
            val level = rms(out, 400, 15_600)
            assertTrue("$freq Hz 只衰減到 $level", level < 0.5 / sqrt(2.0) / 1000) // 至少 −60 dB
        }
        // 44.1 kHz 裡的 9 kHz 也一樣
        val out = resampleAll(sine(9_000.0, 44_100, 44_100), 44_100, 16_000)
        assertTrue(rms(out, 400, 15_600) < 0.5 / sqrt(2.0) / 1000)
        // 通帶內（6 kHz）不能被削弱
        val pass = resampleAll(sine(6_000.0, 48_000, 48_000), 48_000, 16_000)
        assertEquals(0.5 / sqrt(2.0), rms(pass, 400, 15_600), 0.004)
    }

    @Test
    fun resamplerGivesSameResultInChunks() {
        val input = FloatArray(44_100) { (0.3 * sin(2 * PI * 440 * it / 44_100) + 0.2 * sin(2 * PI * 3000.0 * it / 44_100)).toFloat() }
        val whole = resampleAll(input, 44_100, 16_000)
        for (chunk in listOf(1, 7, 1024, 4096)) {
            val pieces = resampleAll(input, 44_100, 16_000, chunk)
            assertEquals(whole.size, pieces.size)
            for (i in whole.indices) assertEquals(whole[i], pieces[i], 1e-6f)
        }
    }

    @Test
    fun resamplerLengthSilenceAndPassthrough() {
        // 輸出個數 = ceil(輸入個數 × 16000 ÷ 輸入取樣率)
        assertEquals(1, resampleAll(FloatArray(1) { 1f }, 48_000, 16_000).size)
        assertEquals(34, resampleAll(FloatArray(100), 48_000, 16_000).size)
        assertEquals(363, resampleAll(FloatArray(1000), 44_100, 16_000).size)
        assertEquals(0, resampleAll(FloatArray(0), 48_000, 16_000).size)
        // 直流（固定值）經過後還是同樣的值
        val dc = resampleAll(FloatArray(48_000) { 0.25f }, 48_000, 16_000)
        for (i in 400 until 15_600) assertEquals(0.25f, dc[i], 1e-4f)
        // 補靜音和餵 0 一樣
        val r = StreamResampler(48_000, 16_000)
        val n = r.process(sine(500.0, 48_000, 4800)).size + r.processSilence(4800).size + r.flush().size
        assertEquals(3200, n)
        // 本來就是 16 kHz：原樣通過
        val same = sine(300.0, 16_000, 1000)
        assertArrayEquals(same, resampleAll(same, 16_000, 16_000), 0f)
    }

    @Test
    fun downmixWeightsFavorCenterChannel() {
        assertArrayEquals(floatArrayOf(1f), Downmix.weights(1), 0f)
        assertArrayEquals(floatArrayOf(0.5f, 0.5f), Downmix.weights(2), 0f)
        // 5.1（不知道聲道配置時假設標準順序：左、右、中置、重低音、左後、右後）
        assertArrayEquals(floatArrayOf(0.25f, 0.25f, 0.5f, 0f, 0f, 0f), Downmix.weights(6), 0f)
        // 5.1 的聲道配置（左 0x4、右 0x8、中置 0x10、重低音 0x20、左後 0x40、右後 0x80）
        assertArrayEquals(floatArrayOf(0.25f, 0.25f, 0.5f, 0f, 0f, 0f), Downmix.weights(6, 0xFC), 0f)
        // 四聲道（左、右、左後、右後）沒有中置：平均
        assertArrayEquals(floatArrayOf(0.25f, 0.25f, 0.25f, 0.25f), Downmix.weights(4, 0xCC), 0f)
        // 配置和聲道數對不上：不猜，平均
        assertArrayEquals(FloatArray(6) { 1f / 6 }, Downmix.weights(6, 0x0C), 1e-6f)
    }

    @Test
    fun pcmDownmixHandlesBitDepthsAndChannels() {
        val mixer = PcmDownmixer()
        // 16-bit 立體聲：兩個音框
        val s16 = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        s16.putShort(16384).putShort(-16384).putShort(32767).putShort(32767).flip()
        val a = mixer.toMono(s16, PcmEncoding.PCM_16, 2, Downmix.weights(2))
        assertEquals(2, a.size)
        assertEquals(0f, a[0], 1e-6f)
        assertEquals(32767f / 32768f, a[1], 1e-6f)

        // float 單聲道；NaN 與超出範圍的值要處理掉
        val f = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        f.putFloat(0.5f).putFloat(Float.NaN).putFloat(3f).flip()
        assertArrayEquals(floatArrayOf(0.5f, 0f, 1f), mixer.toMono(f, PcmEncoding.FLOAT, 1, Downmix.weights(1)), 0f)

        // 8-bit 是無號數
        val u8 = ByteBuffer.wrap(byteArrayOf(128.toByte(), 0, 255.toByte()))
        assertArrayEquals(floatArrayOf(0f, -1f, 127f / 128f), mixer.toMono(u8, PcmEncoding.PCM_8, 1, Downmix.weights(1)), 1e-6f)

        // 24-bit 小端序：0x400000 = 0.5、0xC00000 = −0.5
        val p24 = ByteBuffer.wrap(byteArrayOf(0, 0, 0x40, 0, 0, 0xC0.toByte())).order(ByteOrder.LITTLE_ENDIAN)
        assertArrayEquals(floatArrayOf(0.5f, -0.5f), mixer.toMono(p24, PcmEncoding.PCM_24, 1, Downmix.weights(1)), 1e-6f)

        // 32-bit
        val p32 = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        p32.putInt(1 shl 30).flip()
        assertArrayEquals(floatArrayOf(0.5f), mixer.toMono(p32, PcmEncoding.PCM_32, 1, Downmix.weights(1)), 1e-6f)

        // 從緩衝區中間開始讀（解碼器的輸出常有 offset），不足一個音框的尾巴忽略
        val off = ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
        off.putShort(1).putShort(8192).putShort(8192).putShort(16384).put(7)
        off.position(2)
        assertArrayEquals(floatArrayOf(0.375f), mixer.toMono(off, PcmEncoding.PCM_16, 3, floatArrayOf(0.25f, 0.25f, 0.5f)), 1e-6f)

        assertEquals(PcmEncoding.FLOAT, PcmEncoding.fromAndroid(4))
        assertEquals(PcmEncoding.PCM_16, PcmEncoding.fromAndroid(0))
    }

    @Test
    fun audioTrackMatchingTheSpokenLanguageIsTriedFirst() {
        // 英文配音在前、日文原音在後的影片：日文的工作先試日文那一條
        assertEquals(listOf(1, 0, 2), AudioTracks.order(listOf("eng", "jpn", null), Lang.JA))
        assertEquals(listOf(2, 0, 1), AudioTracks.order(listOf("jpn", "eng", "zh-TW"), Lang.ZH))
        // 沒有標示語言、或自動判斷：維持檔案裡的順序
        assertEquals(listOf(0, 1), AudioTracks.order(listOf(null, "und"), Lang.JA))
        assertEquals(listOf(0, 1), AudioTracks.order(listOf("eng", "jpn"), null))
        assertTrue(AudioTracks.matches("ja-JP", Lang.JA))
        assertFalse(AudioTracks.matches("jav", Lang.JA))
    }

    // ── 檔名與路徑 ──────────────────────────────────────────────

    @Test
    fun subtitleBaseNameFollowsTheVideoName() {
        assertEquals("第1話", SubtitlePaths.baseName("第1話.mp4"))
        assertEquals("movie.2024", SubtitlePaths.baseName("movie.2024.mkv"))
        assertEquals("noext", SubtitlePaths.baseName("noext"))
        assertEquals(".hidden", SubtitlePaths.baseName(".hidden"))
        assertEquals("a_b_c", SubtitlePaths.baseName("a:b?c.webm"))
        assertEquals("clip", SubtitlePaths.baseName("folder/clip.MP4"))
        assertEquals("字幕", SubtitlePaths.baseName("   "))
        // 太長的檔名截短到加上 .zh-TW.srt 還放得進 255 位元組
        val long = SubtitlePaths.baseName("あ".repeat(200) + ".mp4")
        assertTrue((long + ".zh-TW.srt").toByteArray(Charsets.UTF_8).size <= 255)
        assertTrue(long.all { it == 'あ' })
    }

    @Test
    fun videoFolderFromDocumentIdAndPath() {
        assertEquals(
            VideoLocation("primary", "Movies/動畫/", "第1話.mp4"),
            SubtitlePaths.fromExternalStorageDocumentId("primary:Movies/動畫/第1話.mp4"),
        )
        assertEquals(VideoLocation("primary", "", "a.mp4"), SubtitlePaths.fromExternalStorageDocumentId("primary:a.mp4"))
        assertEquals(
            VideoLocation("1234-abcd", "Movies/", "a.mkv"),
            SubtitlePaths.fromExternalStorageDocumentId("1234-ABCD:Movies/a.mkv"),
        )
        assertEquals(VideoLocation("primary", "Documents/tv/", "a.mp4"), SubtitlePaths.fromExternalStorageDocumentId("home:tv/a.mp4"))
        assertNull(SubtitlePaths.fromExternalStorageDocumentId("video:1234"))
        assertNull(SubtitlePaths.fromExternalStorageDocumentId("primary:"))
        assertNull(SubtitlePaths.fromExternalStorageDocumentId("primary:Movies/../../a.mp4"))

        assertEquals(
            VideoLocation("primary", "Download/tv/", "a.mp4"),
            SubtitlePaths.fromFilePath("/storage/emulated/0/Download/tv/a.mp4"),
        )
        assertEquals(VideoLocation("primary", "Movies/", "a.mp4"), SubtitlePaths.fromFilePath("/sdcard/Movies/a.mp4"))
        assertEquals(VideoLocation("0a1b-2c3d", "DCIM/Camera/", "v.mp4"), SubtitlePaths.fromFilePath("/storage/0A1B-2C3D/DCIM/Camera/v.mp4"))
        assertNull(SubtitlePaths.fromFilePath("/data/user/0/tw.jptranslator/files/a.mp4"))
        assertNull(SubtitlePaths.fromFilePath("/storage/emulated/0"))
        assertEquals(
            VideoLocation("primary", "Download/", "a.mp4"),
            SubtitlePaths.fromDownloadsDocumentId("raw:/storage/emulated/0/Download/a.mp4"),
        )
        assertNull(SubtitlePaths.fromDownloadsDocumentId("msf:1234"))

        assertEquals("Movies/動畫/", SubtitlePaths.normalizeDir("/Movies/動畫"))
        assertEquals("", SubtitlePaths.normalizeDir("/"))
        assertEquals("內部儲存空間/Movies/動畫/第1話.srt", SubtitlePaths.describe("primary", "Movies/動畫/", "第1話.srt"))
        assertEquals("記憶卡（1234-ABCD）/a.srt", SubtitlePaths.describe("1234-abcd", "", "a.srt"))
        assertTrue(SubtitlePaths.FALLBACK_DIR.startsWith("Download/"))
    }

    // ── 工作存檔 ────────────────────────────────────────────────

    private fun tempDir(): File = Files.createTempDirectory("video-jobs").toFile().apply { deleteOnExit() }

    private val fullJob = VideoJob(
        id = "job-1",
        uri = "content://com.android.externalstorage.documents/document/primary%3AMovies%2Fa.mp4",
        displayName = "第1話.mp4",
        options = VideoJobOptions(sourceLang = null, outputMode = SrtMode.TWO_FILES, asrModelId = "whisper-large-v3-turbo"),
        phase = VideoJobPhase.DONE,
        durationMs = 1_440_000,
        recognitionProgress = 1f,
        translationProgress = 1f,
        recognizedCount = 300,
        totalCues = 320,
        translatedCues = 320,
        failedCues = 2,
        elapsedMs = 600_000,
        etaMs = null,
        preview = listOf(PreviewLine(1000, "こんにちは", "你好")),
        outputs = listOf(
            SavedSubtitle(SubtitleKind.ZH, "第1話.zh-TW.srt", "/data/x/第1話.zh-TW.srt", "content://media/external/file/12", "內部儲存空間/Movies/第1話.zh-TW.srt", true),
            SavedSubtitle(SubtitleKind.SOURCE, "第1話.ja.srt", "/data/x/第1話.ja.srt"),
        ),
        error = null,
        note = "提醒",
        asrModelName = "Whisper large-v3-turbo",
        createdAt = 1_700_000_000_000,
        finishedAt = 1_700_000_600_000,
    )

    @Test
    fun jobJsonRoundTrip() {
        val queued = VideoJob(id = "job-2", uri = "content://x/2", displayName = "b.mkv")
        val text = VideoJobStore.encodeJobs(listOf(fullJob, queued))
        assertEquals(listOf(fullJob, queued), VideoJobStore.parseJobs(text))
        // 預設值：日文、只有中文、用設定裡的模型
        assertEquals(VideoJobOptions(Lang.JA, SrtMode.ZH_ONLY, null), queued.options)
        // 之後的版本多了欄位、或出現不認得的階段，舊資料還是讀得進來
        val future = """[{"id":"job-3","uri":"content://x/3","displayName":"c.mp4","phase":"UPLOADING","brandNew":123}]"""
        assertEquals(VideoJobPhase.QUEUED, VideoJobStore.parseJobs(future).single().phase)
    }

    @Test
    fun jobProgressHelpers() {
        val recognizing = fullJob.copy(phase = VideoJobPhase.RECOGNIZING, recognitionProgress = 0.5f, translationProgress = 0f)
        assertEquals(0.5f, recognizing.progress, 0f)
        assertEquals(0.25f, recognizing.overallProgress, 0f)
        assertFalse(recognizing.canResume)
        assertTrue(recognizing.phase.active && recognizing.phase.running)
        assertTrue(VideoJobPhase.QUEUED.active && !VideoJobPhase.QUEUED.running)
        assertEquals(1f, fullJob.overallProgress, 0f)
        // 完成但有幾句沒翻成功：可以只重翻那幾句
        assertTrue(fullJob.canResume)
        assertFalse(fullJob.copy(failedCues = 0).canResume)
        assertTrue(fullJob.copy(phase = VideoJobPhase.CANCELLED).canResume)
    }

    @Test
    fun storeListsJobsAfterRestartAndMarksInterruptedOnes() {
        val dir = tempDir()
        val store = VideoJobStore(dir) { 42L }
        store.add(fullJob)
        store.add(VideoJob(id = "job-2", uri = "content://x/2", displayName = "b.mkv"))
        store.add(VideoJob(id = "job-3", uri = "content://x/3", displayName = "c.mkv"))
        store.update("job-3", save = true) { it.copy(phase = VideoJobPhase.TRANSLATING, translationProgress = 0.4f, etaMs = 5000) }
        assertNull(store.update("no-such-job") { it })
        store.flush()

        val reopened = VideoJobStore(dir) { 99L }
        val jobs = reopened.jobs.value
        assertEquals(listOf("job-1", "job-2", "job-3"), jobs.map { it.id })
        assertEquals(fullJob, jobs[0])
        // 排隊中、處理中的工作在 App 重開後變成「中斷，可以繼續」
        for (job in jobs.drop(1)) {
            assertEquals(VideoJobPhase.FAILED, job.phase)
            assertEquals(VideoJobStore.INTERRUPTED_MESSAGE, job.error)
            assertTrue(job.canResume)
            assertNull(job.etaMs)
            assertEquals(99L, job.finishedAt)
        }
        assertEquals(0.4f, jobs[2].translationProgress, 0f)

        reopened.remove("job-2")
        reopened.flush()
        assertEquals(listOf("job-1", "job-3"), VideoJobStore(dir).jobs.value.map { it.id })
    }

    @Test
    fun storeFallsBackToTheBackupWhenTheJobListIsUnreadable() {
        val dir = tempDir()
        val store = VideoJobStore(dir)
        store.add(VideoJob(id = "job-1", uri = "content://x/1", displayName = "a.mp4", phase = VideoJobPhase.DONE))
        store.flush()
        store.add(VideoJob(id = "job-2", uri = "content://x/2", displayName = "b.mp4", phase = VideoJobPhase.DONE))
        store.flush()

        // 清單檔壞掉了（內容不完整）：用上一次存好的那份，不會整個清單變空
        File(dir, "jobs.json").writeText("[{\"id\":\"job-1\",\"uri\":")
        val reopened = VideoJobStore(dir)
        assertEquals(listOf("job-1"), reopened.jobs.value.map { it.id })
        // 壞掉的那份留著，沒有被蓋掉
        assertTrue(File(dir, "jobs.json.bad").exists())

        // 清單檔不見了（剛好在換檔的那一瞬間被關掉）也一樣
        reopened.add(VideoJob(id = "job-3", uri = "content://x/3", displayName = "c.mp4", phase = VideoJobPhase.DONE))
        reopened.flush()
        reopened.add(VideoJob(id = "job-4", uri = "content://x/4", displayName = "d.mp4", phase = VideoJobPhase.DONE))
        reopened.flush()
        File(dir, "jobs.json").delete()
        assertEquals(listOf("job-1", "job-3"), VideoJobStore(dir).jobs.value.map { it.id })
    }

    @Test
    fun recognitionStateRemembersWhereTheFileCouldNotBeRead() {
        val dir = tempDir()
        val store = VideoJobStore(dir)
        store.add(VideoJob(id = "job-1", uri = "content://x/1", displayName = "a.mp4"))
        assertEquals(-1L, store.loadRecognition("job-1").truncatedAtMs)

        store.appendSegment("job-1", RecognizedSegment(0, 1500, "こんにちは", "ja"))
        store.saveRecognitionState("job-1", RecognitionState(resumeMs = 600_000, complete = false, truncatedAtMs = 600_000))
        val ck = VideoJobStore(dir).loadRecognition("job-1")
        assertEquals(600_000L, ck.truncatedAtMs)
        assertEquals(600_000L, ck.resumeMs)
        assertFalse(ck.complete)

        // 整部片都沒聽到人聲時，下次「繼續」要從頭重新辨識
        store.resetRecognition("job-1")
        val fresh = store.loadRecognition("job-1")
        assertEquals(0, fresh.segments.size)
        assertEquals(0L, fresh.resumeMs)
        assertEquals(-1L, fresh.truncatedAtMs)
    }

    @Test
    fun storeCheckpointsSurviveATornWrite() {
        val dir = tempDir()
        val store = VideoJobStore(dir)
        store.add(VideoJob(id = "job-1", uri = "content://x/1", displayName = "a.mp4"))

        assertEquals(0, store.loadRecognition("job-1").segments.size)
        store.appendSegment("job-1", RecognizedSegment(0, 1500, "こんにちは", "ja"))
        store.appendSegment("job-1", RecognizedSegment(2000, 4000, "元気ですか\n「はい」", "ja"))
        // 模擬寫到一半 App 被關掉：檔案最後留下半行
        File(store.dir("job-1"), "segments.jsonl").appendText("\n{\"startMs\":5000,\"endMs\":60")
        store.appendSegment("job-1", RecognizedSegment(7000, 9000, "三番目", "zh"))
        store.saveRecognitionState("job-1", RecognitionState(resumeMs = 3000))

        val ck = VideoJobStore(dir).loadRecognition("job-1")
        assertEquals(listOf("こんにちは", "元気ですか\n「はい」", "三番目"), ck.segments.map { it.text })
        // 中斷點不會早於最後一段的結尾
        assertEquals(9000, ck.resumeMs)
        assertFalse(ck.complete)
        store.saveRecognitionState("job-1", RecognitionState(resumeMs = 60_000, complete = true))
        assertEquals(60_000, store.loadRecognition("job-1").resumeMs)
        assertTrue(store.loadRecognition("job-1").complete)

        store.appendTranslation("job-1", TranslatedLine(1, "こんにちは", "", ok = false))
        store.appendTranslation("job-1", TranslatedLine(2, "元気ですか", "你好嗎"))
        store.appendTranslation("job-1", TranslatedLine(1, "こんにちは", "你好"))
        val lines = store.loadTranslations("job-1")
        assertEquals(TranslatedLine(1, "こんにちは", "你好", ok = true), lines[1])
        assertEquals("你好嗎", lines[2]?.translation)

        val cues = listOf(SubtitleCue(1, 0, 1500, "こんにちは", "ja", "你好"))
        assertNull(store.loadCues("job-1"))
        store.saveCues("job-1", cues)
        assertEquals(cues, store.loadCues("job-1"))

        store.clearCheckpoints("job-1")
        assertTrue(store.loadRecognition("job-1").segments.isEmpty())
        assertTrue(store.loadTranslations("job-1").isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun storeRejectsIdsThatCouldEscapeItsFolder() {
        VideoJobStore(tempDir()).dir("../outside")
    }

    @Test
    fun jobListShowsRunningThenQueuedThenFinishedNewestFirst() {
        fun job(id: String, phase: VideoJobPhase) = VideoJob(id = id, uri = "content://x/$id", displayName = "$id.mp4", phase = phase)
        // 存的順序是「舊 → 新」
        val jobs = listOf(
            job("done-old", VideoJobPhase.DONE),
            job("failed", VideoJobPhase.FAILED),
            job("running", VideoJobPhase.TRANSLATING),
            job("done-new", VideoJobPhase.DONE),
            job("queued-1", VideoJobPhase.QUEUED),
            job("queued-2", VideoJobPhase.QUEUED),
        )
        assertEquals(
            listOf("running", "queued-1", "queued-2", "done-new", "failed", "done-old"),
            tw.jptranslator.ui.subtitles.ordered(jobs).map { it.id },
        )
    }
}
