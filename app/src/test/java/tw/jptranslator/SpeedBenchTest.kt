package tw.jptranslator

import java.io.File
import kotlin.random.Random
import org.junit.Assume.assumeTrue
import org.junit.Test
import tw.jptranslator.core.OpenCC
import tw.jptranslator.core.TaiwanTerms
import tw.jptranslator.engine.ocr.paddle.ImageOps
import tw.jptranslator.engine.ocr.paddle.PaddleOcr
import tw.jptranslator.engine.ocr.paddle.PaddleParams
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
 * 加速前後各花多久（選用）：設環境變數 SPEED_BENCH=1 才跑，結果印在測試報告裡。
 * 電腦上的數字只用來比較新舊寫法，不是手機上的時間。新舊輪流跑、取中位數，不受當時電腦忙不忙影響太多。
 */
class SpeedBenchTest {
    private var sink = 0L

    private fun compare(name: String, old: () -> Any?, new: () -> Any?) {
        fun once(f: () -> Any?): Double {
            val t = System.nanoTime()
            sink += f().hashCode()
            return (System.nanoTime() - t) / 1e6
        }
        val warm = System.nanoTime()
        while (System.nanoTime() - warm < 1_500_000_000L) { once(old); once(new) }
        val a = ArrayList<Double>()
        val b = ArrayList<Double>()
        val start = System.nanoTime()
        while (a.size < 15 || System.nanoTime() - start < 2_500_000_000L) { a += once(old); b += once(new) }
        a.sort()
        b.sort()
        println("BENCH|$name|%.3f|%.3f|%.1f|%d".format(a[a.size / 2], b[b.size / 2], a[a.size / 2] / b[b.size / 2], a.size))
    }

    @Test
    fun bench() {
        assumeTrue("沒有設 SPEED_BENCH，略過", System.getenv("SPEED_BENCH") == "1")
        val r = Random(1)
        val w = 1080
        val h = 2400
        val screen = Pixels(w, h, IntArray(w * h) { i -> if (i % w % 7 < 2 && i / w % 60 in 10..40) 0xFF202020.toInt() else 0xFFF0F0F0.toInt() - (i / w / 40) * 0x010101 })
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        for ((label, p) in listOf("標準版" to PaddleParams.STOCK, "漫畫版" to PaddleParams.MANGA)) {
            val (dw, dh) = PaddleOcr.detSize(w, h, p.detMaxSide, p.stripBudget)
            val out = FloatArray(3 * dw * dh)
            compare("找字前縮圖 1080×2400→$dw×$dh（$label）", { RefImageOps.resizeNormalized(screen, dw, dh, mean, std, out) }, { ImageOps.resizeNormalized(screen, dw, dh, mean, std, out) })
        }
        val lines = List(40) { n ->
            val x = 40f + n % 3 * 20
            val y = 30f + n * 57
            val bw = 300f + n * 15
            TextBox(floatArrayOf(x, x + bw, x + bw, x), floatArrayOf(y, y + 1, y + 47, y + 46), 1f)
        }
        val strip = FloatArray(3 * 48 * 1200)
        fun rw(b: TextBox) = kotlin.math.ceil(48 * b.width / b.height).toInt()
        compare("讀字前裁切 40 行", { for (b in lines) RefImageOps.cropNormalized(screen, b, false, rw(b), 48, 1200, strip, 0) }, { for (b in lines) ImageOps.cropNormalized(screen, b, false, rw(b), 48, 1200, strip, 0) })
        val box = Box(0, 0, 600, 110)
        val px = IntArray(600 * 110) { i -> if (i % 600 % 9 < 3) 0xFF303030.toInt() else (0xFFC0D0E0.toInt() - (i % 600 / 10) * 0x000100) }
        val ink = TextInk(0xFFC0D0E0.toInt(), 0xFF000000.toInt(), 40)
        val fog = Fog.make(px, box, ink)
        compare("疊圖扣掉原文（有霧），20 塊", { repeat(20) { sink += RefVeil.make(px, box, 0.8f, fog, ink.background, false)!!.colors[9] } }, { repeat(20) { sink += Veil.make(px, box, 0.8f, fog, ink.background, false)!!.colors[9] } })

        fun dict(name: String) = File("src/main/assets/opencc/$name").inputStream()
        val old = RefOpenCC(::dict)
        val new = OpenCC(::dict)
        val text = "请问这附近有没有便利店？我想买一些软件相关的书，然后坐出租车去机场，但是我的信用卡好像不能用，可以用现金付吗？"
        // 翻譯時每多一個字，就把到目前為止的整句重新整理一次
        val steps = (1..text.length).map { text.substring(0, it) }
        compare("轉台灣用語：一句 ${text.length} 字，邊翻邊顯示", { for (s in steps) sink += RefTaiwanTerms.toTaiwan(old.s2twp(s)).length }, { for (s in steps) sink += TaiwanTerms.toTaiwan(new.s2twp(s)).length })
        println("sink $sink")
    }
}
