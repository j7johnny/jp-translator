package tw.jptranslator.engine.vision

import android.graphics.Bitmap
import tw.jptranslator.engine.translate.SoundWords
import kotlin.math.ceil

/**
 * 漫畫畫在圖上的狀聲詞：保留原圖，不蓋掉。[SoundWords] 對照表查得到的，在旁邊放小小的中文；查不到的什麼都不做，也不送去翻。
 * 模型翻狀聲詞常常亂翻，又因為字很大排在對話前面，拿掉之後對話可以早一點翻好。
 *
 * 寧可少認：對話框裡的「えっ？」「はい」也是短假名，當成狀聲詞就漏翻了，所以要全是假名、而且真的畫在圖上（或比對話大很多）。
 */
object SoundNotes {
    /** 比對話大這麼多倍的假名，就是狀聲詞。 */
    private const val LARGE = 1.5f

    /** 字的框外面這麼多像素當作它的四周。 */
    private const val RING = 8

    /** 四周和底色差不多的像素不到這個比例：畫在圖上，不是在對話框裡。 */
    private const val PLAIN = 0.7f

    private const val PLAIN_DELTA = 24

    /** 小字和狀聲詞、別的字之間留幾個像素。 */
    private const val GAP = 6

    private const val LINE = 1.3f

    /**
     * 把 [texts] 裡的狀聲詞換成小字（[ScreenText.note]）或拿掉，其他的照舊。[avoid]：小字不能壓到的地方（別的字、浮動按鈕、已經貼上去的譯文），
     * [size]：小字多大（像素），[dialogue]：已經貼上譯文的對話多大（它們被遮住，不在 [texts] 裡）。
     */
    fun apply(frame: Bitmap, texts: List<ScreenText>, avoid: List<Box>, size: Float, dialogue: List<Int> = emptyList()): List<ScreenText> {
        val usual = usualSize(texts, dialogue)
        val sounds = texts.filter { t ->
            SoundWords.isNoise(t.text) || isSound(t.text, (t.ink?.size ?: 0).toFloat(), usual) { onArt(frame, t.box) }
        }.toSet()
        if (sounds.isEmpty()) return texts
        val taken = (avoid + texts.map { it.box }).toMutableList()
        return texts.mapNotNull { t ->
            if (t !in sounds) return@mapNotNull t
            val zh = SoundWords.find(t.text, comic = true)?.takeIf { !SoundWords.isNoise(t.text) } ?: return@mapNotNull null
            val at = spot(t.box, noteWidth(zh, size), ceil(size * LINE).toInt(), taken, frame.width, frame.height) { busy(frame, it) } ?: return@mapNotNull null
            taken += at
            ScreenText(at, t.text, noteInk(frame, at, size), note = zh, source = t.box)
        }
    }

    /** 對話平常多大：不是短假名的那些字的中位數；沒有就是 0。 */
    private fun usualSize(texts: List<ScreenText>, dialogue: List<Int>): Float {
        val sizes = (texts.filter { !SoundWords.isShortKana(it.text) }.map { it.ink?.size ?: 0 } + dialogue).filter { it > 0 }.sorted()
        return if (sizes.isEmpty()) 0f else sizes[sizes.size / 2].toFloat()
    }

    /** [size] 這一塊的字多大，[usual] 對話多大（0 = 不知道），[onArt] 是不是畫在圖上（要看像素，需要才問）。 */
    internal fun isSound(text: String, size: Float, usual: Float, onArt: () -> Boolean): Boolean {
        if (!SoundWords.isShortKana(text)) return false
        val large = usual > 0f && size >= usual * LARGE
        if (SoundWords.find(text, comic = true) != null) return large || onArt()
        return (large && SoundWords.isShortKatakana(text) || SoundWords.soundsLike(text)) && onArt()
    }

    internal fun noteWidth(zh: String, size: Float): Int = ceil((TextInk.advance(zh) + 0.3f) * size).toInt()

    /**
     * 小字放哪裡：狀聲詞的右、左、下、上，挑畫面最單純的（[busy] 越小越單純）。
     * 會超出畫面、壓到 [taken] 的不行；都不行就回傳 null（不放）。
     */
    internal fun spot(source: Box, w: Int, h: Int, taken: List<Box>, width: Int, height: Int, busy: (Box) -> Float): Box? {
        val right = source.right + GAP
        val left = source.left - GAP - w
        val midX = (source.left + source.right - w) / 2
        val midY = (source.top + source.bottom - h) / 2
        return listOf(
            right to source.top, right to midY, right to source.bottom - h,
            left to source.top, left to midY, left to source.bottom - h,
            midX to source.bottom + GAP, midX to source.top - GAP - h,
        ).map { (x, y) -> Box(x, y, x + w, y + h) }
            .filter { b -> b.left >= 0 && b.top >= 0 && b.right <= width && b.bottom <= height && taken.none { it != source && it.inflate(GAP / 2).intersects(b) } }
            .minByOrNull(busy)
    }

    private fun pixels(frame: Bitmap, b: Box): IntArray =
        IntArray(b.width * b.height).also { frame.getPixels(it, 0, b.width, b.left, b.top, b.width, b.height) }

    /** 字的四周不是單純的底色：畫在圖上。 */
    private fun onArt(frame: Bitmap, box: Box): Boolean {
        val region = box.inflate(RING).clip(frame.width, frame.height)
        if (region.isEmpty) return false
        return plainRatio(pixels(frame, region), region.width, Box(box.left - region.left, box.top - region.top, box.right - region.left, box.bottom - region.top)) < PLAIN
    }

    /** [inner] 外面那一圈，有多少比例和那一圈最常見的亮度差不多。 */
    internal fun plainRatio(px: IntArray, width: Int, inner: Box): Float {
        val count = IntArray(256)
        var n = 0
        for (i in px.indices) {
            val x = i % width
            val y = i / width
            if (x >= inner.left && x < inner.right && y >= inner.top && y < inner.bottom) continue
            count[light(px[i])]++
            n++
        }
        if (n == 0) return 1f
        // 找出最多像素落在裡面的一段亮度
        var sum = 0
        var best = 0
        for (v in 0..255) {
            sum += count[v]
            if (v > PLAIN_DELTA) sum -= count[v - PLAIN_DELTA - 1]
            best = maxOf(best, sum)
        }
        return best.toFloat() / n
    }

    /** 這一塊有多花：左右相鄰的點平均差多少亮度。 */
    private fun busy(frame: Bitmap, b: Box): Float {
        val px = pixels(frame, b)
        var sum = 0L
        for (i in 1 until px.size) if (i % b.width != 0) sum += kotlin.math.abs(light(px[i]) - light(px[i - 1]))
        return sum.toFloat() / px.size
    }

    /** 亮的地方黑字白邊，暗的地方白字黑邊。 */
    private fun noteInk(frame: Bitmap, at: Box, size: Float): TextInk {
        val dark = pixels(frame, at).map(::light).average() < 110
        val black = 0xFF1A1A1A.toInt()
        return if (dark) TextInk(black, -1, size.toInt()) else TextInk(-1, black, size.toInt())
    }

    private fun light(c: Int): Int = ((c shr 16 and 0xFF) * 3 + (c shr 8 and 0xFF) * 6 + (c and 0xFF)) / 10
}
