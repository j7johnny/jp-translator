package tw.jptranslator.ui.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.vision.InkSampler
import tw.jptranslator.engine.vision.OverlayStyle
import tw.jptranslator.service.OverlayItem
import tw.jptranslator.service.OverlayRenderer
import tw.jptranslator.ui.components.ChipChoice
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SliderItem

/**
 * 「設定 → 外觀」裡調譯文疊圖的那一組：蓋住原文的那層霧有多濃、有多不透明（相機和螢幕翻譯共用，見 [OverlayStyle]）。
 * 上面有一張示意圖，拉的時候馬上看得到；放開才存起來。[fog]、[opacity] 是存著的值（百分比）。
 */
@Composable
internal fun OverlayLookGroup(fog: Int, opacity: Int, onChange: (fog: Int, opacity: Int) -> Unit) {
    var f by remember(fog) { mutableIntStateOf(fog) }
    var o by remember(opacity) { mutableIntStateOf(opacity) }
    // 螢幕的即時翻譯：整個視窗最多八成不透明（Android 的規定）
    var live by rememberSaveable { mutableStateOf(false) }
    SettingsGroup("畫面上的譯文") {
        OverlayPreview(f, o, live, Modifier.padding(horizontal = PagePadding, vertical = 8.dp))
        ChipChoice(
            listOf(false to "相機、暫停畫面", true to "螢幕即時翻譯"),
            live,
            { live = it },
            Modifier.padding(horizontal = PagePadding),
        )
        SliderItem(
            "霧的濃度",
            f.toFloat(),
            { f = it.toInt() / STEP * STEP },
            0f..100f,
            "$f%",
            body = "蓋住原文的那一層。低：留著背景的花紋，原文的痕跡比較明顯；高：接近一整塊純色。",
            onValueChangeFinished = { onChange(f, o) },
        )
        SliderItem(
            "底的不透明度",
            o.toFloat(),
            { o = it.toInt() / STEP * STEP },
            OverlayStyle.OPACITY_MIN.toFloat()..100f,
            "$o%",
            body = "調低會透出底下的畫面和原文。",
            onValueChangeFinished = { onChange(f, o) },
        )
        Row(Modifier.padding(horizontal = 4.dp)) {
            TextButton(
                onClick = { onChange(OverlayStyle.FOG_DEFAULT, OverlayStyle.OPACITY_DEFAULT) },
                enabled = f != OverlayStyle.FOG_DEFAULT || o != OverlayStyle.OPACITY_DEFAULT,
            ) { Text("恢復預設") }
        }
    }
    HelpText(
        "相機和螢幕翻譯共用。螢幕的即時翻譯要讓你還能點、能捲底下的 App，Android 規定浮在上面的視窗最多 80% 不透明，" +
            "所以原文一定會隱約透出來，調到 100% 也一樣；相機和螢幕翻譯的暫停畫面沒有這個限制。濃度改了之後，新辨識到的字才會換。",
        Modifier.padding(horizontal = PagePadding + 8.dp),
    )
}

/** 滑桿一格是百分之幾（不畫刻度，放開時落在最近的一格）。 */
private const val STEP = 5

/** 示意圖：一張有花紋、有純色的假畫面，上面兩行日文，用現在的數字蓋上譯文。[live]：再疊成螢幕即時翻譯的樣子（八成）。 */
@Composable
private fun OverlayPreview(fog: Int, opacity: Int, live: Boolean, modifier: Modifier = Modifier) {
    val sample = remember { OverlaySample.make() }
    val covered = remember(fog, opacity) {
        // 設定存起來之前先用拉到的數字畫；放開之後 App 會寫進同樣的數字
        OverlayStyle.set(fog, opacity)
        OverlayRenderer.flatten(sample.bitmap, sample.items(), sample.dp).asImageBitmap()
    }
    val original = remember(sample) { sample.bitmap.asImageBitmap() }
    Box(modifier.fillMaxWidth().aspectRatio(OverlaySample.W.toFloat() / OverlaySample.H).clip(MaterialTheme.shapes.medium)) {
        if (live) Image(original, contentDescription = null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
        Image(
            covered,
            contentDescription = "譯文蓋在畫面上的樣子",
            Modifier.fillMaxWidth(),
            contentScale = ContentScale.FillWidth,
            alpha = if (live) LIVE_ALPHA else 1f,
        )
    }
}

/** 螢幕即時翻譯的視窗最多多不透明（Android 12 起的規定）。 */
private const val LIVE_ALPHA = 0.8f

/** 示意用的假畫面：左邊是漸層加斜紋（像照片、漫畫的網點），右邊是純色；各有一行日文。 */
internal class OverlaySample(val bitmap: Bitmap, private val blocks: List<Pair<OcrBlock, String>>) {
    val dp: Float get() = 2f

    /** 用現在的 [OverlayStyle] 取顏色、做霧。 */
    fun items(): List<OverlayItem> = blocks.map { (block, translation) -> OverlayItem(Rect(block.box), translation, InkSampler.sample(bitmap, block)) }

    companion object {
        const val W = 720
        const val H = 260

        fun make(): OverlaySample {
            val bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            // 上半：漸層加斜紋
            paint.shader = LinearGradient(0f, 0f, W.toFloat(), H / 2f, Color.rgb(32, 96, 120), Color.rgb(214, 120, 52), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, W.toFloat(), H / 2f, paint)
            paint.shader = null
            paint.color = Color.argb(70, 255, 255, 255)
            paint.strokeWidth = 6f
            var x = -H
            while (x < W) {
                canvas.drawLine(x.toFloat(), H / 2f, x + H / 2f, 0f, paint)
                x += 28
            }
            // 下半：純色
            paint.color = Color.rgb(253, 247, 232)
            canvas.drawRect(0f, H / 2f, W.toFloat(), H.toFloat(), paint)

            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 44f; typeface = Typeface.DEFAULT_BOLD }
            fun line(s: String, baseline: Float, color: Int): Rect {
                text.color = color
                canvas.drawText(s, 40f, baseline, text)
                val fm = text.fontMetrics
                return Rect(38, (baseline + fm.ascent).toInt() + 4, (40 + text.measureText(s)).toInt() + 2, (baseline + fm.descent).toInt())
            }
            val a = line("本日は大変混雑しています", 82f, Color.WHITE)
            val b = line("入場まで約30分お待ちください", 212f, Color.rgb(70, 60, 50))
            return OverlaySample(
                bitmap,
                listOf(
                    OcrBlock("本日は大変混雑しています", a, listOf(a), true) to "今天人非常多",
                    OcrBlock("入場まで約30分お待ちください", b, listOf(b), true) to "入場大約要等 30 分鐘",
                ),
            )
        }
    }
}
