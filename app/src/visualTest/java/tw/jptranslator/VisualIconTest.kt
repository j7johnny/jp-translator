package tw.jptranslator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 七款圖示照啟動器的裁切畫成一張圖：上排圓形、中排圓角方形、下排主題圖示（單色圖層＋桌布的顏色）。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xxhdpi")
class VisualIconTest {
    @Test
    fun launcherIcons() {
        val context = RuntimeEnvironment.getApplication()
        val ids = listOf(
            R.mipmap.bento_plum, R.mipmap.bento_salmon, R.mipmap.bento_classic, R.mipmap.bento_grill,
            R.mipmap.bento_cake, R.mipmap.bento_bao, R.mipmap.bento_wagui, R.mipmap.ic_launcher_beta,
        )
        val size = 180
        val gap = 24
        val bmp = Bitmap.createBitmap(ids.size * (size + gap) + gap, 3 * (size + gap) + gap, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp).apply { drawColor(Color.WHITE) }
        ids.forEachIndexed { x, id ->
            val icon = context.getDrawable(id) as AdaptiveIconDrawable
            for (row in 0..2) {
                val left = (gap + x * (size + gap)).toFloat()
                val top = (gap + row * (size + gap)).toFloat()
                canvas.save()
                val round = if (row == 1) size * 0.28f else size / 2f
                canvas.clipPath(Path().apply { addRoundRect(RectF(left, top, left + size, top + size), round, round, Path.Direction.CW) })
                fun layer(d: Drawable) {
                    val extra = size / 4
                    d.setBounds(left.toInt() - extra, top.toInt() - extra, left.toInt() + size + extra, top.toInt() + size + extra)
                    d.draw(canvas)
                }
                if (row < 2) {
                    layer(icon.background)
                    layer(icon.foreground)
                } else {
                    canvas.drawColor(0xFFD3E3FD.toInt())
                    layer(icon.monochrome!!.mutate().apply { setTint(0xFF041E49.toInt()) })
                }
                canvas.restore()
            }
        }
        File("build/visual").mkdirs()
        File("build/visual/icons.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
