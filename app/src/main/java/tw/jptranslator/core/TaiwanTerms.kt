package tw.jptranslator.core

/**
 * 台灣用語與中國大陸用語的對照（OpenCC 字典沒有收的常用詞彙）。
 *
 * 實測 HY-MT 等本機模型主要用大陸中文訓練：
 * - 中翻日時看不懂台灣用語（「便利商店」被翻成「便利な店舗」），所以送進本機模型前先換成大陸說法；
 * - 日翻中時會輸出大陸用語（便利店、早上好），所以 OpenCC 之後再換成台灣說法。
 *
 * 只收「換了不會改變意思」的詞；像「土豆」這種兩岸意思不同的詞不收。
 */
object TaiwanTerms {

    /** 台灣 → 大陸（中翻日，送進本機模型前） */
    private val TO_MAINLAND = mapOf(
        "便利商店" to "便利店",
        "超商" to "便利店",
        "捷運" to "地鐵",
        "計程車" to "出租車",
        "機車" to "摩托車",
        "腳踏車" to "自行車",
        "公車" to "公交車",
        "網路" to "網絡",
        "軟體" to "軟件",
        "影片" to "視頻",
        "優格" to "酸奶",
        "冷氣" to "空調",
        "鳳梨" to "菠蘿",
        "高麗菜" to "捲心菜",
        "泡麵" to "方便麵",
        "外帶" to "打包帶走",
        "內用" to "堂食",
        "行動電源" to "充電寶",
        "隨身碟" to "U盤",
        "原子筆" to "圓珠筆",
        "洗手乳" to "洗手液",
        "藥局" to "藥店",
        "宅配" to "快遞",
        "轉乘" to "換乘",
        "訊號" to "信號",
        "簡訊" to "短信",
    )

    /** 大陸 → 台灣（日翻中，OpenCC 之後） */
    private val TO_TAIWAN = mapOf(
        "便利店" to "便利商店",
        "早上好" to "早安",
        "換乘" to "轉乘",
        "公交車" to "公車",
        "出租車" to "計程車",
        "打車" to "叫車",
        "酸奶" to "優格",
        "充電寶" to "行動電源",
        "方便麵" to "泡麵",
        "短信" to "簡訊",
        "打包帶走" to "外帶",
        "堂食" to "內用",
        "藥店" to "藥局",
        "網絡" to "網路",
        "軟件" to "軟體",
        "視頻" to "影片",
        "信號" to "訊號",
        "菠蘿" to "鳳梨",
        "質量好" to "品質好",
        // 單獨的「程序」不換（手續、登機程序），明確是軟體的才換
        // 單獨的「奔馳」不換（在草原上奔馳），明確是車的才換
        "奔馳車" to "賓士車",
        "奔馳轎車" to "賓士轎車",
        "應用程序" to "應用程式",
        "電腦程序" to "電腦程式",
        "計算機程序" to "電腦程式",
        // OpenCC 把「账」轉成「賬」，台灣寫「帳」
        "結賬" to "結帳",
        "付賬" to "付帳",
        "賬單" to "帳單",
        "賬號" to "帳號",
        "賬戶" to "帳戶",
    )

    private val maxMainland = TO_MAINLAND.keys.maxOf { it.length }
    private val maxTaiwan = TO_TAIWAN.keys.maxOf { it.length }

    /** 每個詞的第一個字：不在裡面的字不可能是詞的開頭，不用查。 */
    private val headsMainland = TO_MAINLAND.keys.map { it[0] }.distinct().joinToString("")
    private val headsTaiwan = TO_TAIWAN.keys.map { it[0] }.distinct().joinToString("")

    fun toMainland(text: String): String = replace(text, TO_MAINLAND, maxMainland, headsMainland)

    fun toTaiwan(text: String): String = replace(text, TO_TAIWAN, maxTaiwan, headsTaiwan)

    /** 正向最長匹配替換。 */
    private fun replace(text: String, map: Map<String, String>, maxLen: Int, heads: String): String {
        val sb = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            if (heads.indexOf(text[i]) < 0) {
                sb.append(text[i])
                i++
                continue
            }
            var len = minOf(maxLen, text.length - i)
            var hit: String? = null
            while (len >= 2) {
                hit = map[text.substring(i, i + len)]
                if (hit != null) break
                len--
            }
            if (hit != null) {
                sb.append(hit)
                i += len
            } else {
                sb.append(text[i])
                i++
            }
        }
        return sb.toString()
    }
}
