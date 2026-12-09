package tw.jptranslator.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.ASR_PRESETS
import tw.jptranslator.core.CloudProvider
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.cloud.cloudConfig
import tw.jptranslator.ui.common.Pill

/** 設定頁的「雲端備援 AI」：選服務、填金鑰、選模型、測試連線。 */
@Composable
internal fun CloudSection(s: Settings) {
    val g = App.graph
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p = s.cloudProvider
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var loadingModels by remember { mutableStateOf(false) }
    var modelList by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(p) { testResult = null; modelList = null }

    fun setModel(id: String) = g.settings.update {
        val m = if (id.isBlank()) it.cloudModels - p else it.cloudModels + (p to id.trim())
        it.copy(cloudModels = m)
    }

    Section("雲端備援 AI") {
        Text(
            "本地模型翻不出來、或選「雲端優先」時使用；相機的「雲端精翻」也會用它。各家的金鑰分開保存，只存在這支手機的 App 私有空間。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ProviderPicker(p) { chosen -> g.settings.update { it.copy(cloudProvider = chosen) } }
        Text(p.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (p == CloudProvider.CUSTOM) {
            OutlinedTextField(
                value = s.cloudCustomBaseUrl,
                onValueChange = { v -> g.settings.update { it.copy(cloudCustomBaseUrl = v.trim()) } },
                label = { Text("API 網址（例如 http://192.168.1.10:11434/v1）") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SecretField(if (p.keyOptional) "API Key（沒有可以留空）" else "${p.shortName} API Key", s.cloudKey(p)) { v ->
            g.settings.update { it.copy(cloudKeys = it.cloudKeys + (p to v.trim())) }
        }
        if (p.keyUrl.isNotBlank()) {
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.keyUrl))) }
            }) { Text("到 ${p.shortName} 網站建立 API Key") }
        }

        Text("模型", style = MaterialTheme.typography.labelLarge)
        val current = s.cloudModelId(p)
        p.models.forEach { m ->
            Row(
                Modifier.fillMaxWidth().clickable { setModel(m.id) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = current == m.id, onClick = { setModel(m.id) })
                Column(Modifier.weight(1f)) {
                    Text(m.label)
                    Text(
                        m.note + if (!m.vision) "・不支援照片" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }
        val custom = if (p.option(current) == null) current else ""
        OutlinedTextField(
            value = custom,
            onValueChange = { v -> setModel(v) },
            label = { Text(if (p.models.isEmpty()) "模型名稱" else "其他模型（輸入名稱）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    loadingModels = true
                    testResult = null
                    scope.launch {
                        try {
                            modelList = g.cloud.listModels(s.cloudConfig(p))
                            if (modelList.isNullOrEmpty()) testResult = "沒有找到可用的模型"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            testResult = "✗ ${e.message}"
                        }
                        loadingModels = false
                    }
                },
                enabled = !loadingModels && (s.cloudKey(p).isNotBlank() || p.keyOptional),
            ) { Text("載入模型清單") }
            OutlinedButton(
                onClick = {
                    testing = true
                    testResult = null
                    scope.launch {
                        testResult = try {
                            val out = g.cloud.test(s.cloudConfig(p))
                            "✓ 連線成功：ありがとうございます → ${g.openCC.s2twp(out)}"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            "✗ ${e.message}"
                        }
                        testing = false
                    }
                },
                enabled = s.cloudReady && !testing,
            ) { Text("測試連線") }
            if (testing || loadingModels) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
        testResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }

    modelList?.takeIf { it.isNotEmpty() }?.let { list ->
        AlertDialog(
            onDismissRequest = { modelList = null },
            title = { Text("${p.shortName} 可用的模型") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(list) { id ->
                        Text(
                            id,
                            Modifier.fillMaxWidth().clickable { setModel(id); modelList = null }.padding(vertical = 10.dp),
                            color = if (id == s.cloudModelId(p)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { modelList = null }) { Text("關閉") } },
        )
    }
}

@Composable
private fun ProviderPicker(selected: CloudProvider, onSelect: (CloudProvider) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedCard(Modifier.fillMaxWidth().clickable { open = true }) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("雲端服務", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                    Text(selected.label, style = MaterialTheme.typography.titleMedium)
                }
                Icon(Icons.Outlined.ArrowDropDown, null)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            CloudProvider.entries.forEach { p ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(p.label)
                            Text(p.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                        }
                    },
                    onClick = { onSelect(p); open = false },
                )
            }
        }
    }
}

/** 設定頁的「雲端語音辨識（選用）」。 */
@Composable
internal fun CloudAsrSection(s: Settings) {
    val g = App.graph
    Section("雲端語音辨識（選用）") {
        Text(
            "本地語音模型無法使用、或選「雲端優先」時，改用相容 OpenAI 的語音辨識 API。金鑰留空時，會共用上面同一家服務的金鑰。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SwitchRow("啟用雲端語音辨識", s.cloudAsrEnabled) { v -> g.settings.update { it.copy(cloudAsrEnabled = v) } }
        if (s.cloudAsrEnabled) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ASR_PRESETS.forEach { preset ->
                    Pill(
                        preset.label,
                        s.cloudAsrBaseUrl.trimEnd('/') == preset.baseUrl,
                        { g.settings.update { it.copy(cloudAsrBaseUrl = preset.baseUrl, cloudAsrModel = preset.model) } },
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            ASR_PRESETS.firstOrNull { s.cloudAsrBaseUrl.trimEnd('/') == it.baseUrl }?.let {
                Text("${it.label}：${it.note}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
            OutlinedTextField(
                value = s.cloudAsrBaseUrl,
                onValueChange = { v -> g.settings.update { it.copy(cloudAsrBaseUrl = v.trim()) } },
                label = { Text("API 網址") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            SecretField("API Key（留空 = 共用翻譯服務的金鑰）", s.cloudAsrApiKey) { v ->
                g.settings.update { it.copy(cloudAsrApiKey = v.trim()) }
            }
            OutlinedTextField(
                value = s.cloudAsrModel,
                onValueChange = { v -> g.settings.update { it.copy(cloudAsrModel = v.trim()) } },
                label = { Text("模型名稱") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
