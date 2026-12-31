package tw.jptranslator.engine.translate

// 這個檔案不依賴 Android，可以直接在電腦上做單元測試。

/**
 * 漫畫、遊戲畫面上的狀聲詞。翻譯模型對一兩個假名的字很不準（GalTransl 4B 實測：「ガチャッ」→「抽卡」、
 * 「しーん」→「畫面中」、「くるっ」→「我轉過身去」），所以常見的直接查表；
 * 只有一個假名的多半是把畫的線條讀成字，不翻。
 */
object SoundWords {
    /** 一般的詞。鍵是片假名，結尾的「ッ」「ー」可有可無（見 [keys]）；會和外來語、介面文字混淆的不放。 */
    private val WORDS: Map<String, String> = mapOf(
        // 動作
        "ドヤ" to "得意", "ニヤ" to "奸笑", "ニヤリ" to "奸笑", "ニコ" to "微笑", "ニコッ" to "微笑", "ペコ" to "鞠躬", "ペコリ" to "鞠躬",
        "クル" to "轉身", "クルッ" to "轉身", "クルリ" to "轉身", "クルン" to "轉圈", "グルン" to "轉圈", "コク" to "點頭", "コクッ" to "點頭",
        "コクン" to "點頭", "コクリ" to "點頭", "ビク" to "一驚", "ビクッ" to "一驚", "ギク" to "心虛", "ギクッ" to "心虛", "ギクリ" to "心虛",
        "ゴクリ" to "吞口水", "ゴクッ" to "吞口水", "ゴクン" to "吞下", "ジー" to "盯——", "ジーッ" to "盯——", "ジロ" to "瞪", "ジロッ" to "瞪", "ジロリ" to "瞪",
        "チラ" to "偷瞄", "チラッ" to "偷瞄", "チラリ" to "偷瞄", "ギュ" to "抱緊", "ギュッ" to "抱緊", "スッ" to "唰", "サッ" to "唰", "バッ" to "唰",
        "ヌッ" to "冒出", "ガシ" to "抓住", "ガシッ" to "抓住", "ガバ" to "猛然起身", "ガバッ" to "猛然起身", "ピク" to "一顫", "ピクッ" to "一顫",
        "フラッ" to "搖晃", "ガク" to "癱軟", "ガクッ" to "癱軟", "ゾク" to "發毛", "ゾクッ" to "發毛", "ゾッ" to "發毛", "イラッ" to "煩躁",
        "ムカッ" to "火大", "ムスッ" to "不高興", "シュン" to "沮喪", "ションボリ" to "沮喪", "ポカン" to "發呆", "ホッ" to "鬆一口氣", "キョトン" to "愣住",
        // 聲音
        "ドッ" to "咚", "ドン" to "咚", "ドンッ" to "咚", "ドーン" to "轟——", "ドカン" to "轟", "ドカーン" to "轟——", "ドガッ" to "砰", "ドゴッ" to "砰",
        "ドサ" to "砰咚", "ドサッ" to "砰咚", "ドスン" to "咚", "ドタン" to "砰", "バタン" to "砰", "バタッ" to "啪嗒", "バンッ" to "砰", "バーン" to "砰——",
        "ガチャッ" to "喀嚓", "ガチャリ" to "喀嚓", "ガチャン" to "哐啷", "ガチッ" to "喀", "カチッ" to "喀", "カチャ" to "喀嚓", "カチャッ" to "喀嚓", "カチャリ" to "喀嚓",
        "ガシャン" to "哐啷", "ガタッ" to "喀噠", "ガタン" to "喀噠", "ガラッ" to "嘩啦", "ガラガラッ" to "嘩啦", "ギィ" to "吱呀", "ギシッ" to "嘎吱",
        "バサ" to "啪沙", "バサッ" to "啪沙", "ザッ" to "沙", "ザー" to "嘩——", "ザーッ" to "嘩——", "ザワッ" to "騷動", "パチン" to "啪", "パシッ" to "啪", "ペシッ" to "啪",
        "ポン" to "啪", "ポンッ" to "啪", "ポトッ" to "啪嗒", "ポタッ" to "滴答", "ゴンッ" to "咚", "ゴーン" to "噹——", "ズズ" to "滋滋", "ズドン" to "轟", "ズシン" to "咚",
        "ヒュッ" to "咻", "ヒューッ" to "咻——", "シュッ" to "咻", "ビュッ" to "咻", "ビューッ" to "呼——", "ボソッ" to "小聲", "チッ" to "嘖",
    )

