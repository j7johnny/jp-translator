package tw.jptranslator.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.R
import tw.jptranslator.core.Lang
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.forLang

/**
 * 關於（設計規格 S11）：這個 App 為什麼存在。上面是一篇故事，下面一組清單：名稱與版本、開放原始碼授權。
 */
@Composable
fun AboutScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val pro = isProMode()
    // 推論函式庫的資訊只有專業模式顯示，簡易模式不用為了它載入原生函式庫。
    // 第一次呼叫會載入 llama.cpp 的原生函式庫，放到背景執行緒，避免卡住畫面
    val systemInfo by produceState("", pro) {
        value = if (pro) withContext(Dispatchers.IO) { runCatching { g.llm.systemInfo() }.getOrDefault("") } else ""
    }
    AboutPage(
        appName = stringResource(R.string.app_name),
        version = "${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
        systemInfo = systemInfo,
        onBack = nav.back,
    )
}

/**
 * 這一頁的畫面（拿狀態就能畫）。[systemInfo]：推論函式庫的資訊，專業模式才給（空的就不畫那一列）。
 * [licensesOpen]：一開始就展開授權清單（截圖用）。
 */
@Composable
internal fun AboutPage(appName: String, version: String, systemInfo: String, onBack: () -> Unit, licensesOpen: Boolean = false) {
    var showLicenses by rememberSaveable { mutableStateOf(licensesOpen) }
    SubPage("關於", onBack = onBack) {
        // 故事：比介面大一級的字、較寬的行距，像一篇短文而不是設定頁
        Column(
            Modifier.fillMaxWidth().padding(horizontal = PagePadding + 8.dp).padding(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(STORY_TITLE, style = MaterialTheme.typography.headlineSmall.forLang(Lang.ZH))
            val body = MaterialTheme.typography.bodyLarge.forLang(Lang.ZH).copy(lineHeight = 1.75.em)
            STORY.forEach { Text(it, style = body) }
        }

        SettingsGroup {
            SettingsItem(appName, body = "版本 $version", icon = Icons.Outlined.Info)
            if (systemInfo.isNotBlank()) {
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsItem("推論引擎", body = systemInfo, icon = Icons.Outlined.Memory)
            }
            HorizontalDivider(Modifier.padding(start = 56.dp))
            SettingsItem(
                "開放原始碼授權",
                body = "用到的程式和模型，以及它們的授權",
                icon = Icons.Outlined.Gavel,
                onClick = { showLicenses = !showLicenses },
                trailing = {
                    Icon(
                        if (showLicenses) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        if (showLicenses) "收起" else "展開",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
            AnimatedVisibility(showLicenses) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(top = 4.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Banner(NON_COMMERCIAL_NOTE, title = "有兩個翻譯模型只限非商業用途")
                    Text(LICENSES, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private const val STORY_TITLE = "一顆不用連線的飯糰"

/** 「關於」的故事（設計規格 §8 的全文，一段一項；照抄，不要改寫）。 */
private val STORY = listOf(
    "山裡的公車一天只有三班。",
    "站牌上貼著一張手寫的紙，墨水被雨暈開了一半。你拿出手機，右上角那幾格訊號，早在兩個彎道之前就不見了。",
    "紙上寫的也許是「今日停駛」，也許只是「小心熊出沒」。你站在那裡，第一次覺得，看不懂一行字原來是這麼具體的一件事。",
    "船離港之後也是一樣。",
    "廣播用很快的日文說了些什麼，周圍的人開始起身、收拾、往同一個方向走。海上沒有基地台，雲端在很遠的陸地上。你只能跟著人群，假裝自己也聽懂了。",
    "我們太習慣「查一下就好」，忘了查一下這件事，需要一條看不見的線，一路牽到某個機房去。線斷了，口袋裡那個什麼都知道的東西，就只剩下時鐘和手電筒。",
    "還有另一種時刻。線明明沒斷，你卻不想用它。",
    "在台灣長大的人，多少都和日文一起生活過：便利商店的零食包裝，追到一半的新番，還沒有人翻譯的那一話，遊戲裡選錯就回不去的選項，同人場上只印了三十本的本子。",
    "也包括那些，你不會在捷運上打開的。",
    "把那樣的一頁截下來，上傳給一間公司，請它告訴你上面寫了什麼。光是想到對面有一台機器正在讀，耳朵就熱了。更何況它常常只回你一句：很抱歉，這類內容我幫不上忙。",
    "喜歡什麼，本來就不需要誰同意。讀了什麼，也不必讓誰知道。",
    "所以有了這顆飯糰。",
    "小時候的卡通裡，有一種吃下去就聽得懂所有語言的蒟蒻。我們一直想要一塊。",
    "我們做不出那個，只好捏了一顆飯糰：一隻手就拿得住，走到哪裡都可以吃，而且不用連線。",
    "字是手機自己認的，話是手機自己聽的，翻譯是手機自己想的，念出來的聲音也是它自己發的。沒有哪一句話需要離開你的口袋。",
    "它比雲端上的那些笨一點、慢一點，有時候翻得有點呆。但它在山裡醒著，在船上醒著，在凌晨三點只有你一個人的房間裡也醒著，而且什麼都不會說出去。",
    "你當然可以替它接上雲端。那是你的選擇，不是它開口的條件。",
    "把它帶著吧。",
    "到訊號到不了的地方去。",
    "也到不想被任何人看見的那一頁去。",
)

/** 設計規格的授權提醒：這兩個模型分別是輕量、漫畫・動漫組合的翻譯模型。 */
private const val NON_COMMERCIAL_NOTE =
    "輕量組合用的 PLaMo 3 Translate，和漫畫・動漫組合用的 GalTransl v4，授權都只限非商業用途。自己用沒有問題；拿來做收費或有廣告的服務就不行。"

private val LICENSES = """
    程式：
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
    • 「換個包裝」的標題字體（SIL Open Font License 1.1，只取用得到的字並改名）：Reggae One、Kaisei Tokumin、Yuji Boku、WDXL Lubrifont TC
    • 測速用的日文錄音：Mozilla Common Voice（CC0）

    模型：
    • Tencent Hy-MT3（Apache License 2.0）
    • PLaMo 3 Translate（PLaMo Community License：個人、非商業使用免費）
    • Index-Translate、Qwen3.5、Qwen3-ASR（Apache License 2.0）
    • Gemma 4（Apache License 2.0）
    • TranslateGemma（Gemma Terms of Use）
    • SakuraLLM GalTransl v4、GalTransl 7B v3.7、Sakura 14B v2（CC BY-NC-SA 4.0：限非商業用途）
    • SenseVoice（FunASR Model License）
    • NVIDIA Parakeet TDT-CTC 0.6B ja（CC BY 4.0）
    • Haas-ja v1.5、v1.0（Third Intelligence）、v1.0 對話版（DeNA）（Apache License 2.0）
    • FireRedASR2、X-ASR、Cohere Transcribe、Cohere Transcribe 2.0 nano（Apache License 2.0）
    • OpenAI Whisper（MIT License）
    • ReazonSpeech k2 v2（Apache License 2.0）
    • Moonshine 日文模型（Moonshine Community License：限非商業用途）
""".trimIndent()
