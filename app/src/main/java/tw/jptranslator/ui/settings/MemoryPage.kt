package tw.jptranslator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.AlertDialog
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.Icon
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.MemoryMode
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.translate.TranslationMemory
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.ChoiceCard
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.showsDebug
import tw.jptranslator.ui.nav.LocalAppNav

/** 跨次保留的紀錄現在的樣子（從檔案讀出來的）：幾句、佔多少、上限幾句。 */
internal data class KeptStats(val count: Int, val bytes: Long, val max: Int)

/**
 * 專業模式多顯示的：這次用了幾次紀錄。
 * [features]：相機、螢幕、即時字幕各自這一次使用以來的句數（沒有在用的那幾個是 0）；[keptHits]：這次開 App 從跨次的紀錄拿了幾次。
 */
internal data class MemoryUsage(val features: List<Pair<String, TranslationMemory.Counts>>, val keptHits: Int) {
    /** 各功能合計直接拿紀錄、沒有重翻的次數。 */
    val reused: Int get() = features.sumOf { it.second.session + it.second.kept }
}

/** 受這個設定影響的三個功能（翻譯頁每一句都重翻、影片轉字幕有自己的工作檔，都不在裡面）。 */
private val MEMORY_FEATURES = listOf(UseCase.CAMERA to "相機", UseCase.SCREEN to "螢幕", UseCase.LIVE_SUBTITLE to "即時字幕")

/**
 * 記住翻過的句子（設計規格 S13）：相機、螢幕、即時字幕共用的三段設定——不紀錄／只在這一次使用（預設）／跨次保留。
 * 簡易模式三段都看得到、都能改（不需要認識模型）；專業模式最下面多一組「這次用了幾次紀錄」。
 *
 * 跨次的紀錄只在選「跨次保留」時存在：改成另外兩段就立刻刪掉，並說清了幾句（規格「改了設定之後，舊紀錄還算不算數」）。
 */
@Composable
fun MemorySettingsScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val messenger = LocalMessenger.current
    val s by g.settings.state.collectAsState()
    val debug = showsDebug()
    // 畫面上的句數、大小要和實際的檔案一致：清除之後馬上重讀；螢幕翻譯、字幕可能正在背景往裡面寫，所以開著這一頁時每兩秒再看一次
    // （第一次要讀整個檔案，之後只是問記憶體裡那一份有幾句、檔案多大，很便宜）
    var reload by remember { mutableIntStateOf(0) }
    val kept by produceState<KeptStats?>(null, s.memoryMode, reload) {
        if (s.memoryMode != MemoryMode.KEEP) {
            value = null
            return@produceState
        }
        while (true) {
            value = withContext(Dispatchers.IO) { KeptStats(g.memory.keptSize(), g.memory.keptBytes(), g.memory.keptMax) }
            delay(2000)
        }
    }
    // 螢幕翻譯、字幕可能正在背景跑，數字會一直變：每秒看一次（只有專業模式要顯示時才看）
    val usage by produceState<MemoryUsage?>(null, debug) {
        if (!debug) {
            value = null
            return@produceState
        }
        while (true) {
            value = MemoryUsage(MEMORY_FEATURES.map { (u, name) -> name to g.memory.counts(u) }, g.memory.keptHits)
            delay(1000)
        }
    }

    // 刪除用 App 的 scope：按了就離開這一頁，也要刪完
    fun clear(report: (Int) -> String?) {
        g.scope.launch {
            val n = withContext(Dispatchers.IO) { g.memory.clearKept() }
            AppLog.i("設定", "清除跨次保留的紀錄：$n 句")
            withContext(Dispatchers.Main) {
                report(n)?.let { messenger.show(it) }
                reload++
            }
        }
    }

    MemorySettingsPage(
        mode = s.memoryMode,
        kept = kept,
        usage = usage,
        onBack = nav.back,
        onMode = { mode ->
            val before = s.memoryMode
            if (mode != before) {
                g.settings.update { it.copy(memoryMode = mode) }
                AppLog.i("設定", "記住翻過的句子：${before.label} → ${mode.label}")
                // 不再跨次保留：存在手機裡的立刻刪掉。本來就沒有存東西的話不用特地說
                if (before == MemoryMode.KEEP) clear { n -> if (n > 0) "已清除跨次保留的 $n 句" else null }
            }
        },
        onClear = { clear { n -> if (n > 0) "已清除 $n 句" else "沒有可以清除的紀錄" } },
    )
}

