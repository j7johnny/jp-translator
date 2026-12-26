package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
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
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.langName
import tw.jptranslator.models.Hardware
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelFacts
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.common.Button
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.LocalAppNav
import tw.jptranslator.ui.common.NoticeCard
import tw.jptranslator.ui.common.OptionRow
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.common.TextButton
import tw.jptranslator.ui.common.optionLabel

/** 「換模型重翻」：語音已經辨識好的影片，選另一個翻譯模型再翻一次。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RetranslateSheet(job: VideoJob, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) { RetranslateContent(job, onDismiss) }
}

@Composable
internal fun RetranslateContent(job: VideoJob, onDismiss: () -> Unit) {
    val g = App.graph
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val states by g.models.states.collectAsState()
    val settings by g.settings.state.collectAsState()

    val options = remember(states) {
        val order = ModePlan.preference(UseCase.VIDEO_SUBTITLE, ModelSlot.LLM)
        g.translator.localModels(job.options.from).sortedBy { s -> order.indexOf(s.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }
    // 名稱互相包含的（Sakura 14B 和它的 NPU 版）要整段一樣才算
    fun isCurrent(s: ModelSpec) = job.translatorName?.substringBeforeLast('・') == s.name
    var chosenId by remember(options) { mutableStateOf(options.firstOrNull { !isCurrent(it) }?.id ?: options.firstOrNull()?.id) }
    var device by remember { mutableStateOf<LlmDevice?>(null) }
    // 翻到一半的：可以只翻剩下的
    val partial = job.translatedCues in 1 until job.totalCues || job.recognitionProgress < 1f && job.translatedCues > 0
    var all by remember { mutableStateOf(true) }
    val chosen = options.firstOrNull { it.id == chosenId }

    /** 照建議時在哪裡算（不看「影片轉字幕」這個用途指定的，那是給另一個模型的）。 */
    fun planned(s: ModelSpec) =
        if (g.llmDevice(UseCase.VIDEO_SUBTITLE, s, settings.withDevice(UseCase.VIDEO_SUBTITLE, null)).wantsNpu) Hardware.NPU else Hardware.CPU

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("換模型重翻", style = MaterialTheme.typography.titleLarge)
        Text(
            "辨識好的語音直接拿來用，不會重新辨識。只影響這部影片，不會改到設定。",
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )
        if (options.isEmpty()) {
            NoticeCard("還沒有下載會${langName(job.options.from)}翻${langName(job.options.to)}的翻譯模型", actionLabel = "去下載", onAction = { onDismiss(); nav.openModels() })
            return@Column
        }

        GroupLabel("翻譯模型")
        for (s in options) {
            val hw = planned(s)
            OptionRow(
                optionLabel(s) + if (isCurrent(s)) "・目前這份用的" else "",
                s.id == chosenId,
                { chosenId = s.id; device = null },
                body = listOfNotNull(
                    if (hw == Hardware.NPU) "NPU" else "CPU（比較慢、比較熱）",
                    ModelFacts.phoneSec(s, hw)?.let { "一句約 $it 秒（手機實測）" },
                    ModelFacts.tagline(s).ifEmpty { null },
                ).joinToString("・"),
            )
        }
        TextButton(onClick = { onDismiss(); nav.openModels() }) { Text("下載其他模型") }

        if (chosen != null && g.llmBackend.npuBundled) {
            GroupLabel("在哪裡算")
            val format = ModelFacts.npuUnsupported(chosen)
            if (format != null) {
                Text("這個檔案的壓縮格式（$format）NPU 不支援，只能用 CPU。", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            } else {
                SegmentedChoice(
                    listOf(null to "建議（${planned(chosen).label}）", LlmDevice.NPU to "NPU", LlmDevice.CPU to "CPU"),
                    device, { device = it }, Modifier.fillMaxWidth(), fill = true,
                )
                if (device == LlmDevice.NPU && !ModelFacts.npuTested(chosen)) {
                    Text(
                        "這個模型還沒在 NPU 上實測過，可能放不進去或翻壞；失敗時會停下來，不會改用 CPU。",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (partial) {
            GroupLabel("翻哪些")
            SegmentedChoice(
                listOf(true to "全部重翻", false to "只翻剩下的"),
                all, { all = it }, Modifier.fillMaxWidth(), fill = true,
            )
        }
        Text(
            if (all || !partial) {
                (if (job.translatedCues > 0) "現在的譯文會留著，之後在「看全部內容」可以對照，也可以換回來。" else "") +
                    if (job.outputs.isNotEmpty()) "翻完後，影片旁邊的字幕檔會換成新的。" else ""
            } else {
                "翻好的 ${job.translatedCues} 句不動，後面的改用新的模型。"
            },
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )
        Button(
            onClick = {
                VideoSubtitleService.retranslate(context, job.id, chosenId, device, all || !partial)
                onDismiss()
            },
            enabled = chosen != null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (chosen != null) "用 ${chosen.shortName} 開始翻" else "開始翻") }
    }
}
