package tw.jptranslator.ui.models

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelKind
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.shortModelName
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.engine.EngineSheet
import tw.jptranslator.ui.engine.Feature
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.extended

internal fun kindLabel(kind: ModelKind): String = when (kind) {
    ModelKind.LLM -> "翻譯模型"
    ModelKind.ASR -> "語音辨識模型"
    ModelKind.OCR -> "文字辨識模型"
}

/**
 * 設定 → 模型。由上到下：
 * 1. 建議的模型：照「功能」列，缺的按一下就下載（和第一次使用時勾選的是同一份）。
 * 2. 各功能使用的模型：點了打開那個功能的引擎面板。
 * 3. 模型庫：三類模型的完整清單。
 */
@Composable
fun ModelsScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    val loaded by g.llm.loaded.collectAsState()
    var sheetFor by remember { mutableStateOf<UseCase?>(null) }

    val free = remember(states) { g.models.freeBytes() }
    val used = remember(states, models) { models.filter { !it.bundled && states[it.id] == InstallState.Installed }.sumOf { it.totalBytes } }
    val allMissing = remember(states) { g.models.missing(Feature.ids(Feature.entries)) }

    SubPage("模型", onBack = nav.back) {
        SettingsGroup(
            "建議的模型",
            footer = "照功能下載：模型由 App 依功能自動挑，重複用到的只下載一次。" +
                "已下載 ${ModelManager.formatBytes(used)}・手機剩餘 ${ModelManager.formatBytes(free)}",
        ) {
            Feature.entries.forEach { f ->
                val missing = remember(states, f) { g.models.missing(f.ids()) }
                val downloading = missing.filter { states[it.id] is InstallState.Downloading }
                SettingsItem(
                    f.label,
                    icon = f.icon,
                    body = when {
                        missing.isEmpty() -> "已就緒"
                        downloading.isNotEmpty() -> "下載中：${downloading.joinToString("、") { it.shortName }}"
                        else -> "還需要 ${missing.joinToString("、") { it.shortName }}"
                    },
                    trailing = {
                        when {
                            missing.isEmpty() -> Icon(Icons.Outlined.CheckCircle, "已就緒", tint = MaterialTheme.extended.success)
                            downloading.isNotEmpty() -> {
                                val done = downloading.sumOf { (states[it.id] as? InstallState.Downloading)?.downloaded ?: 0L }
                                val total = downloading.sumOf { it.totalBytes }.coerceAtLeast(1)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text("${(done * 100 / total).toInt()}%", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            else -> FilledTonalButton(onClick = { g.models.downloadAll(f.ids()) }) {
                                Text(ModelManager.formatBytes(missing.sumOf { it.totalBytes }))
                            }
                        }
                    },
                )
            }
            if (allMissing.size > 1 && allMissing.none { states[it.id] is InstallState.Downloading }) {
                Row(Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 8.dp)) {
                    Button(onClick = { g.models.downloadAll(Feature.ids(Feature.entries)) }, Modifier.weight(1f)) {
                        Text("全部下載（${ModelManager.formatBytes(allMissing.sumOf { it.totalBytes })}）")
                    }
                }
            }
        }

        SettingsGroup(
            "各功能使用的模型",
            footer = if (loaded.isEmpty()) null else "已經載入記憶體：${loaded.joinToString("、") { shortModelName(it) }}",
        ) {
            UseCase.entries.forEach { u ->
                val line = remember(settings, states, u) {
                    ModePlan.slots(u).map { slot ->
                        val c = g.chooser.choose(u, slot)
                        (c.spec?.shortName ?: "沒有${slot.label}") + if (c.pinned) "（指定）" else ""
                    }.distinct().joinToString("・")
                }
                SettingsItem(u.label, body = line, onClick = { sheetFor = u })
            }
            if (settings.modeModels.isNotEmpty() || settings.modeDevices.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    TextButton(onClick = { g.settings.update { it.resetToRecommended() } }) { Text("全部改回自動") }
                }
            }
        }

        SettingsGroup("模型庫", footer = "所有可以下載的模型。下載、刪除、看每個模型的說明都在這裡。") {
            listOf(
                ModelKind.LLM to Icons.Outlined.Translate,
                ModelKind.ASR to Icons.Outlined.GraphicEq,
                ModelKind.OCR to Icons.Outlined.DocumentScanner,
            ).forEach { (kind, icon) ->
                val count = models.count { it.kind == kind && !it.bundled && states[it.id] == InstallState.Installed }
                SettingsItem(
                    kindLabel(kind),
                    icon = icon,
                    value = if (count > 0) "已下載 $count 個" else "尚未下載",
                    onClick = { nav.openModels(kind) },
                )
            }
        }
        HelpText(
            "模型下載後存在手機裡，翻譯時不需要網路。解除安裝 App 時會一起刪除。",
            Modifier.padding(horizontal = PagePadding + 8.dp),
        )
    }

    sheetFor?.let { u -> EngineSheet(u, onDismiss = { sheetFor = null }) }
}
