package tw.jptranslator

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.vision.InkSampler
import tw.jptranslator.engine.vision.OverlayStyle
import tw.jptranslator.service.OverlayItem
import tw.jptranslator.service.ScreenOverlayWindow
import java.io.File
import kotlin.math.abs

/**
 * 在真的 Android 上確認：螢幕即時翻譯的半透明視窗蓋上去之後，看不到底下的原文（[tw.jptranslator.engine.vision.Veil]）。
 * 電腦上的測試只能照公式算；系統實際怎麼疊（透明度、座標有沒有差一個像素）要在這裡看。
 *
 * 不用測試框架，直接是一個 Instrumentation：
 *   adb shell appops set tw.jptranslator.beta SYSTEM_ALERT_WINDOW allow
 *   adb shell am instrument -w tw.jptranslator.beta.test/tw.jptranslator.OverlayCheck
 * 截圖存在 Android/data/tw.jptranslator.beta/files/overlay/。
 */
class OverlayCheck : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val report = StringBuilder()
        var ok = true
        try {
            ok = run(report)
        } catch (e: Throwable) {
            ok = false
            report.append(e.stackTraceToString())
        }
        finish(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", "\n$report\n${if (ok) "OVERLAY OK" else "OVERLAY FAILED"}\n")
        })
    }

    private class Row(val name: String, val top: Int, val bottom: Int, val text: Rect)

    private fun run(report: StringBuilder): Boolean {
        val wm = targetContext.getSystemService(WindowManager::class.java)
        val size = wm.maximumWindowMetrics.bounds
        val rows = ArrayList<Row>()
        val page = page(size.width(), size.height(), rows)
        lateinit var behind: View
        lateinit var live: ScreenOverlayWindow
        runOnMainSync {
            behind = object : View(targetContext) {
                override fun onDraw(canvas: Canvas) {
                    val at = IntArray(2)
                    getLocationOnScreen(at)
                    canvas.drawBitmap(page, -at[0].toFloat(), -at[1].toFloat(), null)
                }
            }
            wm.addView(behind, params())
            live = ScreenOverlayWindow(targetContext, passThrough = true)
        }
        val out = File(targetContext.getExternalFilesDir(null), "overlay").apply { mkdirs() }
        try {
            val before = capture(File(out, "1-original.png"))
            report.append("視窗不透明度 ${live.windowAlpha}\n")
            fun items(veil: Boolean) = rows.map { r ->
                val ink = InkSampler.sample(before, OcrBlock(r.name, r.text, listOf(r.text), true), windowAlpha = live.windowAlpha)!!
                OverlayItem(r.text, "", if (veil) ink else ink.copy(veil = null))
            }
            runOnMainSync {
                check(live.show()) { "視窗加不上去：沒有顯示在其他應用程式上層的權限？" }
                live.view.setContent(null, items(veil = false))
            }
            val old = capture(File(out, "2-without.png"))
            runOnMainSync { live.view.setContent(null, items(veil = true)) }
            val soft = capture(File(out, "3-default.png"))
            // 「即時翻譯完全蓋住原文」打開
            OverlayStyle.set(OverlayStyle.BLUR_DEFAULT, OverlayStyle.TINT_DEFAULT, cover = true)
            runOnMainSync { live.view.setContent(null, items(veil = true)) }
            val now = capture(File(out, "4-cover.png"))
            var ok = true
            for (r in rows) {
                val was = ghost(before, old, r)
                val left = ghost(before, now, r)
                val faint = ghost(before, soft, r)
                val good = left <= 3.0 && was >= 10 && faint < was * 0.7
                if (!good) ok = false
                report.append("${if (good) "✓" else "✗"} ${r.name}：原文的痕跡 ${"%.1f".format(was)} → 預設 ${"%.1f".format(faint)}、完全蓋住 ${"%.1f".format(left)}\n")
            }
            return ok
        } finally {
            OverlayStyle.set(OverlayStyle.BLUR_DEFAULT, OverlayStyle.TINT_DEFAULT)
            runOnMainSync {
                live.hide()
                wm.removeView(behind)
            }
        }
    }

    /** 蓋上去之後，原本是字的地方和旁邊不是字的地方平均差多少（同一列裡相鄰的像素比，背景的漸層不算）。 */
    private fun ghost(before: Bitmap, after: Bitmap, r: Row): Double {
        var sum = 0L
        var n = 0
        for (y in r.text.top until r.text.bottom) {
            var x = r.text.left
            while (x < r.text.right - 6) {
                val a = before.getPixel(x, y)
                val b = before.getPixel(x + 6, y)
                if (delta(a, b) > 120) {
                    sum += delta(after.getPixel(x, y), after.getPixel(x + 6, y))
                    n++
                }
                x++
            }
        }
        check(n > 200) { "${r.name}：畫面上找不到字（$n）" }
        return sum.toDouble() / n
    }

    private fun delta(a: Int, b: Int) = maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)))

    private fun capture(file: File): Bitmap {
        waitForIdleSync()
        SystemClock.sleep(1500)
        val shot = uiAutomation.takeScreenshot() ?: error("截不到圖")
        val soft = shot.copy(Bitmap.Config.ARGB_8888, false)
        file.outputStream().use { soft.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return soft
    }

    private fun page(w: Int, h: Int, rows: MutableList<Row>): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val kinds = listOf(
            Triple("白底黑字", Color.WHITE to Color.WHITE, Color.BLACK),
            Triple("黑底白字", Color.BLACK to Color.BLACK, Color.WHITE),
            Triple("黃底深字", Color.rgb(245, 195, 66) to Color.rgb(245, 195, 66), Color.rgb(60, 40, 0)),
            Triple("漸層白字", Color.rgb(32, 96, 120) to Color.rgb(140, 60, 90), Color.WHITE),
        )
        c.drawColor(Color.GRAY)
        val rowH = h / 8
        kinds.forEachIndexed { i, (name, bg, fg) ->
            val top = h / 5 + i * rowH
            p.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, bg.first, bg.second, Shader.TileMode.CLAMP)
            c.drawRect(0f, top.toFloat(), w.toFloat(), (top + rowH).toFloat(), p)
            p.shader = null
            p.color = fg
            p.textSize = rowH * 0.35f
            p.typeface = Typeface.DEFAULT
            val s = "本日は大変混雑しています"
            val x = w * 0.06f
            val base = top + rowH * 0.62f
            c.drawText(s, x, base, p)
            val b = Rect()
            p.getTextBounds(s, 0, s.length, b)
            b.offset(x.toInt(), base.toInt())
            b.inset(-4, -4)
            b.right = minOf(b.right, w - 8)
            rows += Row(name, top, top + rowH, b)
        }
        return bmp
    }

    private fun params() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.OPAQUE,
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    }
}
