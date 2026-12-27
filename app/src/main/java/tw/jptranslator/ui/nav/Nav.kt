package tw.jptranslator.ui.nav

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.vector.ImageVector
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.UseCase

/**
 * 底部導覽列的五個目的地。順序：最輕的（貼字就翻）在最前面，再來是看（相機、螢幕）、聽（字幕）、說（對話）。
 * [key] 會存在設定裡（上次停留的分頁），也用在通知、捷徑、快速設定方塊的 Intent，不要改。
 */
enum class Tab(val key: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    TEXT("text", "文字", Icons.Outlined.Translate, Icons.Filled.Translate),
    CAMERA("camera", "相機", Icons.Outlined.CameraAlt, Icons.Filled.CameraAlt),
    SCREEN("screen", "螢幕", Icons.AutoMirrored.Outlined.ScreenShare, Icons.AutoMirrored.Filled.ScreenShare),
    SUBTITLES("subtitles", "字幕", Icons.Outlined.ClosedCaption, Icons.Filled.ClosedCaption),
    CONVERSATION("conversation", "對話", Icons.Outlined.Forum, Icons.Filled.Forum);

    companion object {
        /** 「video」是影片轉字幕的通知，在字幕分頁裡。舊版的「settings」「models」分頁已經不是分頁了。 */
        fun fromKey(key: String?): Tab? = when (key) {
            "video" -> SUBTITLES
            else -> entries.firstOrNull { it.key == key }
        }
    }
}

/** 推進去的全螢幕頁面（從功能頁右上角的「設定」進來）。 */
enum class Page {
    SETTINGS,

    /** 模型總覽：建議組合、各功能使用的模型、模型庫。 */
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
    PERFORMANCE,
    DIAGNOSTICS,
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

/** 讓各頁可以跳到別的地方（例如「還沒下載模型」的提示直接帶去模型頁）。 */
class AppNav(
    val open: (Route) -> Unit = {},
    val back: () -> Unit = {},
    val openTab: (Tab) -> Unit = {},
    /** 打開字幕分頁的「影片轉字幕」。 */
    val openVideo: () -> Unit = {},
) {
    fun openSettings() = open(Route(Page.SETTINGS))

    /** 模型總覽；給了 [kind] 就直接到那一類的模型庫。 */
    fun openModels(kind: ModelKind? = null) =
        if (kind == null) open(Route(Page.MODELS)) else open(Route(Page.MODEL_LIBRARY, kind.name))

    fun openModel(id: String) = open(Route(Page.MODEL_DETAIL, id))

    /** 翻譯引擎（雲端服務與金鑰在這裡）。 */
    fun openEngine() = open(Route(Page.ENGINE))
}

val LocalAppNav = staticCompositionLocalOf { AppNav() }

/** 目前這一頁是哪一種功能（決定引擎晶片顯示、引擎面板切換的是哪一組模型）。 */
val LocalUseCase = staticCompositionLocalOf<UseCase?> { null }
