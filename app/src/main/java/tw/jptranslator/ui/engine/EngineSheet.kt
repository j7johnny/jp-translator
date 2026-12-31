package tw.jptranslator.ui.engine

import tw.jptranslator.ui.components.display
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import tw.jptranslator.ui.components.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.models.Hardware
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.shortModelName
import tw.jptranslator.ui.common.EngineInfo
import tw.jptranslator.ui.common.EngineLoads
import tw.jptranslator.ui.common.EngineNotice
import tw.jptranslator.ui.common.EngineNotices
import tw.jptranslator.ui.common.EngineRow
import tw.jptranslator.ui.common.NoticeKind
import tw.jptranslator.ui.common.npuFallbackReason
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.FailureCard
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.RadioItem
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.SegmentedChoice
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.nav.LocalAppNav

/**
 * 引擎面板（專業模式才進得來）：點引擎晶片出現，只管「這個功能」用什麼翻。
 * 第一層是摘要（翻譯來源、每個模型一列：名稱、運算位置、載入花多久、佔多少記憶體、退回 CPU 的原因）；
 * 點任何一列，在同一個面板裡換成選擇清單。每個功能各自記住自己的選擇，預設都是「自動」。
 * [initialLevel]：一打開就停在哪一層（[ModelSlot] 的名稱；準備卡的〔換別的模型〕用）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EngineSheet(
    useCase: UseCase,
    slots: List<ModelSlot> = ModePlan.slots(useCase),
    onDismiss: () -> Unit,
    initialLevel: String = LEVEL_HOME,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        EngineSheetContent(useCase, slots, onDismiss, initialLevel)
    }
}

/** 面板裡現在顯示哪一層：摘要、翻譯來源，或某一項的模型清單（[ModelSlot] 的名稱）。 */
private const val LEVEL_HOME = ""
private const val LEVEL_MODE = "MODE"

@Composable
internal fun EngineSheetContent(
    useCase: UseCase,
    slots: List<ModelSlot> = ModePlan.slots(useCase),
    onDismiss: () -> Unit,
    initialLevel: String = LEVEL_HOME,
) {
    var level by rememberSaveable { mutableStateOf(initialLevel) }
    AnimatedContent(level, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "engine-sheet") { current ->
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            when (current) {
                LEVEL_HOME -> Home(useCase, slots, onDismiss) { level = it }
                LEVEL_MODE -> ModePicker(onBack = { level = LEVEL_HOME }, onDismiss)
                else -> {
                    val slot = ModelSlot.entries.firstOrNull { it.name == current } ?: ModelSlot.LLM
                    ModelPicker(useCase, slot, onBack = { level = LEVEL_HOME }, onDismiss)
                }
            }
        }
    }
}

private fun slotIcon(slot: ModelSlot): ImageVector = when (slot.kind) {
    ModelKind.LLM -> Icons.Outlined.Translate
    ModelKind.ASR -> Icons.Outlined.GraphicEq
    ModelKind.OCR -> Icons.Outlined.DocumentScanner
}

@Composable
private fun Home(useCase: UseCase, slots: List<ModelSlot>, onDismiss: () -> Unit, open: (String) -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val models by g.models.models.collectAsState()
    val loaded by g.llm.loaded.collectAsState()
    // 下面幾個只是為了在它們變的時候重新算每一列（載入完成、換了位置、NPU 失敗、辨識完一張）
    val placements by g.llm.placements.collectAsState()
    val npuError by g.llmBackend.npuError.collectAsState()
    val asrStatus by g.asr.status.collectAsState()
    val ocrTiming by g.ocr.lastTiming.collectAsState()
    val ocrError by g.ocr.paddleError.collectAsState()
    val state = rememberEngineState(useCase)

    val rows = slots.map { slot ->
        val choice = remember(settings, states, useCase, slot) { g.chooser.choose(useCase, slot) }
        EngineSlotUi(
            slot,
            remember(choice, loaded, placements, npuError, asrStatus, ocrTiming, ocrError, state.localReady) { choice.spec?.let { engineRow(it, useCase) } },
            when {
                choice.spec == null -> "下載"
                choice.pinned -> "指定"
                else -> "自動"
            },
        )
    }
    // 記憶體裡其他功能的翻譯模型（這個功能沒在用的）
    val mine = rows.mapNotNull { it.row?.name }.toSet()
    val others = remember(loaded, placements, models, mine) {
        loaded.filter { shortModelName(it) !in mine }.map { name -> loadedRow(name, placements[name].orEmpty(), models.firstOrNull { it.name == name }) }
    }
    val needsCloud = settings.engineMode != EngineMode.LOCAL_ONLY && !settings.cloudReady

    EngineHomeView(
        title = "${useCase.pageLabel}的翻譯引擎",
        notice = state.notice,
        now = state.now,
        sourceBody = when {
            settings.engineMode == EngineMode.LOCAL_ONLY -> "只用手機上的模型"
            needsCloud -> "還沒設定雲端服務"
            else -> "雲端：${settings.cloudLabel}"
        },
        sourceValue = settings.engineMode.label,
        slots = rows,
        others = others,
        onOpen = open,
        // 簡易模式沒有模型庫（正常進不來這裡；保險起見導到「下載內容」）
        onManage = { onDismiss(); if (settings.proMode) nav.openModels() else nav.openDownloads() },
    )
}

