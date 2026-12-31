package tw.jptranslator.ui.subtitles

import tw.jptranslator.ui.components.display
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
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
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.nav.LocalAppNav

/*
 * 即時字幕和影片轉字幕共用的小東西：面板（ModalBottomSheet）的外框和標題、「還缺語音辨識模型」的提醒。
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
        Text(title, style = MaterialTheme.typography.titleLarge.display(title))
        if (body != null) HelpText(body)
    }
}

/**
 * 還缺語音辨識模型：寫明缺的是哪一種（簡易：種類和大小；專業：哪一個模型），按一下就在原地下載。
 *
 * 準備卡（SetupCard）只看能不能翻譯，語音模型不在它「還不能用」的判斷裡，所以另外提醒；
 * 準備卡已經在請使用者下載這個功能的語音模型時，就不再多一張。
 */
@Composable
internal fun AsrMissingBanner(useCase: UseCase, modifier: Modifier = Modifier) {
    val g = App.graph
    val nav = LocalAppNav.current
    val pro = isProMode()
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val catalog by g.models.models.collectAsState()
    // 這個功能建議的模型裡還沒下載的（換組合、下載狀態變了都要重算）
    val missing = remember(states, catalog, settings.pack, useCase) {
        g.models.missing(ModePlan.slots(useCase).mapNotNull { Recommended.model(useCase, it) }.distinct())
    }
    val offered = remember(states, settings, useCase) {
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
    val asr = missing.filter { it.kind == ModelKind.ASR }
    AsrMissingCard(
        missing = asr,
        pro = pro,
        onDownload = { g.models.downloadAll(asr.map { it.id }) },
        // 簡易模式選的是組合，不是一個一個模型
        onPick = { if (pro) nav.openModels(ModelKind.ASR) else nav.openDownloads() },
        modifier = modifier,
    )
}

/**
 * [AsrMissingBanner] 的樣子（拿狀態就能畫）。[missing]：建議的語音辨識模型裡還沒下載的；
 * 空的代表不是「下載就好」（例如選了自動判斷語言，手上的模型卻不會），帶去下載內容（專業模式是模型庫）自己挑。
 */
@Composable
internal fun AsrMissingCard(
    missing: List<ModelSpec>,
    pro: Boolean,
    onDownload: () -> Unit,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val download = missing.isNotEmpty()
    Banner(
        asrMissingText(missing, pro),
        modifier,
        icon = Icons.Outlined.Download,
        actionLabel = if (download) "下載" else if (pro) "選擇模型" else "看下載內容",
        onAction = if (download) onDownload else onPick,
        secondaryLabel = if (download && pro) "換別的模型" else null,
        onSecondary = onPick,
    )
}
