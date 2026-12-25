package tw.jptranslator.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.engine.llm.LlmBudget
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.Recommended
import tw.jptranslator.ui.common.EngineInfo
import tw.jptranslator.ui.common.TextButton
import androidx.compose.material3.FilledTonalButton
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.shortModelName
import tw.jptranslator.ui.common.EngineSheet
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.common.SwitchRow
import tw.jptranslator.ui.theme.stateColors
import tw.jptranslator.ui.theme.styleShape

/**
 * 「設定 → 用途」：五種用法各自用哪些模型（自動挑的或指定的）、哪些已經在記憶體裡。
 * 點一張卡片就能換那種用法的模型。最下面是「記憶體裡同時留幾個翻譯模型」。
 */
@Composable
fun UsesScreen() {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    var editing by remember { mutableStateOf<UseCase?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text(
                "每一種用法最適合的模型不一樣：對話要兩個方向都會又要快、看漫畫要懂口語、影片轉字幕不趕時間可以用最準的。" +
                    "「自動」會從已經下載的模型裡，替每一種用法挑最適合的；也可以點卡片自己指定。" +
                    "常用的幾個模型會同時留在記憶體裡，換分頁時不用重新載入；要換成還沒載入的模型時，會先用已經載入的頂著翻，在背景載好再換過去。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item { RecommendedCard() }
        items(UseCase.entries.toList(), key = { it.name }) { u -> UseCaseCard(u) { editing = u } }
        item { MemorySection() }
    }

    editing?.let { u -> EngineSheet(u, onDismiss = { editing = null }) }
}

@Composable
private fun UseCaseCard(useCase: UseCase, onClick: () -> Unit) {
    val g = App.graph
    val scheme = MaterialTheme.colorScheme
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val loaded by g.llm.loaded.collectAsState()
    @Suppress("UNUSED_VARIABLE")
    val placements by g.llm.placements.collectAsState()
    val shape = styleShape(6.dp)
    val missing = remember(states, useCase) { g.models.missing(Recommended.ids(useCase)) }
    val custom = settings.modeModels.keys.any { it.startsWith("${useCase.name}.") } || settings.pinnedDevice(useCase) != null
    val rows = remember(settings, states, useCase) {
        ModePlan.slots(useCase).map { slot -> slot to g.chooser.choose(useCase, slot) }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surfaceContainerLow)
            .border(BorderStroke(1.dp, scheme.outlineVariant), shape)
            .clickable(role = Role.Button, onClickLabel = "換${useCase.label}用的模型", onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(useCase.label, style = MaterialTheme.typography.titleMedium)
                Text(useCase.blurb, style = MaterialTheme.typography.labelMedium, color = scheme.outline)
                Text("建議：${Recommended.why(useCase)}", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = scheme.outline)
        }
        Spacer(Modifier.height(8.dp))
        for ((slot, choice) in rows) {
            val spec = choice.spec
            val cloudOnly = slot.kind == ModelKind.LLM && settings.engineMode == EngineMode.CLOUD_ONLY
            Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(slot.label, Modifier.width(72.dp), style = MaterialTheme.typography.labelMedium, color = scheme.outline)
                // 翻譯模型已經在記憶體裡的，前面一顆綠點
                val inMemory = slot.kind == ModelKind.LLM && spec != null && spec.name in loaded
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (inMemory) stateColors.ok else androidx.compose.ui.graphics.Color.Transparent),
                )
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    val isRec = spec != null && spec.id == Recommended.model(useCase, slot)
                    Text(
                        when {
                            cloudOnly -> "只用雲端"
                            spec == null -> "還沒有下載"
                            choice.pinned -> "${spec.shortName}（指定）"
                            isRec -> "${spec.shortName}（建議）"
                            else -> "${spec.shortName}（自動）"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (choice.pinned) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (spec == null && !cloudOnly) scheme.error else scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // 用什麼推論、在哪個硬體上算
                    if (spec != null && !cloudOnly) {
                        Text(
                            EngineInfo.runtimeAndHardware(spec, useCase),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.outline,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        // 建議的模型還沒下載完：一鍵下載這個用法的建議組合
        if (missing.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "建議的 ${missing.joinToString("、") { it.shortName }} 還沒下載（${ModelManager.formatBytes(missing.sumOf { it.totalBytes })}）",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = { g.models.downloadAll(Recommended.ids(useCase)) }) { Text("一鍵下載") }
            }
        }
        if (custom) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("有自己指定的模型或執行位置", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = scheme.outline)
                TextButton(onClick = {
                    g.settings.update { s ->
                        ModePlan.slots(useCase).fold(s) { acc, slot -> acc.withPinned(useCase, slot, null) }.withDevice(useCase, null)
                    }
                }) { Text("改回建議") }
            }
        }
    }
}