/** 引擎面板第一層的一列：[slot] 這一項現在用的模型（[row]，一個都沒有是 null）和右邊的字（自動／指定／下載）。 */
internal data class EngineSlotUi(val slot: ModelSlot, val row: EngineRow?, val badge: String)

/**
 * 引擎面板第一層的畫面（拿狀態就能畫）。
 * 每個模型一列：名稱・運算位置，下一行是「載入多久・佔多少記憶體」；退回 CPU 時再接一行原因。
 * 這個面板只有專業模式進得來，所以這些都直接寫，不另外看「顯示除錯資訊」。
 * [others]：記憶體裡其他功能的模型。
 */
@Composable
internal fun EngineHomeView(
    title: String,
    notice: EngineNotice?,
    now: Long,
    sourceBody: String,
    sourceValue: String,
    slots: List<EngineSlotUi>,
    others: List<EngineRow>,
    onOpen: (String) -> Unit = {},
    onManage: () -> Unit = {},
) {
    Text(title, Modifier.padding(horizontal = PagePadding + 8.dp), style = MaterialTheme.typography.titleLarge.display(title))
    HelpText(
        "每個功能各自記住自己的選擇。「自動」會照現在的組合，用已下載的模型裡最適合這個功能的。",
        Modifier.padding(horizontal = PagePadding + 8.dp).padding(top = 4.dp, bottom = 8.dp),
    )

    // 載入中、失敗：在這裡把原因寫完整（晶片上只有幾個字）
    notice?.let { n ->
        val tone = when (n.kind) {
            NoticeKind.LOADING -> Tone.INFO
            NoticeKind.DONE -> Tone.SUCCESS
            NoticeKind.ERROR -> Tone.ERROR
        }
        val heading = if (n.kind == NoticeKind.LOADING && n.since > 0) "${n.title}…${((now - n.since) / 1000).coerceAtLeast(0)} 秒" else n.title
        if (n.kind == NoticeKind.ERROR) {
            // 載入失敗的完整原因在紀錄檔（AppGraph 記的時候用的就是這一句）
            FailureCard(n.detail, Modifier.padding(horizontal = PagePadding).padding(bottom = 8.dp), title = heading)
        } else {
            Banner(n.detail, Modifier.padding(horizontal = PagePadding).padding(bottom = 8.dp), tone = tone, title = heading)
        }
    }

    SettingsItem(
        "翻譯來源",
        icon = Icons.AutoMirrored.Outlined.AltRoute,
        body = sourceBody,
        value = sourceValue,
        onClick = { onOpen(LEVEL_MODE) },
    )
    for (ui in slots) {
        val row = ui.row
        SettingsItem(
            ui.slot.label,
            icon = slotIcon(ui.slot),
            body = when {
                row == null -> "還沒有可以用的模型"
                else -> listOf(row.headline, row.detail { ModelManager.formatBytes(it) }).filter { it.isNotEmpty() }.joinToString("\n")
            },
            value = ui.badge,
            onClick = { onOpen(ui.slot.name) },
        )
        row?.fallback?.let { FallbackLine(it) }
    }
    if (others.isNotEmpty()) {
        SectionHeader("記憶體裡其他功能的模型", Modifier.padding(horizontal = 8.dp).padding(top = 12.dp, bottom = 4.dp))
        others.forEach { row ->
            SettingsItem(row.headline, body = row.detail { ModelManager.formatBytes(it) })
            row.fallback?.let { FallbackLine(it) }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onManage) { Text("各功能使用的模型") }
    }
}

