package tw.jptranslator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.NpuCheckState
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.npu.NpuCheckReport
import tw.jptranslator.engine.npu.NpuItem
import tw.jptranslator.engine.npu.NpuItemResult
import tw.jptranslator.engine.npu.NpuItemStatus
import tw.jptranslator.engine.npu.NpuJudge
import tw.jptranslator.engine.npu.NpuProgress
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.components.showsDebug
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.extended
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * 設定 → NPU 加速（設計規格 S10）。
 * NPU 預設關；在這一頁跑過檢測、通過了，使用者才能自己把開關打開。
 * 畫面只看 [NpuPageState]（不碰 App.graph），所以每一種狀態都可以直接拿假資料畫出來檢查。
 */

/** 這一頁要畫的所有東西。 */
internal data class NpuPageState(
    /** 檢測的結論（`settings.npuCheck`）。 */
    val check: NpuCheckState = NpuCheckState.NONE,
    /** 開關（`settings.npuEnabled`）。 */
    val enabled: Boolean = false,
    val visionOk: Boolean = true,
    val speechOk: Boolean = true,
    /** 上次檢測的結果；沒做過是 null。 */
    val report: NpuCheckReport? = null,
    /** 檢測進行中的進度；沒有在跑是 null。 */
    val progress: NpuProgress? = null,
    /** 現在不能開始檢測的原因（每個一句話）。 */
    val blockers: List<String> = emptyList(),
    /** 這次檢測會略過的項目和原因。 */
    val willSkip: Map<NpuItem, String> = emptyMap(),
    /** 這支手機有可能支援（這個版本有 NPU 的執行環境，而且是 Snapdragon）。 */
    val maybeSupported: Boolean = true,
    /** 專業模式：多了每個功能各自選、文字辨識也用 NPU。 */
    val pro: Boolean = false,
    /** 顯示找問題用的資訊：結果下面多「詳細」。 */
    val debug: Boolean = false,
    /** 「詳細」一開始是不是展開的。 */
    val detailOpen: Boolean = false,
    /** NPU 最近一次載入失敗的原因（已經自動改用 CPU）；沒有是 null。 */
    val npuError: String? = null,
    /** 上次 App 是在用 NPU 時被關閉的，這次先用 CPU。 */
    val crashedLastTime: Boolean = false,
    /** 專業模式：每個功能指定的運算位置（沒指定就是照建議）。 */
    val devices: Map<UseCase, LlmDevice> = emptyMap(),
    /** 專業模式：這支手機可以把文字辨識也放到 NPU（有那個選項）。 */
    val ocrNpuAvailable: Boolean = false,
    val ocrNpu: Boolean = false,
) {
    val running: Boolean get() = progress != null
}

/** 這一頁上的操作。 */
internal class NpuPageActions(
    val onToggle: (Boolean) -> Unit = {},
    val onStart: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onCopy: (NpuCheckReport) -> Unit = {},
    val onDevice: (UseCase, LlmDevice?) -> Unit = { _, _ -> },
    val onOcrNpu: (Boolean) -> Unit = {},
)

