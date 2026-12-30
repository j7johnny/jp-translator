package tw.jptranslator.ui.engine

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.downloadFailureKey
import tw.jptranslator.models.kindLabel
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.FailureCard
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.nav.LocalUseCase

/**
 * 準備卡：這個功能還缺模型時，出現在那一頁最上面，按一下就在原地下載。沒有要處理的事時不顯示任何東西。
 *
 * 缺什麼照「目前的組合」算（[PackPlan.parts]）；按〔下載〕下載的就是這個功能在這個組合裡還缺的。
 * 怎麼說照設計規格「缺東西時怎麼說」：
 * - 簡易模式說**種類和大小**（「還缺翻譯模型（1.35 GB）。下載後不用網路也能翻。」），不出現模型名稱。
 * - 專業模式說是**哪一個模型**，列出出品者、大小、速度、特點、限制，多一顆〔換別的模型〕。
 *
 * 依情況是下面其中一種（判斷在 [setupState]）：
 * - 正在下載：在原地顯示進度，可以取消。
 * - 下載失敗：原因＋〔再試一次〕（專業模式多「詳細」）。
 * - 還不能翻譯（沒有翻譯模型、也沒有雲端）：缺什麼＋〔下載〕。
 * - 只用雲端但還沒設定：〔設定雲端服務〕〔改用本機〕。
 * - 可以用，但這個組合建議的還沒下載：一行的建議，可以關掉（關掉後這個功能不再提醒）。
 *
 * [slots]：這一頁用得到的項目（只打字的地方只給翻譯模型）。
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
    val catalog by g.models.models.collectAsState()
    // 處理影片時不能換模型（和引擎晶片一樣）
    val videoRunning by VideoSubtitleBus.running.collectAsState()
    val pro = settings.proMode

    val parts = remember(useCase, slots, settings.pack, catalog) { PackPlan.parts(listOf(useCase), settings.pack, catalog, slots) }
    val local = remember(settings, states, useCase) { g.translator.localModel(useCase) }
    val state = setupState(
        parts, states, settings.engineMode, settings.cloudReady,
        hasLocal = local != null, hintOff = useCase.name in settings.setupHintsOff,
        // 只問語音辨識、文字辨識（沒有翻譯模型那一格）：缺了那個功能就不能用，一定要說
        required = ModelSlot.LLM !in slots,
    )
    val ids = parts.map { it.spec.id }
    // 要請人下載之前，先看線上的推薦有沒有換
    val blocked = state is SetupState.Blocked
    LaunchedEffect(blocked) { if (blocked) g.catalog.refreshAsync() }

    // 〔換別的模型〕打開引擎面板：只缺一樣時直接停在那一樣的清單
    var sheetLevel by remember { mutableStateOf<String?>(null) }
    val missing = (state as? SetupState.Blocked)?.parts.orEmpty()
    val changeLevel = missing.singleOrNull()
        ?.let { p -> slots.firstOrNull { Recommended.model(useCase, it) == p.spec.id }?.name }
        .orEmpty()

    if (state != null) {
        SetupCardView(
            state,
            pro,
            modifier,
            onDownload = { g.models.downloadAll(ids) },
            onCancel = { (state as? SetupState.Downloading)?.items?.forEach { g.models.cancel(it.part.spec.id) } },
            onChangeModel = if (pro && !videoRunning) ({ sheetLevel = changeLevel }) else null,
            onCloud = { nav.openEngine() },
            onUseLocal = { g.settings.update { it.copy(engineMode = EngineMode.LOCAL_FIRST) } },
            // 簡易模式沒有模型庫：換組合、補下載都在「下載內容」
            onManage = { if (pro) nav.openModels() else nav.openDownloads() },
            onDismissHint = { g.settings.update { it.copy(setupHintsOff = it.setupHintsOff + useCase.name) } },
        )
    }

    // 面板放在卡片外面：在面板裡換了模型、卡片跟著消失時，面板不會被一起收掉
    sheetLevel?.let { EngineSheet(useCase, slots, onDismiss = { sheetLevel = null }, initialLevel = it) }
}

/**
 * 準備卡的畫面（拿狀態就能畫）。[pro]：專業模式（顯示模型名稱和事實）。
 * [onChangeModel] 是 null 就不顯示〔換別的模型〕。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SetupCardView(
    state: SetupState,
    pro: Boolean,
    modifier: Modifier = Modifier,
    onDownload: () -> Unit = {},
    onCancel: () -> Unit = {},
    onChangeModel: (() -> Unit)? = null,
    onCloud: () -> Unit = {},
    onUseLocal: () -> Unit = {},
    onManage: () -> Unit = {},
    onDismissHint: () -> Unit = {},
) {
    when (state) {
        is SetupState.Downloading -> PrepCard(
            modifier,
            title = if (pro) "正在下載模型" else "正在下載" + state.items.map { it.part.spec.kind }.distinct().joinToString("、", transform = ::kindLabel),
            actions = { TextButton(onClick = onCancel) { Text("取消") } },
        ) {
            // 簡易模式一種一條進度（同一種有兩個模型時加在一起）；專業模式一個模型一條
            val rows: List<Triple<String, Long, Long>> = if (pro) {
                state.items.map { Triple(it.part.spec.shortName, it.downloaded, it.total) }
            } else {
                state.items.groupBy { it.part.spec.kind }.map { (kind, items) ->
                    Triple(kindLabel(kind), items.sumOf { it.downloaded }, items.sumOf { it.total })
                }
            }
            rows.forEach { (name, done, total) ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row {
                        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${ModelManager.formatBytes(done)} / ${ModelManager.formatBytes(total)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        is SetupState.Failed -> FailureCard(
            // 專業模式的那一句帶模型名稱，紀錄檔裡找得到這一次失敗的完整經過（見 downloadFailureKey）
            if (pro) downloadFailureKey(state.part.spec, state.message) else state.message,
            modifier,
            title = if (pro) "${state.part.spec.shortName} 下載失敗" else "${state.part.label}下載失敗",
            retryLabel = "再試一次",
            onRetry = onDownload,
        )

        SetupState.CloudNotSet -> PrepCard(
            modifier,
            title = "還不能翻譯",
            actions = {
                Button(onClick = onCloud) { Text("設定雲端服務") }
                TextButton(onClick = onUseLocal) { Text("改用本機") }
            },
        ) {
            Text("翻譯來源是「只用雲端」，但還沒設定雲端服務。", style = MaterialTheme.typography.bodyMedium)
        }

        is SetupState.Blocked -> {
            val needs = PackPlan.needs(state.parts.map { it.spec })
            PrepCard(
                modifier,
                title = if (pro) null else NeedText.missing(needs),
                actions = {
                    Button(onClick = onDownload) { Text("下載") }
                    if (pro && onChangeModel != null) OutlinedButton(onClick = onChangeModel) { Text("換別的模型") }
                    if (state.canUseCloud) TextButton(onClick = onCloud) { Text("改用雲端") }
                },
            ) {
                if (pro) {
                    state.parts.forEach { part ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(NeedText.title(part), style = MaterialTheme.typography.titleSmall)
                            Text(NeedText.paragraph(part.spec), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                } else {
                    Text("${NeedText.after(needs)}。", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        SetupState.NoModel -> PrepCard(
            modifier,
            title = "還不能翻譯",
            actions = { Button(onClick = onManage) { Text(if (pro) "管理模型" else "看下載內容") } },
        ) {
            Text("目前沒有可以用的翻譯模型。", style = MaterialTheme.typography.bodyMedium)
        }

        // 已經能用、只是還有更合適的：不擋路，縮成一行
        is SetupState.Suggest -> SetupHint(
            text = if (pro) NeedText.suggestNamed(state.parts) else NeedText.suggest(PackPlan.needs(state.parts.map { it.spec })),
            modifier = modifier,
            onDownload = onDownload,
            onDismiss = onDismissHint,
        )
    }
}

/**
 * 準備卡的底（規格 §7）：主色容器底、一句話、下面一排按鈕。不是錯誤，所以不用錯誤色。
 * 按鈕用會換行的排法：專業模式有三顆（下載、換別的模型、改用雲端），360dp 寬放不下時自己折到下一行。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PrepCard(
    modifier: Modifier,
    title: String?,
    actions: @Composable FlowRowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall)
            content()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        }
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
