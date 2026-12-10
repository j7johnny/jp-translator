package tw.jptranslator.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.models.ModelKind
import tw.jptranslator.ui.common.ScreenHeader
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.models.ModelsScreen

/** 「設定」分頁裡的五個子頁。 */
enum class SettingsPage(val label: String) {
    USES("用途"),
    TRANSLATE_MODELS("翻譯"),
    SPEECH_MODELS("語音"),
    OCR_MODELS("辨識"),
    GENERAL("一般"),
}

/** 「設定」分頁：模型管理和一般設定放在一起，上面一排切換。 */
@Composable
fun SettingsTab(page: SettingsPage, onPage: (SettingsPage) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        // 換模型後馬上看得到「切換中／載入中／已就緒」
        ScreenHeader("設定", engineNotice = false)
        SegmentedChoice(
            SettingsPage.entries.map { it to it.label },
            page,
            onPage,
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
            fill = true,
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (page) {
                SettingsPage.USES -> UsesScreen()
                SettingsPage.TRANSLATE_MODELS -> ModelsScreen(ModelKind.LLM)
                SettingsPage.SPEECH_MODELS -> ModelsScreen(ModelKind.ASR)
                SettingsPage.OCR_MODELS -> ModelsScreen(ModelKind.OCR)
                SettingsPage.GENERAL -> SettingsScreen()
            }
        }
    }
}
