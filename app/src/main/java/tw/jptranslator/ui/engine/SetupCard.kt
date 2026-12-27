package tw.jptranslator.ui.engine

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.LinearProgressIndicator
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
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.nav.LocalUseCase

/**
 * 準備卡：這個功能還缺模型時，出現在那一頁最上面，按一下就在原地下載。沒有要處理的事時不顯示任何東西。
 *
 * 依情況是下面其中一種：
 * - 正在下載：每個模型的進度。
 * - 還不能翻譯（沒有翻譯模型、也沒有雲端）：說明＋〔下載〕。
 * - 可以用，但建議的模型還沒下載：建議＋〔下載〕，可以關掉（關掉後這個功能不再提醒）。
 * - 下載失敗：原因＋〔再試一次〕。
 */
@Composable
fun SetupCard(
    modifier: Modifier = Modifier,
    useCase: UseCase = LocalUseCase.current ?: UseCase.CONVERSATION,
    slots: List<ModelSlot> = ModePlan.slots(useCase),
) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val recIds = remember(useCase, slots) { slots.mapNotNull { Recommended.model(useCase, it) }.distinct() }
    val missing: List<ModelSpec> = remember(states, recIds) { g.models.missing(recIds) }
    val local = remember(settings, states, useCase) { g.translator.localModel(useCase) }
    val cloudOk = settings.cloudReady
    val blocked = when (settings.engineMode) {
        EngineMode.CLOUD_ONLY -> !cloudOk
        EngineMode.LOCAL_ONLY -> local == null
        else -> local == null && !cloudOk
    }
    val downloading = missing.filter { states[it.id] is InstallState.Downloading }
    val failed = missing.firstOrNull { states[it.id] is InstallState.Failed }
    val names = missing.joinToString("、") { it.shortName }
    val size = ModelManager.formatBytes(missing.sumOf { it.totalBytes })

    when {
        downloading.isNotEmpty() -> Banner(
            "",
            modifier,
            title = "正在下載模型",
            icon = Icons.Outlined.Download,
            secondaryLabel = "取消",
            onSecondary = { downloading.forEach { g.models.cancel(it.id) } },
        ) {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                downloading.forEach { spec ->
                    val st = states[spec.id] as? InstallState.Downloading ?: return@forEach
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row {
                            Text(spec.shortName, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${ModelManager.formatBytes(st.downloaded)} / ${ModelManager.formatBytes(st.total)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        LinearProgressIndicator(progress = { st.fraction }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        failed != null -> Banner(
            (states[failed.id] as? InstallState.Failed)?.message.orEmpty(),
            modifier,
            tone = Tone.ERROR,
            title = "${failed.shortName} 下載失敗",
            actionLabel = "再試一次",
            onAction = { g.models.downloadAll(recIds) },
        )
        blocked && settings.engineMode == EngineMode.CLOUD_ONLY -> Banner(
            "翻譯來源是「只用雲端」，但還沒設定雲端服務。",
            modifier,
            title = "還不能翻譯",
            actionLabel = "設定雲端服務",
            onAction = { nav.openEngine() },
            secondaryLabel = "改用本機",
            onSecondary = { g.settings.update { it.copy(engineMode = EngineMode.LOCAL_FIRST) } },
        )
        blocked && missing.isNotEmpty() -> Banner(
            "這個功能需要下載 $names（共 $size）。下載後不用網路也能翻。",
            modifier,
            title = "還不能翻譯",
            icon = Icons.Outlined.Download,
            actionLabel = "下載",
            onAction = { g.models.downloadAll(recIds) },
            secondaryLabel = if (settings.engineMode == EngineMode.LOCAL_ONLY) null else "改用雲端",
            onSecondary = { nav.openEngine() },
        )
        blocked -> Banner(
            "目前沒有可以用的翻譯模型。",
            modifier,
            title = "還不能翻譯",
            actionLabel = "管理模型",
            onAction = { nav.openModels() },
        )
        // 已經能用、只是還有更合適的模型：不擋路，縮成一行
        missing.isNotEmpty() && useCase.name !in settings.setupHintsOff -> SetupHint(
            text = "建議再下載 " + (if (missing.size == 1) names else "${missing.first().shortName} 等 ${missing.size} 個模型") + "（$size）",
            modifier = modifier,
            onDownload = { g.models.downloadAll(recIds) },
            onDismiss = { g.settings.update { it.copy(setupHintsOff = it.setupHintsOff + useCase.name) } },
        )
    }
}

/** 一行的建議：文字＋〔下載〕＋關閉（關掉後這個功能不再提醒）。 */
@Composable
private fun SetupHint(text: String, modifier: Modifier, onDownload: () -> Unit, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = scheme.surfaceContainerHigh, contentColor = scheme.onSurfaceVariant) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
            Text(
                text,
                Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onDownload) { Text("下載") }
            IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "不再提醒", Modifier.size(18.dp)) }
        }
    }
}
