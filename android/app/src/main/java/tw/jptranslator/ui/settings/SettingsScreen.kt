package tw.jptranslator.ui.settings

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.core.CloudModel
import tw.jptranslator.core.EngineMode
import tw.jptranslator.ui.common.Pill

@Composable
fun SettingsScreen() {
    val g = App.graph
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by g.settings.state.collectAsState()
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var showLicenses by remember { mutableStateOf(false) }
    val systemInfo = remember { g.llm.systemInfo() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text("設定", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }

        item {
            Section("翻譯模式") {
                EngineMode.entries.forEach { mode ->
                    Row(
                        Modifier.fillMaxWidth().clickable { g.settings.update { it.copy(engineMode = mode) } }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.engineMode == mode, onClick = { g.settings.update { it.copy(engineMode = mode) } })
                        Column {
                            Text(mode.label, style = MaterialTheme.typography.titleSmall)
                            Text(mode.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        item {
            Section("雲端備援：Claude") {
                Text(
                    "到 console.anthropic.com 建立 API Key 貼在這裡。金鑰只存在這支手機的 App 私有空間。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SecretField("Claude API Key", s.claudeApiKey) { v -> g.settings.update { it.copy(claudeApiKey = v.trim()) } }
                Text("雲端模型", style = MaterialTheme.typography.labelLarge)
                CloudModel.entries.forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable { g.settings.update { it.copy(cloudModel = m) } },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.cloudModel == m, onClick = { g.settings.update { it.copy(cloudModel = m) } })
                        Text(m.label, Modifier.weight(1f))
                        Text(m.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = {
                            testing = true
                            testResult = null
                            scope.launch {
                                testResult = try {
                                    g.cloud.test(s.claudeApiKey, s.cloudModel)
                                    "✓ 連線成功"
                                } catch (e: Exception) {
                                    "✗ ${e.message}"
                                }
                                testing = false
                            }
                        },
                        enabled = s.claudeApiKey.isNotBlank() && !testing,
                    ) { Text("測試連線") }
                    Spacer(Modifier.padding(4.dp))
                    if (testing) CircularProgressIndicator(Modifier.height(20.dp))
                    testResult?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }

        item {
            Section("雲端語音辨識（選用）") {
                Text(
                    "本地語音模型無法使用、或選「雲端優先」時，改用相容 OpenAI 的語音辨識 API（例如 OpenAI Whisper、Groq）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchRow("啟用雲端語音辨識", s.cloudAsrEnabled) { v -> g.settings.update { it.copy(cloudAsrEnabled = v) } }
                if (s.cloudAsrEnabled) {
                    OutlinedTextField(
                        value = s.cloudAsrBaseUrl,
                        onValueChange = { v -> g.settings.update { it.copy(cloudAsrBaseUrl = v.trim()) } },
                        label = { Text("API 網址") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SecretField("API Key", s.cloudAsrApiKey) { v -> g.settings.update { it.copy(cloudAsrApiKey = v.trim()) } }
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

        item {
            Section("中文輸出") {
                SwitchRow(
                    "一律轉成台灣正體字與用語",
                    s.forceTaiwanChinese,
                    "用 OpenCC 把簡體、大陸用語轉成台灣用語（例如 软件→軟體、出租车→計程車）",
                ) { v -> g.settings.update { it.copy(forceTaiwanChinese = v) } }
            }
        }

        item {
            Section("語音") {
                SwitchRow("自動念出日文譯文", s.autoSpeak, "說中文後，自動把日文翻譯念給對方聽") { v ->
                    g.settings.update { it.copy(autoSpeak = v) }
                }
                Text("語速：${"%.1f".format(s.speechRate)}×", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = s.speechRate,
                    onValueChange = { v -> g.settings.update { it.copy(speechRate = (v * 10).toInt() / 10f) } },
                    valueRange = 0.5f..1.5f,
                )
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                }) { Text("開啟系統文字轉語音設定（下載日文／中文語音）") }
            }
        }

        item {
            Section("效能") {
                Text(
                    "ROG Phone 9 建議：翻譯 6 執行緒、語音 4 執行緒。改了之後下次翻譯時會自動重新載入模型。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("翻譯模型執行緒：${s.llmThreads}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = s.llmThreads.toFloat(),
                    onValueChange = { v -> g.settings.update { it.copy(llmThreads = v.toInt()) } },
                    valueRange = 2f..8f,
                    steps = 5,
                )
                Text("語音辨識執行緒：${s.asrThreads}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = s.asrThreads.toFloat(),
                    onValueChange = { v -> g.settings.update { it.copy(asrThreads = v.toInt()) } },
                    valueRange = 1f..8f,
                    steps = 6,
                )
                Text("翻譯模型上下文長度", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2048, 4096, 8192).forEach { n ->
                        Pill("$n", s.llmContext == n, { g.settings.update { it.copy(llmContext = n) } })
                    }
                }
            }
        }

        item {
            Section("關於") {
                Text("旅日翻譯 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
                if (systemInfo.isNotBlank()) {
                    Text(systemInfo, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                }
                TextButton(onClick = { showLicenses = !showLicenses }) { Text(if (showLicenses) "隱藏開放原始碼授權" else "開放原始碼授權") }
                if (showLicenses) {
                    Text(LICENSES, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private val LICENSES = """
    • llama.cpp（MIT License）— 本地翻譯模型推論
    • sherpa-onnx（Apache License 2.0）— 本地語音辨識與 VAD
    • ONNX Runtime（MIT License）
    • Silero VAD（MIT License）
    • OpenCC（Apache License 2.0）— 簡繁與台灣用語轉換字典
    • Google ML Kit Text Recognition — 離線文字辨識
    • Anthropic Java SDK（MIT License）— 雲端備援
    • OkHttp（Apache License 2.0）、Kotlin、Jetpack Compose、CameraX（Apache License 2.0）
    模型：
    • Tencent HY-MT1.5（Tencent HY Community License）
    • Qwen3.5、Qwen3-ASR（Apache License 2.0）
    • TranslateGemma（Gemma Terms of Use）
    • SenseVoice（FunASR Model License）
    • ReazonSpeech k2 v2（Apache License 2.0）
    • Moonshine（MIT License / Moonshine Community License）
""".trimIndent()

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked, onChange)
    }
}

@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (visible) "隱藏" else "顯示")
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}
