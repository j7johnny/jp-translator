package tw.jptranslator.ui.settings

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.R
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.ThemeMode
import tw.jptranslator.engine.llm.LlmBudget
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.shortModelName
import tw.jptranslator.ui.common.CrashReportDialog
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.RadioItem
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SliderItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.nav.Page
import tw.jptranslator.ui.nav.Route

/*
 * 設定：首頁是一張清單，每一項推進去一個主題的子頁。
 * 加設定時先想它屬於哪個主題；日常會調的放前面的頁，開發、除錯用的放「診斷與實驗」。
 */

/** 設定首頁。 */
@Composable
fun SettingsHome() {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    val models by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()
    val installed = models.count { !it.bundled && states[it.id] == InstallState.Installed }
    fun open(page: Page) = nav.open(Route(page))

    SubPage("設定", onBack = nav.back) {
        SettingsGroup {
            SettingsItem(
                "模型", icon = Icons.Outlined.Memory,
                body = if (installed > 0) "已下載 $installed 個・各功能用哪個模型" else "還沒下載模型",
                onClick = { open(Page.MODELS) },
            )
            SettingsItem(
                "翻譯引擎", icon = Icons.AutoMirrored.Outlined.AltRoute,
                body = s.engineMode.label + if (s.cloudReady) "・雲端：${s.cloudLabel}" else "・未設定雲端",
                onClick = { open(Page.ENGINE) },
            )
            SettingsItem("語言與用語", icon = Icons.Outlined.Language, body = "台灣用語、名詞表", onClick = { open(Page.LANGUAGE) })
            SettingsItem(
                "朗讀", icon = Icons.AutoMirrored.Outlined.VolumeUp,
                body = (if (s.autoSpeak) "自動朗讀" else "不自動朗讀") + "・語速 ${"%.1f".format(s.speechRate)}×",
                onClick = { open(Page.SPEECH) },
            )
        }
        SettingsGroup {
            SettingsItem(
                "外觀", icon = Icons.Outlined.Palette,
                body = s.themeMode.label + if (s.dynamicColor) "・跟隨系統色彩" else "",
                onClick = { open(Page.APPEARANCE) },
            )
            SettingsItem("效能", icon = Icons.Outlined.Speed, body = "執行緒、記憶體、過熱提醒", onClick = { open(Page.PERFORMANCE) })
            SettingsItem("診斷與實驗", icon = Icons.Outlined.BugReport, body = "測速、自我測試、實驗功能、當機紀錄", onClick = { open(Page.DIAGNOSTICS) })
            SettingsItem("關於", icon = Icons.Outlined.Info, body = "版本 ${BuildConfig.VERSION_NAME}", onClick = { open(Page.ABOUT) })
        }
    }
}

/** 翻譯引擎：本機和雲端誰先用、雲端服務與金鑰、雲端語音辨識。 */
@Composable
fun EngineSettingsScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    val npuError by g.llmBackend.npuError.collectAsState()
    SubPage("翻譯引擎", onBack = nav.back) {
        SettingsGroup("翻譯來源", footer = "所有功能共用。每個功能用哪個本機模型，在那一頁上方的引擎晶片裡換。") {
            EngineMode.entries.forEach { mode ->
                RadioItem(mode.label, s.engineMode == mode, { g.settings.update { it.copy(engineMode = mode) } }, body = mode.description)
            }
        }
        if (g.npuCrashedLastTime) {
            Banner(
                "剛載入不久就出事的模型，這次先改用 CPU；已經順利翻了很多次才發生的，照樣用 NPU。",
                Modifier.padding(horizontal = PagePadding),
                tone = Tone.WARNING,
                title = "上次在 NPU 上翻譯時 App 被關閉",
            )
        }
        npuError?.let {
            Banner(it, Modifier.padding(horizontal = PagePadding), tone = Tone.WARNING, title = "NPU 最近一次的錯誤（已改用 CPU）")
        }
        CloudSection(s)
        CloudAsrSection(s)
    }
}

/** 語言與用語：譯文的用語、名詞表。 */
@Composable
fun LanguageSettingsScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    SubPage("語言與用語", onBack = nav.back) {
        SettingsGroup("中文譯文") {
            SwitchItem(
                "轉成台灣正體字與用語",
                s.forceTaiwanChinese,
                { v -> g.settings.update { it.copy(forceTaiwanChinese = v) } },
                body = "簡體字、其他地區的用語自動換成台灣的寫法（例如 软件→軟體、出租车→計程車）",
            )
        }
        GlossarySection()
    }
}

