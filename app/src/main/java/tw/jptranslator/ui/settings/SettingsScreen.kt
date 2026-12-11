package tw.jptranslator.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import tw.jptranslator.core.AppStyle
import tw.jptranslator.ui.theme.Seal
import tw.jptranslator.ui.theme.StylePreview
import tw.jptranslator.ui.theme.styleShape
import android.content.Intent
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import tw.jptranslator.ui.common.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
import tw.jptranslator.engine.asr.AsrAccel
import tw.jptranslator.engine.llm.LlmDevice
import tw.jptranslator.ui.common.CrashReportDialog
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.OptionRow
import tw.jptranslator.ui.common.Pill
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.theme.paper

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
                StylePicker(s.style) { picked -> g.settings.update { it.copy(style = picked) } }
                Spacer(Modifier.height(12.dp))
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
                    OptionRow(mode.label, s.engineMode == mode, { g.settings.update { it.copy(engineMode = mode) } }, body = mode.description)
                }
            }
        }

        item {
            Section("本地翻譯的執行位置") {
                val npuError by g.llmBackend.npuError.collectAsState()
                if (!g.llmBackend.npuBundled) {
                    Text(
                        "這個版本只有 CPU。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LlmDevice.entries.forEach { d ->
                        OptionRow(d.label, s.llmDevice == d, { g.settings.update { it.copy(llmDevice = d) } }, body = d.blurb)
                    }
                    Text(
                        "模型檔不變，不用重新下載；換了之後下次翻譯時自動重新載入。ROG Phone 9 實測一句：CPU 約 0.6 秒、NPU 約 0.4 秒；" +
                            "NPU 第一個字比較慢（約 0.25 秒）、比較耗電（約 13 W 對 10 W）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (g.npuCrashedLastTime && s.llmDevice == LlmDevice.AUTO) {
                        Text(
                            "上次在 NPU 上翻譯時 App 被關閉，這次先用 CPU。重新開 App 會再試 NPU。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    npuError?.let {
                        Text(
                            (if (s.llmDevice == LlmDevice.AUTO) "NPU 不能用，已改用 CPU：" else "NPU 不能用：") + it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }

        if (g.accelAsrBundled) item {
            Section("SenseVoice NPU 版的執行位置") {
                Text(
                    "只影響「SenseVoice Small（NPU／GPU 版）」這個語音模型（在模型頁下載，約 940 MB）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                AsrAccel.entries.forEach { a ->
                    OptionRow(a.label, s.asrAccel == a, { g.settings.update { it.copy(asrAccel = a) } }, body = a.blurb)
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

        item { GlossarySection() }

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
                    "ROG Phone 9 建議先用下面的「測速」實測一次，再套用最快的組合。改了之後下次翻譯時會自動生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchRow(
                    "手機變熱時提醒",
                    s.heatReminder,
                    "手機變熱時，螢幕翻譯和相機的即時翻譯會自動放慢，很熱時先暫停、降溫後自動繼續。開著的話會跳提醒，螢幕翻譯的提醒可以一鍵結束翻譯。",
                ) { v -> g.settings.update { it.copy(heatReminder = v) } }
                Text("翻譯模型執行緒：${s.llmThreads}", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = s.llmThreads.toFloat(),
                    onValueChange = { v -> g.settings.update { it.copy(llmThreads = v.toInt()) } },
                    valueRange = 2f..8f,
                    steps = 5,
                )
                Text("畫面上有很多句時，同時翻幾句", style = MaterialTheme.typography.bodyMedium)
                SegmentedChoice(
                    listOf(1 to "1 句", 2 to "2 句", 4 to "4 句", 8 to "8 句"),
                    s.llmParallel,
                    { n -> g.settings.update { it.copy(llmParallel = n) } },
                    Modifier.fillMaxWidth(),
                    fill = true,
                )
                Text(
                    "同時翻比較多句，整頁翻完比較快（漫畫、選單特別有感）；每一句各自會慢一點。對話和字幕一次只有一句，不受影響。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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

        item { SpeedTestSection() }

        item { SelfTestSection() }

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
    • Qualcomm GenieX（BSD-3-Clause＋Qualcomm 條款）— NPU 上的翻譯模型推論（內含 llama.cpp Hexagon 版）
    • sherpa-onnx（Apache License 2.0）— 本地語音辨識與 VAD
    • ONNX Runtime（MIT License）— 含 QNN 執行方式（NPU／GPU 語音辨識）
    • Qualcomm AI Engine Direct（QNN）執行函式庫（Qualcomm 條款）— NPU／GPU 語音辨識
    • Silero VAD（MIT License）
    • OpenCC（Apache License 2.0）— 簡繁與台灣用語轉換字典
    • Google ML Kit Text Recognition — 離線文字辨識（內建）
    • PP-OCRv6（Apache License 2.0，百度 PaddlePaddle／PaddleOCR）— 離線文字辨識（另外下載）
    • Anthropic Java SDK（MIT License）— Claude 雲端備援
    • OkHttp（Apache License 2.0）— 其他雲端 AI（Gemini、OpenAI…）
    • Kotlin、Jetpack Compose、CameraX（Apache License 2.0）
    模型：
    • Tencent Hy-MT3（Apache License 2.0）
    • PLaMo 3 Translate（PLaMo Community License：個人、非商業使用免費）
    • Index-Translate、Qwen3.5、Qwen3-ASR（Apache License 2.0）
    • Gemma 4（Apache License 2.0）
    • TranslateGemma（Gemma Terms of Use）
    • SakuraLLM GalTransl v4（CC BY-NC-SA 4.0：限非商業使用）
    • SenseVoice（FunASR Model License）
    • NVIDIA Parakeet TDT-CTC 0.6B ja（CC BY 4.0）
    • FireRedASR2、X-ASR、Cohere Transcribe（Apache License 2.0）
    • OpenAI Whisper（MIT License）
    • ReazonSpeech k2 v2（Apache License 2.0）
    • Moonshine 日文模型（Moonshine Community License：限非商業使用）
""".trimIndent()

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        GroupLabel(title, Modifier.padding(bottom = 6.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .paper(color = MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}

@Composable
internal fun SwitchRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    tw.jptranslator.ui.common.SwitchRow(title, checked, onChange, body = subtitle)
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

/** 選介面風格：兩排各兩張縮圖，每張用那個風格自己的顏色和形狀畫；選到的那張有粗框和標籤。點了馬上換。 */
@Composable
private fun StylePicker(selected: AppStyle, onPick: (AppStyle) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (row in AppStyle.entries.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (style in row) {
                    val on = style == selected
                    val shape = styleShape(6.dp)
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(shape)
                            .background(scheme.surfaceContainerLowest)
                            .border(BorderStroke(if (on) 2.dp else 1.dp, if (on) scheme.primary else scheme.outlineVariant), shape)
                            .selectable(on, role = Role.RadioButton) { onPick(style) },
                    ) {
                        StylePreview(style, Modifier.fillMaxWidth())
                        Box(Modifier.fillMaxWidth().height(1.dp).background(scheme.outlineVariant))
                        Column(Modifier.padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    style.label,
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = scheme.onSurface,
                                    maxLines = 1,
                                )
                                if (on) {
                                    Seal(
                                        "選",
                                        Modifier.semantics { contentDescription = "使用中" },
                                        filled = true,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                            Text(
                                style.blurb,
                                Modifier.padding(top = 3.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
