package tw.jptranslator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import tw.jptranslator.engine.ocr.OrtNative
import tw.jptranslator.engine.ocr.paddle.Ctc
import tw.jptranslator.engine.ocr.paddle.DbBoxes
import tw.jptranslator.engine.ocr.paddle.ImageOps
import tw.jptranslator.engine.ocr.paddle.OcrLine
import tw.jptranslator.engine.ocr.paddle.OrtModel
import tw.jptranslator.engine.ocr.paddle.PaddleKeys
import tw.jptranslator.engine.ocr.paddle.PaddleLayout
import tw.jptranslator.engine.ocr.paddle.PaddleOcr
import tw.jptranslator.engine.ocr.paddle.PaddleParams
import tw.jptranslator.engine.ocr.paddle.Pixels
import tw.jptranslator.engine.ocr.paddle.TextBox
import tw.jptranslator.engine.ocr.OcrEngine
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.LooseLine
import tw.jptranslator.engine.vision.TextLayout
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * PP-OCR 文字辨識流程的測試。前半不需要模型；最後一個要用 -PocrLab=<資料夾> 才會跑，資料夾裡要有：
 *
 *   native/libocr-jni.so                          電腦版的 JNI：
 *       g++ -std=c++17 -O2 -fPIC -shared -I$JAVA_HOME/include -I$JAVA_HOME/include/linux -I<ORT>/include \
 *           app/src/main/cpp/ocr_jni.cpp app/src/main/cpp/asr_ort_jni.cpp -o libocr-jni.so -L<ORT>/lib -lonnxruntime -Wl,-rpath,<ORT>/lib
 *       （<ORT> 是解開的 onnxruntime-linux-x64-1.28.2.tgz）
 *   models/PP-OCRv6_small_det_onnx/inference.onnx   從 Hugging Face 的 PaddlePaddle/PP-OCRv6_small_det_onnx 下載
 *   models/PP-OCRv6_small_rec_onnx/inference.onnx   同上（_rec_onnx）
 *   models/PP-OCRv6_small_rec_onnx/inference.yml
 *   models/PP-OCRv6_small_rec_onnx/keys.txt         用 PyYAML 讀 inference.yml 的 character_dict，一行一個字（核對用）
 *   frames/（任意）.jpg                              要辨識的影像，結果會印出來。
 *       檔名以 clean 開頭的，會檢查有沒有讀到開發時用的那一頁漫畫上的字（那幾張影像是使用者的錄影，沒有放進版本庫）。
 */
class PaddleOcrTest {

    // ── 偵測的後處理 ─────────────────────────────────────────────

    private fun map(w: Int, h: Int, inside: (x: Float, y: Float) -> Boolean) =
        FloatArray(w * h) { i -> if (inside(i % w + 0.5f, i / w + 0.5f)) 0.9f else 0.02f }

    @Test
    fun findsUprightBoxAndGrowsItBack() {
        // 機率圖上一塊 60×12 的橫條（模型學的是縮小一圈的範圍）
        val prob = map(160, 80) { x, y -> x in 40f..100f && y in 30f..42f }
        val boxes = DbBoxes.find(prob, 160, 80, 2f, 2f, 320, 160, unclip = 1.6f)
        assertEquals(1, boxes.size)
        val b = boxes[0]
        // 往外放大：每邊多出 面積×1.6÷周長 = 60×12×1.6÷144 = 8，再乘上座標倍率 2
        assertEquals((40 - 8) * 2f, b.left, 3f)
        assertEquals((100 + 8) * 2f, b.right, 3f)
        assertEquals((30 - 8) * 2f, b.top, 3f)
        assertEquals((42 + 8) * 2f, b.bottom, 3f)
        assertTrue("橫的框：寬大於高", b.width > b.height * 2)
        assertTrue(b.score > 0.8f)
    }

    @Test
    fun findsTiltedBoxWithoutInflatingIt() {
        // 斜 20 度的長條：外框要跟著斜，寬高不能因為歪了就變大很多
        val a = Math.toRadians(20.0)
        val ux = cos(a).toFloat()
        val uy = sin(a).toFloat()
        val prob = map(200, 160) { x, y ->
            val dx = x - 100
            val dy = y - 80
            abs(dx * ux + dy * uy) <= 50 && abs(-dx * uy + dy * ux) <= 8
        }
        val boxes = DbBoxes.find(prob, 200, 160, 1f, 1f, 200, 160, unclip = 0f)
        assertEquals(1, boxes.size)
        assertEquals(100f, boxes[0].width, 4f)
        assertEquals(16f, boxes[0].height, 4f)
    }

