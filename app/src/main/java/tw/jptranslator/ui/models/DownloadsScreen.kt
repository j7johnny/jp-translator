package tw.jptranslator.ui.models

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.CircularProgressIndicator
import tw.jptranslator.ui.components.FilledTonalButton
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.ModelPack
import tw.jptranslator.models.CatalogState
import tw.jptranslator.models.CatalogUpdater
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.PickUpdate
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.downloadFailureKey
import tw.jptranslator.models.kindLabel
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.FailureCard
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.rememberResumeTick
import tw.jptranslator.ui.engine.DownloadsUi
import tw.jptranslator.ui.engine.EngineSheet
import tw.jptranslator.ui.engine.Feature
import tw.jptranslator.ui.engine.FeatureStatus
import tw.jptranslator.ui.engine.FeatureUi
import tw.jptranslator.ui.engine.NeedText
import tw.jptranslator.ui.engine.PackChange
import tw.jptranslator.ui.engine.PackChoice
import tw.jptranslator.ui.engine.PackPlan
import tw.jptranslator.ui.engine.Part
import tw.jptranslator.ui.engine.downloadsUi
import tw.jptranslator.ui.engine.featureLine
import tw.jptranslator.ui.engine.icon
import tw.jptranslator.ui.engine.packChangeLines
import tw.jptranslator.ui.engine.pageLabel
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.extended

/**
 * 下載內容（「更多 → 下載內容」，設計規格 S8）：現在的組合、各功能準備好了沒（缺的在原地下載）、儲存空間。
 * 簡易模式整頁只說「缺哪一種、多大」，沒有模型名稱；專業模式每個功能列出實際用的模型和它的事實，
 * 多了換模型的入口和模型庫。
 * 換組合要先確認（[PackChangeDialog]）：要多下載多少、哪些可以刪；不會自動刪任何東西。
 */
@Composable
fun DownloadsScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    val settings by g.settings.state.collectAsState()
    val catalog by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    val online by g.catalog.state.collectAsState()
    val update by g.catalog.update.collectAsState()
    LaunchedEffect(Unit) { g.catalog.refreshAsync() }
    val checkCatalog = rememberCatalogCheck()
    val openCatalog = rememberOpenCatalogPage()
    // 回到這一頁時重新量一次剩餘空間（可能在別的 App 清過）
    val tick = rememberResumeTick()
    val free = remember(states, tick) { g.models.freeBytes() }
    val ui = remember(settings.pack, settings.modeModels, catalog, states, free) {
        downloadsUi(settings.pack, catalog, states, free, settings.modeModels)
    }
    val installed = remember(states) { states.filterValues { it == InstallState.Installed }.keys }

    var pendingPack by remember { mutableStateOf<ModelPack?>(null) }
    var confirmCleanUp by remember { mutableStateOf(false) }
    var sheetFor by remember { mutableStateOf<UseCase?>(null) }

    fun cancel(parts: List<Part>) = parts.forEach { if (states[it.spec.id] is InstallState.Downloading) g.models.cancel(it.spec.id) }

    DownloadsContent(
        ui,
        pro = settings.proMode,
        online = online,
        update = update,
        actions = DownloadsActions(
            onBack = nav.back,
            onPickPack = { if (it != settings.pack) pendingPack = it },
            onDownload = { f -> g.models.downloadAll(f.ids(settings.pack)) },
            onCancel = { f -> cancel(ui.features.first { it.feature == f }.parts) },
            onDownloadAll = { g.models.downloadAll(Feature.ids(Feature.entries, settings.pack)) },
            onDownloadModel = { g.models.download(it) },
            onCancelModel = { g.models.cancel(it.id) },
            onOpenModel = { nav.openModel(it.id) },
            onChangeModel = { sheetFor = it },
            onOpenPins = { nav.openModels() },
            onOpenLibrary = { nav.openModels(it) },
            onCleanUp = { confirmCleanUp = true },
            onCheckCatalog = checkCatalog,
            onOpenCatalog = openCatalog,
            onAcceptUpdate = { g.catalog.accept() },
            onSkipUpdate = { g.catalog.later() },
        ),
    )

    pendingPack?.let { to ->
        val change = remember(to, settings.pack, catalog, installed, settings.modeModels, settings.modeDevices) {
            PackPlan.change(settings.pack, to, catalog, installed, hasPins = settings.modeModels.isNotEmpty() || settings.modeDevices.isNotEmpty())
        }
        PackChangeDialog(
            change,
            pro = settings.proMode,
            freeBytes = free,
            onConfirm = {
                pendingPack = null
                // 改了組合，「建議的模型」會跟著變（SettingsStore.update 會告訴 Recommended）
                g.settings.update { s -> s.copy(pack = to).let { if (change.resetsPins) it.resetToRecommended() else it } }
                // 空間不夠就只換組合（視窗裡說過了），之後在各功能那一列自己按下載
                if (change.downloadBytes <= free) g.models.downloadAll(change.download.map { it.id })
                messenger.show("已換成「${to.label}」組合")
            },
            onDismiss = { pendingPack = null },
        )
    }

    if (confirmCleanUp) {
        CleanUpDialog(
            ui.removable,
            pro = settings.proMode,
            onConfirm = {
                confirmCleanUp = false
                val specs = ui.removable
                scope.launch {
                    specs.forEach { deleteModel(it) }
                    messenger.show("已刪除，釋放了 ${ModelManager.formatBytes(specs.sumOf { it.totalBytes })}")
                }
            },
            onDismiss = { confirmCleanUp = false },
        )
    }

    sheetFor?.let { u -> EngineSheet(u, onDismiss = { sheetFor = null }) }
}

