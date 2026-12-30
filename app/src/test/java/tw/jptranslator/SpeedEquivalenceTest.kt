package tw.jptranslator

import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.TaiwanTerms
import tw.jptranslator.engine.ocr.paddle.ImageOps
import tw.jptranslator.engine.ocr.paddle.Pixels
import tw.jptranslator.engine.ocr.paddle.TextBox
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.Fog
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.engine.vision.Veil
import tw.jptranslator.reference.RefImageOps
import tw.jptranslator.reference.RefOpenCC
import tw.jptranslator.reference.RefTaiwanTerms
import tw.jptranslator.reference.RefVeil

/**
 * 加速過的寫法和原本的（[tw.jptranslator.reference]）算出來要完全一樣：小數比的是每一個位元，不是「差不多」。
 * 亂數的種子固定，每次跑的內容都相同。
 */
class SpeedEquivalenceTest {
    private fun dict(name: String) = File("src/main/assets/opencc/$name").inputStream()
    private val now = OpenCC(::dict)
    private val ref = RefOpenCC(::dict)

    private fun same(what: String, want: FloatArray, got: FloatArray) {
        assertEquals("$what：長度", want.size, got.size)
        for (i in want.indices) if (want[i].toRawBits() != got[i].toRawBits()) throw AssertionError("$what：第 $i 個不同，原本 ${want[i]}，現在 ${got[i]}")
    }