/** 最上面：建議組合的說明、一鍵下載全部、全部改回建議。 */
@Composable
private fun RecommendedCard() {
    val g = App.graph
    val scheme = MaterialTheme.colorScheme
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val missing = remember(states) { g.models.missing(Recommended.allIds()) }
    val downloading = states.values.count { it is InstallState.Downloading }
    val shape = styleShape(6.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surfaceContainerLowest)
            .border(BorderStroke(2.dp, scheme.primary), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("建議組合", style = MaterialTheme.typography.titleMedium)
        Text(
            "依 ROG Phone 9 實測，替每一種用法搭好模型和硬體：一句一句來的（對話、字幕）翻譯放 NPU，" +
                "整頁很多句的（相機、螢幕）用 CPU 同時翻好幾句。下面每張卡片都寫了用什麼模型、什麼推論、在哪個硬體上算。",
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
        if (missing.isNotEmpty()) {
            FilledTonalButton(onClick = { g.models.downloadAll(Recommended.allIds()) }, modifier = Modifier.fillMaxWidth()) {
                Text("一鍵下載全部建議模型（還要 ${ModelManager.formatBytes(missing.sumOf { it.totalBytes })}）")
            }
            Text(
                "要下載：${missing.joinToString("、") { it.shortName }}。建議連 Wi-Fi；可以在背景下載，中斷了會續傳。",
                style = MaterialTheme.typography.labelSmall,
                color = scheme.outline,
            )
        } else {
            Text("建議的模型都下載好了。", style = MaterialTheme.typography.bodySmall, color = stateColors.ok)
        }
        if (downloading > 0) Text("下載中：$downloading 個", style = MaterialTheme.typography.labelSmall, color = scheme.outline)
        if (settings.modeModels.isNotEmpty() || settings.modeDevices.isNotEmpty()) {
            TextButton(onClick = { g.settings.update { it.resetToRecommended() } }) { Text("全部改回建議（清掉自己指定的模型與執行位置）") }
        }
    }
}

/** 記憶體裡同時留幾個翻譯模型、換模型時要不要先用已載入的頂著。 */
@Composable
private fun MemorySection() {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val loaded by g.llm.loaded.collectAsState()
    val auto = remember { LlmBudget.forDevice(g.totalMemBytes) }
    val gb = g.totalMemBytes / (1L shl 30).toDouble()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GroupLabel("記憶體")
        Text(
            "同時留在記憶體裡的翻譯模型（這支手機約 ${"%.0f".format(gb)} GB）",
            style = MaterialTheme.typography.bodyMedium,
        )
        SegmentedChoice(
            listOf(0 to "自動（${auto.maxModels} 個）", 1 to "1 個", 2 to "2 個", 3 to "3 個"),
            settings.llmKeepLoaded.takeIf { it in 0..3 } ?: 0,
            { n -> g.settings.update { it.copy(llmKeepLoaded = n) } },
            Modifier.fillMaxWidth(),
            fill = true,
        )
        Text(
            "留越多個，換分頁越不用等，但其他 App 可以用的記憶體越少。自動是加起來不超過手機記憶體的三分之一左右；" +
                "系統說記憶體不夠時會自動只留一個。" +
                if (loaded.isNotEmpty()) "\n現在記憶體裡：${loaded.joinToString("、") { shortModelName(it) }}" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SwitchRow(
            "換模型時不用等",
            settings.llmBackgroundLoad,
            { on -> g.settings.update { it.copy(llmBackgroundLoad = on) } },
            body = "要用的模型還沒載入時，先用已經載入的模型翻，同時在背景載入，載好之後的句子就換過去。" +
                "關掉的話會等最適合的模型載好才開始翻。影片轉字幕一律等最適合的模型。",
        )
    }
}