/** 「下載內容」頁面上所有按得到的動作（截圖測試不用給，預設什麼都不做）。 */
internal class DownloadsActions(
    val onBack: () -> Unit = {},
    val onPickPack: (ModelPack) -> Unit = {},
    /** 下載這個功能還缺的全部。 */
    val onDownload: (Feature) -> Unit = {},
    val onCancel: (Feature) -> Unit = {},
    val onDownloadAll: () -> Unit = {},
    val onCheckCatalog: () -> Unit = {},
    val onOpenCatalog: () -> Unit = {},
    val onAcceptUpdate: () -> Unit = {},
    val onSkipUpdate: () -> Unit = {},
    // 以下只有專業模式用得到
    val onDownloadModel: (ModelSpec) -> Unit = {},
    val onCancelModel: (ModelSpec) -> Unit = {},
    val onOpenModel: (ModelSpec) -> Unit = {},
    val onChangeModel: (UseCase) -> Unit = {},
    val onOpenPins: () -> Unit = {},
    val onOpenLibrary: (ModelKind) -> Unit = {},
    val onCleanUp: () -> Unit = {},
)

/** 下載內容的畫面（拿狀態就能畫）。[pro]：專業模式。 */
@Composable
internal fun DownloadsContent(
    ui: DownloadsUi,
    pro: Boolean,
    online: CatalogState = CatalogState(),
    update: PickUpdate? = null,
    actions: DownloadsActions = DownloadsActions(),
) {
    SubPage("下載內容", onBack = actions.onBack) {
        if (update != null) PickUpdateBanner(update, pro, ui.freeBytes, actions.onAcceptUpdate, actions.onSkipUpdate)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader("組合", Modifier.padding(horizontal = 8.dp))
            PackChoice(ui.pack, ui.packBytes, actions.onPickPack, Modifier.padding(horizontal = PagePadding))
            HelpText(
                "大小是四個功能全部下載的合計，好幾個功能共用的只算一次。換組合前會先告訴你要多下載多少。",
                Modifier.padding(horizontal = PagePadding + 8.dp),
            )
        }
        CatalogGroup(online, actions.onCheckCatalog, actions.onOpenCatalog)

        // 兩個以上的功能還沒準備好時，給一顆一次下載全部的。放在各功能上面：不用捲到底就看得到
        if (ui.waiting > 1 && !ui.downloading && ui.missingBytes > 0) {
            Button(onClick = actions.onDownloadAll, Modifier.fillMaxWidth().padding(horizontal = PagePadding)) {
                Text("全部下載（${ModelManager.formatBytes(ui.missingBytes)}）")
            }
        }

        if (pro) {
            ui.features.forEach { f -> ProFeatureGroup(f, actions) }
        } else {
            SettingsGroup("各功能") {
                // 同一樣東西下載失敗，會讓好幾個功能一起失敗：原因只在第一個寫一次，其他的只給〔再試一次〕
                val told = mutableSetOf<String>()
                ui.features.forEach { f ->
                    val message = (f.status as? FeatureStatus.Failed)?.message
                    SimpleFeatureRow(f, actions, showFailure = message == null || told.add(message))
                }
            }
        }

        if (pro) {
            SettingsGroup("模型", footer = "模型庫是所有可以下載的模型：下載、刪除、看每個模型的說明都在那裡。") {
                SettingsItem(
                    "各功能使用的模型",
                    icon = Icons.Outlined.Tune,
                    body = "每個功能可以各自指定模型和運算位置",
                    onClick = actions.onOpenPins,
                )
                listOf(
                    ModelKind.LLM to Icons.Outlined.Translate,
                    ModelKind.ASR to Icons.Outlined.GraphicEq,
                    ModelKind.OCR to Icons.Outlined.DocumentScanner,
                ).forEach { (kind, icon) ->
                    val count = ui.library[kind] ?: 0
                    SettingsItem(
                        "模型庫：${kindLabel(kind)}",
                        icon = icon,
                        value = if (count > 0) "已下載 $count 個" else "尚未下載",
                        onClick = { actions.onOpenLibrary(kind) },
                    )
                }
            }
        }

        SettingsGroup("儲存空間", footer = "下載的內容存在手機裡，用的時候不需要網路。解除安裝 App 時會一起刪除。") {
            SettingsItem(
                "已下載 ${ModelManager.formatBytes(ui.usedBytes)}",
                icon = Icons.Outlined.SdStorage,
                body = "手機還有 ${ModelManager.formatBytes(ui.freeBytes)}",
            )
            if (ui.removable.isNotEmpty()) {
                SettingsItem(
                    "刪除用不到的（${ModelManager.formatBytes(ui.removable.sumOf { it.totalBytes })}）",
                    icon = Icons.Outlined.DeleteOutline,
                    body = "目前的組合用不到：" + removableNames(ui.removable, pro),
                    onClick = actions.onCleanUp,
                )
            }
        }
    }
}

