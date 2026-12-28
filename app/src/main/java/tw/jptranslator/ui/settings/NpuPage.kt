package tw.jptranslator.ui.settings

import androidx.compose.runtime.Composable
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.nav.LocalAppNav

/** NPU 加速（設計規格 S10）：說明、檢測、結果、開關。 TODO(2.0)：還沒做。 */
@Composable
fun NpuScreen() {
    val nav = LocalAppNav.current
    SubPage("NPU 加速", onBack = nav.back) {}
}
