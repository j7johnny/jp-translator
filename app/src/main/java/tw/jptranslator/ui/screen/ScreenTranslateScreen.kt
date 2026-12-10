package tw.jptranslator.ui.screen

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material.icons.outlined.AdsClick
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import tw.jptranslator.App
import tw.jptranslator.core.BubblePull
import tw.jptranslator.core.BubbleSize
import tw.jptranslator.core.BubbleTuck
import tw.jptranslator.core.ScreenMode
import tw.jptranslator.ui.common.LocalAppNav
import tw.jptranslator.models.ModelCatalog
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.common.OutlinedButton
import tw.jptranslator.service.QuickTiles
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.ScreenTranslateService
import tw.jptranslator.service.SubtitleBus
import tw.jptranslator.ui.camera.CameraViewModel
import android.content.ClipData
import android.content.ClipboardManager
import tw.jptranslator.ui.common.BigActionButton
import tw.jptranslator.ui.common.Foldout
import tw.jptranslator.ui.common.SegmentedChoice
import tw.jptranslator.ui.common.SwitchRow
import tw.jptranslator.ui.common.TextButton
import tw.jptranslator.ui.theme.InkRule
import tw.jptranslator.ui.theme.paper
import androidx.compose.foundation.layout.width
import tw.jptranslator.ui.common.ChoiceCard
import tw.jptranslator.ui.common.DirectionSwitch
import tw.jptranslator.ui.common.GroupLabel
import tw.jptranslator.ui.common.NoticeCard
import tw.jptranslator.ui.common.ScreenHeader
import tw.jptranslator.ui.common.StateKind
import tw.jptranslator.ui.common.StatePill
import tw.jptranslator.ui.common.TipCard
import tw.jptranslator.ui.common.findActivity

/**
 * 「螢幕」分頁：翻譯其他 App 的畫面。這一頁只負責選方式、開始和停止；
 * 真正的翻譯在 [ScreenTranslateService] 裡，用浮動按鈕操作。
 *
 * [autoStart]：從捷徑或快速設定方塊進來時，打開這一頁就直接開始。
 */
