package tw.jptranslator.ui.settings

import tw.jptranslator.engine.experiment.HeatRun
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.engine.experiment.Experiment
import tw.jptranslator.engine.experiment.HeatEnv
import tw.jptranslator.engine.experiment.HeatIssue
import tw.jptranslator.engine.experiment.HeatPlan
import tw.jptranslator.engine.experiment.HeatReport
import tw.jptranslator.engine.experiment.HeatTrace
import tw.jptranslator.engine.experiment.HeatTrial
import tw.jptranslator.engine.experiment.HeatWay
import tw.jptranslator.engine.llm.NpuPlan
import tw.jptranslator.models.isQairt
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.CheckItem
import tw.jptranslator.ui.components.ChipChoice
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.findActivity
import tw.jptranslator.ui.nav.LocalAppNav

/** 一個可以測的翻譯模型。[big]：7B 以上，CPU 和 NPU 各放一份記憶體不夠。 */
internal data class HeatModel(val id: String, val name: String, val big: Boolean, /** 編譯版：只能測 NPU 的跑法。 */ val qairt: Boolean = false)

/** 「溫度比較」整頁的狀態（不碰 App.graph，所以每一種都可以拿假資料畫出來檢查）。 */
internal data class HeatPageState(
    val models: List<HeatModel>,
    val chosen: Set<String>,
    val ways: Set<HeatWay>,
    /** 基準溫度。 */
    val baseC: Int = HeatTrial.AUTO,
    val env: HeatEnv = HeatEnv(),
    /** 這支手機、這個版本能用 NPU。 */
    val npuPossible: Boolean = true,
    /** 「NPU 加速」打開了（通過檢測）。 */
    val npuOn: Boolean = true,
    val plugged: Boolean = false,
    /** 按開始之後會先重新開啟 App。 */
    val restart: Boolean = false,
    val running: Boolean = false,
    val step: String = "",
    /** 別的事正在用模型，現在不能開始的原因。 */
    val busy: String? = null,
    val result: String? = null,
) {
    /** 真的會測的跑法：NPU 沒開時選了也不算。 */
    val usable: List<HeatWay> get() = ways.filter { !it.npu || npuOn }.sorted()

    /** 總共要跑幾次。 */
    val runs: Int get() = models.filter { it.id in chosen }.sumOf { m -> usable.count { if (m.qairt) !it.cpu else it != HeatWay.BOTH || !m.big } }
}

