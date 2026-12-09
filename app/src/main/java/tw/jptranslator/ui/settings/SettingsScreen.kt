package tw.jptranslator.ui.settings

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.ThemeMode
import tw.jptranslator.ui.common.CrashReportDialog
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.Pill
import tw.jptranslator.ui.common.SegmentedChoice

@Composable
fun SettingsScreen() {
    val g = App.graph
    val context = LocalContext.current
    val s by g.settings.state.collectAsState()
    var showLicenses by remember { mutableStateOf(false) }
    var showCrashes by remember { mutableStateOf(false) }
    var crashes by remember { mutableStateOf<List<CrashReporter.Report>>(emptyList()) }
    val scope = rememberCoroutineScope()
    // 第一次呼叫會載入 llama.cpp 的原生函式庫，放到背景執行緒，避免卡住畫面
    val systemInfo by produceState("") { value = withContext(Dispatchers.IO) { g.llm.systemInfo() } }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Section("外觀") {
                SegmentedChoice(
                    ThemeMode.entries.map { it to it.label },
                    s.themeMode,
                    { m -> g.settings.update { it.copy(themeMode = m) } },
                    Modifier.fillMaxWidth(),
                    fill = true,
                )
            }
        }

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

        item { CloudSection(s) }

        item { CloudAsrSection(s) }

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
                Row {
                    TextButton(onClick = { showLicenses = !showLicenses }) { Text(if (showLicenses) "隱藏開放原始碼授權" else "開放原始碼授權") }
                    TextButton(onClick = {
                        scope.launch {
                            crashes = withContext(Dispatchers.IO) { runCatching { CrashReporter.all(context) }.getOrDefault(emptyList()) }
                            showCrashes = true
                        }
                    }) { Text("當機紀錄") }
                }
                if (showCrashes) {
                    if (crashes.isEmpty()) {
                        AlertDialog(
                            onDismissRequest = { showCrashes = false },
                            title = { Text("當機紀錄") },
                            text = { Text("目前沒有當機紀錄。") },
                            confirmButton = { TextButton(onClick = { showCrashes = false }) { Text("好") } },
                        )
                    } else {
                        CrashReportDialog(crashes, title = "當機紀錄（${crashes.size} 筆）") { showCrashes = false }
                    }
                }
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
    • Anthropic Java SDK（MIT License）— Claude 雲端備援
    • OkHttp（Apache License 2.0）— 其他雲端 AI（Gemini、OpenAI…）
    • Kotlin、Jetpack Compose、CameraX（Apache License 2.0）
    模型：
    • Tencent Hy-MT3（Apache License 2.0）
    • PLaMo 3 Translate（PLaMo Community License）
    • Index-Translate、Qwen3.5、Qwen3-ASR（Apache License 2.0）
    • TranslateGemma（Gemma Terms of Use）
    • SenseVoice（FunASR Model License）
    • NVIDIA Parakeet TDT-CTC 0.6B ja（CC BY 4.0）
    • FireRedASR2（Apache License 2.0）
    • OpenAI Whisper（MIT License）
    • ReazonSpeech k2 v2（Apache License 2.0）
    • Moonshine（MIT License / Moonshine Community License）
""".trimIndent()

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        GroupLabel(title, Modifier.padding(bottom = 6.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}

@Composable
internal fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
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
internal fun SecretField(label: String, value: String, onChange: (String) -> Unit) {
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
