package tw.jptranslator.ui.camera

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import tw.jptranslator.engine.vision.OverlayGeometry
import tw.jptranslator.service.OverlayRenderer
import kotlin.math.roundToInt

/** 量疊圖時間用：一組譯文只在排好之後第一次畫的時候量一次。 */
private class OverlayClock {
    var layNanos = 0L
    var measured: OverlayRenderer.Sheet? = null
}

/** 很小的一塊譯文也要點得到。 */
private val MIN_TAP = 32.dp

/**
 * 把譯文疊在影像上（設計規格 §9）。畫法就是螢幕翻譯的那一套——同一個 [OverlayRenderer]：
 * 原文的地方起霧、用原文的字色寫上譯文、沒有外框、原文直排就直排。這裡只負責把影像座標對到畫面上。
 *
 * [blocks] 的座標是影像像素；[fit] 是影像放在畫面上的位置和倍率。[imageSize]：影像的大小，霧淡出的邊緣不畫到影像外面
 * （存成圖片時本來就畫不出去，畫面上也切掉，兩邊才一樣）；null 是影像和畫面一樣大。
 * [onTap]：點了某一塊（只有譯文的範圍接得到觸控，其他地方照樣點得到底下的相機畫面，對焦、縮放不受影響）。
 * [onMeasured]：把 [blocks] 排好、畫上去花了幾毫秒（專業模式的除錯資訊用；換了一組譯文才量一次）。
 */
@Composable
internal fun TranslationOverlay(
    blocks: List<OverlayBlock>,
    fit: OverlayGeometry.Fit,
    modifier: Modifier = Modifier,
    imageSize: IntSize? = null,
    onMeasured: (ms: Float, count: Int) -> Unit = { _, _ -> },
    onTap: (OverlayBlock) -> Unit,
) {
    val density = LocalDensity.current
    // 照片縮小顯示時，「一個 dp」在照片上是比較多個像素：這樣最小的字、留的邊在畫面上看起來才和螢幕翻譯一樣大
    val dp = density.density / fit.scale
    val renderer = remember(dp) { OverlayRenderer(dp) }
    val clock = remember { OverlayClock() }
    // 排版（找字級、斷行）只在譯文換了的時候做；每一格重畫只是把排好的結果畫出來
    val sheet = remember(renderer, blocks) {
        val t0 = System.nanoTime()
        renderer.lay(blocks.map { it.toItem() }).also { clock.layNanos = System.nanoTime() - t0 }
    }
    val report by rememberUpdatedState(onMeasured)

    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize().clipToBounds()) {
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                val t0 = System.nanoTime()
                native.save()
                native.translate(fit.dx, fit.dy)
                native.scale(fit.scale, fit.scale)
                if (imageSize != null) native.clipRect(0, 0, imageSize.width, imageSize.height)
                renderer.draw(native, sheet)
                native.restore()
                if (clock.measured !== sheet) {
                    clock.measured = sheet
                    if (sheet.size > 0) report((clock.layNanos + System.nanoTime() - t0) / 1_000_000f, sheet.size)
                }
            }
        }
        for (b in blocks) {
            val w = with(density) { (b.box.width * fit.scale).toDp() }.coerceAtLeast(MIN_TAP)
            val h = with(density) { (b.box.height * fit.scale).toDp() }.coerceAtLeast(MIN_TAP)
            Box(
                Modifier
                    .offset { IntOffset(fit.x(b.box.left).roundToInt(), fit.y(b.box.top).roundToInt()) }
                    .size(w, h)
                    .clickable(onClickLabel = "放大這一句", role = Role.Button) { onTap(b) }
                    .semantics { contentDescription = b.text },
            )
        }
    }
}