@Composable
fun ScreenTranslateScreen(vm: CameraViewModel, autoStart: Boolean = false, onAutoStartConsumed: () -> Unit = {}) {
    val context = LocalContext.current
    val ui by vm.ui.collectAsState()
    val settings by App.graph.settings.state.collectAsState()
    val mode = settings.screenMode
    val running by ScreenTranslateBus.running.collectAsState()
    val status by ScreenTranslateBus.status.collectAsState()
    val subtitlesRunning by SubtitleBus.running.collectAsState()
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var showNotes by rememberSaveable { mutableStateOf(false) }
    var showSpeed by rememberSaveable { mutableStateOf(false) }
    // 從捷徑、快速設定方塊開始的：開始之後自動退到背景，回到原本在看的 App
    var leaveAfterStart by remember { mutableStateOf(false) }

    // 從系統設定回來時重新檢查懸浮視窗權限
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            canOverlay = Settings.canDrawOverlays(context)
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ScreenTranslateService.start(context, result.resultCode, data)
            if (leaveAfterStart) {
                leaveAfterStart = false
                context.findActivity()?.moveTaskToBack(true)
            }
        } else {
            leaveAfterStart = false
            Toast.makeText(context, "需要允許「螢幕錄製／投放」才能讀取螢幕上的文字", Toast.LENGTH_LONG).show()
        }
    }

    fun launch() {
        val mpm = context.getSystemService(MediaProjectionManager::class.java)
        // 一定要擷取整個螢幕（不是單一 App），譯文的位置才對得上
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { launch() }

    fun openOverlaySettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
            )
        }
    }

    fun start() {
        if (!Settings.canDrawOverlays(context)) {
            openOverlaySettings()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launch()
        }
    }

    LaunchedEffect(autoStart) {
        if (autoStart) {
            onAutoStartConsumed()
            if (!ScreenTranslateBus.running.value) {
                // 還缺懸浮視窗權限時會先跳去系統設定，那就不要自動離開
                leaveAfterStart = Settings.canDrawOverlays(context)
                start()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("螢幕") { DirectionSwitch(ui.source, { vm.setSource(ui.source.other) }) }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("螢幕翻譯", style = MaterialTheme.typography.headlineSmall)

            // 現在的狀態：沒開、執行中、或是出了什麼問題
            when {
                // 服務回報的狀態不是平常那幾句，就是出了問題（例如翻譯失敗）
                running && status.startsWith("即時翻譯已暫停") -> StatePill(StateKind.IDLE, "已暫停・點一下浮動按鈕繼續")
                running && (status.isBlank() || status.startsWith("按住") || status.startsWith("點一下") || status.startsWith("即時翻譯中")) ->
                    StatePill(
                        StateKind.LIVE,
                        when (mode) {
                            ScreenMode.LIVE -> "執行中・切到其他 App，文字會自動翻譯"
                            ScreenMode.TAP -> "執行中・切到其他 App，點一下浮動按鈕「譯」翻譯"
                            ScreenMode.HOLD -> "執行中・切到其他 App，按住浮動按鈕「譯」翻譯"
                            ScreenMode.TAP_HOLD -> "執行中・點一下「譯」翻譯，按住暫停畫面"
                        },
                    )
                status.isNotBlank() -> StatePill(StateKind.ERROR, status)
                running -> StatePill(StateKind.LIVE, "執行中")
                else -> Text(
                    "翻譯其他 App 畫面上的文字：遊戲、漫畫、網頁、訂位 App 都可以。開始後會出現浮動按鈕「譯」。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            GroupLabel(if (running) "翻譯方式（浮動按鈕的選單也能換）" else "翻譯方式")
            fun pick(m: ScreenMode) = App.graph.settings.update { it.copy(screenMode = m) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceCard(
                    Icons.Outlined.Bolt,
                    ScreenMode.LIVE.label,
                    "畫面一停下來就自動翻，譯文蓋在原文上。適合網頁、漫畫、訂位 App。",
                    selected = mode == ScreenMode.LIVE,
                    onClick = { pick(ScreenMode.LIVE) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceCard(
                    Icons.Outlined.AdsClick,
                    ScreenMode.TAP.label,
                    "點一下「譯」翻目前的畫面；一捲動、換頁就收起來。適合聊天、選單，也省電。",
                    selected = mode == ScreenMode.TAP,
                    onClick = { pick(ScreenMode.TAP) },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceCard(
                    Icons.Outlined.TouchApp,
                    ScreenMode.HOLD.label,
                    "按住「譯」暫停畫面並翻譯，放開繼續。適合遊戲、影片。",
                    selected = mode == ScreenMode.HOLD,
                    onClick = { pick(ScreenMode.HOLD) },
                    modifier = Modifier.weight(1f),
                )
                ChoiceCard(
                    Icons.Outlined.Gesture,
                    ScreenMode.TAP_HOLD.label,
                    "點一下翻目前的畫面；按住則暫停畫面看譯文。兩種都能用。",
                    selected = mode == ScreenMode.TAP_HOLD,
                    onClick = { pick(ScreenMode.TAP_HOLD) },
                    modifier = Modifier.weight(1f),
                )
            }

            if (!canOverlay) {
                NoticeCard(
                    "要先開啟「顯示在其他應用程式上層」，浮動按鈕和譯文才能顯示在其他 App 上面。",
                    title = "還缺一個權限",
                    actionLabel = "去開啟",
                    onAction = ::openOverlaySettings,
                )
            }
            if (subtitlesRunning && !running) {
                NoticeCard("「字幕」正在擷取手機播放的聲音。Android 同時間只允許一個螢幕擷取，開始螢幕翻譯後那邊會停止。")
            }

            if (!running && !settings.screenTileAdded) {
                TipCard(
                    "加到快速設定面板：在任何 App 裡從上方往下拉，點一下就能開始或停止，不用先回到這裡。",
                    actionLabel = "加入",
                    onAction = {
                        QuickTiles.requestAdd(context, screen = true) {
                            App.graph.settings.update { it.copy(screenTileAdded = true) }
                        }
                    },
                    title = "更快開始",
                )
            }

            // 漫畫的對話框：直排的欄合併成一句再翻，句子才通順、也翻得快
            Column(Modifier.fillMaxWidth().paper().padding(horizontal = 14.dp, vertical = 6.dp)) {
                SwitchRow(
                    "合併直排對話框",
                    settings.mergeVertical,
                    { on -> App.graph.settings.update { it.copy(mergeVertical = on) } },
                    body = "看漫畫時把同一個對話框的每一欄接成一句再翻。合併錯了可以關掉。",
                )
                // 用哪一套引擎找出畫面上的字（相機分頁也是同一套）
                val states by App.graph.models.states.collectAsState()
                val ocrError by App.graph.ocr.paddleError.collectAsState()
                val ocr = remember(settings, states, ocrError) { App.graph.ocr.active(UseCase.SCREEN) }
                val nav = LocalAppNav.current
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("文字辨識引擎：${ocr.shortName}", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (ocr.bundled) {
                                "直排的漫畫、遊戲文字讀得亂的話，下載 PP-OCRv6 漫畫版（22 MB）就會自動改用它。"
                            } else {
                                "直排文字比較準；覺得慢或有問題可以在「設定 → 用途」改回內建的 ML Kit。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = nav.openOcrModels) { Text("更換") }
                }
            }

            BubbleLookPanel()

            SpeedPanel(showSpeed, { showSpeed = !showSpeed }, running)

            // 注意事項平常收起來，畫面乾淨一點
            Foldout("使用須知", showNotes, { showNotes = !showNotes }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    NOTES.forEach { note ->
                        Row {
                            Text("・", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        BigActionButton(
            text = if (running) "停止螢幕翻譯" else "開始螢幕翻譯",
            icon = Icons.AutoMirrored.Outlined.ScreenShare,
            running = running,
            onClick = { if (running) ScreenTranslateService.stop(context) else start() },
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
        )
    }
}

/** 浮動按鈕「譯」的樣子：大小、靠邊時吃進螢幕邊多少、拉多遠打開選單、要不要底座、拖曳時的文字提示（執行中改了馬上套用）。 */
@Composable
internal fun BubbleLookPanel() {
    val settings by App.graph.settings.state.collectAsState()
    Column(
        Modifier.fillMaxWidth().paper().padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("浮動按鈕「譯」", style = MaterialTheme.typography.bodyLarge)
        Text("大小", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SegmentedChoice(
            BubbleSize.entries.map { it to it.label },
            settings.bubbleSize,
            { v -> App.graph.settings.update { it.copy(bubbleSize = v) } },
            Modifier.fillMaxWidth(),
            fill = true,
        )
        Text("靠邊時", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SegmentedChoice(
            BubbleTuck.entries.map { it to it.label },
            settings.bubbleTuck,
            { v -> App.graph.settings.update { it.copy(bubbleTuck = v) } },
            Modifier.fillMaxWidth(),
            fill = true,
        )
        Text("拉多遠打開選單", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SegmentedChoice(
            BubblePull.entries.map { it to it.label },
            settings.bubblePull,
            { v -> App.graph.settings.update { it.copy(bubblePull = v) } },
            Modifier.fillMaxWidth(),
            fill = true,
        )
        SwitchRow(
            "靠邊時顯示底座",
            settings.bubbleHolder,
            { on -> App.graph.settings.update { it.copy(bubbleHolder = on) } },
            body = "按鈕後面加一個貼著邊的半圓底座。吃進邊緣時不加也看得出靠在邊上，畫面比較乾淨。",
        )
        SwitchRow(
            "拖曳時顯示文字提示",
            settings.bubbleHints,
            { on -> App.graph.settings.update { it.copy(bubbleHints = on) } },
            body = "拉出來時的「往內拉出來打開選單／放開打開選單」、✕ 下面的「結束」。熟悉之後可以關掉，畫面比較乾淨。",
        )
    }
}

/**
 * 「速度」：最近一次各階段花的時間，以及同時翻幾句的設定。
 * 覺得慢的時候看這裡就知道是慢在辨識還是翻譯，也可以整段複製回報。
 */
@Composable
internal fun SpeedPanel(open: Boolean, onToggle: () -> Unit, running: Boolean) {
    val context = LocalContext.current
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val timing by ScreenTranslateBus.timing.collectAsState()
    val perf by g.llm.perf.collectAsState()
    val ocrTiming by g.ocr.lastTiming.collectAsState()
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
            add("本地模型" to "每秒 ${"%.1f".format(p.genPerSec)} 個 token（同時最多 ${p.maxActive} 句）")
        }
    }
    val summary = when {
        timing.translated > 0 -> "${timing.translated} 句 ${seconds(timing.totalMs)}"
        running -> "還沒有資料"
        else -> "同時翻 ${settings.llmParallel} 句"
    }
    Foldout("速度", open, onToggle, summary = summary) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("同時翻幾句", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SegmentedChoice(
                listOf(1 to "1", 2 to "2", 4 to "4", 8 to "8"),
                settings.llmParallel,
                { n -> g.settings.update { it.copy(llmParallel = n) } },
                Modifier.fillMaxWidth(),
                fill = true,
            )
            Text(
                "本地模型幾句一起算，總速度比一句一句算快；字多的畫面（漫畫、文章）差別最明顯。" +
                    "哪個數字最快每支手機不同，可以到「設定 → 一般設定 → 測速」實測。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (lines.isEmpty()) {
                Text(
                    "開始螢幕翻譯之後，這裡會顯示辨識和翻譯各花了多少時間。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                InkRule()
                for ((label, value) in lines) {
                    Row {
                        Text(label, Modifier.width(88.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.bodySmall)
                    }
                }
                TextButton(onClick = {
                    val text = "旅日翻譯 螢幕翻譯速度\n" + lines.joinToString("\n") { "${it.first}：${it.second}" } +
                        "\n同時翻 ${settings.llmParallel} 句・執行緒 ${settings.llmThreads}"
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("螢幕翻譯速度", text))
                    Toast.makeText(context, "已複製", Toast.LENGTH_SHORT).show()
                }) { Text("複製這些數字") }
            }
        }
    }
}

private fun seconds(ms: Long): String = "%.1f 秒".format(ms / 1000.0)

private val NOTES = listOf(
    "開始時系統會問是否允許擷取螢幕，請選「整個螢幕」。",
    "畫面只在手機上辨識文字；只有設定使用雲端翻譯時，辨識出來的文字才會送到雲端。",
    "浮動按鈕「譯」平常靠在螢幕左邊或右邊（大小、吃進邊緣多少、要不要底座可以在上面調）。可以拖曳，放開會吸到比較近的那一邊；拖曳時下方會出現 ✕，拖到上面就結束。",
    "把「譯」從邊上往畫面內側拉出來再放開，會叫出選單：換翻譯方式、結束。拉的時候會從邊上拉出一條水平的底座（像抽屜），拉夠遠變成金邊、上面寫「放開打開選單」；拉過畫面中間就是換到另一邊。即時、點一下翻譯時長按也可以。通知列也有「停止」。",
    "翻譯時按鈕外圈是進度：轉圈＝正在找字；一圈慢慢填滿＝翻好幾句了，旁邊的小數字是還剩幾句。",
    "譯文直接用原文的底色和字色蓋在原文的位置（和系統「畫圈搜尋」的翻譯一樣），不另外加框。",
    "即時翻譯、點一下翻譯的譯文最多只能 80% 不透明（Android 的規定，這樣才能照常點下面的 App），底下會隱約看到原文；按住翻譯是暫停的畫面，看不到原文。",
    "譯文顯示時，有些 App 的付款、確認按鈕會點不動：即時翻譯先點一下「譯」暫停，點一下翻譯就再點一下「譯」收起來，再操作。",
    "相機分頁的「按住翻譯」是另外的設定，和這裡的翻譯方式分開。",
    "手機變熱時，即時翻譯會自動放慢；很熱時先暫停，降溫後自動繼續（點一下「譯」可以馬上繼續）。浮動按鈕旁會跳提醒，可以一鍵結束；不想看提醒可以在「設定 → 一般 → 效能」關掉。",
    "原文是直排的（漫畫的對話框），譯文也直排。角色名、地名的固定翻法可以寫在「設定 → 一般 → 名詞表」。",
    "有版權保護的 App（部分影音串流、銀行）擷取到的畫面是黑的，無法翻譯。",
    "鎖定螢幕後系統會結束螢幕擷取，要再開始一次。",
)
