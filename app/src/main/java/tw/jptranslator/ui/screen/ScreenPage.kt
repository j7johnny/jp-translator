package tw.jptranslator.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.outlined.AdsClick
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.TextRotateVertical
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import tw.jptranslator.R
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.ScreenDebug
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceCard
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.ContextEnd
import tw.jptranslator.ui.components.DebugLine
import tw.jptranslator.ui.components.FailureCard
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PermissionGuide
import tw.jptranslator.ui.components.PermissionNeed
import tw.jptranslator.ui.components.PermissionState
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard

/*
 * 螢幕頁「拿狀態就能畫」的畫面（設計規格 S4）：操作畫面 [ScreenPage]、缺權限時整頁的引導 [ScreenPermissionPage]。
 * 權限、螢幕擷取的授權、服務的啟動都在 ScreenTranslateScreen.kt；這裡不碰 Android 的服務，截圖測試可以直接畫。
 */

/** 螢幕頁操作畫面要顯示的東西。 */
internal data class ScreenPageState(
    /** 螢幕上文字的語言（和相機頁同一個）。 */
    val source: Lang = Lang.JA,
    val mode: ScreenMode = ScreenMode.LIVE,
    val running: Boolean = false,
    /** 服務回報的狀態文字（[ScreenTranslateBus.status]）。 */
    val status: String = "",
    val timing: ScreenTranslateBus.Timing = ScreenTranslateBus.Timing(),
    val step: StartStep = StartStep.IDLE,
    /** 「浮動按鈕外觀」那一列第二行（[lookSummary]）。 */
    val look: String = "",
    val mergeVertical: Boolean = true,
    /** 專業模式：多出翻譯速度、文字辨識引擎兩列。 */
    val pro: Boolean = false,
    /** 專業模式「文字辨識引擎」那一列的說明（現在用哪一套）。 */
    val ocrEngine: String = "",
    /** 執行中、但通知被關掉了：通知列沒有「停止」，要提醒。 */
    val notifyMissing: Boolean = false,
    /** 「字幕」正在擷取手機的聲音：開始螢幕翻譯會把它停掉。 */
    val subtitlesRunning: Boolean = false,
    /** 還沒把快速設定方塊加進面板：顯示「更快開始」的提示。 */
    val tileTip: Boolean = false,
    /** 現在翻不了（沒有能用的翻譯模型，雲端也不能用）：開始的按鈕先停用，上面的準備卡會說要下載什麼。 */
    val canTranslate: Boolean = true,
)

/** 螢幕頁操作畫面上按得到的事。 */
internal class ScreenPageActions(
    val onSource: (Lang) -> Unit = {},
    val onMode: (ScreenMode) -> Unit = {},
    val onStart: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onHelp: () -> Unit = {},
    val onLook: () -> Unit = {},
    val onMergeVertical: (Boolean) -> Unit = {},
    val onEngine: () -> Unit = {},
    val onSpeed: () -> Unit = {},
    val onNotifySettings: () -> Unit = {},
    val onNotifyHintDismiss: () -> Unit = {},
    val onAddTile: () -> Unit = {},
    val onDismissTile: () -> Unit = {},
)

/**
 * 螢幕頁的操作畫面：語言、（缺模型時）準備卡、狀態卡、翻譯方式、選項；主要按鈕貼在最下面，不用捲動就看得到。
 *
 * 簡易模式：翻譯方式、浮動按鈕外觀、合併直排文字。專業模式多：引擎晶片、文字辨識引擎、翻譯速度，狀態卡多一行除錯資訊。
 * [setup]：最上面的準備卡（預設是這個功能的 [SetupCard]，沒有缺東西時它什麼都不畫）。
 */