    /** 以 (cx, cy) 為中心、長 [len] 寬 [thick]、長邊和水平夾 [degrees] 度的長條。 */
    private fun bar(w: Int, h: Int, cx: Float, cy: Float, len: Float, thick: Float, degrees: Double): FloatArray {
        val a = Math.toRadians(degrees)
        val ux = cos(a).toFloat()
        val uy = sin(a).toFloat()
        return map(w, h) { x, y ->
            val dx = x - cx
            val dy = y - cy
            abs(dx * ux + dy * uy) <= len / 2 && abs(-dx * uy + dy * ux) <= thick / 2
        }
    }

    @Test
    fun tiltedColumnStillStartsAtItsTopEnd() {
        // 直排的一欄（長 300、寬 40），手拿歪了往兩邊各倒 15 度、30 度。
        // 以前角點是照 x 座標排的，歪超過 7.6 度就會把欄的下端當成「左邊」，整欄變成橫排而且頭尾顛倒。
        for (tilt in listOf(-30.0, -15.0, -5.0, 0.0, 5.0, 15.0, 30.0)) {
            val prob = bar(400, 400, 200f, 200f, 300f, 40f, 90.0 + tilt)
            val b = DbBoxes.find(prob, 400, 400, 1f, 1f, 400, 400, unclip = 0f).single()
            assertEquals("歪 $tilt 度：高", 300f, b.height, 6f)
            assertEquals("歪 $tilt 度：寬", 40f, b.width, 6f)
            // 前兩個角是上端（左上、右上），後兩個是下端
            assertTrue("歪 $tilt 度：上端在上面", b.ys[0] < 120 && b.ys[1] < 120 && b.ys[2] > 280 && b.ys[3] > 280)
            assertTrue("歪 $tilt 度：左上在右上的左邊", b.xs[0] < b.xs[1] && b.xs[3] < b.xs[2])
        }
        // 橫排的一行歪 20 度、-20 度：從左端排起
        for (tilt in listOf(-20.0, 20.0)) {
            val prob = bar(400, 400, 200f, 200f, 300f, 40f, tilt)
            val b = DbBoxes.find(prob, 400, 400, 1f, 1f, 400, 400, unclip = 0f).single()
            assertEquals(300f, b.width, 6f)
            assertEquals(40f, b.height, 6f)
            assertTrue("歪 $tilt 度：左端在左邊", b.xs[0] < 100 && b.xs[3] < 100 && b.xs[1] > 300 && b.xs[2] > 300)
            assertTrue("歪 $tilt 度：上面的角在上面", b.ys[0] < b.ys[3] && b.ys[1] < b.ys[2])
        }
    }

    @Test
    fun tiltedColumnIsCroppedTopToLeft() {
        // 一欄由上到下從紅變藍、歪了 15 度：裁下來轉正之後，左邊要是紅的、右邊是藍的（不能顛倒）
        val size = 400
        val a = Math.toRadians(90.0 + 15.0)
        val ux = cos(a).toFloat()
        val uy = sin(a).toFloat()
        val img = Pixels(size, size, IntArray(size * size) { i ->
            val dx = i % size + 0.5f - 200
            val dy = i / size + 0.5f - 200
            val along = dx * ux + dy * uy // 沿著欄的方向：-150（上端）～150（下端）
            val across = -dx * uy + dy * ux
            if (abs(along) <= 150 && abs(across) <= 20) {
                val t = ((along + 150) / 300 * 255).toInt().coerceIn(0, 255)
                (0xFF shl 24) or ((255 - t) shl 16) or t
            } else {
                0xFFFFFFFF.toInt()
            }
        })
        val prob = bar(size, size, 200f, 200f, 300f, 40f, 90.0 + 15.0)
        val box = DbBoxes.find(prob, size, size, 1f, 1f, size, size, unclip = 0f).single()
        assertTrue(box.height >= box.width * 1.5f)
        val outW = 240
        val out = FloatArray(3 * 48 * outW)
        ImageOps.cropNormalized(img, box, vertical = true, w = outW, h = 48, fullWidth = outW, out = out, offset = 0)
        val plane = 48 * outW
        fun blue(x: Int) = out[24 * outW + x]
        fun red(x: Int) = out[2 * plane + 24 * outW + x]
        assertTrue("左邊（欄的上端）是紅的", red(12) > 0.6f && blue(12) < -0.6f)
        assertTrue("右邊（欄的下端）是藍的", blue(outW - 13) > 0.6f && red(outW - 13) < -0.6f)
    }

