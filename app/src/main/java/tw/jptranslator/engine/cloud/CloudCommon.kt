package tw.jptranslator.engine.cloud

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import tw.jptranslator.core.CloudModelOption
import tw.jptranslator.core.CloudProvider
import tw.jptranslator.core.Settings

class CloudException(
    val kind: Kind,
    message: String,
    /** HTTP 狀態碼（沒有就是 0） */
    val status: Int = 0,
) : Exception(message) {
    enum class Kind { NO_KEY, AUTH, RATE, NETWORK, REFUSAL, UNSUPPORTED, OTHER }
}

/** 這次呼叫雲端要用的服務、金鑰、模型與網址。 */
data class CloudConfig(
    val provider: CloudProvider,
    val apiKey: String,
    val model: String,
    val baseUrl: String,
) {
    /** 內建推薦清單裡的模型資訊（使用者自己輸入的模型沒有） */
    val option: CloudModelOption? get() = provider.option(model)

    /** 顯示在譯文下方的名稱 */
    val label: String get() = "${provider.shortName}・${option?.label ?: model}"
}

/** 依設定組出這次要用的雲端服務（可指定別家服務，例如設定頁測試時）。 */
fun Settings.cloudConfig(p: CloudProvider = cloudProvider, model: String = cloudModelId(p)) =
    CloudConfig(p, cloudKey(p), model, cloudBaseUrl(p))

/** 照片翻譯的一個項目。 */
data class SignItem(
    val original: String,
    val reading: String,
    val translation: String,
    val note: String,
    /** 在送出的圖片上的像素座標 */
    val x1: Int, val y1: Int, val x2: Int, val y2: Int,
)

data class SignResult(val scene: String, val summary: String, val items: List<SignItem>)

/** 照片翻譯（雲端精翻）各家服務共用的提示、輸出格式與解析。 */
object SignPhoto {

    /**
     * [normalized] = true 時要求 0～1000 的相對座標（Gemini、GPT 等），
     * false 時要求圖片的像素座標（Claude，圖片已先縮到它實際處理的大小）。
     */
    fun prompt(width: Int, height: Int, normalized: Boolean): String {
        val boxRule = if (normalized) {
            "- box: the unit's bounding box with coordinates normalized to 0–1000 for both axes (0,0 = top-left corner of the image, 1000,1000 = bottom-right corner; x1,y1 = top-left of the box, x2,y2 = bottom-right)."
        } else {
            "- box: the unit's bounding box in absolute pixel coordinates of this ${width}×${height} image (x1,y1 = top-left, x2,y2 = bottom-right)."
        }
        return """
            A reader from Taiwan took this photo and wants to know what the Japanese text says. It can be anything: a sign, menu, product label, manual, document, book, comic, screen… The image is ${width}×${height} pixels.

            Find every piece of readable text that matters to the reader and group it into natural units — one menu item with its price, one sign, one button label, one sentence or speech bubble. Translate each unit into Traditional Chinese using Taiwan vocabulary.

            For each unit give:
            - original: the text exactly as written.
            - reading: hiragana reading when the original has kanji a Chinese reader may not know how to say in Japanese ; otherwise "".
            - translation: the Traditional Chinese (Taiwan) translation. If the text is already Chinese or a number only, copy it.
            - note: a short helpful note in Traditional Chinese when useful — what a dish is (main ingredients, flavour), whether a price includes tax, what a button or sign asks for, what a term or cultural reference means; otherwise "".
            $boxRule

            Also give:
            - scene: one short Traditional Chinese line describing what the photo shows (e.g. 拉麵店的點餐機).
            - summary: one or two Traditional Chinese sentences with the most useful takeaway (e.g. 先在點餐機買餐券再入座；左上角的豚骨拉麵最受歡迎), or "".

            List units in natural reading order. Skip decorative or unreadable text. Return at most 60 units. If there is no readable text, return an empty list and say so in summary.
        """.trimIndent()
    }

    /** 只能要求「JSON 物件」的服務需要在提示裡寫出格式。 */
    const val JSON_SHAPE = "\n\nReply with only a JSON object of this shape: " +
        "{\"scene\": string, \"summary\": string, \"items\": [{\"original\": string, \"reading\": string, " +
        "\"translation\": string, \"note\": string, \"box\": {\"x1\": int, \"y1\": int, \"x2\": int, \"y2\": int}}]}"