/**
 * 線上的推薦清單：是哪一天的、什麼時候檢查過，一顆「更新清單」馬上再讀一次，結果跳訊息說明；也可以打開網頁看整份清單。
 * 「下載內容」和模型庫都有。
 */
@Composable
internal fun CatalogGroup(state: CatalogState, onCheck: () -> Unit, onOpenList: () -> Unit) {
    SettingsGroup("推薦的模型清單", footer = "推薦哪些模型、去哪裡下載會隨時更新，不用等 App 更新。平常打開這一頁就會自動檢查。") {
        Column(Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text(if (state.updated.isEmpty()) "App 內建的清單" else "${state.updated} 的清單", style = MaterialTheme.typography.bodyLarge)
                HelpText(catalogText(state), color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = onCheck, enabled = !state.checking) {
                    if (state.checking) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.checking) "檢查中…" else "更新清單")
                }
                TextButton(onClick = onOpenList) { Text("在網頁上看清單") }
            }
        }
    }
}

internal fun catalogText(state: CatalogState, zone: ZoneId = ZoneId.systemDefault()): String {
    val last = if (state.checkedAt > 0) "上次檢查：" + CHECKED.format(Instant.ofEpochMilli(state.checkedAt).atZone(zone)) else "還沒有檢查過"
    return when {
        state.error != null -> "${state.error}，先用這一份" + if (state.checkedAt > 0) "。$last" else ""
        state.needsApp > 0 -> "$last。另外有 ${state.needsApp} 個模型要更新 App 才能用"
        else -> last
    }
}

private val CHECKED = DateTimeFormatter.ofPattern("M/d HH:mm")

/** 按了「更新清單」：馬上讀一次，用訊息說結果。「下載內容」和模型庫共用。 */
@Composable
internal fun rememberCatalogCheck(): () -> Unit {
    val g = App.graph
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            val before = g.catalog.remote?.revision
            g.catalog.refresh(0)
            val now = g.catalog.state.value
            messenger.show(
                when {
                    now.error != null -> "${now.error}，請晚一點再試"
                    g.catalog.remote?.revision == before -> "已經是最新的清單"
                    else -> "清單更新好了（${now.updated}）"
                },
            )
        }
    }
}