/** 朗讀。 */
@Composable
fun SpeechSettingsScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val s by g.settings.state.collectAsState()
    SubPage("朗讀", onBack = nav.back) {
        SettingsGroup {
            SwitchItem(
                "對話時自動朗讀譯文",
                s.autoSpeak,
                { v -> g.settings.update { it.copy(autoSpeak = v) } },
                body = "你說完之後，把翻好的外語念給對方聽",
            )
            SliderItem(
                "語速",
                s.speechRate,
                { v -> g.settings.update { it.copy(speechRate = (v * 10).toInt() / 10f) } },
                0.5f..1.5f,
                valueLabel = "${"%.1f".format(s.speechRate)}×",
                steps = 9,
            )
        }
        SettingsGroup(footer = "朗讀用的是手機的文字轉語音。沒有聲音時，到系統設定下載那種語言的語音資料。") {
            SettingsItem(
                "系統的文字轉語音設定",
                body = "下載語音、換聲音",
                onClick = { runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) } },
            )
        }
    }
}

/** 外觀。 */
@Composable
fun AppearanceScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    SubPage("外觀", onBack = nav.back) {
        SettingsGroup {
            ChoiceItem(
                "深淺色",
                ThemeMode.entries.map { it to it.label },
                s.themeMode,
                { m -> g.settings.update { it.copy(themeMode = m) } },
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SwitchItem(
                    "跟隨系統色彩",
                    s.dynamicColor,
                    { v -> g.settings.update { it.copy(dynamicColor = v) } },
                    body = "用手機桌布的顏色（Material You）；關掉用 App 自己的配色",
                )
            }
        }
        HelpText(
            "螢幕翻譯的浮動按鈕、字幕的樣子，在「螢幕」「字幕」那兩頁調整。",
            Modifier.padding(horizontal = PagePadding + 8.dp),
        )
    }
}

/** 效能：執行緒、同時翻幾句、記憶體、過熱提醒。 */
@Composable
fun PerformanceScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    val loaded by g.llm.loaded.collectAsState()
    val auto = remember { LlmBudget.forDevice(g.totalMemBytes) }
    val gb = g.totalMemBytes / (1L shl 30).toDouble()
    SubPage("效能", onBack = nav.back) {
        SettingsGroup("發熱") {
            SwitchItem(
                "手機變熱時提醒",
                s.heatReminder,
                { v -> g.settings.update { it.copy(heatReminder = v) } },
                body = "變熱時即時翻譯會自動放慢，很熱時先暫停、降溫後繼續。開著會跳提醒",
            )
        }
        SettingsGroup(
            "記憶體",
            footer = "留越多個，換功能時越不用等，但其他 App 可以用的記憶體越少。系統記憶體不夠時會自動只留一個。" +
                if (loaded.isNotEmpty()) "\n現在記憶體裡：${loaded.joinToString("、") { shortModelName(it) }}" else "",
        ) {
            ChoiceItem(
                "同時留在記憶體裡的翻譯模型",
                listOf(0 to "自動", 1 to "1 個", 2 to "2 個", 3 to "3 個"),
                s.llmKeepLoaded.takeIf { it in 0..3 } ?: 0,
                { n -> g.settings.update { it.copy(llmKeepLoaded = n) } },
                body = "這支手機約 ${"%.0f".format(gb)} GB",
            )
            SwitchItem(
                "換模型時不用等",
                s.llmBackgroundLoad,
                { on -> g.settings.update { it.copy(llmBackgroundLoad = on) } },
                body = "要用的模型還沒載入時，先用已經載入的翻，同時在背景載入",
            )
        }
        SettingsGroup("運算", footer = "不確定就先到「診斷與實驗」跑一次測速，再照結果調整。改了之後下次翻譯時生效。") {
            SliderItem(
                "翻譯模型執行緒（CPU）",
                s.llmThreads.toFloat(),
                { v -> g.settings.update { it.copy(llmThreads = v.toInt()) } },
                2f..8f,
                valueLabel = "${s.llmThreads}",
                steps = 5,
            )
            ChoiceItem(
                "同時翻幾句（CPU）",
                listOf(1 to "1", 2 to "2", 4 to "4", 8 to "8"),
                s.llmParallel,
                { n -> g.settings.update { it.copy(llmParallel = n) } },
                body = "畫面上有很多句時整頁比較快翻完；對話和字幕一次一句，不受影響",
            )
            SliderItem(
                "語音辨識執行緒",
                s.asrThreads.toFloat(),
                { v -> g.settings.update { it.copy(asrThreads = v.toInt()) } },
                1f..8f,
                valueLabel = "${s.asrThreads}",
                steps = 6,
            )
            ChoiceItem(
                "翻譯模型一次能讀多長",
                listOf(2048 to "2048", 4096 to "4096", 8192 to "8192"),
                s.llmContext,
                { n -> g.settings.update { it.copy(llmContext = n) } },
                body = "上下文長度（token）。越長越吃記憶體",
            )
        }
    }
}