internal class HeatPageActions(
    val onModel: (String) -> Unit = {},
    val onWay: (HeatWay) -> Unit = {},
    val onBase: (Int) -> Unit = {},
    val onEnv: (HeatEnv) -> Unit = {},
    val onStart: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onOpenNpu: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onReport: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeatScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val s by g.settings.state.collectAsState()
    val ex by g.experiments.state.collectAsState()
    val bench by g.benchmark.state.collectAsState()
    val video by VideoSubtitleBus.running.collectAsState()
    val installed by g.models.states.collectAsState()

    val models = remember(installed, s) {
        g.experiments.heatModels().map { HeatModel(it.id, it.shortName, NpuPlan.isBig(it.totalBytes), it.isQairt) }
    }
    val saved = remember { g.experiments.heatPlan() }
    var chosen by rememberSaveable { mutableStateOf(saved.models) }
    var ways by rememberSaveable { mutableStateOf(saved.ways.map { it.name }) }
    var baseC by rememberSaveable { mutableStateOf(saved.baseC) }
    var case by rememberSaveable { mutableStateOf(saved.env.case) }
    var fan by rememberSaveable { mutableStateOf(saved.env.fan) }
    var draft by remember { mutableStateOf<Pair<List<HeatRun>, HeatIssue.Draft>?>(null) }
    val scope = rememberCoroutineScope()
    // 選過的模型刪掉了、或還沒選過：選第一個
    val valid = chosen.filter { id -> models.any { it.id == id } }.ifEmpty { models.take(1).map { it.id } }
    val picked = HeatWay.entries.filter { it.name in ways }.toSet()

    // 為了測試剛重新開啟 App：接著開始
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { g.experiments.resumeHeat() } }

    // 有沒有插著充電線、NPU 能不能直接測會自己變：停在這一頁時一直看
    val phone by produceState(false to false, ex.running, ways) {
        while (true) {
            value = g.experiments.plugged() to (g.experiments.heatNeedsRestart(HeatPlan(ways = picked.toList())) != null)
            delay(REFRESH_MS)
        }
    }

    // 測的時候螢幕關掉，系統會讓 App 變慢，量到的就不準了；亮度固定調低，每一次螢幕用的電才會一樣
    val view = LocalView.current
    DisposableEffect(ex.running == Experiment.HEAT) {
        val window = context.findActivity()?.window
        val on = ex.running == Experiment.HEAT
        fun brightness(x: Float) = window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = x } }
        if (on) {
            view.keepScreenOn = true
            brightness(DIM)
        }
        onDispose {
            if (on) {
                view.keepScreenOn = false
                brightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
            }
        }
    }

    val state = HeatPageState(
        models, valid.toSet(), picked, baseC, HeatEnv(case, fan),
        npuPossible = g.npuMaybe, npuOn = g.llmBackend.npuBundled && s.npuEnabled,
        plugged = phone.first, restart = phone.second,
        running = ex.running == Experiment.HEAT, step = ex.step,
        busy = when {
            video -> VideoSubtitleBus.BUSY_MESSAGE
            bench.running -> "正在測速，等它跑完"
            ex.running != null && ex.running != Experiment.HEAT -> "正在跑另一項實測，等它跑完"
            else -> null
        },
        result = ex.results[Experiment.HEAT],
    )
    val actions = HeatPageActions(
        // 至少留一個
        onModel = { id -> chosen = if (id !in valid) valid + id else (valid - id).ifEmpty { valid } },
        onWay = { w -> ways = if (w.name in ways) ways - w.name else ways + w.name },
        onBase = { baseC = it },
        onEnv = {
            case = it.case
            fan = it.fan
        },
        onStart = { g.experiments.startHeat(HeatPlan(valid, state.usable, baseC, state.env)) },
        onCancel = { g.experiments.cancel() },
        onOpenNpu = { nav.openNpu() },
        onCopy = {
            state.result?.let {
                copyToClipboard(context, "溫度比較", it)
                messenger.show("已複製，可以貼給開發者看")
            }
        },
        onShare = {
            scope.launch {
                val file = runCatching { DiagnosticsFiles.write(context, DiagnosticsFiles.fileName("heat-test"), withContext(Dispatchers.IO) { g.experiments.heatExport() }) }.getOrNull()
                if (file == null || !DiagnosticsFiles.share(context, file, "溫度比較的結果")) messenger.show("分享不了，請改用複製")
            }
        },
        onReport = {
            scope.launch {
                val runs = withContext(Dispatchers.IO) { g.experiments.heatToReport() }
                if (runs.isEmpty()) messenger.show("還沒有測完的結果可以回報")
                else draft = runs to HeatIssue.draft(
                    runs,
                    HeatIssue.Phone("${Build.MANUFACTURER} ${Build.MODEL}", Build.SOC_MODEL, Build.VERSION.RELEASE, BuildConfig.VERSION_NAME),
                )
            }
        },
    )
    SubPage("溫度比較", onBack = nav.back) { HeatContent(state, actions) }
    draft?.let { (runs, d) ->
        ModalBottomSheet(onDismissRequest = { draft = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            HeatReportContent(d, onCancel = { draft = null }) {
                if (openInBrowser(context, d.url)) {
                    draft = null
                    scope.launch(Dispatchers.IO) { g.experiments.heatReported(runs) }
                } else {
                    messenger.show("打不開瀏覽器，請改用分享")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.HeatContent(state: HeatPageState, actions: HeatPageActions = HeatPageActions()) {
    HelpText(Experiment.HEAT.blurb, Modifier.padding(horizontal = PagePadding + 8.dp))

    if (state.running) {
        SettingsGroup("正在測", footer = "停在這一頁，螢幕會一直亮著，並自動調暗（每一次都一樣亮才能比）。按停止後，已經量到的都會留著。") {
            RunProgress(state.step, null)
            RunActions(running = true, startLabel = "", onStart = {}, onCancel = actions.onCancel)
        }
    } else {
        SettingsGroup("翻譯模型", footer = "可以選好幾個，會一個接一個測。這裡的選擇只用在測試，不會改到其他功能的設定。") {
            if (state.models.isEmpty()) GroupIntro("還沒有下載會日翻中的翻譯模型")
            for (m in state.models) CheckItem(m.name, m.id in state.chosen, { actions.onModel(m.id) }, body = if (m.qairt) "只測 NPU 的跑法" else null)
        }
        SettingsGroup("跑法") {
            if (state.npuPossible && !state.npuOn) {
                Banner("打開並檢測過才能測 NPU 的幾種跑法。", GroupContent, title = "NPU 加速還沒打開", actionLabel = "去打開", onAction = actions.onOpenNpu)
            }
            for (w in HeatWay.entries) {
                if (w.npu && !state.npuOn) continue
                CheckItem(w.label, w in state.ways, { actions.onWay(w) }, body = if (w == HeatWay.BOTH) "7B 以上的模型不測這種，記憶體不夠" else null)
            }
        }
        SettingsGroup(
            "基準溫度",
            footer = "每一種跑法都從同一個電池溫度開始量。「自動」照手機現在的狀況決定，等最少，這一輪都用同一個；" +
                "想接著之前的比，就選結果裡寫的那個溫度。",
        ) {
            ChipChoice(listOf(HeatTrial.AUTO to "自動") + (HeatTrial.BASES + state.baseC).filter { it != HeatTrial.AUTO }.distinct().sorted().map { it to "$it°C" }, state.baseC, actions.onBase, GroupContent)
        }
        SettingsGroup("散熱條件", footer = "照實際的選。條件不同的結果會分開，不會混在一起比；測到一半不要改。") {
            ChipChoice(listOf(true to "裝著手機殼", false to "沒有手機殼"), state.env.case, { actions.onEnv(state.env.copy(case = it)) }, GroupContent)
            ChipChoice(listOf(false to "沒有風扇", true to "有風扇"), state.env.fan, { actions.onEnv(state.env.copy(fan = it)) }, GroupContent)
        }
        SettingsGroup("開始") {
            if (state.busy != null) Banner(state.busy, GroupContent, tone = Tone.WARNING)
            GroupIntro(
                when {
                    state.models.isEmpty() -> "先下載翻譯模型才能測。"
                    state.runs == 0 -> "選至少一個模型和一種跑法。"
                    else -> "共 ${state.runs} 次，約 ${state.runs * HeatTrial.MINUTES_MIN}～${state.runs * HeatTrial.MINUTES_MAX} 分鐘（看手機降溫多快）。先關掉遊戲和其他 App。"
                },
            )
            if (state.runs > 0 && state.plugged) GroupIntro("現在接著充電線：按開始後拔掉，就會自動開始測。")
            if (state.runs > 0 && state.restart) GroupIntro("按開始會先重新開啟 App，回到這一頁後自動接著測，不用做別的事。")
            RunActions(
                running = false,
                startLabel = if (state.result != null) "再測一次" else "開始",
                onStart = actions.onStart,
                onCancel = {},
                enabled = state.runs > 0 && state.busy == null,
            )
        }
    }

    state.result?.let { result ->
        var open by rememberSaveable { mutableStateOf(false) }
        SettingsGroup("結果", footer = "分享的檔案另外有從頭到尾每 2 秒一筆的紀錄。") {
            Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OldVersionNote(result)
                val lines = resultBody(result).lines()
                SelectionContainer {
                    Text(
                        lines.filter { open || !HeatReport.isDetail(it) }.joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall.tabular,
                    )
                }
                if (lines.any(HeatReport::isDetail)) {
                    TextButton(onClick = { open = !open }) { Text(if (open) "收起溫度變化" else "看每 ${HeatTrace.EVERY_S} 秒的溫度變化") }
                }
            }
            if (!state.running) {
                FlowRow(Modifier.padding(horizontal = PagePadding - 12.dp)) {
                    CopyButton("複製結果", actions.onCopy)
                    TextButton(onClick = actions.onShare) { Text("分享成檔案") }
                    TextButton(onClick = actions.onReport) { Text("回報到 GitHub") }
                }
            }
        }
    }
}

/**
 * 回報到 GitHub 之前的同意畫面：說清楚會公開什麼、不包含什麼，全文都看得到，打勾同意之後才能打開 GitHub。
 * App 不會自己送出：最後要在 GitHub 的網頁上按送出。
 */
@Composable
internal fun HeatReportContent(draft: HeatIssue.Draft, onCancel: () -> Unit, onOpen: () -> Unit) {
    var agreed by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val side = Modifier.padding(horizontal = PagePadding)
        Text("回報到 GitHub", side, style = MaterialTheme.typography.titleLarge)
        Text(
            "把測試結果貼到這個專案的 GitHub，幫忙找出各種手機最省熱的跑法。\n" +
                "• 會公開：手機型號、晶片、Android 和 App 版本、散熱條件、模型名稱、速度、溫度和耗電\n" +
                "• 不包含：翻譯的內容、金鑰、其他設定\n" +
                "• 任何人都看得到，也會顯示你的 GitHub 帳號名稱",
            side,
            style = MaterialTheme.typography.bodyMedium,
        )
        Banner("App 不會自己送出。會打開瀏覽器並填好內容，要登入 GitHub，看過後由你按送出。想附上每 2 秒的完整紀錄，可以先「分享成檔案」存下來，再加到那一頁。", side)
        Text("會填進去的全文（可以往下捲）", side, style = MaterialTheme.typography.labelLarge)
        Surface(side.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
            SelectionContainer {
                Text(
                    "${draft.title}\n\n${draft.body}",
                    Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                    style = MaterialTheme.typography.bodySmall.tabular,
                )
            }
        }
        CheckItem("我同意公開上面的內容", agreed, { agreed = it })
        Row(side.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onCancel, Modifier.weight(1f)) { Text("取消") }
            Button(onClick = onOpen, Modifier.weight(1f), enabled = agreed) { Text("打開 GitHub") }
        }
    }
}

/** 用瀏覽器打開，不要被 GitHub 的 App 接走（它不會帶入填好的內容）；不行時照一般的方式開。 */
private fun openInBrowser(context: Context, url: String): Boolean {
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    // 什麼網址都能開的才是瀏覽器：用沒有指定網站的 https 去挑
    val browser = Intent(view).apply {
        selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    }
    return runCatching { context.startActivity(browser) }.isSuccess || runCatching { context.startActivity(view) }.isSuccess
}

/** 測試時的螢幕亮度。 */
private const val DIM = 0.1f
private const val REFRESH_MS = 2_000L