@Composable
fun NpuScreen() {
    val nav = LocalAppNav.current
    val g = App.graph
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)

    val s by g.settings.state.collectAsState()
    val progress by g.npuCheck.progress.collectAsState()
    val npuError by g.llmBackend.npuError.collectAsState()
    val video by VideoSubtitleBus.running.collectAsState()
    val screen by ScreenTranslateBus.running.collectAsState()
    val subtitles by SubtitleBus.running.collectAsState()

    // 能不能開始：電量、有沒有下載模型會自己變，停在這一頁時每幾秒重看一次
    val ready by produceState(emptyList<String>() to emptyMap<NpuItem, String>(), progress == null, video, screen, subtitles) {
        while (true) {
            value = withContext(Dispatchers.Default) { g.npuCheck.blockers().map { it.text } to g.npuCheck.willSkip() }
            delay(READY_REFRESH_MS)
        }
    }

    // 檢測要兩三分鐘：螢幕關掉之後系統會讓 App 變慢，量到的時間就不準了
    val view = LocalView.current
    DisposableEffect(progress != null) {
        if (progress != null) view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    /** 文字辨識要不要放 NPU 變了：把載入好的放掉，下次辨識時照新的設定重新準備。 */
    fun reloadOcr() {
        g.ocr.npu?.retry()
        scope.launch { g.ocr.release() }
    }

    val state = NpuPageState(
        check = s.npuCheck,
        enabled = s.npuEnabled,
        visionOk = s.npuVisionOk,
        speechOk = s.npuSpeechOk,
        report = NpuCheckReport.decode(s.npuCheckReport),
        progress = progress,
        blockers = ready.first,
        willSkip = ready.second,
        maybeSupported = g.npuMaybe,
        pro = isProMode(),
        debug = showsDebug(),
        npuError = npuError,
        crashedLastTime = g.npuCrashedLastTime,
        devices = UseCase.entries.mapNotNull { u -> s.pinnedDevice(u)?.let { u to it } }.toMap(),
        ocrNpuAvailable = g.ocr.npu != null,
        ocrNpu = s.ocrNpu,
    )
    val actions = NpuPageActions(
        onToggle = { on ->
            // 沒通過檢測的打不開（開關本身也是鎖住的，這裡再擋一次）
            if (!on || s.npuCheck.usable) {
                g.settings.update { it.copy(npuEnabled = on && it.npuCheck.usable) }
                if (s.ocrNpu) reloadOcr()
            }
        },
        onStart = { g.npuCheck.start().firstOrNull()?.let { messenger.show(it.text) } },
        onCancel = { g.npuCheck.cancel() },
        onCopy = { report ->
            copyToClipboard(context, "NPU 檢測", report.text(appName))
            messenger.show("已複製檢測結果")
        },
        onDevice = { useCase, device -> g.settings.update { it.withDevice(useCase, device) } },
        onOcrNpu = { on ->
            g.settings.update { it.copy(ocrNpu = on) }
            reloadOcr()
        },
    )
    NpuPage(state, actions, onBack = nav.back)
}

/** 整頁（含標題列）。 */
@Composable
internal fun NpuPage(state: NpuPageState, actions: NpuPageActions = NpuPageActions(), onBack: () -> Unit = {}) {
    SubPage("NPU 加速", onBack = onBack) { NpuContent(state, actions) }
}

