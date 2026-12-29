package tw.jptranslator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import tw.jptranslator.engine.ocr.OcrBlock
import tw.jptranslator.engine.vision.Box
import tw.jptranslator.engine.vision.InkSampler
import tw.jptranslator.engine.vision.LiveTextTracker
import tw.jptranslator.engine.vision.TextInk
import tw.jptranslator.engine.vision.VerticalText
import tw.jptranslator.service.OverlayItem

/**
 * 截圖用的假畫面：一張圖，加上「文字辨識會找到的每一塊字」（位置、每一行的框、原文、譯文）。
 * 相機頁和螢幕翻譯的疊圖都拿它當底，看霧有沒有蓋住原文、字色看不看得清楚、直排有沒有維持直排。
 */
class Scene(val bitmap: Bitmap) {
    class Found(val text: String, val box: Rect, val lines: List<Rect>, val translation: String)

    val found = ArrayList<Found>()
    private val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun fill(color: Int) = canvas.drawColor(color)

    fun rect(l: Float, t: Float, r: Float, b: Float, color: Int, radius: Float = 0f) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawRoundRect(l, t, r, b, radius, radius, paint)
    }

    fun gradient(l: Float, t: Float, r: Float, b: Float, from: Int, to: Int) {
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(l, t, r, b, from, to, Shader.TileMode.CLAMP)
        canvas.drawRect(l, t, r, b, paint)
        paint.shader = null
    }

    fun circle(cx: Float, cy: Float, r: Float, color: Int) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawCircle(cx, cy, r, paint)
    }

    /** 橫排的字（可以好幾行）。文字辨識找到的框比字大一點點。 */
    fun write(lines: List<String>, x: Float, y: Float, size: Float, color: Int, translation: String, bold: Boolean = false) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.LEFT
        paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        paint.textSize = size
        paint.color = color
        val all = Rect()
        val each = ArrayList<Rect>()
        lines.forEachIndexed { i, s ->
            val by = y + i * size * 1.35f
            canvas.drawText(s, x, by, paint)
            val r = Rect()
            paint.getTextBounds(s, 0, s.length, r)
            r.offset(x.toInt(), by.toInt())
            each += Rect(r).apply { inset(-4, -4) }
            if (i == 0) all.set(r) else all.union(r)
        }
        all.inset(-4, -4)
        found += Found(lines.joinToString(""), all, each, translation)
    }

    /** 漫畫的對話框：白底黑框的橢圓，裡面直排的字（欄由右往左）。 */
    fun bubble(cx: Float, cy: Float, rx: Float, ry: Float, columns: List<String>, size: Float, translation: String) {
        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        paint.color = Color.BLACK
        canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, paint)
        paint.style = Paint.Style.FILL
        paint.typeface = Typeface.DEFAULT
        paint.color = Color.rgb(15, 15, 15)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = size
        val gap = size * 0.35f
        val total = columns.size * size + (columns.size - 1) * gap
        val top = cy - columns.maxOf { it.length } * size * 1.05f / 2f
        val lines = ArrayList<Rect>()
        columns.forEachIndexed { i, col ->
            val x = cx + total / 2f - size / 2f - i * (size + gap)
            col.forEachIndexed { j, ch -> canvas.drawText(VerticalText.vertical(ch.toString()), x, top + j * size * 1.05f + size * 0.88f, paint) }
            lines += Rect((x - size / 2f - 4).toInt(), (top - 4).toInt(), (x + size / 2f + 4).toInt(), (top + col.length * size * 1.05f + 4).toInt())
        }
        val all = Rect(lines[0]).apply { lines.forEach { union(it) } }
        found += Found(columns.joinToString(""), all, lines, translation)
        paint.textAlign = Paint.Align.LEFT
    }

    fun frame(l: Float, t: Float, r: Float, b: Float) {
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 8f
        paint.color = Color.BLACK
        canvas.drawRect(l, t, r, b, paint)
        paint.style = Paint.Style.FILL
    }

    // ── 轉成各個畫面要的樣子 ─────────────────────────────────────

    fun blocks(): List<OcrBlock> = found.map { OcrBlock(it.text, it.box, it.lines, true) }

    /** 每一塊字原本的樣子（底色、字色、大小、直排、霧）：和 App 裡用同一支取樣。 */
    fun inks(): List<TextInk?> = blocks().map { InkSampler.sample(bitmap, it) }

    fun translations(): Map<String, String> = found.associate { it.text to it.translation }

    /** 相機即時模式追蹤中的每一塊字。 */
    fun liveItems(): List<LiveTextTracker.Item> = found.map { LiveTextTracker.Item(Box(it.box.left, it.box.top, it.box.right, it.box.bottom), listOf(it.text), true) }

    /** 螢幕翻譯的疊圖要畫的每一塊。 */
    fun overlayItems(windowAlpha: Float = 1f): List<OverlayItem> =
        found.mapIndexed { i, f -> OverlayItem(f.box, f.translation, InkSampler.sample(bitmap, blocks()[i], windowAlpha = windowAlpha)) }

    companion object {
        private fun scene(w: Int, h: Int) = Scene(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))

        /** 淺底深字：餐廳的菜單看板。 */
        fun menu(w: Int = 1080, h: Int = 1440): Scene = scene(w, h).apply {
            fill(Color.rgb(58, 52, 46))
            rect(90f, 160f, w - 90f, h - 160f, Color.rgb(240, 232, 214), 24f)
            write(listOf("本日のおすすめ"), 150f, 320f, 84f, Color.rgb(32, 30, 28), "今日推薦", bold = true)
            write(listOf("天ぷら定食　1,200円"), 150f, 520f, 60f, Color.rgb(32, 30, 28), "天婦羅定食　1,200 日圓")
            write(listOf("刺身盛り合わせ　1,800円"), 150f, 680f, 60f, Color.rgb(32, 30, 28), "綜合生魚片　1,800 日圓")
            write(listOf("お一人様一品のご注文を", "お願いいたします"), 150f, 860f, 46f, Color.rgb(140, 40, 30), "每位客人請至少點一道")
            write(listOf("ラストオーダー 21:30"), 150f, 1100f, 60f, Color.rgb(32, 30, 28), "最後點餐 21:30")
        }

        /** 深底淺字：晚上的招牌、車站的電子看板。 */
        fun night(w: Int = 1080, h: Int = 1440): Scene = scene(w, h).apply {
            fill(Color.rgb(12, 14, 22))
            rect(60f, 140f, w - 60f, 520f, Color.rgb(24, 28, 44), 16f)
            write(listOf("東京メトロ 銀座線"), 110f, 260f, 72f, Color.rgb(255, 170, 40), "東京地下鐵 銀座線", bold = true)
            write(listOf("次は 渋谷 終点です"), 110f, 420f, 60f, Color.WHITE, "下一站 澀谷 是終點站")
            rect(60f, 600f, w - 60f, 900f, Color.rgb(150, 20, 30), 16f)
            write(listOf("居酒屋 まる"), 110f, 730f, 96f, Color.rgb(255, 240, 200), "居酒屋 圓", bold = true)
            write(listOf("飲み放題 2時間 1,980円"), 110f, 850f, 52f, Color.rgb(255, 240, 200), "喝到飽 2 小時 1,980 日圓")
            write(listOf("足元にご注意ください"), 110f, 1100f, 56f, Color.rgb(120, 230, 160), "請小心腳下")
        }

        /** 背景很花：照片上的字（漸層、光點、柱子），看得出背景有沒有跟著霧化。 */
        fun busy(w: Int = 1080, h: Int = 1440): Scene = scene(w, h).apply {
            gradient(0f, 0f, w.toFloat(), h.toFloat(), Color.rgb(40, 70, 140), Color.rgb(150, 60, 110))
            for (k in 0 until 14) circle(60f + k * 80f, 240f + (k * 211 % (h - 400)), 40f + k * 6, Color.argb(150, 90 + k * 10, 60 + k * 9, 70))
            for (k in 0 until 5) rect(90f + k * 210f, h - 420f, 130f + k * 210f, h.toFloat(), Color.rgb(28, 40, 60))
            write(listOf("夏の終わりの花火大会"), 120f, 300f, 76f, Color.rgb(255, 236, 150), "夏末的煙火大會", bold = true)
            write(listOf("8月30日（土）19時から", "荒川河川敷にて"), 140f, 560f, 54f, Color.WHITE, "8 月 30 日（六）19 點開始，在荒川河岸")
            rect(120f, 800f, 640f, 920f, Color.rgb(246, 196, 69), 60f)
            write(listOf("今すぐ予約する"), 190f, 878f, 48f, Color.rgb(90, 58, 0), "立即預約")
            write(listOf("ここから先は立入禁止です"), 150f, h - 180f, 56f, Color.WHITE, "前方禁止進入")
        }

        /** 漫畫的一頁：網點背景、粗框的格子、直排的對話框。 */
        fun manga(w: Int = 1080, h: Int = 1440): Scene = scene(w, h).apply {
            fill(Color.rgb(250, 250, 250))
            for (y in 0 until h step 14) for (x in (if (y / 14 % 2 == 0) 0 else 7) until w step 14) circle(x.toFloat(), y.toFloat(), 2.2f, Color.rgb(190, 190, 190))
            val mid = h / 2f
            frame(20f, 20f, w - 20f, mid - 10f)
            frame(20f, mid + 10f, w / 2f - 10f, h - 20f)
            frame(w / 2f + 10f, mid + 10f, w - 20f, h - 20f)
            bubble(300f, mid / 2f, 170f, 230f, listOf("明日の朝", "駅で待ち", "合わせね！"), 44f, "明天早上在車站碰面喔！")
            bubble(800f, mid / 2f - 40f, 150f, 190f, listOf("本当に？", "嘘でしょ…"), 48f, "真的嗎？騙人的吧…")
            bubble(270f, mid + (h - mid) / 2f, 190f, 250f, listOf("この先は", "危ないから", "気をつけて", "行くんだぞ"), 40f, "前面很危險，要小心走喔。")
            bubble(800f, mid + (h - mid) / 2f, 150f, 200f, listOf("９時に", "来てね"), 52f, "9點來喔")
        }

        /** 手機上其他 App 的畫面（淺色）：標題列、聊天的對話框、按鈕、照片上的字。 */
        fun appLight(w: Int = 1080, h: Int = 1440): Scene = scene(w, h).apply {
            fill(Color.WHITE)
            rect(0f, 0f, w.toFloat(), 170f, Color.rgb(31, 42, 68))
            write(listOf("おすすめの観光地"), 48f, 110f, 54f, Color.WHITE, "推薦的觀光景點")
            rect(40f, 220f, 800f, 420f, Color.rgb(236, 236, 236), 36f)
            write(listOf("明日の朝9時に駅で", "待ち合わせしましょう"), 76f, 300f, 46f, Color.rgb(20, 20, 20), "明早9點車站見")
            rect(420f, 460f, 1040f, 580f, Color.rgb(141, 224, 138), 36f)
            write(listOf("了解です！楽しみ！"), 456f, 538f, 46f, Color.rgb(20, 20, 20), "了解！好期待！")
            rect(40f, 640f, 560f, 760f, Color.rgb(246, 196, 69), 60f)
            write(listOf("今すぐ予約する"), 110f, 718f, 48f, Color.rgb(90, 58, 0), "立即預約")
            gradient(0f, 820f, w.toFloat(), h.toFloat(), Color.rgb(40, 70, 140), Color.rgb(120, 50, 110))
            for (k in 0 until 9) circle(80f + k * 120f, 1010f + (k * 53 % 270), 46f + k * 5, Color.argb(150, 90 + k * 12, 60 + k * 9, 60))
            write(listOf("夏の終わりの花火大会"), 120f, 940f, 62f, Color.rgb(255, 236, 150), "夏末的煙火大會")
            write(listOf("ここから先は立入禁止です"), 150f, 1250f, 56f, Color.WHITE, "前方禁止進入")
        }

        /** 手機上其他 App 的畫面（深色）：深色主題的新聞。 */
        fun appDark(w: Int = 1080, h: Int = 1440): Scene = scene(w, h).apply {
            fill(Color.rgb(18, 18, 20))
            rect(0f, 0f, w.toFloat(), 170f, Color.rgb(30, 30, 34))
            write(listOf("ニュース"), 48f, 112f, 58f, Color.WHITE, "新聞", bold = true)
            write(listOf("台風10号、週末に関東へ接近"), 48f, 320f, 60f, Color.rgb(235, 235, 235), "10 號颱風週末接近關東", bold = true)
            write(listOf("気象庁は30日、台風10号が週末にかけて", "関東地方に接近するおそれがあると発表した。"), 48f, 440f, 40f, Color.rgb(170, 170, 175), "氣象廳 30 日發布，10 號颱風可能在週末接近關東地區。")
            rect(48f, 640f, w - 48f, 1000f, Color.rgb(40, 44, 52), 24f)
            write(listOf("新幹線は計画運休の可能性"), 84f, 760f, 52f, Color.rgb(255, 200, 90), "新幹線可能計畫性停駛")
            write(listOf("最新の運行情報をご確認ください。"), 84f, 880f, 40f, Color.rgb(200, 200, 205), "請確認最新的行駛資訊。")
            rect(48f, 1100f, 420f, 1210f, Color.rgb(90, 140, 255), 55f)
            write(listOf("続きを読む"), 120f, 1172f, 46f, Color.WHITE, "繼續閱讀")
        }
    }
}
