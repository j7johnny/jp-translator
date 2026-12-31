package tw.jptranslator.engine.vision

import android.graphics.Bitmap
import tw.jptranslator.engine.ocr.OcrBlock

/** 從畫面上取一塊字原本的樣子（螢幕翻譯和自我測試共用）。 */
object InkSampler {

    /** 取原文底色時，往字的框外面多看幾個像素。 */
    private const val MARGIN = 6

    /**
     * 原文的樣子（[block] 是辨識到的一塊字）：框外面一圈當底色，框裡最不像底色的當字色，每一行的高度當字的大小，
     * 每一行細長直立就是直排。[masked] 是畫面上被塗掉的地方（浮動按鈕、狀態列、自己的譯文），那裡的顏色不算。
     * [windowAlpha]：譯文畫在多不透明的視窗上；不到 1（螢幕即時翻譯）就多做一份扣掉原文的底，見 [Veil]。
     */
    fun sample(frame: Bitmap, block: OcrBlock, masked: List<Box> = emptyList(), windowAlpha: Float = 1f): TextInk? = runCatching {
        val r = block.box
        val box = Box(r.left, r.top, r.right, r.bottom)
        val region = box.inflate(MARGIN).clip(frame.width, frame.height)
        if (region.isEmpty) return@runCatching null
        val px = pixels(frame, region, masked)
        val inner = Box(box.left - region.left, box.top - region.top, box.right - region.left, box.bottom - region.top)
        val lines = block.lineBoxes.map { Box(it.left, it.top, it.right, it.bottom) }
        val ink = TextInk.sample(px, region.width, inner)
            ?.copy(size = TextInk.glyphSize(lines, box), vertical = VerticalText.isVertical(lines, box))
            ?.let { if (it.vertical) it else it.copy(em = TextInk.emSize(block.text, lines, it.size), pitch = TextInk.linePitch(lines, it.size)) }
            ?: return@runCatching null
        // 霧要連淡出的邊緣一起蓋到，看的範圍比取底色時大一點
        val wide = box.inflate(ScreenLiveTracker.edge(ink)).clip(frame.width, frame.height)
        val around = pixels(frame, wide, masked)
        val fog = Fog.make(around, wide, ink, OverlayStyle.blur, OverlayStyle.tint)
        val veil = Veil.make(around, wide, windowAlpha, fog, ink.background)
        ink.copy(fog = fog, veil = veil)
    }.getOrNull()

    /** [region] 的像素；[masked] 的地方是透明的（不知道）。 */
    private fun pixels(frame: Bitmap, region: Box, masked: List<Box>): IntArray {
        val px = IntArray(region.width * region.height)
        frame.getPixels(px, 0, region.width, region.left, region.top, region.width, region.height)
        // 塗掉的地方是灰色的，不是原本的顏色：標成「不知道」（透明）
        for (m in masked) {
            if (!m.intersects(region)) continue
            for (y in maxOf(m.top, region.top) until minOf(m.bottom, region.bottom)) {
                val row = (y - region.top) * region.width - region.left
                for (x in maxOf(m.left, region.left) until minOf(m.right, region.right)) px[row + x] = 0
            }
        }
        return px
    }
}
