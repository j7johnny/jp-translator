package tw.jptranslator.ui.settings

import tw.jptranslator.core.HeatLimits
import tw.jptranslator.core.NpuPower
import tw.jptranslator.core.UiSkin
import androidx.compose.material.icons.outlined.Style
import tw.jptranslator.ui.components.display
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RiceBowl
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.Flavor
import tw.jptranslator.core.Flavors
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.LeaveMode
import tw.jptranslator.core.CrashReporter
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Settings
import tw.jptranslator.core.ThemeMode
import tw.jptranslator.models.shortModelName
import tw.jptranslator.ui.common.CrashReportDialog
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.ExpandItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.RadioItem
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SliderItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.SwitchItem
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.nav.Page
import tw.jptranslator.ui.nav.Route

/*
 * 設定（設計規格 S9）：所有不屬於單一功能的設定。從「更多 → 設定」進來。
 * 首頁是一張清單，每一項推進去一個主題的子頁；最下面是專業模式的開關。
 * 加設定時先想它屬於哪個主題；日常會調的放前面的頁，開發、找問題用的放「診斷與實驗」。
 *
 * 簡易模式（預設）的原則：不需要認得任何一個模型的名字，但該有的功能都在（規格 §6）。
 * 專業模式才有的東西用 isProMode() 包起來；它只決定看不看得到，不改變行為。
 */

/** 專業模式關掉時說的那一句（設計規格 §8「關掉專業模式」，照抄）。 */
internal const val PRO_MODE_OFF_MESSAGE = "已經指定的模型會繼續生效，只是不再顯示。"

/** 設定首頁。 */
@Composable
fun SettingsHome() {
    val g = App.graph
    val nav = LocalAppNav.current
    val messenger = LocalMessenger.current
    val s by g.settings.state.collectAsState()
    val glossaries by g.glossary.lists.collectAsState()

    SettingsHomePage(
        s = s,
        glossaries = glossaries.size,
        activeGlossaries = glossaries.count { it.enabled },
        npuMaybe = g.npuMaybe,
        flavor = remember { Flavors.current(g.app) },
        onBack = nav.back,
        onOpen = { page ->
            when (page) {
                Page.NPU -> nav.openNpu()
                Page.MODELS -> nav.openModels()
                else -> nav.open(Route(page))
            }
        },
        onProMode = { on ->
            g.settings.update { it.copy(proMode = on) }
            // 打開不需要確認。記這一行的同時，這次開 App 以來的紀錄會補寫進檔案（見 AppLog.flush）
            AppLog.i("設定", "專業模式：${if (on) "開" else "關"}")
            if (!on) messenger.show(PRO_MODE_OFF_MESSAGE)
        },
    )
}

/**
 * 設定首頁的畫面（拿狀態就能畫）。每一列：圖示、標題、第二行寫現在的狀態、箭頭。
 * [glossaries]／[activeGlossaries]：名詞表有幾份、其中幾份開著。[npuMaybe]：這支手機有可能支援 NPU。
 * [flavor]：現在的桌面圖示。
 * [onOpen]：點了哪個主題。專業模式（[Settings.proMode]）多一組「各功能使用的模型」。
 */
