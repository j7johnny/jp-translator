package tw.jptranslator.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.BubblePull
import tw.jptranslator.core.BubbleSize
import tw.jptranslator.core.BubbleTuck
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SwitchItem

/*
 * 螢幕頁收在 bottom sheet 裡的三塊內容：浮動按鈕的外觀、翻譯速度、使用說明。
 * 這裡只有內容（一欄，自己帶左右邊距）；sheet 和捲動在 ScreenTranslateScreen.kt 包。
 */

/** 面板最上面的標題＋一句說明。 */
@Composable
private fun PanelTitle(title: String, body: String? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (body != null) HelpText(body)
    }
}

/** 浮動按鈕「譯」的樣子：大小、靠邊時吃進螢幕邊多少、拉多遠打開選單、要不要底座、拖曳時的文字提示（執行中改了馬上套用）。 */
@Composable
internal fun BubbleLookPanel(modifier: Modifier = Modifier) {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    Column(modifier.fillMaxWidth()) {
        PanelTitle("浮動按鈕的外觀", "螢幕翻譯執行中改了會馬上套用。")
        ChoiceItem(
            "大小",
            BubbleSize.entries.map { it to it.label },
            settings.bubbleSize,
            { v -> g.settings.update { it.copy(bubbleSize = v) } },
        )
        ChoiceItem(
            "靠邊時",
            BubbleTuck.entries.map { it to it.label },
            settings.bubbleTuck,
            { v -> g.settings.update { it.copy(bubbleTuck = v) } },
            body = "按鈕靠在螢幕邊上時，圓圈吃進邊緣多少",
        )
        ChoiceItem(
            "拉多遠打開選單",
            BubblePull.entries.map { it to it.label },
            settings.bubblePull,
            { v -> g.settings.update { it.copy(bubblePull = v) } },
            body = "把按鈕從邊上往畫面內側拉出來，放開就打開選單",
        )
        SwitchItem(
            "靠邊時顯示底座",
            settings.bubbleHolder,
            { on -> g.settings.update { it.copy(bubbleHolder = on) } },
            body = "按鈕後面加一個貼著邊的半圓底座。吃進邊緣時不加也看得出靠在邊上，畫面比較乾淨",
        )
        SwitchItem(
            "拖曳時顯示文字提示",
            settings.bubbleHints,
            { on -> g.settings.update { it.copy(bubbleHints = on) } },
            body = "拉出來時的「放開打開選單」、✕ 下面的「結束」。熟悉之後可以關掉",
        )
    }
}

private fun seconds(ms: Long): String = "%.1f 秒".format(ms / 1000.0)

/** 最近一輪翻譯的一句話摘要（「14 句 3.9 秒」）；還沒翻過是 null。 */
internal fun speedSummary(timing: ScreenTranslateBus.Timing): String? =
    if (timing.translated > 0) "${timing.translated} 句 ${seconds(timing.totalMs)}" else null

/**
 * 「翻譯速度」：最近一次各階段花的時間，以及同時翻幾句的設定。
 * 覺得慢的時候看這裡就知道是慢在辨識還是翻譯，也可以整段複製回報。
 *
 * [running]：螢幕翻譯是不是執行中（只影響還沒有數字時的說明）。
 */
@Composable
internal fun SpeedPanel(running: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val timing by ScreenTranslateBus.timing.collectAsState()
    val perf by g.llm.perf.collectAsState()
    val ocrTiming by g.ocr.lastTiming.collectAsState()
    val appName = stringResource(R.string.app_name)
    val lines = buildList {
        if (timing.ocrMs > 0) {
            add("看一次畫面" to "${timing.lookMs} 毫秒")
            val engine = ocrTiming?.let { t ->
                if (t.detMs > 0 || t.recMs > 0) "・${t.engine}：找字 ${t.detMs}、讀字 ${t.recMs} 毫秒" else "・${t.engine}"
            }.orEmpty()
            add("文字辨識" to "${timing.ocrMs} 毫秒（${timing.blocks} 塊文字$engine）")
        }
        if (timing.translated > 0) {
            add("翻譯" to "第一句 ${seconds(timing.firstMs)}，${timing.translated} 句共 ${seconds(timing.totalMs)}")
        }
        perf?.let { p ->
            add("本機模型" to "每秒 ${"%.1f".format(p.genPerSec)} 個 token（同時最多 ${p.maxActive} 句）")
        }
    }
    // 面板開在 sheet 裡，Snackbar 會被蓋住，所以「已複製」直接寫在按鈕上，過兩秒換回來
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }

    Column(modifier.fillMaxWidth()) {
        PanelTitle("翻譯速度", "最近一次各階段花的時間。覺得慢的時候，看這裡就知道是慢在辨識還是翻譯。")
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = PagePadding),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (lines.isEmpty()) {
                    Text(
                        if (running) "還沒有資料。翻過一次畫面之後，這裡會顯示辨識和翻譯各花了多少時間。"
                        else "開始螢幕翻譯之後，這裡會顯示辨識和翻譯各花了多少時間。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                for ((label, value) in lines) {
                    Row {
                        Text(
                            label,
                            Modifier.width(88.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        if (lines.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = PagePadding), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = {
                    val text = "$appName 螢幕翻譯速度\n" + lines.joinToString("\n") { "${it.first}：${it.second}" } +
                        "\n同時翻 ${settings.llmParallel} 句・執行緒 ${settings.llmThreads}"
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("螢幕翻譯速度", text))
                    copied = true
                }) {
                    Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (copied) "已複製" else "複製這些數字")
                }
            }
        }
        ChoiceItem(
            "同時翻幾句",
            listOf(1 to "1", 2 to "2", 4 to "4", 8 to "8"),
            settings.llmParallel,
            { n -> g.settings.update { it.copy(llmParallel = n) } },
            Modifier.padding(top = 8.dp),
            body = "本機模型幾句一起算，總速度比一句一句算快；字多的畫面（漫畫、文章）差別最明顯。" +
                "哪個數字最快每支手機不同，可以到「設定 → 診斷與實驗」測速。",
        )
    }
}