    private fun obj(required: List<String>, properties: Map<String, Any>) = mapOf(
        "type" to "object",
        "additionalProperties" to false,
        "required" to required,
        "properties" to properties,
    )

    /** 結構化輸出的 JSON Schema（Map 形式，Claude SDK 與其他服務各自轉換）。 */
    val schema: Map<String, Any> by lazy {
        val str = mapOf("type" to "string")
        val int = mapOf("type" to "integer")
        val box = obj(listOf("x1", "y1", "x2", "y2"), mapOf("x1" to int, "y1" to int, "x2" to int, "y2" to int))
        val item = obj(
            listOf("original", "reading", "translation", "note", "box"),
            mapOf("original" to str, "reading" to str, "translation" to str, "note" to str, "box" to box),
        )
        obj(
            listOf("scene", "summary", "items"),
            mapOf("scene" to str, "summary" to str, "items" to mapOf("type" to "array", "items" to item)),
        )
    }

    /** 把 Map 形式的 schema 轉成 kotlinx JSON。 */
    fun toJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJson(v) })
        is List<*> -> JsonArray(value.map { toJson(it) })
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> JsonPrimitive(value.toString())
    }

    /**
     * Claude 會把圖片縮到「長邊與視覺 token 上限」都符合的尺寸。
     * 先自己縮到同樣大小再送出，回傳的像素座標就能直接對應到這張圖。
     * 其他服務用相對座標，同樣大小也足夠清楚。
     */
    fun targetSize(width: Int, height: Int, maxEdge: Int = 2576, maxTokens: Int = 4784): Pair<Int, Int> {
        fun fits(w: Int, h: Int): Boolean {
            val cw = (w + 27) / 28
            val ch = (h + 27) / 28
            return cw * 28 <= maxEdge && ch * 28 <= maxEdge && cw * ch <= maxTokens
        }
        if (fits(width, height)) return width to height
        if (height > width) {
            val (h, w) = targetSize(height, width, maxEdge, maxTokens)
            return w to h
        }
        val aspect = width.toDouble() / height
        var lo = 1
        var hi = width
        while (lo + 1 < hi) {
            val mid = (lo + hi) / 2
            if (fits(mid, maxOf(Math.rint(mid / aspect).toInt(), 1))) lo = mid else hi = mid
        }
        return lo to maxOf(Math.rint(lo / aspect).toInt(), 1)
    }

    /**
     * 解析模型回傳的 JSON（容許前後多了說明文字或 ``` 區塊）。
     * [normalized] = true 時把 0～1000 的相對座標換算成 [width]×[height] 的像素座標。
     */
    fun parse(text: String, width: Int, height: Int, normalized: Boolean = false): SignResult {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end < start) throw CloudException(CloudException.Kind.OTHER, "無法解析辨識結果")
        val root = runCatching { Json.parseToJsonElement(text.substring(start, end + 1)) }
            .getOrElse { throw CloudException(CloudException.Kind.OTHER, "辨識結果格式有誤，請再試一次") }
        val o = root as? JsonObject ?: throw CloudException(CloudException.Kind.OTHER, "辨識結果格式有誤")
        fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content.orEmpty()
        fun JsonObject.num(k: String, size: Int): Int {
            val v = (this[k] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.0
            val px = if (normalized) v * size / 1000.0 else v
            return px.toInt().coerceIn(0, size)
        }
        val items = (o["items"] as? JsonArray).orEmpty().mapNotNull { el ->
            val it = el as? JsonObject ?: return@mapNotNull null
            val b = it["box"] as? JsonObject ?: JsonObject(emptyMap())
            var x1 = b.num("x1", width); var x2 = b.num("x2", width)
            var y1 = b.num("y1", height); var y2 = b.num("y2", height)
            if (x2 < x1) x1 = x2.also { x2 = x1 }
            if (y2 < y1) y1 = y2.also { y2 = y1 }
            SignItem(it.str("original"), it.str("reading"), it.str("translation"), it.str("note"), x1, y1, x2, y2)
                .takeIf { s -> s.original.isNotBlank() || s.translation.isNotBlank() }
        }
        return SignResult(o.str("scene"), o.str("summary"), items)
    }
}