@Composable
internal fun SettingsHomePage(
    s: Settings,
    glossaries: Int,
    activeGlossaries: Int,
    npuMaybe: Boolean,
    flavor: Flavor?,
    onBack: () -> Unit,
    onOpen: (Page) -> Unit,
    onProMode: (Boolean) -> Unit,
) {
    SubPage("設定", onBack = onBack) {
        SettingsGroup {
            SettingsItem("翻譯引擎", body = engineLine(s, s.proMode), icon = Icons.Outlined.Cloud, onClick = { onOpen(Page.ENGINE) })
            RowDivider()
            SettingsItem(
                "語言與用語",
                body = languageLine(s, glossaries, activeGlossaries),
                icon = Icons.Outlined.Translate,
                onClick = { onOpen(Page.LANGUAGE) },
            )
            RowDivider()
            SettingsItem("記住翻過的句子", body = s.memoryMode.label, icon = Icons.Outlined.History, onClick = { onOpen(Page.MEMORY) })
            RowDivider()
            SettingsItem("朗讀", body = speechLine(s), icon = Icons.AutoMirrored.Outlined.VolumeUp, onClick = { onOpen(Page.SPEECH) })
            RowDivider()
            SettingsItem("外觀", body = appearanceLine(s), icon = Icons.Outlined.Palette, onClick = { onOpen(Page.APPEARANCE) })
            RowDivider()
            SettingsItem("換個包裝", body = s.skin.label, icon = Icons.Outlined.Style, onClick = { onOpen(Page.SKIN) })
            RowDivider()
            SettingsItem(
                stringResource(R.string.bento_title),
                body = flavor?.let { stringResource(it.title) } ?: "桌面圖示和名稱",
                icon = Icons.Outlined.RiceBowl,
                onClick = { onOpen(Page.FLAVOR) },
            )
            RowDivider()
            SettingsItem("效能", body = performanceLine(s), icon = Icons.Outlined.Speed, onClick = { onOpen(Page.PERFORMANCE) })
            RowDivider()
            // 第二行永遠寫現在的狀態：這是讓人之後自己找到 NPU 的其中一條路（規格 S10 的引導）
            SettingsItem("NPU 加速", body = npuLine(s, npuMaybe), icon = Icons.Outlined.Memory, onClick = { onOpen(Page.NPU) })
            RowDivider()
            SettingsItem("診斷與實驗", body = diagnosticsLine(s), icon = Icons.Outlined.BugReport, onClick = { onOpen(Page.DIAGNOSTICS) })
        }
        SettingsGroup(
            footer = if (s.proMode) {
                "顯示模型名稱、每個功能可以各自選模型，並顯示找問題用的資訊。關掉之後，$PRO_MODE_OFF_MESSAGE"
            } else {
                "一般使用不用打開：模型照「下載內容」選的組合自動挑。"
            },
        ) {
            SwitchItem("專業模式", s.proMode, onProMode, body = "選模型、看除錯資訊", icon = Icons.Outlined.Tune)
        }
        if (s.proMode) {
            SettingsGroup {
                SettingsItem("各功能使用的模型", body = pinnedLine(s), icon = Icons.Outlined.Layers, onClick = { onOpen(Page.MODELS) })
            }
        }
    }
}

/** 清單裡兩列之間的線（從文字開始，圖示那一欄不畫）。 */
@Composable
private fun RowDivider() {
    HorizontalDivider(Modifier.padding(start = 56.dp))
}

/**
 * 翻譯引擎：本機和雲端誰先用、手機上的、每一家雲端服務、雲端語音辨識。簡易模式也是完整的。
 * 全部收成一列一列，右邊寫現在的狀態：一眼看得出有哪些可以設定，點了才展開。一次只展開一列。
 * [initiallyOpen]：一開始展開哪一列（截圖測試用）。
 */
@Composable
fun EngineSettingsScreen(initiallyOpen: String? = null) {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    val npuError by g.llmBackend.npuError.collectAsState()
    val pro = isProMode()
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    val toggle = { row: String -> open = if (open == row) null else row }
    SubPage("翻譯引擎", onBack = nav.back) {
        SettingsGroup("先用哪一邊") {
            ExpandItem(
                "翻譯來源",
                expanded = open == MODE_ROW,
                onToggle = { toggle(MODE_ROW) },
                body = "所有功能共用",
                icon = Icons.Outlined.SwapVert,
                value = s.engineMode.label,
                highlight = true,
            ) {
                EngineMode.entries.forEach { mode ->
                    RadioItem(
                        mode.label,
                        s.engineMode == mode,
                        {
                            g.settings.update { it.copy(engineMode = mode) }
                            open = null
                        },
                        body = mode.description,
                    )
                }
            }
        }
        // 退回 CPU 對使用者來說照常能用，簡易模式不顯示（規格 S14）；NPU 的狀態在「NPU 加速」那一頁
        if (pro && s.npuEnabled) {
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
        }
        SettingsGroup("手機上的（本機）") {
            SettingsItem("組合和下載內容", value = s.pack.label, icon = Icons.Outlined.Download, onClick = { nav.openDownloads() })
            if (pro) {
                RowDivider()
                SettingsItem("各功能使用的模型", body = pinnedLine(s), icon = Icons.Outlined.Layers, onClick = { nav.openModels() })
            }
            RowDivider()
            SettingsItem("NPU 加速", body = npuLine(s, g.npuMaybe), icon = Icons.Outlined.Memory, onClick = { nav.openNpu() })
            RowDivider()
            SettingsItem("效能", body = performanceLine(s), icon = Icons.Outlined.Speed, onClick = { nav.open(Route(Page.PERFORMANCE)) })
        }
        CloudSection(s, open, toggle)
        CloudAsrSection(s, open, toggle)
    }
}