    /** 平常是別的意思（抽卡、場景、麵包），只有在漫畫裡才當成狀聲詞。 */
    private val COMIC_ONLY: Map<String, String> = mapOf(
        "ガチャ" to "喀嚓", "シーン" to "一片寂靜", "バン" to "砰", "パン" to "啪", "ガン" to "咚", "トン" to "咚",
    )

    /** 同一段重複兩次以上的（「ゴゴゴゴ」「ドキドキ」）：鍵是重複的那一段。 */
    private val REPEATED: Map<String, String> = mapOf(
        "ゴ" to "轟隆隆", "ド" to "咚咚咚", "ドン" to "咚咚咚", "ダ" to "噠噠噠", "ガ" to "喀喀喀", "バ" to "啪啪啪", "ズ" to "滋滋滋",
        "ドキ" to "怦怦", "ドク" to "怦怦", "ザワ" to "議論紛紛", "ガヤ" to "鬧哄哄", "ワイ" to "鬧哄哄", "ヒソ" to "竊竊私語", "ニヤ" to "奸笑", "ニコ" to "笑咪咪",
        "クス" to "竊笑", "パチ" to "啪啪", "キラ" to "閃亮", "ピカ" to "閃亮", "ガタ" to "喀噠喀噠", "カタ" to "喀噠喀噠", "ガチャ" to "喀嚓喀嚓", "カチャ" to "喀嚓喀嚓",
        "グル" to "團團轉", "クル" to "轉圈", "ゴロ" to "滾來滾去", "ウロ" to "走來走去", "キョロ" to "東張西望", "ジロ" to "打量", "チラ" to "偷瞄",
        "ブル" to "發抖", "ガク" to "發抖", "プル" to "發抖", "ビク" to "戰戰兢兢", "オド" to "怯生生", "モジ" to "扭扭捏捏", "ソワ" to "坐立不安", "イラ" to "煩躁",
        "ムカ" to "火大", "ワク" to "興奮", "ウキ" to "雀躍", "ルン" to "雀躍", "フラ" to "搖搖晃晃", "ヨロ" to "踉踉蹌蹌", "トボ" to "垂頭喪氣", "スタ" to "快步走",
        "テク" to "邁步走", "トコ" to "小步走", "コソ" to "偷偷摸摸", "コツ" to "叩叩", "コン" to "叩叩", "トン" to "咚咚", "カツ" to "喀喀",
        "モグ" to "嚼嚼", "ムシャ" to "大口吃", "パク" to "大口吃", "ゴク" to "咕嚕咕嚕", "グツ" to "咕嘟咕嘟", "ザク" to "沙沙", "サク" to "沙沙", "ガサ" to "窸窸窣窣",
        "ゴソ" to "窸窸窣窣", "ポタ" to "滴答滴答", "ギシ" to "嘎吱嘎吱", "ミシ" to "嘎吱嘎吱", "バタ" to "手忙腳亂", "ペコ" to "頻頻鞠躬", "スヤ" to "熟睡", "グー" to "呼嚕呼嚕",
        "メラ" to "熊熊燃燒", "ゼェ" to "喘氣", "ハァ" to "喘氣", "ポリ" to "搔搔", "ナデ" to "摸摸", "ツン" to "戳戳", "ペラ" to "滔滔不絕", "ブツ" to "碎碎念",
    )

    /** 平假名寫的才是狀聲詞（片假名是「場景」）。 */
    private val SILENCE = Regex("し[ーん〜]*[ー〜][ーん〜]*")

    private val MARKS = Regex("[\\s!！?？。．.…・、,，「」『』♪♡♥☆★〜~～]+")

    private fun kana(c: Char) = c in '\u3041'..'\u3096' || c in '\u30A1'..'\u30FA'

    /** 只有假名（和長音、標點）：一兩個詞的狀聲詞、感嘆詞。 */
    private fun kanaOnly(s: String): Boolean = s.any(::kana) && s.all { kana(it) || it == 'ー' }

    private fun core(text: String): String = text.replace(MARKS, "").replace(Regex("[―—－\\-ー]+"), "ー")

    /** 只有假名的短句：可能是狀聲詞，也可能是「はい」「えっ？」。 */
    fun isShortKana(text: String): Boolean = core(text).let { kanaOnly(it) && it.length <= SHORT }

