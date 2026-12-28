package tw.jptranslator.ui.translate

import tw.jptranslator.core.Lang
import tw.jptranslator.core.TextDirection

// 翻譯頁的方向（設計規格 S2）：預設自動判斷，也可以固定成單向。這個檔案都是純函式，不碰 Android。

private val KANA = Regex("[\\u3040-\\u30FF\\u31F0-\\u31FF\\uFF66-\\uFF9F]")

/**
 * 自動判斷這段文字是哪一種語言：有假名（平假名、片假名、半形片假名）就當日文，否則當中文。
 * 只有漢字的日文（「禁煙」「営業中」）會被當成中文——規格接受這一點，判斷錯了長按卡片「對調方向重翻」。
 */
fun detectSource(text: String): Lang = if (KANA.containsMatchIn(text)) Lang.JA else Lang.ZH

/** 固定方向時的來源語言；自動判斷是 null。 */
val TextDirection.fixedSource: Lang?
    get() = when (this) {
        TextDirection.AUTO -> null
        TextDirection.JA_ZH -> Lang.JA
        TextDirection.ZH_JA -> Lang.ZH
    }

/** [text] 在這個方向下當成哪一種語言：固定方向就照固定的，自動判斷才看內容。 */
fun TextDirection.sourceFor(text: String): Lang = fixedSource ?: detectSource(text)

/**
 * 麥克風列要有哪幾顆按鈕：自動判斷時每種語言一顆（對方的在左、我的在右，和卡片同一側），固定方向時只有來源語言那一顆。
 */
fun TextDirection.micLangs(): List<Lang> = fixedSource?.let(::listOf) ?: Lang.entries.sortedBy { it == MY_LANG }

/**
 * 「我」這一方說的語言（拿手機的人）：卡片靠右、用主色；翻成對方的語言後會自動念出來的也是這一方。
 */
val MY_LANG = Lang.ZH

/** 把 [pasted] 放進 [text] 的游標位置（有選取就取代選取的那一段），最長 [limit] 字。回傳新的文字和游標位置。 */
fun insertAt(text: String, start: Int, end: Int, pasted: String, limit: Int): Pair<String, Int> {
    val a = minOf(start, end).coerceIn(0, text.length)
    val b = maxOf(start, end).coerceIn(0, text.length)
    val room = (limit - (text.length - (b - a))).coerceAtLeast(0)
    val piece = pasted.take(room)
    return (text.substring(0, a) + piece + text.substring(b)) to (a + piece.length)
}

/** 注音符號（含聲調）：注音輸入法還沒選字時，輸入框裡暫時是這些。 */
private val BOPOMOFO = Regex("[\\u3105-\\u312F\\u31A0-\\u31BF\\u02C7\\u02CA\\u02CB\\u02D9]")

/**
 * 草稿要翻的是輸入框裡的哪些字。注音輸入法還沒選字的那一段（[composingStart]..[composingEnd]，沒有就給 -1）先不算：
 * 選字時常常停超過 0.5 秒，拿「ㄓㄜˋ」去翻只會閃過一句亂翻的草稿。日文輸入法還沒變換的假名照算（假名本身就是日文）。
 */
fun draftText(text: String, composingStart: Int, composingEnd: Int): String {
    val a = minOf(composingStart, composingEnd)
    val b = maxOf(composingStart, composingEnd)
    if (a < 0 || b > text.length || a == b) return text
    return if (BOPOMOFO.containsMatchIn(text.substring(a, b))) text.removeRange(a, b) else text
}