@Composable
internal fun ScreenPage(
    state: ScreenPageState,
    actions: ScreenPageActions = ScreenPageActions(),
    setup: @Composable (Modifier) -> Unit = { SetupCard(it, useCase = UseCase.SCREEN) },
) {
    val phase = screenPhase(state.running, state.status, state.step)
    val problem = screenProblem(state.running, state.status)
    val busy = state.step != StartStep.IDLE
    val tileLabel = stringResource(R.string.tile_screen)

    FeaturePage(
        "螢幕",
        actions = {
            IconButton(onClick = actions.onHelp) { Icon(Icons.AutoMirrored.Outlined.HelpOutline, "使用說明") }
        },
        context = {
            ContextBar {
                // 螢幕上文字的語言；相機頁用的是同一個（服務執行中也可以換）
                LanguagePair(state.source, { lang -> if (lang != null) actions.onSource(lang) })
                ContextEnd { EngineChip(useCase = UseCase.SCREEN) }
            }
        },
        bottomBar = {
            PrimaryActionBar {
                if (state.running) {
                    FilledTonalButton(
                        onClick = actions.onStop,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    ) {
                        Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("停止")
                    }
                } else {
                    Button(onClick = actions.onStart, modifier = Modifier.weight(1f), enabled = !busy && state.canTranslate) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.AutoMirrored.Outlined.ScreenShare, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when (state.step) {
                                StartStep.ASKING -> "等待授權…"
                                StartStep.STARTING -> "啟動中…"
                                StartStep.IDLE -> if (state.canTranslate) "開始螢幕翻譯" else "先下載上面的內容"
                            },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val inset = Modifier.padding(horizontal = PagePadding)

            setup(inset)

            // 現在的狀態：沒開、執行中、暫停，或是出了什麼問題
            val footnote = speedSummary(state.timing)?.takeIf { state.running }
            // 專業模式多一行：最近一輪是誰翻的、每一步多久（簡易模式這一行不會畫出來）
            val debug = if (state.running && state.timing.rounds > 0) ScreenDebug.line(state.timing) else null
            when (phase) {
                ScreenPhase.PAUSED -> StatusCard(
                    StatusKind.IDLE, "已暫停",
                    title = runningTitle(state.mode, state.timing.rounds),
                    body = state.status, footnote = footnote, debug = debug, modifier = inset,
                )
                ScreenPhase.TROUBLE -> StatusCard(
                    StatusKind.ERROR, "執行中・出了問題",
                    title = runningTitle(state.mode, state.timing.rounds),
                    footnote = footnote, debug = debug, modifier = inset,
                )
                ScreenPhase.RUNNING -> StatusCard(
                    StatusKind.LIVE, "執行中",
                    title = runningTitle(state.mode, state.timing.rounds),
                    body = state.status.ifBlank { state.mode.blurb },
                    footnote = footnote, debug = debug, modifier = inset,
                )
                ScreenPhase.ASKING -> StatusCard(StatusKind.BUSY, "等待授權", title = screenIntro(state.mode), modifier = inset)
                ScreenPhase.STARTING -> StatusCard(StatusKind.BUSY, "啟動中", title = screenIntro(state.mode), modifier = inset)
                ScreenPhase.IDLE ->
                    if (screenLayoutVariant == 0) {
                        StatusCard(StatusKind.IDLE, "還沒開始", title = screenIntro(state.mode), modifier = inset)
                    } else {
                        // 提案：還沒開始時不用卡片，只留一句說明
                        Text(
                            screenIntro(state.mode),
                            Modifier.padding(horizontal = PagePadding + 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
            }

            // 需要處理的事（沒問題時這一段完全不出現）
            if (problem != null) {
                if (!state.running && stoppedBySystem(problem)) {
                    // 被系統停掉不是錯誤：再開始一次就好
                    Banner(problem, inset, tone = Tone.WARNING)
                } else {
                    // 沒開始成功、或翻譯失敗的原因。專業模式可以展開看完整原因、跳到紀錄檔的那一行
                    FailureCard(problem, inset)
                }
            }
            if (state.running && state.notifyMissing) {
                Banner(
                    "通知列不會有「停止」。要結束請回到這一頁，或用浮動按鈕的選單。",
                    inset,
                    title = "通知沒有開啟",
                    secondaryLabel = "去開啟",
                    onSecondary = actions.onNotifySettings,
                    onDismiss = actions.onNotifyHintDismiss,
                )
            }
            if (state.subtitlesRunning && !state.running) {
                Banner(
                    "「字幕」正在擷取手機播放的聲音。Android 同時間只允許一個螢幕擷取，開始螢幕翻譯後那邊會停止。",
                    inset,
                    tone = Tone.WARNING,
                )
            }

            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("翻譯方式", Modifier.padding(horizontal = 8.dp))
                if (screenLayoutVariant == 2) CompactModeGrid(state.mode, actions.onMode, inset) else ModeGrid(state.mode, actions.onMode, inset)
                HelpText(
                    (if (screenLayoutVariant == 2) "${state.mode.blurb}，${state.mode.suits}。" else "${state.mode.label}${state.mode.suits}。") +
                        if (state.running) "執行中也可以從浮動按鈕的選單換。" else "",
                    Modifier.padding(horizontal = PagePadding + 8.dp),
                )
            }

            if (screenLayoutVariant == 3) {
                SettingsGroup {
                    SettingsItem(
                        "選項",
                        body = "浮動按鈕外觀、合併直排文字" + if (state.pro) "、文字辨識引擎、翻譯速度" else "",
                        icon = Icons.Outlined.Layers,
                        onClick = actions.onLook,
                    )
                }
            } else SettingsGroup {
                SettingsItem("浮動按鈕外觀", body = state.look, icon = Icons.Outlined.Layers, onClick = actions.onLook)
                HorizontalDivider(Modifier.padding(start = 56.dp))
                // 漫畫的對話框：直排的欄合併成一句再翻，句子才通順、也翻得快
                SwitchItem(
                    "合併直排文字",
                    state.mergeVertical,
                    actions.onMergeVertical,
                    body = "看漫畫時把同一個對話框的每一欄接成一句再翻。合併錯了可以關掉",
                    icon = Icons.Outlined.TextRotateVertical,
                )
                if (state.pro) {
                    // 用哪一套引擎找出畫面上的字（相機頁也是同一套）
                    HorizontalDivider(Modifier.padding(start = 56.dp))
                    SettingsItem("文字辨識引擎", body = state.ocrEngine, icon = Icons.Outlined.DocumentScanner, onClick = actions.onEngine)
                    HorizontalDivider(Modifier.padding(start = 56.dp))
                    SettingsItem(
                        "翻譯速度",
                        body = speedSummary(state.timing)?.let { "最近一次：$it" } ?: if (state.running) "還沒有資料" else "每一步花了多久、是誰翻的",
                        icon = Icons.Outlined.Speed,
                        onClick = actions.onSpeed,
                    )
                }
            }

            if (!state.running && state.tileTip) {
                Banner(
                    "把「$tileLabel」加到快速設定面板：在任何 App 裡從上方往下拉，點一下就能開始或停止，不用先回到這裡。",
                    inset,
                    title = "更快開始",
                    icon = Icons.Outlined.Lightbulb,
                    // 只是建議，用文字按鈕就好，不要和底下的「開始」搶
                    secondaryLabel = "加入",
                    onSecondary = actions.onAddTile,
                    // 關掉＝不再提醒
                    onDismiss = actions.onDismissTile,
                )
            }
        }
    }
}

private val ScreenMode.icon: ImageVector
    get() = when (this) {
        ScreenMode.LIVE -> Icons.Outlined.Bolt
        ScreenMode.TAP -> Icons.Outlined.AdsClick
        ScreenMode.HOLD -> Icons.Outlined.TouchApp
        ScreenMode.TAP_HOLD -> Icons.Outlined.Gesture
    }

/**
 * 狀態卡：一顆狀態晶片＋現在的情況。
 * [title] 是最重要的一句；[body] 是服務回報的狀態文字；[footnote] 是最近一次的速度；
 * [debug] 是專業模式的那一行除錯資訊（簡易模式不會畫出來）。
 */
@Composable
private fun StatusCard(
    kind: StatusKind,
    chip: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    body: String? = null,
    footnote: String? = null,
    debug: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerHigh) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusChip(kind, chip)
            if (title != null) Text(title, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface)
            if (!body.isNullOrBlank()) Text(body, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            if (footnote != null) {
                Text("最近一次：$footnote", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            DebugLine(debug, maxLines = 3)
        }
    }
}

/** 版面提案用（0 = 現在的樣子）；選定之後會拿掉。 */
internal var screenLayoutVariant = 0

/** 提案 B：四種翻譯方式縮成兩排小卡（圖示＋名稱），說明只在下面寫選中的那一種。 */
@Composable
private fun CompactModeGrid(selected: ScreenMode, onSelect: (ScreenMode) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenMode.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { m ->
                    val on = m == selected
                    Surface(
                        selected = on,
                        onClick = { onSelect(m) },
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = MaterialTheme.shapes.medium,
                        color = if (on) scheme.secondaryContainer else scheme.surface,
                        contentColor = if (on) scheme.onSecondaryContainer else scheme.onSurface,
                        border = if (on) null else androidx.compose.foundation.BorderStroke(1.dp, scheme.outlineVariant),
                    ) {
                        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Icon(m.icon, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(m.label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

/** 四種翻譯方式，兩個一排；同一排的卡片一樣高。 */
@Composable
private fun ModeGrid(selected: ScreenMode, onSelect: (ScreenMode) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenMode.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { m ->
                    ChoiceCard(
                        m.label,
                        selected = m == selected,
                        onClick = { onSelect(m) },
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        body = m.blurb,
                        icon = m.icon,
                    )
                }
            }
        }
    }
}

// ── 權限引導（設計規格 S12「螢幕」那一列）──

internal const val OVERLAY_NAME = "顯示在其他 App 上層"
internal const val OVERLAY_WHY = "浮動按鈕和譯文要蓋在別的 App 上。"

/**
 * 螢幕翻譯要的三項權限。前兩項沒給就整頁只顯示引導；擷取螢幕沒辦法事先允許，每次按開始時系統才會問。
 * [onOverlay]、[onNotify]：那一項的〔去允許〕。
 */
internal fun screenPermissionNeeds(
    canOverlay: Boolean,
    canNotify: Boolean,
    onOverlay: () -> Unit = {},
    onNotify: () -> Unit = {},
): List<PermissionNeed> = listOf(
    PermissionNeed(
        Icons.Outlined.Layers, OVERLAY_NAME, OVERLAY_WHY,
        if (canOverlay) PermissionState.GRANTED else PermissionState.NEEDED, onOverlay,
    ),
    PermissionNeed(
        Icons.Outlined.Notifications, "通知", "背景執行時 Android 規定要有通知，也用它停止。",
        if (canNotify) PermissionState.GRANTED else PermissionState.NEEDED, onNotify,
    ),
    PermissionNeed(Icons.AutoMirrored.Outlined.ScreenShare, "擷取螢幕", "要看得到畫面上的字。", PermissionState.ASK_AT_START),
)

/** 缺權限時的整頁引導：全部允許之前不顯示操作畫面（沒有語言、沒有開始鈕）。 */
@Composable
internal fun ScreenPermissionPage(needs: List<PermissionNeed>) {
    FeaturePage("螢幕") { padding ->
        PermissionGuide(
            lead = "翻譯其他 App 的畫面，要先允許這幾項",
            needs = needs,
            footer = "畫面只在手機裡辨識，不會存檔。這個 App 不會要求通訊錄、位置或檔案權限。",
            modifier = Modifier.padding(padding),
        )
    }
}