/** 標題列下面的內容：照 [state] 畫，不讀任何全域的東西。 */
@Composable
internal fun ColumnScope.NpuContent(state: NpuPageState, actions: NpuPageActions = NpuPageActions()) {
    // 第一次看到「NPU」的人先知道它是什麼（設計規格 §8 的句子）
    Text(
        "NPU 是手機裡專門跑 AI 的晶片。能用的話翻譯比較快、比較不燙；但不是每支手機都相容，所以預設不開。",
        Modifier.padding(horizontal = PagePadding),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    Protections(state)

    SettingsGroup {
        SwitchItem(
            "使用 NPU 加速",
            checked = state.enabled && state.check.usable,
            onCheckedChange = actions.onToggle,
            body = switchBody(state),
            icon = if (state.check.usable) Icons.Outlined.Memory else Icons.Outlined.Lock,
            enabled = state.check.usable && !state.running,
        )
    }

    val progress = state.progress
    when {
        progress != null -> Running(progress, actions.onCancel)
        // 不是 Snapdragon、或這個版本沒有 NPU 的執行環境：不用檢測就知道不行，直接說（設定清單上那一行也是這樣寫）
        state.check == NpuCheckState.NONE && !state.maybeSupported -> Banner(
            "NPU 加速只支援 Snapdragon 的晶片，而且要用有包含 NPU 執行環境的版本。翻譯照常用 CPU，功能都一樣。",
            Modifier.padding(horizontal = PagePadding),
            title = "這支手機不支援 NPU 加速",
        )
        else -> {
            if (state.check != NpuCheckState.NONE) Result(state, actions)
            if (state.check == NpuCheckState.NONE) WhatItDoes()
            StartArea(state, actions.onStart)
        }
    }

    if (state.pro && state.enabled && state.check.usable && !state.running) PerFeature(state, actions)

    SettingsGroup("開啟之後") {
        Note("翻譯用 NPU；文字辨識和語音辨識留在 CPU。這就是檢測實際驗過的搭配。")
        Note("NPU 載入失敗時，會自動改用 CPU。")
        Note("上次如果是在用 NPU 時 App 被關閉，下次打開先用 CPU。")
        Note("發生這些情況時，會寫在這一頁的最上面。")
    }

    HelpText(
        "還不知道的事：NPU 版的翻譯只在 Snapdragon 8 Elite（ROG Phone 9）上實際跑過。其他手機能不能用，要在你的手機上檢測過才知道。",
        Modifier.padding(horizontal = PagePadding + 8.dp),
    )
}

/** 開關下面那一行：現在是什麼狀態、為什麼打不開。 */
private fun switchBody(state: NpuPageState): String = when {
    state.running -> "檢測中，結束之後才能切換"
    state.check == NpuCheckState.NONE && !state.maybeSupported -> "這支手機不支援，打不開"
    state.check == NpuCheckState.NONE -> "要先通過檢測才能打開"
    state.check == NpuCheckState.UNSUPPORTED -> "這支手機不支援，打不開"
    state.check == NpuCheckState.FAILED -> "檢測沒有通過，打不開"
    state.check == NpuCheckState.INTERRUPTED -> "上次檢測中斷了，重新檢測通過才能打開"
    state.enabled -> "已開啟・" + NpuJudge.usage(state.visionOk, state.speechOk)
    state.check == NpuCheckState.SLOWER -> "已通過檢測，可以打開；不過這支手機用 CPU 就夠快"
    state.check == NpuCheckState.PARTIAL -> "可以打開・" + NpuJudge.usage(state.visionOk, state.speechOk)
    else -> "已通過檢測，可以打開"
}

/** 「開啟之後」的保護真的發生時，寫在最上面。 */
@Composable
private fun Protections(state: NpuPageState) {
    if (state.crashedLastTime) {
        Banner(
            "為了避免一打開又被關閉，這次先用 CPU 翻譯。重新開啟 App 之後會再試 NPU；一直發生的話，建議把 NPU 加速關掉。",
            Modifier.padding(horizontal = PagePadding),
            tone = Tone.WARNING,
            title = "上次 App 是在使用 NPU 時被關閉的",
        )
    }
    if (state.npuError != null && state.enabled) {
        Banner(
            "已經自動改用 CPU，翻譯照常能用。重新開啟 App 之後會再試 NPU。",
            Modifier.padding(horizontal = PagePadding),
            tone = Tone.WARNING,
            title = "NPU 載入失敗",
            content = if (state.debug) {
                { Mono(state.npuError) }
            } else {
                null
            },
        )
    }
}

// ── 檢測之前 ─────────────────────────────────────────────────

@Composable
private fun WhatItDoes() {
    SettingsGroup("檢測會做什麼（約 3 分鐘）") {
        Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NpuItem.entries.forEach { item ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${item.number}", style = MaterialTheme.typography.bodyMedium.tabular, color = MaterialTheme.colorScheme.primary)
                    Text(item.does, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                }
            }
            HelpText("每一項都檢查譯文正不正常，並和全部用 CPU 比速度。過程中手機會變熱，其他翻譯會暫停。")
        }
    }
}