    /** [kind] 0：雜訊；1：平滑的漸層；2：白底黑字；3：雜訊裡有一塊不知道（透明）的。 */
    private fun image(r: Random, w: Int, h: Int, kind: Int) = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        when (kind) {
            0 -> r.nextInt() or (0xFF shl 24)
            1 -> (0xFF shl 24) or ((x * 255 / w) shl 16) or ((y * 255 / h) shl 8) or ((x + y) and 0xFF)
            2 -> if (x % 7 < 2 && y % 23 in 4..17) 0xFF101010.toInt() else 0xFFFDFDFD.toInt()
            else -> if (x in w / 4..w / 2 && y < h / 2) 0 else r.nextInt() or (0xFF shl 24)
        }
    }

    // ── 文字辨識 ─────────────────────────────────────────────────

    @Test
    fun resizeIsBitIdentical() {
        val r = Random(1)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        // 縮小、放大、不變、極端的長寬比，每個方向取 1～4 個點都要走到
        val sizes = listOf(1080 to 2400, 2400 to 1080, 333 to 517, 64 to 64, 31 to 1200, 1 to 1, 1 to 90, 641 to 97)
        val targets = listOf(480 to 1056, 736 to 1600, 64 to 64, 32 to 320, 320 to 32, 96 to 160)
        for ((n, s) in sizes.withIndex()) for ((w, h) in targets) {
            val src = Pixels(s.first, s.second, image(r, s.first, s.second, n % 4))
            val a = FloatArray(3 * w * h)
            val b = FloatArray(3 * w * h)
            RefImageOps.resizeNormalized(src, w, h, mean, std, a)
            ImageOps.resizeNormalized(src, w, h, mean, std, b)
            same("$s → $w×$h", a, b)
        }
    }

    @Test
    fun cropIsBitIdentical() {
        val r = Random(2)
        repeat(400) { n ->
            val iw = r.nextInt(8, 700)
            val ih = r.nextInt(8, 700)
            val src = Pixels(iw, ih, image(r, iw, ih, n % 4))
            // 正的、斜的、有一部分在影像外面的框
            val angle = if (n % 3 == 0) 0f else (r.nextFloat() - 0.5f) * 1.2f
            val cx = r.nextFloat() * iw
            val cy = r.nextFloat() * ih
            val bw = 2f + r.nextFloat() * 500
            val bh = 2f + r.nextFloat() * 300
            val c = cos(angle)
            val s = sin(angle)
            fun px(u: Float, v: Float) = cx + u * bw / 2 * c - v * bh / 2 * s
            fun py(u: Float, v: Float) = cy + u * bw / 2 * s + v * bh / 2 * c
            val box = TextBox(
                floatArrayOf(px(-1f, -1f), px(1f, -1f), px(1f, 1f), px(-1f, 1f)),
                floatArrayOf(py(-1f, -1f), py(1f, -1f), py(1f, 1f), py(-1f, 1f)), 1f,
            )
            val w = r.nextInt(1, 400)
            val full = w + r.nextInt(0, 50)
            val offset = r.nextInt(0, 100)
            val a = FloatArray(offset + 3 * full * 48)
            val b = a.copyOf()
            for (vertical in listOf(false, true)) {
                RefImageOps.cropNormalized(src, box, vertical, w, 48, full, a, offset)
                ImageOps.cropNormalized(src, box, vertical, w, 48, full, b, offset)
                same("第 $n 個框 直排=$vertical", a, b)
            }
        }
    }

    // ── 疊圖的底 ─────────────────────────────────────────────────

    @Test
    fun veilIsIdentical() {
        val r = Random(4)
        var fogs = 0
        repeat(500) { n ->
            val w = r.nextInt(1, 260)
            val h = r.nextInt(1, 160)
            val box = Box(r.nextInt(500), r.nextInt(500), 0, 0).let { Box(it.left, it.top, it.left + w, it.top + h) }
            val px = image(r, w, h, n % 4)
            val bg = if (n % 2 == 0) 0xFFFDFDFD.toInt() else r.nextInt() or (0xFF shl 24)
            val ink = TextInk(bg, TextInk.readableOn(bg), r.nextInt(0, 90))
            val blur = listOf(0f, 0.2f, 0.45f, 0.7f, 1f)[n % 5]
            val tint = listOf(0f, 0.3f, 0.8f)[n % 3]
            val a = Fog.make(px, box, ink, blur, tint)
            if (a != null) fogs++
            for (cover in listOf(false, true)) for (fog in listOf(a, null)) {
                val va = RefVeil.make(px, box, 0.8f, fog, ink.background, cover)!!
                val vb = Veil.make(px, box, 0.8f, fog, ink.background, cover)!!
                assertEquals(va.box, vb.box)
                assertTrue("第 $n 塊：底 cover=$cover 霧=${fog != null}", va.colors.contentEquals(vb.colors))
            }
        }
        assertTrue("$fogs", fogs > 200)
    }

    // ── 文字 ─────────────────────────────────────────────────────

    private val files = listOf("STPhrases.txt", "STCharacters.txt", "TWPhrases.txt", "TWVariantsPhrases.txt", "TWVariants.txt")
    private val words by lazy { files.flatMap { f -> dict(f).bufferedReader().readLines().filter { '\t' in it }.map { it.substringBefore('\t') } } }

    /** 字典裡的每一個詞，和把詞、假名、標點、英數亂接在一起的句子。 */
    @Test
    fun chineseConversionIsIdentical() {
        val r = Random(5)
        val filler = "，。！？「」 \nabcXYZ019ー々のはをがアイウ😀𠮷한"
        assertTrue(words.size > 40_000)
        for (w in words) assertEquals(ref.s2twp(w), now.s2twp(w))
        repeat(8_000) {
            val s = buildString {
                repeat(r.nextInt(1, 14)) {
                    val w = words[r.nextInt(words.size)]
                    append(if (r.nextInt(4) == 0) w.dropLast(1) else w)
                    if (r.nextInt(3) == 0) append(filler[r.nextInt(filler.length)])
                }
            }
            val out = ref.s2twp(s)
            assertEquals(out, now.s2twp(s))
            assertEquals(RefTaiwanTerms.toTaiwan(out), TaiwanTerms.toTaiwan(out))
            assertEquals(RefTaiwanTerms.toMainland(out), TaiwanTerms.toMainland(out))
        }
        assertEquals("", now.s2twp(""))
    }
}