/** 退回 CPU 的原因：接在那個模型的一列下面，和圖示後面的文字對齊。 */
@Composable
private fun FallbackLine(text: String) {
    Text(
        text,
        Modifier.padding(start = 56.dp, end = PagePadding + 8.dp, bottom = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

/**
 * [spec] 用在 [useCase] 時，引擎面板上那一列的內容（讀目前的引擎狀態）。
 * 佔多少記憶體：翻譯模型是模型檔的大小（整個檔案對映進記憶體）；語音模型載入後大約也是檔案大小。
 * 文字辨識看不出載入了沒，改寫最近一次辨識花多久。
 */
internal fun engineRow(spec: ModelSpec, useCase: UseCase): EngineRow {
    val g = App.graph
    val s = g.settings.current
    val where = EngineInfo.hardwareLabel(spec, useCase)
    return when (spec.kind) {
        ModelKind.LLM -> {
            val file = g.models.primaryFile(spec)
            // 照設定本來會用 NPU（NPU 加速開著、這種功能檢測有過、這個模型可以放 NPU）才談得上「退回」
            val pinned = s.pinnedDevice(useCase)
            val wantedNpu = g.llmBackend.npuBundled && s.npuAllowed(useCase) && ModelFacts.npuUnsupported(spec) == null &&
                (pinned?.wantsNpu ?: ModelFacts.npuTested(spec))
            val failed = g.llmBackend.npuFailed(file.path)
            EngineRow(
                spec.shortName, where,
                loaded = spec.name in g.llm.loaded.value,
                loadMs = EngineLoads.llmMs(spec.name),
                memBytes = file.length().takeIf { it > 0 } ?: spec.totalBytes,
                fallback = if (!wantedNpu) null else npuFallbackReason(
                    hung = g.llmBackend.npuHung,
                    error = if (failed) g.llmBackend.npuError.value ?: "原因沒有記下來" else null,
                    crashedLastTime = pinned == null && g.avoidNpu(spec),
                ),
            )
        }
        ModelKind.ASR -> if (spec.bundled) {
            EngineRow(spec.shortName, where, loaded = null, note = "不用載入")
        } else {
            val ms = EngineLoads.asrMs(spec.name)
            EngineRow(spec.shortName, where, loaded = ms != null, loadMs = ms, memBytes = spec.totalBytes)
        }
        ModelKind.OCR -> {
            val timing = g.ocr.lastTiming.value?.takeIf { it.engine.startsWith(spec.shortName) }
            EngineRow(
                spec.shortName, where,
                loaded = null,
                note = timing?.let { "最近一次辨識 ${EngineNotices.seconds(it.totalMs)}" },
                fallback = g.ocr.paddleError.value?.takeIf { !spec.bundled }?.let { "這次不能用，已經改用內建的辨識：$it" },
            )
        }
    }
}

/** 記憶體裡的翻譯模型 [name]（[spec] 找得到的話用它的短名稱和檔案大小）在 [devices] 上算。 */
internal fun loadedRow(name: String, devices: Set<LlmDevice>, spec: ModelSpec?): EngineRow {
    val g = App.graph
    val file = spec?.let { g.models.primaryFile(it) }
    return EngineRow(
        shortModelName(name),
        devices.map { if (it == LlmDevice.NPU) Hardware.NPU.label else Hardware.CPU.label }.distinct().sorted().joinToString("＋").ifEmpty { Hardware.CPU.label },
        loaded = true,
        loadMs = EngineLoads.llmMs(name),
        memBytes = file?.length()?.takeIf { it > 0 } ?: spec?.totalBytes,
        fallback = if (file != null && g.llmBackend.npuFailed(file.path)) {
            npuFallbackReason(g.llmBackend.npuHung, g.llmBackend.npuError.value ?: "原因沒有記下來", false)
        } else null,
    )
}

@Composable
private fun LevelHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "回上一層") }
        Text(title, style = MaterialTheme.typography.titleLarge.display(title))
    }
}