    @Test
    fun separatesNeighbouringColumnsAndDropsWeakOnes() {
        val prob = FloatArray(120 * 100) { 0.02f }
        fun fill(x0: Int, x1: Int, y0: Int, y1: Int, v: Float) {
            for (y in y0 until y1) for (x in x0 until x1) prob[y * 120 + x] = v
        }
        fill(20, 28, 10, 80, 0.9f) // 第一欄
        fill(34, 42, 10, 60, 0.9f) // 第二欄（隔 6 個點）
        fill(70, 110, 40, 48, 0.32f) // 很淡的一條：平均機率不到門檻
        fill(5, 7, 90, 92, 0.9f) // 太小，不算文字
        val boxes = DbBoxes.find(prob, 120, 100, 1f, 1f, 120, 100, unclip = 0f).sortedBy { it.left }
        assertEquals(2, boxes.size)
        assertTrue(boxes.all { it.height > it.width * 3 })
        assertEquals(20f, boxes[0].left, 1.5f)
        assertEquals(34f, boxes[1].left, 1.5f)
    }

    // ── 辨識的解碼 ───────────────────────────────────────────────

    @Test
    fun ctcCollapsesRepeatsAndSkipsBlanks() {
        val keys = listOf("日", "本", "語")
        // 位置：0 是空白符號，1～3 是字，4 是空格
        val steps = intArrayOf(1, 1, 0, 2, 0, 0, 2, 4, 3, 3)
        val pairs = FloatArray(steps.size * 2) { if (it % 2 == 0) steps[it / 2].toFloat() else 0.8f }
        val (text, confidence) = Ctc.decode(pairs, 0, steps.size, keys)
        assertEquals("日本本 語", text)
        assertEquals(0.8f, confidence, 1e-4f)
        assertEquals("" to 0f, Ctc.decode(FloatArray(8), 0, 4, keys))
    }

    @Test
    fun detSizeKeepsAspectAndUsesMultiplesOf32() {
        assertEquals(1088 to 1280, PaddleOcr.detSize(1080, 1290, 1600))
        // 手機的螢幕截圖：較長邊縮到 1600 左右
        val (w, h) = PaddleOcr.detSize(1080, 2400, 1600)
        assertEquals(0, w % 32)
        assertEquals(0, h % 32)
        assertEquals(1600, h)
        assertEquals(720f, w.toFloat(), 32f)
        // 小圖不放大
        assertEquals(320 to 224, PaddleOcr.detSize(320, 230, 1600))
    }

    // ── 裁切與轉向 ───────────────────────────────────────────────

    @Test
    fun verticalCropIsRotatedSoTopBecomesLeft() {
        // 一張由上到下從紅變藍的直條：轉正之後應該是由左到右從紅變藍
        val w = 40
        val h = 200
        val img = Pixels(w, h, IntArray(w * h) { i ->
            val t = (i / w) * 255 / (h - 1)
            (0xFF shl 24) or ((255 - t) shl 16) or t
        })
        val box = TextBox(floatArrayOf(0f, w.toFloat(), w.toFloat(), 0f), floatArrayOf(0f, 0f, h.toFloat(), h.toFloat()), 1f)
        val outW = 240
        val out = FloatArray(3 * 48 * outW)
        ImageOps.cropNormalized(img, box, vertical = true, w = outW, h = 48, fullWidth = outW, out = out, offset = 0)
        val plane = 48 * outW
        fun blue(x: Int, y: Int) = out[y * outW + x] // 第一面是藍
        fun red(x: Int, y: Int) = out[2 * plane + y * outW + x]
        assertTrue("左邊（原本的上面）是紅的", red(2, 24) > 0.8f && blue(2, 24) < -0.8f)
        assertTrue("右邊（原本的下面）是藍的", blue(outW - 3, 24) > 0.8f && red(outW - 3, 24) < -0.8f)
        // 同一欄從上到下顏色一樣（原本同一列的顏色相同）
        assertEquals(red(100, 2), red(100, 45), 0.02f)
    }

    @Test
    fun horizontalCropPadsTheRightSideWithZero() {
        val img = Pixels(100, 20, IntArray(2000) { 0xFFFFFFFF.toInt() })
        val box = TextBox(floatArrayOf(0f, 100f, 100f, 0f), floatArrayOf(0f, 0f, 20f, 20f), 1f)
        val out = FloatArray(3 * 48 * 320)
        ImageOps.cropNormalized(img, box, vertical = false, w = 240, h = 48, fullWidth = 320, out = out, offset = 0)
        assertEquals(1f, out[10 * 320 + 100], 1e-3f)
        assertEquals(0f, out[10 * 320 + 300], 0f)
    }