/** 診斷與實驗：測速、自我測試、實驗功能、當機紀錄。平常用不到。 */
@Composable
fun DiagnosticsScreen() {
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCrashes by remember { mutableStateOf(false) }
    var crashes by remember { mutableStateOf<List<CrashReporter.Report>>(emptyList()) }
    SubPage("診斷與實驗", onBack = nav.back) {
        HelpText("平常用不到。用來比較速度、確認辨識和翻譯正常，或回報問題。", Modifier.padding(horizontal = PagePadding + 8.dp))
        SpeedTestSection()
        SelfTestSection()
        ExperimentSection()
        SettingsGroup("問題回報") {
            SettingsItem(
                "當機紀錄",
                body = "App 意外關閉時的紀錄，可以複製給開發者",
                onClick = {
                    scope.launch {
                        crashes = withContext(Dispatchers.IO) { runCatching { CrashReporter.all(context) }.getOrDefault(emptyList()) }
                        showCrashes = true
                    }
                },
            )
        }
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
}

/** 關於：版本、授權。 */
@Composable
fun AboutScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    // 第一次呼叫會載入 llama.cpp 的原生函式庫，放到背景執行緒，避免卡住畫面
    val systemInfo by produceState("") { value = withContext(Dispatchers.IO) { g.llm.systemInfo() } }
    SubPage("關於", onBack = nav.back) {
        SettingsGroup {
            SettingsItem(stringResource(R.string.app_name), body = "版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
            if (systemInfo.isNotBlank()) SettingsItem("推論引擎", body = systemInfo)
        }
        SettingsGroup("開放原始碼與模型授權") {
            Text(
                LICENSES,
                Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private val LICENSES = """
    • llama.cpp（MIT License）— 本機翻譯模型推論
    • Qualcomm GenieX（BSD-3-Clause＋Qualcomm 條款）— NPU 上的翻譯模型推論（內含 llama.cpp Hexagon 版）
    • sherpa-onnx（Apache License 2.0）— 本機語音辨識與 VAD
    • ONNX Runtime（MIT License）— 含 QNN 執行方式（NPU／GPU 語音辨識）
    • Qualcomm AI Engine Direct（QNN）執行函式庫（Qualcomm 條款）— NPU／GPU 語音辨識
    • Silero VAD（MIT License）、FireRedVAD（Apache License 2.0，小紅書）— 判斷有沒有人在說話
    • OpenCC（Apache License 2.0）— 簡繁與台灣用語轉換字典
    • Google ML Kit Text Recognition — 離線文字辨識（內建）
    • PP-OCRv6（Apache License 2.0，百度 PaddlePaddle／PaddleOCR）— 離線文字辨識（另外下載）
    • Anthropic Java SDK（MIT License）— Claude 雲端備援
    • OkHttp（Apache License 2.0）— 其他雲端 AI（Gemini、OpenAI…）
    • Kotlin、Jetpack Compose、CameraX（Apache License 2.0）
    • 測速用的日文錄音：Mozilla Common Voice（CC0）
    模型：
    • Tencent Hy-MT3（Apache License 2.0）
    • PLaMo 3 Translate（PLaMo Community License：個人、非商業使用免費）
    • Index-Translate、Qwen3.5、Qwen3-ASR（Apache License 2.0）
    • Gemma 4（Apache License 2.0）
    • TranslateGemma（Gemma Terms of Use）
    • SakuraLLM GalTransl v4、GalTransl 7B v3.7、Sakura 14B v2（CC BY-NC-SA 4.0：限非商業使用）
    • SenseVoice（FunASR Model License）
    • NVIDIA Parakeet TDT-CTC 0.6B ja（CC BY 4.0）
    • Haas-ja v1.5、v1.0（Third Intelligence）、v1.0 對話版（DeNA）（Apache License 2.0）
    • FireRedASR2、X-ASR、Cohere Transcribe、Cohere Transcribe 2.0 nano（Apache License 2.0）
    • OpenAI Whisper（MIT License）
    • ReazonSpeech k2 v2（Apache License 2.0）
    • Moonshine 日文模型（Moonshine Community License：限非商業使用）
""".trimIndent()
