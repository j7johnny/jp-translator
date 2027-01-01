package tw.jptranslator.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tw.jptranslator.service.SubtitleLine
import tw.jptranslator.ui.translate.TranslateCard
import java.io.File

/** 翻譯頁的內容：卡片和輸入框裡還沒送出的字。 */
@Serializable
data class LeftPage(val cards: List<TranslateCard> = emptyList(), val input: String = "")

/** 只留在記憶體裡、收掉 App 就會不見的內容。 */
@Serializable
data class LeftContent(val page: LeftPage = LeftPage(), val subtitles: List<SubtitleLine> = emptyList()) {
    val isEmpty: Boolean get() = page.cards.isEmpty() && page.input.isEmpty() && subtitles.isEmpty()
}

/**
 * App 自己收掉（[LeaveWatch]）之前寫下 [LeftContent]，下次啟動讀回來就刪掉，不會一直留在手機裡。
 * 讀不出來就當作沒有。
 */
class LeftStore(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun write(content: LeftContent) {
        if (content.isEmpty) {
            file.delete()
            return
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(content))
        if (!tmp.renameTo(file)) tmp.delete()
    }

    fun take(): LeftContent {
        if (!file.exists()) return LeftContent()
        val text = runCatching { file.readText() }.getOrNull()
        file.delete()
        return text?.let { runCatching { json.decodeFromString<LeftContent>(it) }.getOrNull() } ?: LeftContent()
    }
}
