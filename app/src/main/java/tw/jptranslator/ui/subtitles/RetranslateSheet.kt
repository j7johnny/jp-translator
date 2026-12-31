package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.models.Hardware
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.RadioItem
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.engine.optionLabel
import tw.jptranslator.ui.nav.LocalAppNav

/**
 * 「換模型重翻」（專業模式）：語音已經辨識好的影片，選另一個翻譯模型再翻一次。
 * [lines]：只重翻這幾句（字幕序號，對照頁選的），其他句子不動；null 是整部。[onStarted]：真的送出去了。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RetranslateSheet(job: VideoJob, lines: Set<Int>? = null, onStarted: () -> Unit = {}, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        RetranslateContent(job, lines, onStarted, onDismiss)
    }
}

/** 清單裡「雲端服務」那一項的代號（不是模型的 id）。 */
private const val CLOUD = "::cloud"

@Composable
internal fun RetranslateContent(job: VideoJob, lines: Set<Int>? = null, onStarted: () -> Unit = {}, onDismiss: () -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val states by g.models.states.collectAsState()
    val settings by g.settings.state.collectAsState()
    val help = Modifier.padding(horizontal = PagePadding)

    val options = remember(states) {
        val order = ModePlan.preference(UseCase.VIDEO_SUBTITLE, ModelSlot.LLM)
        g.translator.localModels(job.options.from).sortedBy { s -> order.indexOf(s.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }
    // 名稱互相包含的（Sakura 14B 和它的 NPU 版）要整段一樣才算
    fun isCurrent(s: ModelSpec) = job.translatorName?.substringBeforeLast('・') == s.name
    val cloudReady = settings.cloudReady
    var chosenId by remember(options) {
        mutableStateOf(options.firstOrNull { !isCurrent(it) }?.id ?: options.firstOrNull()?.id ?: CLOUD.takeIf { cloudReady })
    }
    var device by remember { mutableStateOf<LlmDevice?>(null) }
    // 翻到一半的：可以只翻剩下的
    val partial = lines == null && (job.translatedCues in 1 until job.totalCues || job.recognitionProgress < 1f && job.translatedCues > 0)
    var all by remember { mutableStateOf(true) }
    val chosen = options.firstOrNull { it.id == chosenId }
    val cloud = chosenId == CLOUD && cloudReady

    /** 照建議時在哪裡算（不看「影片轉字幕」這個功能指定的，那是給另一個模型的）。 */
    fun planned(s: ModelSpec) =
        if (g.llmDevice(UseCase.VIDEO_SUBTITLE, s, settings.withDevice(UseCase.VIDEO_SUBTITLE, null)).wantsNpu) Hardware.NPU else Hardware.CPU

    SheetColumn {
        if (lines == null) {
            SheetHeader("換模型重翻", "辨識好的語音直接拿來用，不會重新辨識。只影響這部影片，不會改到設定。")
        } else {
            SheetHeader("請別的模型翻這 ${lines.size} 句", "只重翻選的句子，其他句子不動。只影響這部影片，不會改到設定。")
        }
        if (options.isEmpty() && !cloudReady) {
            Banner(
                "還沒有下載會${job.options.from.label}翻${job.options.to.label}的翻譯模型。",
                help,
                actionLabel = "下載模型",
                onAction = { onDismiss(); nav.openModels(ModelKind.LLM) },
            )
            return@SheetColumn
        }

        SectionHeader("翻譯模型")
        for (s in options) {
            val hw = planned(s)
            RadioItem(
                optionLabel(s) + if (isCurrent(s)) "・目前這份用的" else "",
                selected = s.id == chosenId,
                onClick = { chosenId = s.id; device = null },
                body = listOfNotNull(
                    if (hw == Hardware.NPU) "NPU" else "CPU（比較慢、比較熱）",
                    ModelFacts.phoneSec(s, hw)?.let { "一句約 $it 秒（手機實測）" },
                    ModelFacts.tagline(s).ifEmpty { null },
                ).joinToString("・"),
            )
        }
        if (cloudReady) {
            RadioItem(
                "雲端・${settings.cloudLabel}",
                selected = cloud,
                onClick = { chosenId = CLOUD; device = null },
                body = "用「設定 → 翻譯引擎」填的雲端服務；要有網路，句子會傳到那個服務",
            )
        }
        Row(Modifier.padding(horizontal = 4.dp)) {
            TextButton(onClick = { onDismiss(); nav.openModels(ModelKind.LLM) }) { Text("下載其他模型") }
        }

        if (chosen != null && g.llmBackend.npuBundled) {
            val format = ModelFacts.npuUnsupported(chosen)
            if (format != null) {
                SectionHeader("運算位置")
                HelpText("這個檔案的壓縮格式（$format）NPU 不支援，只能用 CPU。", help)
            } else {
                ChoiceItem(
                    "運算位置",
                    listOf(null to "建議（${planned(chosen).label}）", LlmDevice.NPU to "NPU", LlmDevice.CPU to "CPU"),
                    device,
                    { device = it },
                )
                if (device == LlmDevice.NPU && !ModelFacts.npuTested(chosen)) {
                    Banner(
                        "這個模型還沒在 NPU 上實測過，可能放不進去或翻壞；失敗時會停下來，不會改用 CPU。",
                        help,
                        tone = Tone.WARNING,
                    )
                }
            }
        }

        if (partial) {
            ChoiceItem("翻哪些", listOf(true to "全部重翻", false to "只翻剩下的"), all, { all = it })
        }
        val effect = if (lines != null) {
            (if (job.mixBase == null) "現在這一份會原封不動另外留著，之後可以在這一頁對照，也可以換回去。" else "") +
                if (job.outputs.isNotEmpty()) "翻完後，影片旁邊的字幕檔會跟著更新。" else ""
        } else if (all || !partial) {
            (if (job.translatedCues > 0) "現在的譯文會留著，之後可以在「對照」一句一句比，也可以換回來。" else "") +
                if (job.outputs.isNotEmpty()) "翻完後，影片旁邊的字幕檔會換成新的。" else ""
        } else {
            "翻好的 ${job.translatedCues} 句不動，後面的改用新的模型。"
        }
        if (effect.isNotEmpty()) HelpText(effect, help)
        Button(
            onClick = {
                val modelId = chosen?.id
                if (lines != null) {
                    VideoSubtitleService.redo(context, job.id, lines, modelId, device, cloud = cloud, say = messenger::show)
                } else {
                    VideoSubtitleService.retranslate(context, job.id, modelId, device, all || !partial, say = messenger::show, cloud = cloud)
                }
                onStarted()
                onDismiss()
            },
            enabled = chosen != null || cloud,
            modifier = help.fillMaxWidth().padding(top = 4.dp),
        ) { Text(if (chosen != null) "用 ${chosen.shortName} 開始翻" else if (cloud) "用雲端開始翻" else "開始翻") }
    }
}