/** 打開網頁看整份清單。 */
@Composable
internal fun rememberOpenCatalogPage(): () -> Unit {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    return {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(CatalogUpdater.PAGE_URL))) }
            .onFailure { messenger.show("找不到可以開網頁的 App") }
    }
}

/** 推薦換了：換成什麼、要下載多少。不按就繼續用現在的。簡易模式不寫模型名稱。 */
@Composable
internal fun PickUpdateBanner(update: PickUpdate, pro: Boolean, freeBytes: Long, onAccept: () -> Unit, onSkip: () -> Unit) {
    val fits = PackPlan.fits(update.bytes, freeBytes)
    val size = ModelManager.formatBytes(update.bytes)
    val lines = update.changes.map { c ->
        val uses = c.useCases.map { it.pageLabel }.distinct().joinToString("、")
        if (pro) "${c.from.shortName} → ${c.to.shortName}（$uses）" else "${kindLabel(c.to.kind)}（$uses）"
    }
    Banner(
        // 清單上的說明會寫模型名稱，只給專業模式看
        (listOfNotNull(update.note.takeIf { pro && it.isNotBlank() }) + lines.distinct() +
            if (fits) "不更新也可以繼續用現在的。更新後舊的不會自動刪除。" else "手機空間不夠，要先清出 $size。").joinToString("\n"),
        Modifier.padding(horizontal = PagePadding),
        title = "有更好的推薦（$size）",
        icon = Icons.Outlined.NewReleases,
        actionLabel = if (fits) "更新" else null,
        onAction = if (fits) onAccept else null,
        secondaryLabel = "先不要",
        onSecondary = onSkip,
    )
}

/** 用不到的東西怎麼稱呼：簡易模式說種類，專業模式說模型名稱。 */
private fun removableNames(specs: List<ModelSpec>, pro: Boolean): String =
    if (pro) specs.joinToString("、") { it.shortName } else PackPlan.needs(specs).joinToString("、") { kindLabel(it.kind) }

// ── 簡易模式：一個功能一列 ───────────────────────────────────

/** 一個功能：已就緒，或還缺哪一種、多大＋〔下載〕；下載中在這一列顯示進度；失敗寫原因＋〔再試一次〕。沒有模型名稱。 */
@Composable
private fun SimpleFeatureRow(ui: FeatureUi, actions: DownloadsActions, showFailure: Boolean = true) {
    val f = ui.feature
    val status = ui.status
    SettingsItem(
        f.label,
        icon = f.icon,
        body = featureLine(f, status),
        trailing = when (status) {
            FeatureStatus.Ready -> ({ Icon(Icons.Outlined.CheckCircle, null, tint = MaterialTheme.extended.success) })
            is FeatureStatus.Missing -> ({ FilledTonalButton(onClick = { actions.onDownload(f) }) { Text("下載") } })
            is FeatureStatus.Downloading -> ({ TextButton(onClick = { actions.onCancel(f) }) { Text("取消") } })
            is FeatureStatus.Failed ->
                if (showFailure) null else ({ TextButton(onClick = { actions.onDownload(f) }) { Text("再試一次") } })
        },
    )
    when (status) {
        is FeatureStatus.Downloading -> Column(
            Modifier.padding(start = 56.dp, end = PagePadding, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LinearProgressIndicator(progress = { status.fraction }, modifier = Modifier.fillMaxWidth())
            HelpText("${ModelManager.formatBytes(status.downloaded)} / ${ModelManager.formatBytes(status.total)}")
        }
        is FeatureStatus.Failed -> if (showFailure) FailureCard(
            status.message,
            Modifier.padding(start = PagePadding, end = PagePadding, bottom = 12.dp),
            retryLabel = "再試一次",
            onRetry = { actions.onDownload(f) },
        )
        else -> Unit
    }
}

// ── 專業模式：一個功能一組，列出實際用的每個模型 ─────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProFeatureGroup(ui: FeatureUi, actions: DownloadsActions) {
    SettingsGroup(ui.feature.label) {
        ui.parts.forEachIndexed { i, part ->
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = PagePadding), color = MaterialTheme.colorScheme.outlineVariant)
            ProModelRow(part, ui.modelStates[part.spec.id] ?: InstallState.NotInstalled, actions)
        }
        // 另外指定了別的模型的功能：上面列的是這個組合建議的，實際用的寫在這裡
        ui.pins.forEach { HelpText(it, Modifier.padding(horizontal = PagePadding).padding(top = 8.dp)) }
        FlowRow(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val cases = ui.feature.useCases
            cases.forEach { u ->
                TextButton(onClick = { actions.onChangeModel(u) }) {
                    Text(if (cases.size == 1) "換別的模型" else "換${u.pageLabel}的模型")
                }
            }
        }
    }
}