    /** 只有片假名的短句。平假名的大字常常是旁白（「そして」），不能當成狀聲詞。 */
    fun isShortKatakana(text: String): Boolean = isShortKana(text) && core(text).none { it in '\u3041'..'\u3096' }

    /** 對照表沒有、但寫法像狀聲詞：片假名，而且結尾是促音、拉長的小字（「ギャァ」），或同一段一直重複。 */
    fun soundsLike(text: String): Boolean {
        val s = core(text)
        if (!isShortKatakana(text)) return false
        val end = s.trimEnd('ー')
        if (end.length < 2) return false
        val before = end[end.length - 2]
        val stretched = when (end.last()) {
            'ッ' -> true
            'ァ' -> before in "アカサタナハマヤラワガザダバパャァ"
            'ゥ' -> before in "ウクスツヌフムユルグズヅブプュゥ"
            'ォ' -> before in "オコソトノホモヨロゴゾドボポョォ"
            else -> false
        }
        return stretched || (1..end.length / 2).any { n -> end.length % n == 0 && (n > 1 || end.length > 2) && end == end.take(n).repeat(end.length / n) }
    }

    /** 平假名換成片假名。 */
    private fun katakana(s: String): String = s.map { if (it in '\u3041'..'\u3096') it + 0x60 else it }.joinToString("")

    /** 要查的寫法：原樣、去掉結尾拉長的音（「ドヤァ」「ニヤー」）、再去掉促音。 */
    private fun keys(s: String): List<String> {
        val short = s.trimEnd('ー', 'ァ', 'ィ', 'ゥ', 'ェ', 'ォ')
        return listOf(s, short, short.trimEnd('ッ')).filterIndexed { i, k -> i == 0 || k.length >= 2 }.distinct()
    }

    /** 常見狀聲詞的中文；不認得回傳 null（交給翻譯模型）。[comic]：畫面上是漫畫。原文有「！」「♪」的照樣加上。 */
    fun find(text: String, comic: Boolean = false): String? {
        val s = core(text)
        if (!kanaOnly(s) || s.length > MAX_LENGTH) return null
        val k = katakana(s)
        val word = if (SILENCE.matches(s)) "一片寂靜" else WORDS[k] ?: COMIC_ONLY[k].takeIf { comic } ?: repeated(k) ?: keys(k).firstNotNullOfOrNull { WORDS[it] } ?: return null
        val end = text.trimEnd()
        return word + when (end.lastOrNull()) {
            '!', '！' -> "！"
            '?', '？' -> "？"
            '♪' -> "♪"
            else -> ""
        }
    }

    /** 「ゴゴゴゴッ」「ドキドキ」：結尾的長音、促音不算，剩下的要剛好是同一段重複。只有一個假名的要重複三次以上。 */
    private fun repeated(k: String): String? {
        val s = k.trimEnd('ー', 'ッ')
        for (n in 1..s.length / 2) {
            if (s.length % n != 0 || (n == 1 && s.length < 3)) continue
            val unit = s.take(n)
            if (s == unit.repeat(s.length / n)) return REPEATED[unit]
        }
        return null
    }

    /**
     * 只有一個假名、或只有長音：多半是把漫畫的線條讀成字，不翻。
     * 「あ」「え」這種一個字的感嘆詞、有「！」「？」的照樣翻。
     */
    fun isNoise(text: String): Boolean {
        val s = core(text)
        if (s.isEmpty() || s.any { !kana(it) && it != 'ー' }) return false
        if (text.any { it in "!！?？…♪" }) return false
        val letters = s.filter { it != 'ー' && it != 'っ' && it != 'ッ' }
        return letters.isEmpty() || (s.length == 1 && letters[0] !in "あいうえおんアイウエオン")
    }

    /**
     * 模型翻只有假名的短句時的收尾：原文沒有句號，譯文多出來的「。」拿掉（「轉盤。」）；
     * 譯文還是一樣的假名就當作沒有翻（回傳原文，畫面上就留著原本的字）。
     */
    fun tidy(text: String, translation: String): String {
        val s = core(text)
        if (!kanaOnly(s) || s.length > MAX_LENGTH) return translation
        if (katakana(core(translation)) == katakana(s)) return text
        return if ('。' in text) translation else translation.trimEnd().removeSuffix("。").ifEmpty { translation }
    }

    private const val MAX_LENGTH = 12
    private const val SHORT = 8
}