/** 翻譯來源：本機和雲端誰先用（所有功能共用）。 */
@Composable
private fun ModePicker(onBack: () -> Unit, onDismiss: () -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    LevelHeader("翻譯來源", onBack)
    HelpText("所有功能共用。", Modifier.padding(horizontal = PagePadding + 8.dp).padding(bottom = 4.dp))
    EngineMode.entries.forEach { mode ->
        RadioItem(mode.label, settings.engineMode == mode, { g.settings.update { it.copy(engineMode = mode) } }, body = mode.description)
    }
    if (settings.engineMode != EngineMode.LOCAL_ONLY && !settings.cloudReady) {
        Banner(
            if (settings.engineMode == EngineMode.LOCAL_FIRST) "還沒設定雲端服務；現在只會用手機上的模型。" else "還沒設定雲端服務（服務商與 API 金鑰）。",
            Modifier.padding(horizontal = PagePadding).padding(top = 8.dp),
            actionLabel = "設定雲端服務",
            onAction = { onDismiss(); nav.openEngine() },
        )
    } else if (settings.engineMode != EngineMode.LOCAL_ONLY) {
        SettingsItem("雲端服務", body = settings.cloudLabel, onClick = { onDismiss(); nav.openEngine() })
    }
}

/**
 * 一個項目（翻譯模型、某種語言的語音、文字辨識）的選擇清單：
 * 「自動」→ 已下載的 → 可以下載的（在這裡直接下載）→（翻譯模型）運算位置。
 */