    // ── 字表 ────────────────────────────────────────────────────

    @Test
    fun readsCharacterListFromModelConfig() {
        val yaml = """
            Global:
              model_name: PP-OCRv6_small_rec
            PostProcess:
              name: CTCLabelDecode
              character_dict:
              - '!'
              - '"'
              - ${"$"}
              - ''${"''"}
              - ':'
              - \
              - A
              - 日
              - ${'\u3000'}
              - 🛁
        """.trimIndent() + "\n"
        // 全形空白也是字表裡的一個字，不能被當成空白吃掉
        assertEquals(listOf("!", "\"", "$", "'", ":", "\\", "A", "日", "\u3000", "🛁"), PaddleKeys.parse(yaml))
        assertEquals(emptyList<String>(), PaddleKeys.parse("Global:\n  model_name: x\n"))
        // 一行一個字的 .txt：行裡的空白也是字，只有最後的空行不算
        assertEquals(listOf("!", "\u3000", " ", "日"), PaddleKeys.load("keys.txt", "!\n\u3000\n \n日\n"))
        assertEquals(listOf("a", "b"), PaddleKeys.load("keys.txt", "a\r\nb"))
    }

    // ── 版面：一行一行的結果分成段落 ─────────────────────────────────

    // ── 網頁、文章的內文：行距很大的一整段 ──

    /** 實機回報的網頁（千歲 JAL 國際馬拉松的公告）：字高 40、行距 66（1.65 倍），兩段中間空一行。 */
    private val article = listOf(
        h("令和9年に開催を予定しておりました「第47回千", 120, 820, 935, 860),
        h("歳ＪＡＬ国際マラソン」について、第1回千歳Ｊ", 120, 886, 925, 926),
        h("ＡＬ国際マラソン実行委員会（令和8年12月1日開", 120, 952, 958, 992),
        h("催）において、マラソンコース付近におけるクマ", 120, 1018, 945, 1058),
        h("対策を実施していきます。誠に苦渋の決断ではあ", 120, 1084, 950, 1124),
        h("1年後の再開を目指し標記大会を中止", 120, 1150, 760, 1190),
        h("することに決定いたしました。", 120, 1216, 630, 1256),
        h("クマの生息域を走る以上リスクをゼロにすること", 120, 1400, 948, 1440),
        h("はできませんが、専門家や関係者からのご意見や", 120, 1466, 950, 1506),
    )

    @Test
    fun wideLineSpacingParagraphIsOneBlock() {
        val groups = TextLayout.arrangeLoose(article)
        assertEquals("兩段各自一塊，不是一行一塊", listOf(7, 2), groups.map { it.lines.size })
        assertEquals("照原本的順序", article.take(7).map { it.text }, groups[0].lines.map { it.text })
        // 剛好折在數字、括號前面的也接得上；上面那行自己就是清單的一項的不算
        assertTrue(TextLayout.sameParagraph(article[4], article[5]))
        val platforms = listOf(
            h("1番線 東京・上野・大宮方面行き", 120, 300, 760, 340),
            h("2番線 横浜・小田原・熱海方面行き", 120, 366, 790, 406),
        )
        assertEquals(listOf(1, 1), TextLayout.arrangeLoose(platforms).map { it.lines.size })
        // 行距這麼大、上面那行又沒排滿的：是分開的兩塊
        assertFalse(TextLayout.sameParagraph(h("本日の営業は終了しました", 120, 300, 560, 340), h("またのご来店をお待ちしております", 120, 370, 760, 410)))
    }

    /** 分段看寬度量的字級，不看框的高度（框的數字照實際辨識結果）。 */
    @Test
    fun paragraphsAreGroupedByMeasuredSize() {
        // 行距 2.3 倍框高，其實是字級的 1.8 倍：同一段
        val body = listOf(
            h("鉄道各社は計画運休を検討しており、利用者に最新", 42, 700, 995, 733),
            h("の情報を確認するよう求めている。空の便にも影響", 42, 773, 1001, 811),
        )
        assertEquals(1, TextLayout.arrangeLoose(body).size)
        // 18 級的標題和 14 級的說明：不是同一段
        val item = listOf(h("文字サイズと表示サイズ", 52, 480, 571, 522), h("テキストを読みやすくします", 52, 540, 530, 583))
        assertEquals(2, TextLayout.arrangeLoose(item).size)
        // 內文 15 級、下面的按鈕 13 級
        val post = listOf(h("うちの猫、また箱に入ってる", 189, 560, 694, 603), h("返信をさらに表示する", 189, 643, 528, 680))
        assertEquals(2, TextLayout.arrangeLoose(post).size)
        // 最後一行只剩一兩個字
        val tail = listOf(h("営業時間は午前十時から午後八時までとなっておりま", 51, 726, 990, 759), h("す。", 45, 782, 104, 832))
        assertEquals(1, TextLayout.arrangeLoose(tail).size)
    }

