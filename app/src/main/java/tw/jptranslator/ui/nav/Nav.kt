package tw.jptranslator.ui.nav

import tw.jptranslator.engine.video.JobKind
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.UseCase

/**
 * 底部導覽列的五格。前四格是「做事」的頁面，各自只有一層：翻譯（打字、貼上、用說的）、相機、螢幕、字幕（即時字幕）；
 * 第五格「更多」放比較少用的工具（影片轉字幕、常用句）和所有管理項目（下載內容、設定、關於）。
 * [key] 會存在設定裡（上次停留的分頁），也用在通知、捷徑、快速設定方塊的 Intent，不要改。
 */
enum class Tab(val key: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    TRANSLATE("translate", "翻譯", Icons.Outlined.Translate, Icons.Filled.Translate),
    CAMERA("camera", "相機", Icons.Outlined.CameraAlt, Icons.Filled.CameraAlt),
    SCREEN("screen", "螢幕", Icons.AutoMirrored.Outlined.ScreenShare, Icons.AutoMirrored.Filled.ScreenShare),
    SUBTITLES("subtitles", "字幕", Icons.Outlined.ClosedCaption, Icons.Filled.ClosedCaption),
    MORE("more", "更多", Icons.Outlined.Widgets, Icons.Filled.Widgets);

    companion object {
        /**
         * 舊版的「text」（文字）和「conversation」（對話）合成了翻譯頁：舊的桌面捷徑、存起來的上次分頁都開到翻譯。
         * 「video」是影片轉字幕的通知（在「更多」裡，由外殼另外把那一頁推進去）。
         */
        fun fromKey(key: String?): Tab? = when (key) {
            "text", "conversation" -> TRANSLATE
            "video", "tool-subtitle", "tool-recording", "tool-document" -> MORE
            else -> entries.firstOrNull { it.key == key }
        }
    }
}

/** 推進去的全螢幕頁面（都從「更多」進來）。 */
enum class Page {
    SETTINGS,

    /** 螢幕翻譯的浮動按鈕外觀（從螢幕頁進來）。 */
    BUBBLE_LOOK,

    /** 影片轉字幕：工作清單 → 逐句內容。 */
    VIDEO,
    SUBTITLE_FILES,
    RECORDINGS,
    DOCUMENTS,

    /** 常用句。 */
    PHRASES,

    /** 下載內容：組合、各功能缺什麼、儲存空間。 */
    DOWNLOADS,

    /** 專業模式：各功能使用的模型、模型庫。 */
    MODELS,

    /** 模型庫的一類；[Route.arg] 是 [ModelKind] 的名稱。 */
    MODEL_LIBRARY,

    /** 一個模型的詳情；[Route.arg] 是模型的 id。 */
    MODEL_DETAIL,

    /** 翻譯引擎：本機／雲端的順序、雲端服務。 */
    ENGINE,
    LANGUAGE,
    SPEECH,
    APPEARANCE,

    /** 換個口味：桌面圖示和桌面名稱。 */
    FLAVOR,

    /** 記住翻過的句子。 */
    MEMORY,
    PERFORMANCE,

    /** NPU 加速：檢測與開關。 */
    NPU,
    DIAGNOSTICS,

    /** 實驗「溫度比較」：選模型、選跑法、開始、看結果都在這一頁。 */
    HEAT,

    /** 實驗「編譯版模型測試」：匯入、刪除、和 GGUF 比譯文。 */
    QAIRT,

    /** 專業模式的紀錄檔；[Route.arg] 給了是要捲到的那一行的編號。 */
    LOG,
    ABOUT,
}

data class Route(val page: Page, val arg: String = "") {
    /** 存起來用的字串（畫面重建時還原）。 */
    fun encode(): String = "${page.name}|$arg"

    companion object {
        fun decode(s: String): Route? {
            val name = s.substringBefore('|')
            val page = Page.entries.firstOrNull { it.name == name } ?: return null
            return Route(page, s.substringAfter('|', ""))
        }
    }
}

/** 讓各頁可以跳到別的地方（例如「還沒下載模型」的提示直接帶去下載內容）。 */
class AppNav(
    val open: (Route) -> Unit = {},
    val back: () -> Unit = {},
    val openTab: (Tab) -> Unit = {},
) {
    fun openSettings() = open(Route(Page.SETTINGS))

    /** 影片轉字幕（在「更多」裡）。 */
    fun openVideo() = open(Route(Page.VIDEO))

    /** 「更多 → 工具」的四個工具：影片轉字幕、字幕檔翻譯、錄音轉逐字稿、文件翻譯。 */
    fun openTool(kind: JobKind) = open(Route(toolPage(kind)))

    fun openPhrases() = open(Route(Page.PHRASES))

    /** 下載內容：換組合、補下載。 */
    fun openDownloads() = open(Route(Page.DOWNLOADS))

    /** 專業模式的模型總覽；給了 [kind] 就直接到那一類的模型庫。 */
    fun openModels(kind: ModelKind? = null) =
        if (kind == null) open(Route(Page.MODELS)) else open(Route(Page.MODEL_LIBRARY, kind.name))

    fun openModel(id: String) = open(Route(Page.MODEL_DETAIL, id))

    /** 翻譯引擎（雲端服務與金鑰在這裡）。 */
    fun openEngine() = open(Route(Page.ENGINE))

    fun openNpu() = open(Route(Page.NPU))

    /** 紀錄檔；[lineId] 給了就捲到那一行（錯誤卡片的「看紀錄檔」）。 */
    fun openLog(lineId: Long? = null) = open(Route(Page.LOG, lineId?.toString().orEmpty()))
}

val LocalAppNav = staticCompositionLocalOf { AppNav() }

/** 目前這一頁是哪一種功能（決定引擎晶片顯示、引擎面板切換的是哪一組模型）。 */
val LocalUseCase = staticCompositionLocalOf<UseCase?> { null }

/** 四個工具各自的頁面。 */
fun toolPage(kind: JobKind): Page = when (kind) {
    JobKind.VIDEO -> Page.VIDEO
    JobKind.SUBTITLE -> Page.SUBTITLE_FILES
    JobKind.RECORDING -> Page.RECORDINGS
    JobKind.DOCUMENT -> Page.DOCUMENTS
}
