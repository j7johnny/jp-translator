package tw.jptranslator.ui.translate

import androidx.compose.runtime.Composable
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.nav.LocalAppNav

/** 常用句（「更多 → 常用句」，翻譯頁標題列也有捷徑）：點一句放大、念出來。TODO(2.0)：內容還沒搬過來。 */
@Composable
fun PhrasesScreen() {
    val nav = LocalAppNav.current
    SubPage("常用句", onBack = nav.back) {}
}
