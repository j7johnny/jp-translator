package tw.jptranslator.core

import java.util.Locale

/** App 支援的兩種語言：日文、台灣繁體中文。 */
enum class Lang(
    val code: String,
    val label: String,
    val english: String,
    val locale: Locale,
) {
    JA("ja", "日本語", "Japanese", Locale.JAPAN),
    ZH("zh", "中文", "Traditional Chinese (Taiwan)", Locale.TAIWAN);

    val other: Lang get() = if (this == JA) ZH else JA

    /** 一個字的簡稱，用在很窄的地方（日→中）。 */
    val short: String get() = if (this == JA) "日" else "中"

    companion object {
        private val KANA = Regex("[\\u3040-\\u30FF\\u31F0-\\u31FF\\uFF66-\\uFF9F]")

        /** 有平假名 / 片假名就當成日文；純漢字預設當中文。 */
        fun detect(text: String): Lang = if (KANA.containsMatchIn(text)) JA else ZH

        fun fromCode(code: String?): Lang? = when {
            code == null -> null
            code.contains("ja") -> JA
            code.contains("zh") || code.contains("yue") -> ZH
            else -> null
        }
    }
}

/** 對話中前幾句，翻譯時當作上下文參考（不翻譯它們）。 */
data class ContextLine(val from: Lang, val source: String, val translation: String)
