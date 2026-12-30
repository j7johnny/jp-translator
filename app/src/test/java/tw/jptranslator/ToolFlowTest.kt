package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.doc.DocException
import tw.jptranslator.engine.doc.DocFormat
import tw.jptranslator.engine.doc.DocReader
import tw.jptranslator.engine.doc.DocWriter
import tw.jptranslator.engine.doc.DocOutput
import tw.jptranslator.engine.doc.SubtitleFiles
import tw.jptranslator.engine.video.CueBuilder
import tw.jptranslator.engine.video.JobImport
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.engine.video.RecognizedSegment
import tw.jptranslator.engine.video.SrtMode
import tw.jptranslator.engine.video.SrtWriter
import tw.jptranslator.engine.video.SubtitleCue
import tw.jptranslator.engine.video.SubtitleKind
import tw.jptranslator.engine.video.TranscriptWriter
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.engine.video.VideoJobStore
import tw.jptranslator.ui.more.toolLine
import tw.jptranslator.ui.subtitles.StepState
import tw.jptranslator.ui.subtitles.steps
import java.nio.file.Files

/** 字幕檔翻譯、錄音轉逐字稿、文件翻譯：來源怎麼變成一句一句、翻完怎麼變回檔案。 */
class ToolFlowTest {

    @Test
    fun subtitleLinesKeepTheirTimesAndAreNotSplit() {
        val long = "これはとても長い字幕の一行です。" + "まだ続きます。".repeat(12)
        val lines = listOf(SubtitleFiles.Line(1000, 3000, "一行目\n二行目"), SubtitleFiles.Line(4000, 4200, long), SubtitleFiles.Line(5000, 6000, "♪～"))
        val segments = JobImport.subtitles(lines, Lang.JA)
        // 只有符號的那一句不翻
        assertEquals(2, segments.size)
        assertEquals("一行目二行目", segments[0].text)
        val cues = CueBuilder.build(segments, verbatim = true)
        assertEquals(listOf(1000L to 3000L, 4000L to 4200L), cues.map { it.startMs to it.endMs })
        assertEquals(long, cues[1].source)
        // 當成辨識結果的話，那一句會被拆開、時間也會被拉長
        assertTrue(CueBuilder.build(segments).size > 2)
    }

    @Test
    fun longParagraphsAreSplitWithoutLosingAnything() {
        val para = ("彼は静かに扉を開けた。「誰かいるのか？」返事はない、ただ風の音だけが聞こえる。" +
            "廊下の奥には古い時計があり、その針は三時を指したまま止まっていた。").repeat(4)
        val pieces = JobImport.split(para)
        assertTrue(pieces.size > 1)
        assertTrue(pieces.all { it.length <= JobImport.MAX_PIECE })
        assertEquals(para, pieces.joinToString(""))
        // 下引號留在前一句
        assertTrue(pieces.none { it.startsWith("」") })
        // 沒有標點的長字串也切得開
        val solid = "あ".repeat(400)
        assertEquals(solid, JobImport.split(solid).joinToString(""))
        assertEquals(listOf("短い段落。"), JobImport.split("短い段落。"))
    }

    @Test
    fun documentPiecesGoBackToTheirParagraphs() {
        val long = "一つ目の文です。".repeat(30)
        val segments = JobImport.document(listOf("題名", long, "最後の段落。"), Lang.JA)
        assertEquals(listOf(0, 2), listOf(segments.first().block, segments.last().block))
        assertTrue(segments.count { it.block == 1 } > 1)
        val cues = CueBuilder.build(segments, verbatim = true).map { c ->
            when {
                c.block == 0 -> c.copy(translation = "標題")
                // 中間那一段有一句沒翻成功：那一句用原文頂替
                c.block == 1 && c.index == 3 -> c.copy(failed = true)
                c.block == 1 -> c.copy(translation = "譯")
                else -> c
            }
        }
        val blocks = JobImport.blocks(cues)
        assertEquals(listOf("題名", long, "最後の段落。"), blocks.sources)
        assertEquals("標題", blocks.translations[0])
        assertTrue(blocks.translations[1]!!.contains("譯") && blocks.translations[1]!!.contains(cues[2].source))
        // 整段都沒有譯文：留原文
        assertNull(blocks.translations[2])
    }