@Composable
internal fun ModelPicker(useCase: UseCase, slot: ModelSlot, onBack: () -> Unit, onDismiss: () -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    @Suppress("UNUSED_VARIABLE")
    val placements by g.llm.placements.collectAsState()
    val choice = remember(settings, states, useCase, slot) { g.chooser.choose(useCase, slot) }
    val rec = remember(models, useCase, slot) { EngineInfo.recommended(useCase, slot) }
    // 照這個功能偏好的順序排
    val order = remember(useCase, slot) { ModePlan.preference(useCase, slot) }
    val candidates = remember(models, slot, order) {
        models
            .filter { !it.retired && (!it.delisted || g.models.isInstalled(it)) && it.kind == slot.kind && (slot.lang == null || slot.lang in it.languages) }
            .sortedBy { spec -> order.indexOf(spec.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }
    val installed = candidates.filter { states[it.id] == InstallState.Installed }
    val available = candidates.filter { states[it.id] != InstallState.Installed && !it.bundled && !it.custom }
    fun pin(id: String?) = g.settings.update { it.withPinned(useCase, slot, id) }
    val openDetail: (ModelSpec) -> Unit = { onDismiss(); nav.openModel(it.id) }

    LevelHeader("${useCase.pageLabel}・${slot.label}", onBack)

    val auto = choice.spec.takeIf { !choice.pinned }
    RadioItem(
        "自動選擇",
        !choice.pinned,
        { pin(null) },
        body = when {
            auto == null && choice.spec == null -> "下載模型後自動使用"
            auto == null -> "用已下載的模型裡最適合這個功能的"
            auto.id == rec?.id -> "目前用 ${auto.shortName}（建議）"
            else -> "目前用 ${auto.shortName}；建議的 ${rec?.shortName.orEmpty()} 還沒下載"
        },
    )

    if (installed.isNotEmpty()) {
        SectionHeader("已下載", Modifier.padding(horizontal = 8.dp).padding(top = 12.dp, bottom = 4.dp))
        installed.forEach { spec ->
            RadioItem(
                optionLabel(spec) + if (spec.id == rec?.id) "（建議）" else "",
                choice.pinned && choice.spec?.id == spec.id,
                { pin(spec.id) },
                body = pickerBody(spec, useCase, slot, rec),
                trailing = { IconButton(onClick = { openDetail(spec) }) { Icon(Icons.Outlined.Info, "${spec.shortName} 的詳情") } },
            )
        }
    }

    if (available.isNotEmpty()) {
        SectionHeader("可以下載", Modifier.padding(horizontal = 8.dp).padding(top = 12.dp, bottom = 4.dp))
        available.forEach { spec ->
            val st = states[spec.id] ?: InstallState.NotInstalled
            SettingsItem(
                optionLabel(spec) + if (spec.id == rec?.id) "（建議）" else "",
                body = listOf(
                    ModelManager.formatBytes(spec.totalBytes) + ModelFacts.tagline(spec).let { if (it.isEmpty()) "" else "・$it" },
                    (st as? InstallState.Failed)?.let { "下載失敗：${it.message}" }.orEmpty(),
                ).filter { it.isNotEmpty() }.joinToString("\n"),
                onClick = { openDetail(spec) },
                trailing = { DownloadButton(spec, st) },
            )
        }
    }

    if (slot.kind == ModelKind.LLM && g.llmBackend.npuBundled) {
        choice.spec?.let { DevicePicker(useCase, it) }
    }
}

private fun pickerBody(spec: ModelSpec, useCase: UseCase, slot: ModelSlot, rec: ModelSpec?): String {
    val lines = mutableListOf<String>()
    ModelFacts.tagline(spec).takeIf { it.isNotEmpty() }?.let(lines::add)
    if (rec != null && rec.id != spec.id) {
        val d = ModelFacts.diff(spec, EngineInfo.hardware(spec, useCase), rec, EngineInfo.hardware(rec, useCase))
        if (d.isNotEmpty()) lines += "和建議的比：$d"
    }
    if (lines.isEmpty()) lines += EngineInfo.runtimeAndHardware(spec, useCase)
    return lines.joinToString("\n")
}

/** 清單右邊的下載鈕：沒下載 →「下載」；下載中 → 進度＋取消；失敗 →「重試」。 */
@Composable
internal fun DownloadButton(spec: ModelSpec, state: InstallState) {
    val g = App.graph
    when (state) {
        is InstallState.Downloading -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(progress = { state.fraction }, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
            Spacer(Modifier.width(8.dp))
            Text("${(state.fraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { g.models.cancel(spec.id) }) { Text("取消") }
        }
        InstallState.Installed -> Unit
        is InstallState.Failed -> FilledTonalButton(onClick = { g.models.download(spec) }) { Text("重試") }
        InstallState.NotInstalled -> FilledTonalButton(onClick = { g.models.download(spec) }) { Text("下載") }
    }
}

/** 翻譯模型在哪裡算：照建議／NPU／CPU。 */
@Composable
private fun DevicePicker(useCase: UseCase, spec: ModelSpec) {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val pinned = settings.pinnedDevice(useCase)
    // 照建議時實際會用的（沒實測過的模型、語音也用 NPU 時是 CPU）
    val rec = if (g.llmDevice(useCase, spec, settings.withDevice(useCase, null)).wantsNpu) LlmDevice.NPU else LlmDevice.CPU
    val format = ModelFacts.npuUnsupported(spec)
    val whyCpu = when {
        rec != LlmDevice.CPU -> null
        format != null -> "這個檔案的壓縮格式（$format）NPU 不支援，只能用 CPU。"
        !ModelFacts.npuTested(spec) -> "這個模型還沒在 NPU 上實測過，建議用 CPU。"
        g.llmBackend.npuHung -> "NPU 這次沒有回應過，重新開啟 App 後會再試。"
        g.llmBackend.npuStale -> "NPU 的工作區已經關閉，重新開啟 App 後會再用。"
        g.avoidNpu(spec) -> "上次在 NPU 上翻譯時 App 被關閉，這次先用 CPU。"
        g.speechOnNpu(useCase, settings) -> "語音正在用 NPU，兩個一起用會互搶。"
        else -> null
    }
    fun speed(hw: Hardware) = ModelFacts.phoneSec(spec, hw)?.let { "一句約 $it 秒" }
    val current = pinned ?: rec
    val detail = if (current == LlmDevice.NPU) {
        listOfNotNull(speed(Hardware.NPU), "第一個字出來最快", "一次翻一句", "不能用時自動改用 CPU").joinToString("、")
    } else {
        listOfNotNull(speed(Hardware.CPU), "可以同時翻好幾句", "手機在忙時會變慢").joinToString("、")
    }

    SectionHeader("${spec.shortName} 的運算位置", Modifier.padding(horizontal = 8.dp).padding(top = 16.dp, bottom = 8.dp))
    Column(Modifier.padding(horizontal = PagePadding + 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SegmentedChoice(
            buildList<Pair<LlmDevice?, String>> {
                add(null to "照建議（${if (rec == LlmDevice.CPU) "CPU" else "NPU"}）")
                if (format == null) add(LlmDevice.NPU to "NPU")
                add(LlmDevice.CPU to "CPU")
            },
            pinned,
            { d -> g.settings.update { it.withDevice(useCase, d) } },
            Modifier.fillMaxWidth(),
        )
        HelpText(listOfNotNull(detail + "。", whyCpu.takeIf { pinned == null }).joinToString(""))
        g.llmBackend.npuError.collectAsState().value?.let {
            HelpText("NPU 最近一次的錯誤：$it", color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(4.dp))
    }
}
