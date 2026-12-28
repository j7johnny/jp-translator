package tw.jptranslator.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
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
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding

/*
 * 螢幕頁收在 bottom sheet 裡的兩塊內容：翻譯速度（專業模式）、使用說明。
 * 這裡只有內容（一欄，自己帶左右邊距）；sheet 和捲動在 ScreenTranslateScreen.kt 包。
 * 浮動按鈕的外觀內容比較多，是推進去的一頁，在 BubbleLook.kt。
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

/**
 * 「翻譯速度」（專業模式才有入口；設計規格 S14「螢幕（App 裡）」）：最近一次各階段花的時間、是哪個模型在哪裡算、
 * 有沒有退回 CPU、新翻和拿紀錄各幾句，以及同時翻幾句的設定。
 * 覺得慢的時候看這裡就知道是慢在辨識、翻譯還是疊圖，也可以整段複製回報。
 *
 * 這一個自己去拿服務和設定的狀態；要直接畫指定的內容用 [SpeedPanelContent]。
 * [running]：螢幕翻譯是不是執行中（只影響還沒有數字時的說明）。
 */
@Composable
internal fun SpeedPanel(running: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val timing by ScreenTranslateBus.timing.collectAsState()
    val perf by g.llm.perf.collectAsState()
    val appName = stringResource(R.string.app_name)
    val lines = remember(timing, perf) {
        speedLines(timing, perf?.let { p -> "每秒 ${"%.1f".format(p.genPerSec)} 個 token（同時最多 ${p.maxActive} 句）" })
    }
    SpeedPanelContent(
        lines = lines,
        running = running,
        parallel = settings.llmParallel,
        onParallel = { n -> g.settings.update { it.copy(llmParallel = n) } },
        onCopy = {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("螢幕翻譯速度", speedReport(appName, lines, settings.llmParallel, settings.llmThreads)))
        },
        modifier = modifier,
    )
}

/**
 * 翻譯速度面板的內容。[lines] 用 [speedLines] 算；[parallel]：同時翻幾句。
 * 不碰服務和設定，截圖測試可以直接畫。
 */
@Composable
internal fun SpeedPanelContent(
    lines: List<Pair<String, String>>,
    running: Boolean,
    parallel: Int,
    onParallel: (Int) -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 面板開在 sheet 裡，Snackbar 會被蓋住，所以「已複製」直接寫在按鈕上，過兩秒換回來
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }

    Column(modifier.fillMaxWidth()) {
        PanelTitle("翻譯速度", "最近一次每一步花的時間，和是誰翻的。覺得慢的時候，看這裡就知道慢在哪一步。")
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = PagePadding),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (lines.isEmpty()) {
                    Text(
                        if (running) "還沒有資料。翻過一次畫面之後，這裡會顯示辨識、翻譯、疊圖各花了多少時間。"
                        else "開始螢幕翻譯之後，這裡會顯示辨識、翻譯、疊圖各花了多少時間。",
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
                    onCopy()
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
            parallel,
            onParallel,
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
            "大小、吃進邊緣多少、要不要底座，在「浮動按鈕外觀」調整；那裡可以先把按鈕叫出來試試看，不用真的開始翻譯。",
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

/** 最短的用法：照著做就能用。細節都在下面的 [HELP]。 */
private val QUICK_STEPS = listOf(
    "按「開始螢幕翻譯」。系統問要分享什麼時，選「整個螢幕」。",
    "切到要看的 App。螢幕邊上會有一顆「譯」：即時翻譯會自己翻，其他方式點一下或按住它。",
    "看完了，把「譯」拖到下方的 ✕，或回到這一頁按「停止」。",
)

/** 最常遇到、知道了就不會卡住的三件事。 */
private val QUICK_NOTES = listOf(
    "隱約看得到原文是正常的：譯文蓋著的時候要還能操作底下的 App，Android 規定最多蓋到八成。",
    "底下的按鈕點不動：先點一下「譯」把譯文收起來再點。",
    "畫面是黑的翻不了：那個 App 有版權保護（部分影音串流、銀行）。",
)

/**
 * 使用說明。先是簡單版：三個步驟和三件常遇到的事，看完就能用；
 * 下面是詳細版，一段一段收著，想知道哪一段再點開（全部攤開的話太長，讀起來很累）。
 * 平常收在標題列的「使用說明」裡。
 */
@Composable
internal fun ScreenHelpContent(modifier: Modifier = Modifier, expanded: Set<Int> = emptySet()) {
    val scheme = MaterialTheme.colorScheme
    var open by rememberSaveable { mutableStateOf(expanded.toList()) }
    Column(modifier.fillMaxWidth()) {
        PanelTitle("使用說明")
        Column(Modifier.padding(horizontal = PagePadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            QUICK_STEPS.forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(scheme.primary), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = MaterialTheme.typography.labelMedium, color = scheme.onPrimary)
                    }
                    Text(step, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                }
            }
        }
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(top = 16.dp),
            shape = MaterialTheme.shapes.medium,
            color = scheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("常遇到的事", style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                QUICK_NOTES.forEach { HelpPoint(it) }
            }
        }

        Text(
            "詳細說明",
            Modifier.padding(horizontal = PagePadding).padding(top = 20.dp, bottom = 4.dp),
            style = MaterialTheme.typography.titleSmall,
            color = scheme.primary,
        )
        HELP.forEachIndexed { i, section ->
            val shown = i in open
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = if (shown) "收起來" else "展開", role = Role.Button) { open = if (shown) open - i else open + i }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = PagePadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(section.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                Icon(if (shown) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = scheme.onSurfaceVariant)
            }
            if (shown) {
                Column(
                    Modifier.padding(horizontal = PagePadding).padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { section.points.forEach { HelpPoint(it) } }
            }
            if (i < HELP.lastIndex) HorizontalDivider(Modifier.padding(horizontal = PagePadding), color = scheme.outlineVariant)
        }
    }
}

@Composable
private fun HelpPoint(text: String) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row {
        Text("・", style = MaterialTheme.typography.bodyMedium, color = color)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}
