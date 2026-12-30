package tw.jptranslator.ui.subtitles

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.ui.graphics.vector.ImageVector
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.engine.video.SrtMode

/**
 * 「更多 → 工具」裡的四個工具用的是同一套頁面和背景工作（排隊、翻譯、放慢降溫、對照、重翻都一樣），
 * 差別只在來源是什麼、畫面上怎麼稱呼。每一種的說法集中在這裡，頁面照 [JobKind] 拿。
 */
internal class KindText(
    /** 頁面標題，也是「更多」那一列的名稱 */
    val title: String,
    /** 處理的東西怎麼稱呼：「影片」「字幕檔」「錄音」「文件」 */
    val item: String,
    /** 量詞：「2 部影片」「2 個字幕檔」 */
    val unit: String,
    /** 主要按鈕 */
    val pick: String,
    val icon: ImageVector,
    /** 檔案選擇器要列出哪些類型 */
    val mimes: List<String>,
    val emptyTitle: String,
    val emptyBody: String,
    /** 選項面板「存成什麼」那一項的名稱、可以選的、預設的 */
    val outputLabel: String,
    val modes: List<Pair<SrtMode, String>>,
    /** 做出來的東西：「字幕檔」「逐字稿」「翻好的文件」 */
    val result: String,
)

internal val JobKind.text: KindText
    get() = when (this) {
        JobKind.VIDEO -> VIDEO_TEXT
        JobKind.SUBTITLE -> SUBTITLE_TEXT
        JobKind.RECORDING -> RECORDING_TEXT
        JobKind.DOCUMENT -> DOCUMENT_TEXT
    }

/** 「2 部影片」「3 個字幕檔」。 */
internal fun KindText.count(n: Int): String = "$n $unit$item"

private val VIDEO_TEXT = KindText(
    title = "影片轉字幕",
    item = "影片",
    unit = "部",
    pick = "選擇影片",
    icon = Icons.Outlined.Movie,
    mimes = listOf("video/*", "audio/*"),
    emptyTitle = "把影片轉成字幕檔",
    emptyBody = "選手機裡的影片，放著讓它在背景做成字幕檔，螢幕關掉也會繼續。",
    outputLabel = "字幕內容",
    // 影片的幾種說法跟著語言換（中日對照／日中對照），在選項面板用 modeLabel 寫
    modes = listOf(SrtMode.ZH_ONLY to "", SrtMode.BILINGUAL to "", SrtMode.TWO_FILES to ""),
    result = "字幕檔",
)

private val SUBTITLE_TEXT = KindText(
    title = "字幕檔翻譯",
    item = "字幕檔",
    unit = "個",
    pick = "選擇字幕檔",
    icon = Icons.Outlined.Subtitles,
    // 字幕檔沒有統一的檔案類型（很多檔案管理員回報成「不明」），全部列出來，選完再看副檔名
    mimes = listOf("*/*"),
    emptyTitle = "把現成的字幕檔翻成中文",
    emptyBody = "選 .srt、.vtt、.ass 字幕檔，時間照原本的，只翻譯文字。不用辨識語音，比影片轉字幕快，也不會聽錯。",
    outputLabel = "字幕內容",
    modes = listOf(SrtMode.ZH_ONLY to "只有譯文", SrtMode.BILINGUAL to "譯文在上、原文在下", SrtMode.SOURCE_FIRST to "原文在上、譯文在下"),
    result = "字幕檔",
)

private val RECORDING_TEXT = KindText(
    title = "錄音轉逐字稿",
    item = "錄音",
    unit = "段",
    pick = "選擇錄音檔",
    icon = Icons.Outlined.GraphicEq,
    mimes = listOf("audio/*"),
    emptyTitle = "把錄音變成逐字稿",
    emptyBody = "現場錄一段，或選手機裡的錄音檔，做成有時間、原文和譯文的文字檔。",
    outputLabel = "逐字稿內容",
    modes = listOf(SrtMode.SOURCE_FIRST to "原文和譯文", SrtMode.ZH_ONLY to "只有譯文", SrtMode.SOURCE_ONLY to "只有原文"),
    result = "逐字稿",
)

private val DOCUMENT_TEXT = KindText(
    title = "文件翻譯",
    item = "文件",
    unit = "份",
    pick = "選擇文件",
    icon = Icons.AutoMirrored.Outlined.Article,
    // epub 在不少檔案管理員裡是「不明類型」，一起列出來，選完再看副檔名
    mimes = listOf(
        "text/plain", "application/epub+zip", "application/pdf",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/octet-stream",
    ),
    emptyTitle = "翻譯整份文件、整本小說",
    emptyBody = "選 txt、epub、Word（.docx）或 PDF，放著讓它在背景一段一段翻。翻好可以在這裡對照著看，也可以存成檔案。",
    outputLabel = "存成什麼",
    modes = listOf(SrtMode.ZH_ONLY to "只有譯文", SrtMode.SOURCE_FIRST to "原文譯文對照"),
    result = "翻好的文件",
)