    @Test
    fun quoteFollowedByAParticleContinuesTheSentence() {
        // 置中的三行標題：第二行在引號結束，第三行從助詞開始，是同一句
        val title = listOf(
            h("令和9年6月開催予定", 280, 480, 800, 536),
            h("「第47回千歳JAL国際マラソン」", 150, 565, 930, 621),
            h("の中止について", 345, 650, 735, 706),
        )
        val groups = TextLayout.arrangeLoose(title)
        assertEquals(listOf(1, 2), groups.map { it.lines.size })
        assertEquals(listOf("「第47回千歳JAL国際マラソン」", "の中止について"), groups[1].lines.map { it.text })
        assertTrue(TextLayout.looksWrapped("「第47回千歳JAL国際マラソン」", "の中止について"))
        // 手機上實際量到的：框比字矮一點，行距剛好超過 1.6 倍，還是同一句
        val real = TextLayout.arrangeLoose(listOf(h("「第47回千歳JAL国際マラソン」", 152, 792, 928, 845), h("の中止について", 340, 875, 726, 931)))
        assertEquals(1, real.size)
        assertFalse("引號後面不是助詞：另一句", TextLayout.looksWrapped("「第47回千歳JAL国際マラソン」", "大会結果はこちら"))
    }

    @Test
    fun linesOfOneRecognizedBlockStayTogether() {
        // 內建的文字辨識自己分好的塊：同一塊的幾行一定在一起（即使看起來不像折行）；另外再把同一段的幾塊合起來
        val lines = listOf(
            h("営業時間", 100, 100, 260, 140).copy(id = 0, block = 0),
            h("10:00〜18:00", 100, 150, 330, 190).copy(id = 1, block = 0),
            article[0].copy(id = 2, block = 1),
            article[1].copy(id = 3, block = 2),
        )
        val groups = TextLayout.arrangeLoose(lines)
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), groups.map { g -> g.lines.map { it.id } })
    }

    private fun v(text: String, l: Int, t: Int, r: Int, b: Int) = LooseLine(text, Box(l, t, r, b), true, r - l)
    private fun h(text: String, l: Int, t: Int, r: Int, b: Int) = LooseLine(text, Box(l, t, r, b), false, b - t)

    /** 實機錄影那一頁漫畫，PP-OCRv6 實際讀到的框（座標照抄）。 */
    private val mangaPage = listOf(
        h("污污漫畫[絵師たか]付き合った翌日、黒髪巨乳の生徒会長が教師にメス堕ち寝取られ～純愛崩壊", 86, 144, 947, 180),
        h("NTR~[DL版]", 88, 177, 211, 208),
        v("生徒諸君", 734, 343, 802, 563),
        v("学生として", 495, 409, 545, 588),
        v("自覚を持ち", 457, 410, 502, 586),
        v("各々が", 539, 411, 587, 522),
        v("励みながら…", 178, 499, 213, 666),
        v("勉学に", 208, 499, 242, 583),
        h("體育館", 738, 698, 856, 743),
        v("生徒会長", 449, 844, 483, 948),
        v("話なげ～", 420, 844, 455, 947),
        v("精神を育み…", 935, 897, 977, 1054),
        v("健全な", 969, 899, 1006, 979),
        v("真面目かよ", 219, 926, 254, 1048),
    )

    private fun texts(lines: List<LooseLine>, mergeVertical: Boolean = true) =
        TextLayout.arrangeLoose(lines, mergeVertical).map { g -> OcrEngine.joinLines(g.lines.map { it.text }) }

    @Test
    fun mangaColumnsBecomeOneSentencePerBubble() {
        val out = texts(mangaPage)
        for (want in listOf(
            "各々が学生として自覚を持ち", "勉学に励みながら…", "生徒会長話なげ～", "健全な精神を育み…",
            "生徒諸君", "真面目かよ", "體育館",
        )) {
            assertTrue("應該有「$want」：$out", want in out)
        }
        // 標題折成兩行：合成一段
        assertTrue(out.toString(), out.any { it.startsWith("污污漫畫") && it.endsWith("NTR~[DL版]") })
        assertEquals(8, out.size)
        // 關掉「合併直排對話框」（或來源是中文）：直排的每一欄各自一塊，但橫排折成兩行的標題照樣合成一段
        val unmerged = texts(mangaPage, mergeVertical = false)
        assertEquals(mangaPage.size - 1, unmerged.size)
        assertTrue(unmerged.toString(), "各々が" in unmerged && "学生として" in unmerged)
        assertTrue(unmerged.toString(), unmerged.any { it.startsWith("污污漫畫") && it.endsWith("NTR~[DL版]") })
    }

    @Test
    fun furiganaBesideAColumnIsDropped() {
        val lines = listOf(
            v("勉学に励む", 100, 100, 140, 300),
            // 右邊貼著一小欄假名（「べんがく」）
            v("べんがく", 142, 104, 158, 190),
            // 另一個對話框裡同樣大小的假名，不是讀音
            v("そうだね", 400, 100, 440, 260),
        )
        assertEquals(listOf("勉学に励む", "そうだね"), texts(lines))
        // 橫排：上面的小字是讀音
        val horizontal = listOf(h("東京特許許可局", 100, 100, 380, 140), h("とうきょう", 104, 80, 200, 98))
        assertEquals(listOf("東京特許許可局"), texts(horizontal))
    }

    @Test
    fun onlyLinesThatBelongTogetherAreJoined() {
        // 左右並排的兩塊（選單的兩欄）不是同一段
        assertEquals(2, texts(listOf(h("ラーメン", 40, 100, 200, 140), h("800円", 320, 100, 420, 140))).size)
        // 上下隔很遠
        assertEquals(2, texts(listOf(h("営業時間", 40, 100, 200, 140), h("年中無休", 40, 220, 200, 260))).size)
        // 字的大小差很多（標題和內文）
        assertEquals(2, texts(listOf(h("本日のおすすめ", 40, 100, 400, 170), h("季節の野菜天ぷら", 40, 176, 240, 204))).size)
        // 一句話折成兩行
        assertEquals(listOf("この先工事中のため通行できません"), texts(listOf(h("この先工事中のため", 40, 100, 330, 140), h("通行できません", 40, 142, 270, 182))))
        // 置中的兩行，上面那行很長
        assertEquals(1, texts(listOf(h("この先の道路は工事中のため", 60, 100, 520, 140), h("通行止めです", 180, 144, 400, 184))).size)
        // 菜單、告示一行一項：排得再整齊也不合併
        val menu = listOf("醤油らーめん", "味噌らーめん", "特製つけ麺", "生ビール（中）").mapIndexed { i, t -> h(t, 140, 230 + i * 105, 140 + t.length * 64, 310 + i * 105) }
        assertEquals(4, texts(menu).size)
        val prices = listOf("850円", "950円", "1,100円").mapIndexed { i, t -> h(t, 880, 230 + i * 105, 880 + t.length * 40, 310 + i * 105) }
        assertEquals(3, texts(prices).size)
        val station = listOf("1番線　山手線（渋谷・新宿方面）", "2番線　山手線（上野・池袋方面）").mapIndexed { i, t -> h(t, 60, 220 + i * 115, 60 + t.length * 64, 300 + i * 115) }
        assertEquals(2, texts(station).size)
        // 上面一句已經結束
        assertEquals(2, texts(listOf(h("本日は定休日です。", 40, 100, 400, 140), h("またのご来店をお待ちしております", 40, 144, 680, 184))).size)
        // 長標題上面一個沒對齊的小標籤：不是同一段
        assertEquals(2, texts(listOf(h("翻譯中6/12", 470, 95, 670, 135), h("付き合った翌日、黒髪の生徒会長が教師に", 86, 144, 947, 184))).size)
        // 手拿著拍，整行歪了 3 度：第二行在左邊，外框的高度和第一行（很長）的左端對得上，中心卻差很多
        val tilt = Math.toRadians(3.0)
        val long = LooseLine("付き合った翌日、黒髪の生徒会長が教師に寝取られ", Box(86, 144, 947, 225), false, 36, cos(tilt).toFloat(), sin(tilt).toFloat())
        val second = LooseLine("NTR~[DL版]", Box(84, 184, 211, 226), false, 34, cos(tilt).toFloat(), sin(tilt).toFloat())
        assertEquals(1, texts(listOf(long, second)).size)
        // 直排的句尾「！」被框成另一塊：接回那一欄（不管有沒有開「合併直排對話框」，順序都要對）
        val tail = listOf(h("！", 104, 224, 136, 256), v("やめろ", 100, 100, 140, 220))
        assertEquals(listOf("やめろ！"), texts(tail))
        assertEquals(listOf("やめろ！"), texts(tail, mergeVertical = false))
        // 中文的告示（來源是中文時不合併直排，但段落要合）
        val zh = listOf(h("前方道路施工中，", 40, 100, 330, 140), h("請改走替代道路。", 40, 142, 330, 182))
        assertEquals(listOf("前方道路施工中，請改走替代道路。"), texts(zh, mergeVertical = false))
    }

    // ── 用真的模型跑（-PocrLab=資料夾）────────────────────────────

    private val lab: File? = System.getProperty("ocrLab")?.let(::File)?.takeIf { it.isDirectory }

    /** 讀 JPEG／PNG。測試編譯時用的是 Android 的類別庫（沒有 javax.imageio），所以繞過編譯期直接叫電腦上 JDK 的。 */
    /** 真的辨識結果 → 合併後每一塊的文字（和 App 走同一條路，含「先把歪的畫面轉正」）。 */
    private fun blocks(lines: List<OcrLine>) =
        PaddleLayout.arrange(lines).map { b -> OcrEngine.joinLines(b.lines.map { it.text }) }

    private fun loadImage(file: File): Pixels {
        val img = Class.forName("javax.imageio.ImageIO").getMethod("read", File::class.java).invoke(null, file)
        val c = img.javaClass
        val w = c.getMethod("getWidth").invoke(img) as Int
        val h = c.getMethod("getHeight").invoke(img) as Int
        val int = Int::class.javaPrimitiveType
        val rgb = c.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int)
            .invoke(img, 0, 0, w, h, null, 0, w) as IntArray
        return Pixels(w, h, rgb)
    }

    /** 一套要測的模型：偵測、辨識、字表、參數。 */
    private class Setup(val name: String, val det: String, val rec: String, val keys: String, val params: PaddleParams)

    private fun setups(dir: File): List<Setup> = listOf(
        Setup(
            "PP-OCRv6 small", "models/PP-OCRv6_small_det_onnx/inference.onnx", "models/PP-OCRv6_small_rec_onnx/inference.onnx",
            "models/PP-OCRv6_small_rec_onnx/inference.yml", PaddleParams.STOCK,
        ),
        Setup("PP-OCRv6 manga", "models/manga/det/manga_det.onnx", "models/manga/rec/manga_rec.onnx", "models/manga/ppocrv6_dict.txt", PaddleParams.MANGA),
    ).filter { File(dir, it.det).exists() && File(dir, it.rec).exists() }

    @Test
    fun readsVerticalMangaTextFromRealFrames() {
        assumeTrue("沒有指定 -PocrLab，略過", lab != null)
        val dir = lab!!
        OrtNative.load(File(dir, "native/libocr-jni.so").absolutePath)
        println("ONNX Runtime ${OrtNative.nativeVersion()}")
        // 官方 small 的字表和 PyYAML 讀出來的逐字相同
        val stockYml = File(dir, "models/PP-OCRv6_small_rec_onnx/inference.yml")
        if (stockYml.exists()) {
            assertEquals(File(dir, "models/PP-OCRv6_small_rec_onnx/keys.txt").readLines().filter { it.isNotEmpty() }, PaddleKeys.parse(stockYml.readText()))
        }
        val images = listOf("frames", "pages", "signs").flatMap { File(dir, it).listFiles().orEmpty().toList() }
            .filter { it.extension == "jpg" || it.extension == "png" }
            .sortedBy { it.name }
        for (setup in setups(dir)) {
            val keys = PaddleKeys.load(setup.keys, File(dir, setup.keys).readText())
            println("######## ${setup.name}：字表 ${keys.size} 字，${setup.params}")
            OrtModel(File(dir, setup.det).path, 4).use { det ->
                OrtModel(File(dir, setup.rec).path, 4).use { rec ->
                    val ocr = PaddleOcr(det, rec, keys, setup.params)
                    for (file in images) checkImage(ocr, file)
                }
            }
        }
        println("######## 字元正確率（%）")
        for ((name, byModel) in results) println("  %-32s %s".format(name, byModel.entries.joinToString("  ") { (k, v) -> "%s=%.1f".format(if ("960" in k) "manga" else "small", v) }))
    }

    private fun checkImage(ocr: PaddleOcr, file: File) {
        val image = loadImage(file)
        ocr.recognize(image) // 第一次比較慢（配置記憶體），不算時間
        val lines = ocr.recognize(image)
        val t = ocr.lastTiming!!
        val (dw, dh) = PaddleOcr.detSize(image.width, image.height, ocr.params.detMaxSide, ocr.params.stripBudget)
        println("== ${file.name} ${image.width}x${image.height}（偵測用 ${dw}x$dh）偵測 ${t.detMs} ms 辨識 ${t.recMs} ms 框 ${t.boxes}")
        if (System.getProperty("ocrVerbose") != null) {
            for (l in lines) {
                println("  [%4d,%4d,%4d,%4d] %s %.2f %s".format(l.box.left.toInt(), l.box.top.toInt(), l.box.right.toInt(), l.box.bottom.toInt(), if (l.vertical) "V" else "H", l.confidence, l.text))
            }
        }
        // 波浪號有兩種寫法（〜 U+301C、～ U+FF5E），模型各用各的，比較時當成一樣
        val merged = blocks(lines).map { it.replace('〜', '～') }
        println("   合併後（歪 %.1f 度）：".format(Math.toDegrees(PaddleLayout.skewRadians(lines).toDouble())) + merged.joinToString("｜"))
        // 開發時用的那一頁漫畫（使用者的錄影，沒有放進版本庫）：每一欄要讀對，合併和順序也要對
        if (file.name.startsWith("clean") || file.name.startsWith("tilt")) {
            for (want in listOf("各々が学生として自覚を持ち", "生徒会長話なげ～", "生徒諸君", "真面目かよ")) {
                assertTrue("${file.name} 合併後應該有「$want」：$merged", want in merged)
            }
            assertTrue(merged.toString(), merged.any { it.startsWith("勉学に励みながら") } && merged.any { it.startsWith("健全な精神を育み") })
            assertTrue(merged.toString(), merged.any { "育館" in it })
        }
        // mokuro 的測試頁：和 mokuro 自己的結果比（那是 manga-ocr 讀的，不是人工校對，只當參考）
        val ref = File(file.path.removeSuffix(".jpg") + ".json")
        val truth = File(file.parentFile, "truth.json").takeIf { it.exists() }
            ?.let { Json.parseToJsonElement(it.readText()).jsonObject[file.name]?.jsonArray?.map { e -> e.jsonPrimitive.content } }
        val want = when {
            truth != null -> truth
            ref.exists() -> Json.parseToJsonElement(ref.readText()).jsonObject["blocks"]!!.jsonArray.map { b ->
                b.jsonObject["lines"]!!.jsonArray.joinToString("") { it.jsonPrimitive.content }
            }
            else -> null
        }
        if (want != null) {
            // 每一塊參考文字，找讀到的裡面最像的那一塊（不管順序、不管合併成幾塊）：
            // 字元正確率 = 1 − 編輯距離 ÷ 參考的字數，照字數加權平均
            var total = 0
            var correct = 0.0
            for (w in want.map(::normalize).filter { it.isNotEmpty() }) {
                val best = merged.map(::normalize).filter { it.isNotEmpty() }.maxOfOrNull { g ->
                    // 讀到的一塊可能包含好幾塊參考（合併了）：用最像的一段來比
                    val d = bestSubstringDistance(w, g)
                    1.0 - d.toDouble() / w.length
                } ?: 0.0
                total += w.length
                correct += best.coerceAtLeast(0.0) * w.length
            }
            println("   和${if (truth != null) "正確答案" else " mokuro（manga-ocr 讀的，不是人工校對）"}比：${want.size} 塊、$total 字，字元正確率 %.1f%%".format(correct * 100 / total.coerceAtLeast(1)))
            results.getOrPut(file.name) { HashMap() }[ocr.params.toString()] = correct * 100 / total.coerceAtLeast(1)
        }
    }

    /** 各張圖、各模型的字元正確率（最後印一張表）。 */
    private val results = LinkedHashMap<String, HashMap<String, Double>>()

    /** [pattern] 和 [text] 裡最像的一段的編輯距離（[text] 的頭尾可以不算）。 */
    private fun bestSubstringDistance(pattern: String, text: String): Int {
        var prev = IntArray(text.length + 1) // 第 0 列全是 0：可以從 text 的任何位置開始
        var cur = IntArray(text.length + 1)
        for (i in 1..pattern.length) {
            cur[0] = i
            for (j in 1..text.length) cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + if (pattern[i - 1] == text[j - 1]) 0 else 1)
            val t = prev; prev = cur; cur = t
        }
        return prev.minOrNull() ?: pattern.length
    }

    /** 比較用：只留文字（標點、刪節號的寫法各家不同）。 */
    private fun normalize(s: String) = s.filter { it.isLetterOrDigit() }

    @Suppress("unused")
    private fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }
}
