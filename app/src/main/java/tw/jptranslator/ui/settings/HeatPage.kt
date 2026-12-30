package tw.jptranslator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.engine.experiment.Experiment
import tw.jptranslator.engine.experiment.HeatPlan
import tw.jptranslator.engine.experiment.HeatTrial
import tw.jptranslator.engine.experiment.HeatWay
import tw.jptranslator.engine.llm.NpuPlan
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
import tw.jptranslator.ui.nav.LocalAppNav

/** 一個可以測的翻譯模型。[big]：7B 以上，CPU 和 NPU 各放一份記憶體不夠。 */
internal data class HeatModel(val id: String, val name: String, val big: Boolean)

/** 「溫度比較」整頁的狀態（不碰 App.graph，所以每一種都可以拿假資料畫出來檢查）。 */
internal data class HeatPageState(
    val models: List<HeatModel>,
    val chosen: Set<String>,
    val ways: Set<HeatWay>,
    /** 基準溫度。 */
    val baseC: Int = HeatTrial.BASE_C,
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
    val runs: Int get() = models.filter { it.id in chosen }.sumOf { m -> usable.count { it != HeatWay.BOTH || !m.big } }
}

internal class HeatPageActions(
    val onModel: (String) -> Unit = {},
    val onWay: (HeatWay) -> Unit = {},
    val onBase: (Int) -> Unit = {},
    val onStart: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onOpenNpu: () -> Unit = {},
    val onCopy: () -> Unit = {},
)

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
        g.experiments.heatModels().map { HeatModel(it.id, it.shortName, NpuPlan.isBig(it.totalBytes)) }
    }
    val saved = remember { g.experiments.heatPlan() }
    var chosen by rememberSaveable { mutableStateOf(saved.models) }
    var ways by rememberSaveable { mutableStateOf(saved.ways.map { it.name }) }
    var baseC by rememberSaveable { mutableStateOf(saved.baseC) }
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

    // 測的時候螢幕關掉，系統會讓 App 變慢，量到的就不準了
    val view = LocalView.current
    DisposableEffect(ex.running != null) {
        if (ex.running != null) view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val state = HeatPageState(
        models, valid.toSet(), picked, baseC,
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
        onStart = { g.experiments.startHeat(HeatPlan(valid, state.usable, baseC)) },
        onCancel = { g.experiments.cancel() },
        onOpenNpu = { nav.openNpu() },
        onCopy = {
            state.result?.let {
                copyToClipboard(context, "溫度比較", it)
                messenger.show("已複製，可以貼給開發者看")
            }
        },
    )
    SubPage("溫度比較", onBack = nav.back) { HeatContent(state, actions) }
}

@Composable
internal fun ColumnScope.HeatContent(state: HeatPageState, actions: HeatPageActions = HeatPageActions()) {
    HelpText(Experiment.HEAT.blurb, Modifier.padding(horizontal = PagePadding + 8.dp))

    if (state.running) {
        SettingsGroup("正在測", footer = "停在這一頁，螢幕會一直亮著，調暗一點比較準。按停止後，已經測完的會留著。") {
            RunProgress(state.step, null)
            RunActions(running = true, startLabel = "", onStart = {}, onCancel = actions.onCancel)
        }
    } else {
        SettingsGroup("翻譯模型", footer = "可以選好幾個，會一個接一個測。這裡的選擇只用在測試，不會改到其他功能的設定。") {
            if (state.models.isEmpty()) GroupIntro("還沒有下載會日翻中的翻譯模型")
            for (m in state.models) CheckItem(m.name, m.id in state.chosen, { actions.onModel(m.id) })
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
            footer = "每一次都從這個電池溫度開始量：太熱就等降溫，太冷就先加溫，沒到不會開始。" +
                "要互相比較的請用同一個溫度；換了基準，結果會分開放。室溫高、降不下去時再調高。",
        ) {
            ChipChoice(HeatTrial.BASES.map { it to "$it°C" }, state.baseC, actions.onBase, GroupContent)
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
        SettingsGroup("結果") {
            Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OldVersionNote(result)
                SelectionContainer { Text(resultBody(result), style = MaterialTheme.typography.bodySmall.tabular) }
            }
            if (!state.running) CopyButton("複製結果", actions.onCopy, Modifier.padding(horizontal = PagePadding - 12.dp))
        }
    }
}

private const val REFRESH_MS = 2_000L