/** 〔開始檢測〕和它旁邊的說明：現在不能開始的原因、這次會略過哪一項。 */
@Composable
private fun StartArea(state: NpuPageState, onStart: () -> Unit) {
    // 晶片本身不支援：再測幾次都一樣，不給按鈕。（驅動啟動不了的那一種可以再試：系統更新之後可能就好了）
    if (state.check == NpuCheckState.UNSUPPORTED && !state.maybeSupported) return
    val again = state.check != NpuCheckState.NONE
    Column(
        Modifier.fillMaxWidth().padding(horizontal = PagePadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val ready = state.blockers.isEmpty()
        // 已經通過的人再測一次不是主要的事：用外框按鈕
        if (again && state.check.usable) {
            OutlinedButton(onClick = onStart, Modifier.heightIn(min = 48.dp), enabled = ready) { StartLabel(again) }
        } else {
            Button(onClick = onStart, Modifier.heightIn(min = 48.dp), enabled = ready) { StartLabel(again) }
        }
        if (!ready) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("現在還不能檢測：", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                state.blockers.forEach { Text("・$it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            }
        } else if (again) {
            HelpText("約 3 分鐘，過程中手機會變熱，其他翻譯會暫停。")
        }
        state.willSkip.forEach { (item, why) ->
            HelpText("「${item.title}」這一項會略過：$why。略過的話，${item.features}就不會用 NPU；下載之後可以再檢測一次。", Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun StartLabel(again: Boolean) {
    Icon(if (again) Icons.Outlined.Refresh else Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
    Box(Modifier.width(8.dp))
    Text(if (again) "再檢測一次" else "開始檢測")
}

// ── 檢測中 ──────────────────────────────────────────────────

@Composable
private fun Running(progress: NpuProgress, onCancel: () -> Unit) {
    val done = progress.items.count { it.status != NpuItemStatus.WAITING && it.status != NpuItemStatus.RUNNING }
    val current = progress.items.firstOrNull { it.status == NpuItemStatus.RUNNING }
    SettingsGroup("檢測中") {
        Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                listOfNotNull(current?.let { "第 ${it.item.number}／${NpuItem.entries.size} 項" }, progress.step.takeIf { it.isNotBlank() })
                    .joinToString("・").ifBlank { "準備中" },
                style = MaterialTheme.typography.bodyMedium.tabular,
            )
            LinearProgressIndicator(
                progress = { ((done + if (current != null) 0.5f else 0f) / NpuItem.entries.size).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        progress.items.forEach { ItemRow(it, compare = false) }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = PagePadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        OutlinedButton(onClick = onCancel, Modifier.heightIn(min = 48.dp)) {
            Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
            Box(Modifier.width(8.dp))
            Text("取消檢測")
        }
        HelpText("檢測期間其他翻譯會暫停，手機會變熱。請讓這一頁留在畫面上；取消的話，設定會維持原樣。")
    }
}

// ── 結果 ────────────────────────────────────────────────────

@Composable
private fun Result(state: NpuPageState, actions: NpuPageActions) {
    val report = state.report
    val items = report?.items.orEmpty()
    val reason = items.firstOrNull { it.status == NpuItemStatus.FAILED }?.note.orEmpty().trimEnd('。')
    val (tone, title, text) = when (state.check) {
        NpuCheckState.PASSED -> Triple(Tone.SUCCESS, "這支手機可以用 NPU，而且比較快", "譯文都正常。要不要打開由你決定，上面的開關現在可以按了。")
        NpuCheckState.SLOWER -> Triple(Tone.INFO, "可以用 NPU，但沒有比較快", "這支手機用 CPU 就夠快。譯文都正常，想開還是可以開，只是不會更快。")
        NpuCheckState.PARTIAL -> Triple(
            Tone.WARNING,
            "只有一部分通過：${NpuJudge.partialSummary(items)}",
            "可以打開。打開之後，" + NpuJudge.usage(state.visionOk, state.speechOk),
        )
        NpuCheckState.UNSUPPORTED -> Triple(
            Tone.INFO,
            "這支手機不支援 NPU 加速",
            reason.ifBlank { "這支手機的晶片不在支援範圍" } + "。翻譯照常用 CPU，功能都一樣。",
        )
        NpuCheckState.FAILED -> Triple(
            Tone.ERROR,
            "檢測沒有通過",
            reason.ifBlank { "NPU 上的翻譯沒有通過檢查" } + "。NPU 加速維持關閉，翻譯照常用 CPU；可以再檢測一次。",
        )
        NpuCheckState.INTERRUPTED -> Triple(
            Tone.WARNING,
            "上次檢測到一半，App 被關掉了",
            "當時正在做：${NpuItem.where(report?.interruptedAt ?: 0)}。NPU 加速維持關閉，可以再檢測一次；每次都停在同一個地方的話，這支手機可能不適合用 NPU。",
        )
        NpuCheckState.NONE -> return
    }
    Banner(text, Modifier.padding(horizontal = PagePadding), tone = tone, title = title)

    if (items.isNotEmpty()) {
        val date = report?.at?.takeIf { it > 0 }?.let { "${SimpleDateFormat("M/d HH:mm", Locale.US).format(Date(it))} 檢測" }
        SettingsGroup("各項結果", footer = date) {
            items.forEachIndexed { i, r ->
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = PagePadding), color = MaterialTheme.colorScheme.outlineVariant)
                ItemRow(r, compare = true)
            }
            if (state.debug && report != null) Detail(report, state.detailOpen, actions.onCopy)
        }
    }
}

/** 一個項目：記號、名稱、狀態；沒過或略過時寫原因；兩邊都量到時畫兩條長條。 */
@Composable
private fun ItemRow(result: NpuItemResult, compare: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val statusColor = when (result.status) {
        NpuItemStatus.PASSED -> MaterialTheme.extended.success
        NpuItemStatus.FAILED -> scheme.error
        NpuItemStatus.RUNNING -> scheme.primary
        else -> scheme.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                when (result.status) {
                    NpuItemStatus.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    NpuItemStatus.PASSED -> Icon(Icons.Outlined.CheckCircle, null, tint = statusColor)
                    NpuItemStatus.FAILED -> Icon(Icons.Outlined.ErrorOutline, null, tint = statusColor)
                    NpuItemStatus.SKIPPED -> Icon(Icons.Outlined.RemoveCircleOutline, null, tint = statusColor)
                    NpuItemStatus.WAITING -> Icon(Icons.Outlined.Schedule, null, tint = statusColor)
                }
            }
            Text("${result.item.number}. ${result.item.heading}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            // 顏色之外一定有字：看不出紅綠的人也分得出來
            Text(result.status.label, style = MaterialTheme.typography.labelLarge, color = statusColor)
        }
        if (result.note.isNotBlank()) {
            Text(
                if (result.status == NpuItemStatus.SKIPPED) "略過：${result.note}" else result.note,
                Modifier.padding(start = 36.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (result.status == NpuItemStatus.FAILED) scheme.error else scheme.onSurfaceVariant,
            )
        }
        if (compare && result.compared) SpeedBars(result.npuMs, result.cpuMs, Modifier.padding(start = 36.dp))
    }
}

/**
 * 同一件事 NPU 和 CPU 各花多久：兩條長條（越短越快），每一條都有名字和秒數，下面一句話說誰快。
 * （建議搬進共用元件：測速頁的整頁比較也是同樣的畫法。）
 */
@Composable
private fun SpeedBars(npuMs: Long, cpuMs: Long, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val top = maxOf(npuMs, cpuMs).coerceAtLeast(1)
    val npuFaster = npuMs <= cpuMs * NpuJudge.FASTER_RATIO
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SpeedBar("NPU", npuMs, top, if (npuFaster) MaterialTheme.extended.success else scheme.primary)
        SpeedBar("CPU", cpuMs, top, scheme.outline)
        Text(
            when {
                npuFaster -> "NPU 快 ${String.format(Locale.US, "%.1f", cpuMs.toDouble() / npuMs.coerceAtLeast(1))} 倍"
                cpuMs <= npuMs * NpuJudge.FASTER_RATIO -> "CPU 比較快"
                else -> "差不多"
            },
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SpeedBar(label: String, ms: Long, top: Long, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.width(36.dp), style = MaterialTheme.typography.labelLarge)
        LinearProgressIndicator(
            progress = { (ms.toFloat() / top).coerceIn(0f, 1f) },
            modifier = Modifier.weight(1f),
            color = color,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            gapSize = 0.dp,
            // 這是比較用的長條，不是進度：尾端不要那個小圓點
            drawStopIndicator = {},
        )
        Text(NpuJudge.seconds(ms), Modifier.width(64.dp), style = MaterialTheme.typography.bodyMedium.tabular)
    }
}

/** 「詳細」：每一項的原始輸出（辨識出的字、譯文、時間），可以複製。只有顯示除錯資訊時才有（設計規格 S14）。 */
@Composable
private fun Detail(report: NpuCheckReport, startOpen: Boolean, onCopy: (NpuCheckReport) -> Unit) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    HorizontalDivider(Modifier.padding(horizontal = PagePadding), color = MaterialTheme.colorScheme.outlineVariant)
    SettingsItem(
        "詳細",
        body = "每一項的原始輸出：辨識出的字、譯文、時間",
        onClick = { open = !open },
        trailing = { Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "收起詳細" else "展開詳細") },
    )
    if (open) {
        CopyButton("複製檢測結果", { onCopy(report) }, Modifier.padding(horizontal = 4.dp))
        SelectionContainer {
            Mono(report.text(stringResource(R.string.app_name)), Modifier.fillMaxWidth().then(GroupContent))
        }
    }
}

@Composable
private fun Mono(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
}

@Composable
private fun Note(text: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("・", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}

// ── 專業模式 ─────────────────────────────────────────────────

/** 專業模式、NPU 加速開著時：每個功能各自選 NPU 或 CPU；文字辨識也可以放 NPU。 */
@Composable
private fun PerFeature(state: NpuPageState, actions: NpuPageActions) {
    SettingsGroup("各功能的翻譯在哪裡算", footer = "「照建議」：沒在 NPU 上實測過的翻譯模型、或 NPU 這次出過問題時，會自動用 CPU。") {
        FEATURES.forEach { (useCase, label) ->
            val vision = useCase == UseCase.CAMERA || useCase == UseCase.SCREEN
            val allowed = if (vision) state.visionOk else state.speechOk
            ChoiceItem<LlmDevice?>(
                label,
                options = listOf(null to "照建議", LlmDevice.NPU to "NPU", LlmDevice.CPU to "CPU"),
                // 檢測裡沒過的那一種用法只會用 CPU（選什麼都一樣），直接顯示 CPU 並鎖住
                selected = if (allowed) state.devices[useCase] else LlmDevice.CPU,
                onSelect = { actions.onDevice(useCase, it) },
                body = if (allowed) null else "檢測裡「${if (vision) NpuItem.VISION.title else NpuItem.SPEECH.title}」沒有通過，只用 CPU",
                enabled = allowed,
            )
        }
    }
    if (state.ocrNpuAvailable) {
        SettingsGroup("文字辨識") {
            SwitchItem(
                "文字辨識也用 NPU（相機、螢幕）",
                checked = state.ocrNpu,
                onCheckedChange = actions.onOcrNpu,
                body = "這個搭配沒有在上面的檢測裡驗過。NPU 正在翻譯、還沒準備好或出錯時，文字辨識自動用 CPU。",
            )
        }
    }
}

/** 專業模式裡各功能的名稱（和檢測結果寫的「相機、螢幕」「翻譯頁、字幕、影片」同樣的說法）。 */
private val FEATURES = listOf(
    UseCase.CONVERSATION to "翻譯頁",
    UseCase.CAMERA to "相機",
    UseCase.SCREEN to "螢幕",
    UseCase.LIVE_SUBTITLE to "字幕",
    UseCase.VIDEO_SUBTITLE to "影片",
)

/** 停在這一頁時，多久重看一次「現在能不能檢測」（電量、下載好了沒）。 */
private const val READY_REFRESH_MS = 5_000L