/** 這一頁下面的詳細說明：（標題，幾點說明）。 */
private val MEMORY_DETAILS = listOf(
    "只在這一次使用" to listOf(
        "相機：從打開相機那一頁，到切到別頁或離開 App。選相簿的照片不算離開。",
        "螢幕翻譯、即時字幕：從按「開始」，到按「停止」。",
        "例子：捲下去又捲回來、遊戲選單重複打開，看過的字馬上出現譯文。停止之後就忘記，下次重新翻。",
        "三個功能各記各的，一個功能最多記 2,000 句，滿了先丟最久沒用到的。",
        "什麼都不會寫進手機的儲存空間。",
    ),
    "跨次保留" to listOf(
        "上面那些照樣有，另外把翻過的句子存在手機裡。停止、關掉 App、重新開機之後還在。",
        "例子：每天玩的遊戲、常去的店的菜單，第二天再看到同樣的字，不用翻就直接出現譯文。",
        "最多存 5,000 句，滿了先丟最久沒用到的。",
        "會全部清掉的時候：按「清除紀錄」、改成另外兩種、更新 App。",
        "譯文不滿意時，同一句會一直拿到同樣的譯文。按「清除紀錄」，或把詞加進名詞表，就會重新翻。",
    ),
    "不紀錄" to listOf(
        "同樣的字每次都重新翻，最慢、也最耗電。",
        "適合不想留下任何內容，或想看同一句不同翻法的時候。",
    ),
    "什麼時候會重新翻" to listOf(
        "字要完全一樣才會直接用。多一個字、少一個標點都算不同的句子。",
        "換了組合或模型、換了翻譯方向，或改了名詞表裡用到的詞，同樣的字會重新翻，不會拿到舊的譯文。",
        "比對時只看這一句，不看前後文。同一句話在別的情境出現，拿到的還是原本的譯文，可能不那麼貼切。",
    ),
    "不受影響的功能" to listOf(
        "翻譯頁每一句都重新翻。",
        "影片、字幕檔、文件有自己的紀錄，從清單移除才會刪掉。",
    ),
)

@Composable
private fun MemoryDetails() {
    SettingsGroup("詳細說明") {
        Column(Modifier.padding(horizontal = PagePadding, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            MEMORY_DETAILS.forEach { (title, points) ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    points.forEach { point ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("・", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(point, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 這一頁的畫面（拿狀態就能畫）。
 * [kept]：選「跨次保留」時從檔案讀到的句數和大小；還在讀、或不是跨次保留時是 null。
 * [usage]：專業模式才給（簡易模式是 null，最下面那一組不畫）。
 * [onClear]：已經確認過要清除了。
 */
@Composable
internal fun MemorySettingsPage(
    mode: MemoryMode,
    kept: KeptStats?,
    usage: MemoryUsage?,
    onBack: () -> Unit,
    onMode: (MemoryMode) -> Unit,
    onClear: () -> Unit,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    val default = remember { Settings().memoryMode }

    SubPage("記住翻過的句子", onBack = onBack) {
        Column(Modifier.padding(horizontal = PagePadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HelpText("相機、螢幕、即時字幕會反覆看到、聽到同樣的字。這三個功能共用這個設定：記得越久越快、越省電，手機裡留下的東西也越多。")
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MemoryMode.entries.forEach { m ->
                    ChoiceCard(
                        m.label + if (m == default) "（預設）" else "",
                        selected = m == mode,
                        onClick = { onMode(m) },
                        modifier = Modifier.fillMaxWidth(),
                        body = m.blurb,
                    )
                }
            }
        }

        if (mode == MemoryMode.KEEP) {
            SettingsGroup {
                SettingsItem(
                    if (kept == null) "正在讀取紀錄…" else keptTitle(kept.count),
                    body = kept?.let { keptBody(it.bytes, it.max) },
                    icon = Icons.Outlined.SaveAlt,
                )
                OutlinedButton(
                    onClick = { confirming = true },
                    Modifier.padding(horizontal = PagePadding, vertical = 8.dp),
                    enabled = kept != null && kept.count > 0,
                ) {
                    Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("清除紀錄")
                }
            }
        }

        Column(Modifier.padding(horizontal = PagePadding + 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HelpText(
                "紀錄裡是畫面上出現過、聽到過的文字和譯文，只存在這支手機，不會備份、不會上傳。" +
                    if (mode == MemoryMode.KEEP) "改成另外兩種，存在手機裡的會立刻全部刪掉。" else "",
            )
        }
        MemoryDetails()

        if (usage != null) {
            SettingsGroup("這次用了幾次紀錄", footer = "正在用的功能才有數字：離開相機、停止螢幕翻譯或字幕之後歸零。") {
                ValueRow("沒有重翻、直接拿紀錄", "${usage.reused} 次", Modifier.padding(top = 4.dp), strong = true)
                HorizontalDivider(Modifier.padding(horizontal = PagePadding, vertical = 4.dp))
                usage.features.forEach { (name, counts) ->
                    ValueRow(name, if (counts.total == 0) "現在沒有在用" else counts.label())
                }
                HorizontalDivider(Modifier.padding(horizontal = PagePadding, vertical = 4.dp))
                ValueRow("這次開 App 從跨次的紀錄拿了", "${usage.keptHits} 次", Modifier.padding(bottom = 4.dp))
            }
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("清除紀錄？") },
            text = { Text("存在手機裡的 ${kept?.count ?: 0} 句會全部刪掉，不能復原。之後看到同樣的字會重新翻譯。") },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    onClear()
                }) { Text("清除") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
        )
    }
}