/**
 * 一個模型：種類、名稱、「出品者・大小・速度」、特點和限制；右邊是狀態（已下載／下載／進度）。
 * 點文字的部分看這個模型的完整說明。
 */
@Composable
private fun ProModelRow(part: Part, state: InstallState, actions: DownloadsActions) {
    val spec = part.spec
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.padding(start = PagePadding, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "看 ${spec.shortName} 的說明") { actions.onOpenModel(spec) },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(part.label, style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                Text(spec.shortName, style = MaterialTheme.typography.titleSmall)
                Text(NeedText.facts(spec), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                NeedText.traits(spec).takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                spec.bundled || state == InstallState.Installed -> Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CheckCircle, null, Modifier.size(18.dp), tint = MaterialTheme.extended.success)
                    Text(
                        if (spec.bundled) "內建" else "已下載",
                        Modifier.padding(start = 4.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.extended.success,
                    )
                }
                state is InstallState.Downloading -> TextButton(onClick = { actions.onCancelModel(spec) }) { Text("取消") }
                state is InstallState.Failed -> Unit
                else -> FilledTonalButton(onClick = { actions.onDownloadModel(spec) }, Modifier.padding(end = 8.dp)) { Text("下載") }
            }
        }
        when (state) {
            is InstallState.Downloading -> Column(Modifier.padding(horizontal = PagePadding), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                HelpText(
                    "${ModelManager.formatBytes(state.downloaded)} / ${ModelManager.formatBytes(state.total)}・${(state.fraction * 100).toInt()}%" +
                        if (state.waiting) "・連線中斷，會自動接著下載" else "",
                )
            }
            // 這一句帶模型名稱，紀錄檔裡找得到這一次失敗的完整經過（哪個檔案、伺服器回什麼、斷在哪裡）
            is InstallState.Failed -> FailureCard(
                downloadFailureKey(spec, state.message),
                Modifier.padding(horizontal = PagePadding),
                title = "下載失敗",
                retryLabel = "再試一次",
                onRetry = { actions.onDownloadModel(spec) },
            )
            else -> Unit
        }
    }
}

// ── 確認視窗 ─────────────────────────────────────────────────

/**
 * 換組合之前的確認：要多下載多少、哪些可以刪（不會自動刪）、專業模式裡指定過的會改回自動。
 * [freeBytes]：手機剩下的空間，不夠時多一句提醒。
 */
@Composable
internal fun PackChangeDialog(
    change: PackChange,
    pro: Boolean,
    freeBytes: Long,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val short = change.downloadBytes > freeBytes
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("換成「${change.to.label}」組合？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(change.to.blurb, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                packChangeLines(change, pro).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (short) {
                    Text(
                        "手機只剩 ${ModelManager.formatBytes(freeBytes)}，不夠下載。可以先換，清出空間後再到這一頁下載。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    when {
                        change.download.isEmpty() -> "換組合"
                        short -> "只換組合，先不下載"
                        else -> "換組合並下載（${ModelManager.formatBytes(change.downloadBytes)}）"
                    },
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 刪除目前的組合用不到的東西之前的確認。 */
@Composable
internal fun CleanUpDialog(specs: List<ModelSpec>, pro: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val total = ModelManager.formatBytes(specs.sumOf { it.totalBytes })
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("刪除用不到的內容？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("目前的組合用不到這些，刪掉可以釋放 $total。之後換回原本的組合要重新下載。", style = MaterialTheme.typography.bodyMedium)
                if (pro) {
                    specs.forEach { Text("・${it.shortName}（${ModelManager.formatBytes(it.totalBytes)}）", style = MaterialTheme.typography.bodyMedium) }
                } else {
                    PackPlan.needs(specs).forEach { Text("・${kindLabel(it.kind)}（${ModelManager.formatBytes(it.bytes)}）", style = MaterialTheme.typography.bodyMedium) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("刪除（$total）", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
