package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.nav.LocalAppNav

/*
 * 字幕分頁裡幾個畫面共用的小東西：面板（ModalBottomSheet）的外框和標題、「還沒有語音辨識模型」的提醒。
 */

/** 面板內容的外框：可以捲動的一欄，項目之間隔 8dp。裡面的項目自己帶左右邊距。 */
@Composable
internal fun SheetColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** 面板最上面的標題和一句說明。 */
@Composable
internal fun SheetHeader(title: String, body: String? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = PagePadding + 8.dp).padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (body != null) HelpText(body)
    }
}

/**
 * 「還沒有語音辨識模型」。準備卡（SetupCard）只看能不能翻譯，語音模型不在它「還不能用」的判斷裡，所以另外提醒；
 * 準備卡已經在請使用者下載這個功能的語音模型時，就不再多一張。
 */
@Composable
internal fun AsrMissingBanner(useCase: UseCase, modifier: Modifier = Modifier) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val offered = remember(states, settings, useCase) {
        val missing = g.models.missing(ModePlan.slots(useCase).mapNotNull { Recommended.model(useCase, it) }.distinct())
        // 只用雲端、雲端又還沒設定時，準備卡講的是雲端，不是下載
        val aboutCloud = settings.engineMode == EngineMode.CLOUD_ONLY && !settings.cloudReady
        // 還不能翻譯時，準備卡一定會出現（不管提示有沒有被關掉）
        val cannotTranslate = g.translator.localModel(useCase) == null &&
            (settings.engineMode == EngineMode.LOCAL_ONLY || !settings.cloudReady)
        val busy = missing.any { states[it.id] is InstallState.Downloading || states[it.id] is InstallState.Failed }
        !aboutCloud && missing.any { it.kind == ModelKind.ASR } &&
            (cannotTranslate || busy || useCase.name !in settings.setupHintsOff)
    }
    if (offered) return
    Banner(
        "要先有語音辨識模型，才聽得懂聲音。",
        modifier,
        title = "還沒有語音辨識模型",
        actionLabel = "選擇模型",
        onAction = { nav.openModels(ModelKind.ASR) },
    )
}