    @Test
    fun importedSegmentsSurviveARestartInFileOrder() {
        val store = VideoJobStore(Files.createTempDirectory("tool").toFile())
        val id = "11111111-1111-1111-1111-111111111111"
        store.add(VideoJob(id, "content://x", "小說.txt", kind = JobKind.DOCUMENT))
        val segments = JobImport.document(listOf("第一段。", "第二段。", "第三段。"), Lang.JA)
        store.importSegments(id, segments)
        val checkpoint = store.loadRecognition(id)
        assertTrue(checkpoint.complete && checkpoint.verbatim)
        assertEquals(listOf("第一段。", "第二段。", "第三段。"), checkpoint.cues().map { it.source })
        assertEquals(listOf(0, 1, 2), checkpoint.cues().map { it.block })
        // 邊翻邊看全部內容的那一邊也是一段一句
        assertEquals(3, store.transcript(id).read().size)
    }

    @Test
    fun outputFileNamesDoNotCollideWithTheOriginal() {
        assertEquals("第1話.zh-TW", JobImport.subtitleBase("第1話.ja.srt", Lang.ZH))
        assertEquals("第1話.zh-TW", JobImport.subtitleBase("第1話.srt", Lang.ZH))
        assertEquals("movie.ja", JobImport.subtitleBase("movie.zh.ass", Lang.JA))
        assertEquals("小說.zh-TW.epub", JobImport.docFileName("小說.epub", DocFormat.EPUB, DocOutput.TRANSLATED, Lang.ZH))
        assertEquals("報告.對照.docx", JobImport.docFileName("報告.pdf", DocFormat.DOCX, DocOutput.BILINGUAL, Lang.ZH))
        assertEquals(DocFormat.DOCX, JobImport.target(DocFormat.PDF, null))
        assertEquals(DocFormat.TXT, JobImport.target(DocFormat.PDF, "TXT"))
        // 這種來源存不了的格式：用預設的
        assertEquals(DocFormat.EPUB, JobImport.target(DocFormat.EPUB, "PDF"))
        assertEquals("application/epub+zip", JobImport.mime("a.zh-TW.epub"))
    }

    /** 真的字幕檔：讀進來、翻完、存成 .srt，時間一格都沒動。 */
    @Test
    fun subtitleFileRoundTripKeepsEveryTime() {
        val srt = "1\n00:00:01,000 --> 00:00:02,500\nおはよう\n\n2\n00:00:03,000 --> 00:00:03,200\n<i>行ってきます</i>\n\n"
        val segments = JobImport.read(JobKind.SUBTITLE, "第1話.ja.srt", Lang.JA) { srt.byteInputStream() }
        assertEquals(listOf("おはよう", "行ってきます"), segments.map { it.text })
        val cues = CueBuilder.build(segments, verbatim = true).mapIndexed { i, c -> c.copy(translation = listOf("早安", "我出門了")[i]) }
        val out = SrtWriter.render(cues, SubtitleKind.ZH).replace("\r\n", "\n")
        assertTrue(out.contains("00:00:01,000 --> 00:00:02,500\n早安"))
        assertTrue(out.contains("00:00:03,000 --> 00:00:03,200\n我出門了"))
    }

    /** 真的文字檔：讀成段落、長的拆開翻、接回去存成 txt 和 Word，段落數和順序都對得上。 */
    @Test
    fun documentRoundTripPutsTranslationsBackInTheirParagraphs() {
        val long = "これは長い段落です。".repeat(40)
        val text = "題名\n\n　$long\n　短い段落。\n"
        val open = { text.byteInputStream() }
        val segments = JobImport.read(JobKind.DOCUMENT, "小說.txt", Lang.JA, open)
        val cues = CueBuilder.build(segments, verbatim = true).map { it.copy(translation = "【${it.block}】") }
        val blocks = JobImport.blocks(cues)
        // 和讀檔那一邊的段落完全一樣（存檔時靠這個對回原檔）
        assertEquals(DocReader.read(DocFormat.TXT, open).blocks, blocks.sources)
        assertEquals(3, blocks.sources.size)

        val txt = java.io.ByteArrayOutputStream()
        DocWriter.write(DocFormat.TXT, DocFormat.TXT, open, blocks.sources, blocks.translations, DocOutput.TRANSLATED, txt)
        val saved = txt.toString(Charsets.UTF_8)
        assertTrue(saved.contains("【0】") && saved.contains("【1】【1】") && saved.contains("【2】"))
        assertFalse(saved.contains("短い段落"))

        val both = java.io.ByteArrayOutputStream()
        DocWriter.write(DocFormat.TXT, DocFormat.TXT, open, blocks.sources, blocks.translations, DocOutput.BILINGUAL, both)
        assertTrue(both.toString(Charsets.UTF_8).let { it.indexOf("短い段落。") in 0 until it.indexOf("【2】") })

        // 存成 Word 再讀回來：譯文一段不少
        val docx = java.io.ByteArrayOutputStream()
        DocWriter.write(DocFormat.TXT, DocFormat.DOCX, open, blocks.sources, blocks.translations, DocOutput.TRANSLATED, docx)
        val back = DocReader.read(DocFormat.DOCX) { docx.toByteArray().inputStream() }.blocks
        assertEquals(3, back.size)
        assertEquals("【2】", back[2])
    }

