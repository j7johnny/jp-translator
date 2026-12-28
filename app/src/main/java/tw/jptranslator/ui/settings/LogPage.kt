package tw.jptranslator.ui.settings

import androidx.compose.runtime.Composable
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.nav.LocalAppNav

/**
 * 紀錄檔（專業模式，設計規格 S14）：最近發生的事，一行一件；可以只看某個功能、只看錯誤，複製、匯出、清除。
 * [focusLine]：要捲到的那一行（錯誤卡片的「看紀錄檔」），見 tw.jptranslator.core.AppLog.Line.id。TODO(2.0)：還沒做。
 */
@Composable
fun LogScreen(focusLine: Long? = null) {
    val nav = LocalAppNav.current
    SubPage("紀錄檔", onBack = nav.back) {}
}