/** 使用說明的一段：小標題＋幾點。 */
private class HelpSection(val title: String, val points: List<String>)

private val HELP = listOf(
    HelpSection(
        "翻譯方式",
        listOf(
            "${ScreenMode.LIVE.label}：畫面一停下來就自動翻，譯文蓋在原文上。適合網頁、漫畫、文章。",
            "${ScreenMode.TAP.label}：點一下「譯」翻目前的畫面；一捲動、換頁就收起來。適合聊天、選單，也比較省電。",
            "${ScreenMode.HOLD.label}：按住「譯」暫停畫面並翻譯，放開繼續。適合遊戲、影片。",
            "${ScreenMode.TAP_HOLD.label}：點一下翻目前的畫面；按住則暫停畫面看譯文。兩種都能用。",
            "相機頁的「按住翻譯」是另外的設定，和這裡的翻譯方式分開。",
        ),
    ),
    HelpSection(
        "開始和結束",
        listOf(
            "開始時系統會問是否允許擷取螢幕，請選「整個螢幕」。",
            "結束：回到這一頁按「停止」、把「譯」拖到下方的 ✕、從「譯」的選單，或通知列的「停止」。",
            "鎖定螢幕後系統會結束螢幕擷取，要再開始一次。",
        ),
    ),
    HelpSection(
        "浮動按鈕「譯」",
        listOf(
            "平常靠在螢幕左邊或右邊。可以拖曳，放開會吸到比較近的那一邊；拖曳時下方會出現 ✕，拖到上面就結束。",
            "把「譯」從邊上往畫面內側拉出來再放開，會打開選單：換翻譯方式、結束。拉的時候會從邊上拉出一條水平的底座（像抽屜），" +
                "拉夠遠邊框會變亮、上面寫「放開打開選單」；拉過畫面中間就是換到另一邊。即時、點一下翻譯時長按也可以。",
            "翻譯時按鈕外圈是進度：轉圈＝正在找字；一圈慢慢填滿＝翻好幾句了，旁邊的小數字是還剩幾句。",
            "大小、吃進邊緣多少、要不要底座，在「浮動按鈕的外觀」調整。",
        ),
    ),
    HelpSection(
        "譯文",
        listOf(
            "譯文直接用原文的底色和字色蓋在原文的位置（和系統「畫圈搜尋」的翻譯一樣），不另外加框。原文是直排的（漫畫的對話框），譯文也直排。",
            "即時翻譯、點一下翻譯的譯文最多只能 80% 不透明（Android 的規定，這樣才能照常點下面的 App），底下會隱約看到原文；按住翻譯是暫停的畫面，看不到原文。",
            "譯文顯示時，有些 App 的付款、確認按鈕會點不動：即時翻譯先點一下「譯」暫停，點一下翻譯就再點一下「譯」收起來，再操作。",
            "角色名、地名的固定翻法可以寫在「設定 → 語言與用語」的名詞表。",
        ),
    ),
    HelpSection(
        "隱私和限制",
        listOf(
            "畫面只在手機上辨識文字；只有設定使用雲端翻譯時，辨識出來的文字才會送到雲端。",
            "有版權保護的 App（部分影音串流、銀行）擷取到的畫面是黑的，無法翻譯。",
            "手機變熱時，即時翻譯會自動放慢；很熱時先暫停，降溫後自動繼續（點一下「譯」可以馬上繼續）。" +
                "浮動按鈕旁會跳提醒，可以一鍵結束；不想看提醒可以在「設定 → 效能」關掉。",
        ),
    ),
)

/** 使用說明：浮動按鈕怎麼用、譯文的樣子、有哪些限制。平常收在標題列的「使用說明」裡。 */
@Composable
internal fun ScreenHelpContent(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        PanelTitle("使用說明")
        Column(Modifier.padding(horizontal = PagePadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            HELP.forEach { section ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(section.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    section.points.forEach { point ->
                        Row {
                            Text("・", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(point, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
