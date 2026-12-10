package tw.jptranslator.engine.selftest

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import tw.jptranslator.engine.selftest.SelfTestScore.Expected
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.VerticalText

/**
 * 自我測試用的畫面：App 自己畫出來（不用有版權的圖），每次都一模一樣，才能和上次比。
 * 每一張畫面都記下每一塊字寫什麼、在哪裡（[Expected]），用來算辨識的正確率。
 */
object SelfTestScenes {

    /** 一張測試畫面。 */
    class Scene(val id: String, val title: String, val bitmap: Bitmap, val expected: List<Expected>)

    /** 所有的測試畫面（照順序跑）。 */
    val ids = listOf("app", "manga", "signs", "subtitle")

    fun title(id: String): String = when (id) {
        "app" -> "App 畫面"
        "manga" -> "漫畫直排"
        "signs" -> "招牌"
        "subtitle" -> "影片字幕"
        else -> id
    }

    fun render(id: String): Scene = when (id) {
        "app" -> app()
        "manga" -> manga()
        "signs" -> signs()
        else -> subtitle()
    }

    private const val W = 1080

    private fun canvas(h: Int): Pair<Bitmap, Canvas> {
        val b = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888)
        return b to Canvas(b)
    }

    private fun paint(size: Float, color: Int, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /** 橫排寫一行字，回傳它的範圍（比字大一點點，和文字辨識找到的框差不多）。 */
    private fun write(c: Canvas, text: String, x: Float, baseline: Float, p: Paint): Box {
        c.drawText(text, x, baseline, p)
        val r = Rect()
        p.getTextBounds(text, 0, text.length, r)
        r.offset(x.toInt(), baseline.toInt())
        return Box(r.left - 4, r.top - 4, r.right + 4, r.bottom + 4)
    }

    /** App 的畫面：深色標題列、清單、按鈕、提示。 */
    private fun app(): Scene {
        val (b, c) = canvas(1300)
        c.drawColor(Color.WHITE)
        val out = ArrayList<Expected>()
        c.drawRect(0f, 0f, W.toFloat(), 170f, Paint().apply { color = Color.rgb(31, 42, 68) })
        out += Expected(write(c, "おすすめの観光地", 48f, 110f, paint(54f, Color.WHITE)), "おすすめの観光地")
        val line = Paint().apply { color = Color.rgb(225, 225, 228) }
        val rows = listOf("浅草寺と雷門" to "営業時間 6:00〜17:00", "東京スカイツリー" to "展望台は予約がおすすめです", "上野動物園" to "月曜日は休園日です")
        rows.forEachIndexed { i, (name, sub) ->
            val top = 220f + i * 190f
            out += Expected(write(c, name, 48f, top + 60f, paint(48f, Color.rgb(20, 20, 20), bold = true)), name)
            out += Expected(write(c, sub, 48f, top + 125f, paint(36f, Color.rgb(110, 110, 115))), sub)
            c.drawRect(48f, top + 165f, W - 48f, top + 167f, line)
        }
        val btn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(246, 196, 69) }
        c.drawRoundRect(48f, 830f, 620f, 960f, 64f, 64f, btn)
        out += Expected(write(c, "今すぐ予約する", 120f, 912f, paint(50f, Color.rgb(90, 58, 0), bold = true)), "今すぐ予約する")
        val warn = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(253, 232, 232) }
        c.drawRoundRect(48f, 1020f, W - 48f, 1200f, 24f, 24f, warn)
        out += Expected(write(c, "本日は大変混雑しています", 84f, 1092f, paint(44f, Color.rgb(176, 36, 36), bold = true)), "本日は大変混雑しています")
        out += Expected(write(c, "入場まで約30分お待ちください", 84f, 1160f, paint(38f, Color.rgb(120, 60, 60))), "入場まで約30分お待ちください")
        return Scene("app", title("app"), b, out)
    }

    /** 漫畫：網點背景、格子、橢圓的對話框裡直排的字。 */
    private fun manga(): Scene {
        val (b, c) = canvas(1300)
        c.drawColor(Color.rgb(250, 250, 250))
        val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(195, 195, 195) }
        for (y in 0 until 1300 step 14) for (x in (if (y / 14 % 2 == 0) 0 else 7) until W step 14) c.drawCircle(x.toFloat(), y.toFloat(), 2.2f, dots)
        val frame = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 8f; color = Color.BLACK }
        c.drawRect(20f, 20f, 1060f, 640f, frame)
        c.drawRect(20f, 660f, 520f, 1280f, frame)
        c.drawRect(540f, 660f, 1060f, 1280f, frame)
        val out = ArrayList<Expected>()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.BLACK }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(15, 15, 15); textAlign = Paint.Align.CENTER }
        fun bubble(cx: Float, cy: Float, rx: Float, ry: Float, columns: List<String>, size: Float) {
            c.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, fill)
            c.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, edge)
            text.textSize = size
            val gap = size * 0.35f
            val total = columns.size * size + (columns.size - 1) * gap
            val longest = columns.maxOf { it.length }
            val top = cy - longest * size * 1.05f / 2f
            var box: Box? = null
            columns.forEachIndexed { i, col ->
                val x = cx + total / 2f - size / 2f - i * (size + gap)
                col.forEachIndexed { j, ch ->
                    c.drawText(VerticalText.vertical(ch.toString()), x, top + j * size * 1.05f + size * 0.88f, text)
                }
                val r = Box((x - size / 2f - 4).toInt(), (top - 4).toInt(), (x + size / 2f + 4).toInt(), (top + col.length * size * 1.05f + 4).toInt())
                box = box?.let { Box(minOf(it.left, r.left), minOf(it.top, r.top), maxOf(it.right, r.right), maxOf(it.bottom, r.bottom)) } ?: r
            }
            out += Expected(box!!, columns.joinToString(""), vertical = true)
        }
        bubble(300f, 300f, 170f, 230f, listOf("明日の朝", "駅で待ち", "合わせね！"), 44f)
        bubble(800f, 260f, 150f, 190f, listOf("本当に？", "嘘でしょ…"), 48f)
        bubble(270f, 960f, 190f, 250f, listOf("この先は", "危ないから", "気をつけて", "行くんだぞ"), 40f)
        bubble(800f, 960f, 150f, 200f, listOf("九時に", "来てね"), 52f)
        return Scene("manga", title("manga"), b, out)
    }

    /** 招牌、標示：有顏色的底、粗的字。 */
    private fun signs(): Scene {
        val (b, c) = canvas(1200)
        c.drawColor(Color.rgb(232, 230, 224))
        val out = ArrayList<Expected>()
        fun sign(l: Float, t: Float, r: Float, bt: Float, bg: Int, fg: Int, text: String, size: Float) {
            c.drawRoundRect(l, t, r, bt, 18f, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg })
            val p = paint(size, fg, bold = true)
            val w = p.measureText(text)
            val fm = p.fontMetrics
            val baseline = (t + bt) / 2f - (fm.ascent + fm.descent) / 2f
            out += Expected(write(c, text, (l + r) / 2f - w / 2f, baseline, p), text)
        }
        sign(60f, 60f, 520f, 260f, Color.rgb(0, 140, 80), Color.WHITE, "非常口", 90f)
        sign(560f, 60f, 1020f, 260f, Color.rgb(20, 70, 160), Color.WHITE, "お手洗い", 80f)
        sign(60f, 320f, 1020f, 540f, Color.rgb(200, 30, 30), Color.WHITE, "関係者以外立入禁止", 86f)
        sign(60f, 600f, 1020f, 800f, Color.rgb(196, 160, 110), Color.rgb(60, 35, 15), "本日休業", 96f)
        sign(60f, 860f, 1020f, 1060f, Color.rgb(250, 220, 60), Color.rgb(30, 30, 30), "足元にご注意ください", 70f)
        return Scene("signs", title("signs"), b, out)
    }

    /** 影片字幕：漸層的畫面上白字黑邊。 */
    private fun subtitle(): Scene {
        val (b, c) = canvas(760)
        c.drawRect(0f, 0f, W.toFloat(), 760f, Paint().apply {
            shader = LinearGradient(0f, 0f, W.toFloat(), 760f, Color.rgb(40, 70, 140), Color.rgb(140, 70, 90), Shader.TileMode.CLAMP)
        })
        // 一些模糊的「背景物體」
        val blob = Paint(Paint.ANTI_ALIAS_FLAG)
        blob.color = Color.argb(90, 255, 220, 160); c.drawCircle(260f, 220f, 160f, blob)
        blob.color = Color.argb(70, 120, 200, 255); c.drawCircle(820f, 300f, 220f, blob)
        val out = ArrayList<Expected>()
        fun line(text: String, baseline: Float) {
            val fill = paint(56f, Color.WHITE, bold = true)
            val stroke = paint(56f, Color.BLACK, bold = true).apply { style = Paint.Style.STROKE; strokeWidth = 8f }
            val x = W / 2f - fill.measureText(text) / 2f
            c.drawText(text, x, baseline, stroke)
            out += Expected(write(c, text, x, baseline, fill).inflate(4), text)
        }
        line("ここから先は立入禁止です", 560f)
        line("気をつけてください", 650f)
        return Scene("subtitle", title("subtitle"), b, out)
    }
}
