package tw.jptranslator.ui.translate

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import tw.jptranslator.ui.text.TextScreen
import tw.jptranslator.ui.text.TextViewModel

/**
 * 「翻譯」分頁：打字、貼上、用說的，都進同一串卡片（設計規格 S2）。
 * [incomingText]：其他 App 分享或選取送進來的文字；處理完叫 [onIncomingConsumed]。
 *
 * TODO(2.0)：暫時先接舊的文字頁，合併後的翻譯頁寫好就換掉。
 */
@Composable
fun TranslateScreen(incomingText: String?, onIncomingConsumed: () -> Unit) {
    val vm: TextViewModel = viewModel()
    TextScreen(vm, incomingText, onIncomingConsumed)
}