/** 「翻譯來源」那一列的代號（展開的是哪一列）。 */
private const val MODE_ROW = "mode"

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

/** 朗讀：自動朗讀、語速。 */
@Composable
fun SpeechSettingsScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val s by g.settings.state.collectAsState()
    SubPage("朗讀", onBack = nav.back) {
        SettingsGroup {
            SwitchItem(
                "用說的時自動朗讀譯文",
                s.autoSpeak,
                { v -> g.settings.update { it.copy(autoSpeak = v) } },
                body = "在翻譯頁用說的，說完之後把翻好的那一句念給對方聽",
            )
            SliderItem(
                "語速",
                s.speechRate,
                { v -> g.settings.update { it.copy(speechRate = (v * 10).toInt() / 10f) } },
                0.5f..1.5f,
                valueLabel = rate(s.speechRate),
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

/** 外觀：深淺色、跟隨系統色彩。用了「換個包裝」的包裝時，配色照包裝的（見 [SkinScreen]）。 */
@Composable
fun AppearanceScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    // 包裝有自己的配色；沒有深色版的，深淺色也不用選
    val skinned = s.skin != UiSkin.PLAIN
    val name = s.skin.label
    SubPage("外觀", onBack = nav.back) {
        SettingsGroup {
            ChoiceItem(
                "深淺色",
                ThemeMode.entries.map { it to it.label },
                s.themeMode,
                { m -> g.settings.update { it.copy(themeMode = m) } },
                body = if (s.skin.hasDark) null else "「$name」只有淺色，手機切到深色時也一樣",
                enabled = s.skin.hasDark,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SwitchItem(
                    "跟隨系統色彩",
                    s.dynamicColor,
                    { v -> g.settings.update { it.copy(dynamicColor = v) } },
                    body = if (skinned) "「$name」用它自己的配色；換回「原味」才能跟隨系統" else "用手機桌布的顏色（Material You）；關掉用 App 自己的配色",
                    enabled = !skinned,
                )
            }
        }
        OverlayLookGroup(s.overlayBlur, s.overlayTint, s.overlayCover) { blur, tint, cover ->
            g.settings.update { it.copy(overlayBlur = blur, overlayTint = tint, overlayCover = cover) }
        }
        HelpText(
            "螢幕翻譯的浮動按鈕、字幕的樣子，在「螢幕」「字幕」那兩頁調整。",
            Modifier.padding(horizontal = PagePadding + 8.dp),
        )
    }
}

/**
 * 效能：執行緒、同時翻幾句、記憶體、過熱提醒。簡易模式也有（不需要認得模型，調的是數字），
 * 但說法換成白話：不出現「執行緒」「模型」「上下文」。
 */
@Composable
fun PerformanceScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    val loaded by g.llm.loaded.collectAsState()
    val pro = isProMode()
    val gb = g.totalMemBytes / (1L shl 30).toDouble()
    SubPage("效能", onBack = nav.back) {
        HeatGroup(
            s.heatReminder, s.heatMode, s.heatCustom, pro,
            onReminder = { v -> g.settings.update { it.copy(heatReminder = v) } },
            onMode = { m -> g.settings.update { it.copy(heatMode = m) } },
            onCustom = { h -> g.settings.update { it.copy(heatCustom = h) } },
        )
        if (pro && g.llmBackend.npuBundled && s.npuEnabled) {
            NpuPowerGroup(
                s.npuPowerVideo, s.npuPowerLive, s.heatLimits,
                onVideo = { p -> g.settings.update { it.copy(npuPowerVideo = p) } },
                onLive = { p -> g.settings.update { it.copy(npuPowerLive = p) } },
            )
        }
        SettingsGroup(
            "記憶體",
            footer = (if (pro) "留越多個" else "備越多組") + "，換功能時越不用等，但其他 App 可以用的記憶體越少。系統記憶體不夠時會自動只留一個。" +
                // 現在載入了哪幾個模型是名稱：專業模式才寫
                if (pro && loaded.isNotEmpty()) "\n現在記憶體裡：${loaded.joinToString("、") { shortModelName(it) }}" else "",
        ) {
            ChoiceItem(
                if (pro) "同時留在記憶體裡的翻譯模型" else "同時備著幾組翻譯",
                if (pro) listOf(0 to "自動", 1 to "1 個", 2 to "2 個", 3 to "3 個") else listOf(0 to "自動", 1 to "1 組", 2 to "2 組", 3 to "3 組"),
                s.llmKeepLoaded.takeIf { it in 0..3 } ?: 0,
                { n -> g.settings.update { it.copy(llmKeepLoaded = n) } },
                body = if (pro) "這支手機約 ${"%.0f".format(gb)} GB" else "每個功能用的翻譯不一定一樣。這支手機的記憶體約 ${"%.0f".format(gb)} GB",
            )
            SwitchItem(
                "換功能時不用等",
                s.llmBackgroundLoad,
                { on -> g.settings.update { it.copy(llmBackgroundLoad = on) } },
                body = if (pro) "要用的翻譯模型還沒載入時，先用已經載入的翻，同時在背景載入" else "要用的那一組還沒準備好時，先用已經備著的翻，同時在背景準備",
            )
        }
        LeaveGroup(s.leaveMode) { m ->
            g.settings.update { it.copy(leaveMode = m) }
            AppLog.i("設定", "離開 App 後：${m.label}")
        }
        SettingsGroup("運算", footer = "不確定就先到「診斷與實驗」跑一次測速，再照結果調整。改了之後下次翻譯時生效。") {
            SliderItem(
                if (pro) "翻譯模型執行緒（CPU）" else "翻譯用幾個處理器核心",
                s.llmThreads.toFloat(),
                { v -> g.settings.update { it.copy(llmThreads = v.toInt()) } },
                2f..8f,
                valueLabel = "${s.llmThreads}",
                steps = 5,
                body = if (pro) null else "越多通常越快，也越熱、越耗電",
            )
            ChoiceItem(
                if (pro) "同時翻幾句（CPU）" else "一次翻幾句",
                listOf(1 to "1", 2 to "2", 4 to "4", 8 to "8"),
                s.llmParallel,
                { n -> g.settings.update { it.copy(llmParallel = n) } },
                body = "畫面上有很多句時整頁比較快翻完；用說的和字幕一次一句，不受影響",
            )
            SliderItem(
                if (pro) "語音辨識執行緒" else "聽聲音用幾個處理器核心",
                s.asrThreads.toFloat(),
                { v -> g.settings.update { it.copy(asrThreads = v.toInt()) } },
                1f..8f,
                valueLabel = "${s.asrThreads}",
                steps = 6,
            )
            ChoiceItem(
                if (pro) "翻譯模型一次能讀多長" else "一次能讀多長的文字",
                listOf(2048 to "2048", 4096 to "4096", 8192 to "8192"),
                s.llmContext,
                { n -> g.settings.update { it.copy(llmContext = n) } },
                // 簡易模式的畫面不出現「token」這類用語（規格 §8）
                body = if (pro) "上下文長度（token）。越長越吃記憶體" else "越長越吃記憶體，一般不用改",
            )
        }
    }
}

/** 離開 App、沒有工作在跑之後，多久把 App 整個收掉（見 [LeaveMode]、LeaveWatch）。 */
@Composable
internal fun LeaveGroup(mode: LeaveMode, onMode: (LeaveMode) -> Unit) {
    SettingsGroup(
        "離開 App 後",
        footer = "即時字幕、螢幕翻譯、影片、文件和下載不受影響：這些在背景照常執行，結束之後才開始算時間。\n" +
            "從 App 打開相簿、檔案、設定或瀏覽器，或相機停在一張照片上時，會多等到 10 分鐘。",
    ) {
        ChoiceItem(
            "多久沒用就關閉 App",
            LeaveMode.entries.map { it to it.label },
            mode,
            onMode,
            body = when (mode) {
                LeaveMode.MINUTE -> "建議。把記憶體和處理器還給手機；回來時會停在原本那一頁，翻譯要重新準備幾秒"
                LeaveMode.TEN -> "常在 App 之間切來切去時比較順；這段時間會一直佔著記憶體"
                LeaveMode.SYSTEM -> "一直佔著記憶體，到系統不夠用時才由系統關閉"
            },
        )
    }
}

/** 溫度：整數就不寫小數（自訂的界線一格是半度）。 */
private fun short(c: Float): String = String.format(java.util.Locale.US, "%.1f", c).removeSuffix(".0")

/** NPU 供電（專業模式）：影片和即時翻譯各選一個。即時翻譯不列「省電」：和平衡差不多，選項太多字會被截斷。 */
@Composable
internal fun NpuPowerGroup(video: NpuPower, live: NpuPower?, limits: HeatLimits, onVideo: (NpuPower) -> Unit, onLive: (NpuPower?) -> Unit) {
    val choices = NpuPower.entries.map { it to it.label }
    SettingsGroup(
        "NPU 供電",
        footer = "只影響在 NPU 上翻譯的速度和發熱，譯文不變。和全速比：高效能慢約 7%、一句省約 18% 的電；平衡慢約 13%、省約 25%" +
            "（GalTransl 4B 實測）；省電和平衡差不多快，再省一點點（Sakura 14B 實測）。換模式時要重新載入一次翻譯模型；文字辨識也放在 NPU 上時不能中途換。",
    ) {
        ChoiceItem("影片轉字幕", choices, video, onVideo, body = "整部影片都用選的這個，不會中途換。建議「${NpuPower.VIDEO.label}」：越省電，越慢熱到要休息\n" +
                "不管選哪個，都會照電池溫度自動休息：${short(limits.slow)}°C 放慢、${short(limits.half)}°C 翻一下停一下、" +
                "${short(limits.stop)}°C 停下來，降到 ${short(limits.resume)}°C 自動繼續（在上面「發熱」調整）")
        ChoiceItem("即時翻譯", listOf<Pair<NpuPower?, String>>(null to "自動") + choices.filter { it.first != NpuPower.SAVER }, live, onLive,
            body = "螢幕、相機、對話、即時字幕。建議「自動」：平常全速，電池到 ${short(limits.npuSaveAt)}°C 改用高效能，降到 ${short(limits.npuFullAt)}°C 再換回來")
    }
}

/**
 * 診斷與實驗：測速、自我測試、實驗功能、當機紀錄（簡易模式也有）。平常用不到。
 * 專業模式最上面多一組找問題用的：紀錄檔、匯出診斷資料、兩個開關（設計規格 S14）；簡易模式完全沒有這一組。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)
    val s by g.settings.state.collectAsState()
    var showCrashes by remember { mutableStateOf(false) }
    var crashes by remember { mutableStateOf<List<CrashReporter.Report>>(emptyList()) }
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }

    // 收集資料、寫成檔案，再交給系統的分享（[save] 是 false）或存到下載資料夾
    fun export(save: Boolean) {
        exporting = true
        scope.launch {
            val name = DiagnosticsFiles.fileName("jptranslator-diagnostics")
            val text = runCatching { DiagnosticsFiles.collect(context, appName) }
                .onFailure { AppLog.e("診斷", "匯出診斷資料失敗", it) }.getOrNull()
            val problem = when {
                text == null -> "匯出不了，原因記在紀錄檔裡"
                save -> if (DiagnosticsFiles.saveToDownloads(context, name, text)) null else "存不進下載資料夾，請改用分享"
                else -> {
                    val file = runCatching { DiagnosticsFiles.write(context, name, text) }.getOrNull()
                    if (file != null && DiagnosticsFiles.share(context, file, "$appName 診斷資料")) null else "分享不了，請改存到下載資料夾"
                }
            }
            exporting = false
            if (problem == null) {
                exportOpen = false
                if (save) messenger.show("已存到下載資料夾：$name")
            } else {
                messenger.show(problem)
            }
        }
    }

    SubPage("診斷與實驗", onBack = nav.back) {
        HelpText("平常用不到。用來比較速度、確認辨識和翻譯正常，或回報問題。", Modifier.padding(horizontal = PagePadding + 8.dp))
        if (s.proMode) {
            val version by AppLog.version.collectAsState()
            val lines = remember(version) { AppLog.snapshot() }
            DiagnosticsProGroup(
                logLines = lines.size,
                logErrors = lines.count { it.level == AppLog.Level.ERROR },
                debugOverlay = s.debugOverlay,
                logText = s.logText,
                onOpenLog = { nav.openLog() },
                onExport = { exportOpen = true },
                onDebugOverlay = { v -> g.settings.update { it.copy(debugOverlay = v) } },
                onLogText = { v ->
                    g.settings.update { it.copy(logText = v) }
                    AppLog.i("設定", "紀錄檔包含原文和譯文：${if (v) "開" else "關"}")
                },
            )
        }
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
    // 專業模式關掉了（從別的地方）就不留著面板
    if (exportOpen && s.proMode) {
        ModalBottomSheet(
            onDismissRequest = { if (!exporting) exportOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            ExportDiagnosticsContent(withText = s.logText, busy = exporting, onShare = { export(save = false) }, onSave = { export(save = true) })
        }
    }
}

/**
 * 「診斷與實驗」最上面、專業模式才有的一組：紀錄檔、匯出診斷資料、在各頁顯示除錯資訊、紀錄檔包含原文和譯文。
 * [logLines]、[logErrors]：這一次開 App 的紀錄有幾行、其中幾個錯誤（「紀錄檔」那一列的第二行）。
 */
@Composable
internal fun DiagnosticsProGroup(
    logLines: Int,
    logErrors: Int,
    debugOverlay: Boolean,
    logText: Boolean,
    onOpenLog: () -> Unit,
    onExport: () -> Unit,
    onDebugOverlay: (Boolean) -> Unit,
    onLogText: (Boolean) -> Unit,
) {
    SettingsGroup("找問題") {
        SettingsItem("紀錄檔", body = "這一次：${logSummary(logLines, logErrors)}", icon = Icons.Outlined.Description, onClick = onOpenLog)
        RowDivider()
        SettingsItem(
            "匯出診斷資料",
            body = "手機、設定、模型、紀錄檔整理成一個文字檔。不含 API 金鑰",
            icon = Icons.Outlined.IosShare,
            onClick = onExport,
        )
        RowDivider()
        SwitchItem(
            "在各頁顯示除錯資訊",
            debugOverlay,
            onDebugOverlay,
            body = "每一句用的模型、在哪裡算、花多久。關掉後畫面和簡易模式一樣乾淨，選模型的功能還在",
            icon = Icons.Outlined.Visibility,
        )
        RowDivider()
        SwitchItem(
            "紀錄檔包含原文和譯文",
            logText,
            onLogText,
            body = if (logText) {
                "開著：紀錄檔和匯出的診斷資料裡，會有你看過、聽過的內容。傳給別人之前先想一下"
            } else {
                "預設只記長度（例如「41 字」）。打開後，紀錄檔和匯出的診斷資料裡會有你看過、聽過的內容"
            },
            icon = Icons.Outlined.TextFields,
        )
    }
}

/**
 * 匯出診斷資料的面板：先說清楚檔案裡有什麼、沒有什麼，再選要分享還是存到下載資料夾。
 * [withText]：紀錄檔現在有沒有記原文和譯文。[busy]：正在整理資料。
 */
@Composable
internal fun ExportDiagnosticsContent(withText: Boolean, busy: Boolean, onShare: () -> Unit, onSave: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PagePadding)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("匯出診斷資料", style = MaterialTheme.typography.titleLarge.display("匯出診斷資料"))
        Text(
            "把找問題需要的資料整理成一個文字檔：\n" +
                "• 手機型號、晶片、記憶體、Android 版本\n" +
                "• App 版本和所有設定\n" +
                "• 已下載的模型、現在的組合、NPU 檢測結果\n" +
                "• 最近一次測速和自我測試\n" +
                "• 當機紀錄和紀錄檔",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (withText) {
            Banner(
                "「紀錄檔包含原文和譯文」開著：檔案裡會有你看過、聽過的內容。不想給別人看到的話，先關掉那個開關、清除紀錄檔再匯出。",
                tone = Tone.WARNING,
                title = "不含 API 金鑰，但有原文和譯文",
            )
        } else {
            Banner("原文和譯文只記長度，名詞表和記住的句子也不會放進去。", title = "不含 API 金鑰，也沒有原文和譯文")
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onSave, Modifier.weight(1f), enabled = !busy) { Text("存到下載") }
            Button(onClick = onShare, Modifier.weight(1f), enabled = !busy) { Text("分享") }
        }
    }
}
