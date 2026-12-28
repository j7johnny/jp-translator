package tw.jptranslator.ui.settings

import androidx.compose.runtime.Composable
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.nav.LocalAppNav

/** 記住翻過的句子（設計規格 S13）：不紀錄／只在這一次使用／跨次保留，以及清除紀錄。 TODO(2.0)：還沒做。 */
@Composable
fun MemorySettingsScreen() {
    val nav = LocalAppNav.current
    SubPage("記住翻過的句子", onBack = nav.back) {}
}