    @Test
    fun unsupportedFilesSayWhyInsteadOfCrashing() {
        val doc = runCatching { JobImport.read(JobKind.DOCUMENT, "舊文件.doc", Lang.JA) { ByteArray(0).inputStream() } }.exceptionOrNull()
        assertTrue(doc is DocException && doc.message!!.contains("docx"))
        val sub = runCatching { JobImport.read(JobKind.SUBTITLE, "影片.mp4", Lang.JA) { ByteArray(0).inputStream() } }.exceptionOrNull()
        assertTrue(sub is DocException)
        val broken = runCatching { JobImport.read(JobKind.DOCUMENT, "壞掉.epub", Lang.JA) { "not a zip".byteInputStream() } }.exceptionOrNull()
        assertTrue(broken is DocException)
    }

    @Test
    fun transcriptShowsTimeThenWhatWasSaid() {
        val cues = listOf(
            SubtitleCue(1, 5_000, 8_000, "こんにちは", translation = "你好"),
            SubtitleCue(2, 3_725_000, 3_728_000, "ありがとう", failed = true),
        )
        assertEquals("[00:05]\nこんにちは\n你好\n\n[1:02:05]\nありがとう\n\n", TranscriptWriter.render(cues, SrtMode.SOURCE_FIRST))
        // 只要譯文時，沒翻成功的那一句用原文頂替
        assertEquals("[00:05]\n你好\n\n[1:02:05]\nありがとう\n\n", TranscriptWriter.render(cues, SrtMode.ZH_ONLY))
        assertEquals("會議.逐字稿.txt", TranscriptWriter.file("會議.m4a", cues, SrtMode.SOURCE_FIRST).fileName)
    }

    @Test
    fun importedJobsShowThreeStepsAndCountOnlyTranslation() {
        val job = VideoJob(
            "a", "content://x", "小說.epub", kind = JobKind.DOCUMENT, phase = VideoJobPhase.TRANSLATING,
            recognitionProgress = 1f, translationProgress = 0.4f, recognizedCount = 100, totalCues = 100, translatedCues = 40,
        )
        val bar = steps(job)
        assertEquals(listOf("讀取檔案", "翻譯", "存檔"), bar.map { it.label })
        assertEquals(listOf(StepState.DONE, StepState.ACTIVE, StepState.TODO), bar.map { it.state })
        assertEquals(0.4f, job.overallProgress, 0.001f)
        // 影片還是四格
        assertEquals(4, steps(job.copy(kind = JobKind.VIDEO)).size)
    }

    @Test
    fun eachToolRowCountsOnlyItsOwnJobs() {
        val jobs = listOf(
            VideoJob("a", "u", "a.mp4", phase = VideoJobPhase.DONE),
            VideoJob("b", "u", "b.epub", kind = JobKind.DOCUMENT, phase = VideoJobPhase.TRANSLATING, recognitionProgress = 1f, translationProgress = 0.25f),
            VideoJob("c", "u", "c.srt", kind = JobKind.SUBTITLE, phase = VideoJobPhase.QUEUED),
        )
        assertEquals("1 個字幕檔", toolLine(JobKind.VIDEO, jobs))
        assertEquals("處理中・25%", toolLine(JobKind.DOCUMENT, jobs))
        assertEquals("1 個排隊中", toolLine(JobKind.SUBTITLE, jobs))
        assertEquals("現場錄音或選錄音檔", toolLine(JobKind.RECORDING, jobs))
    }
}
