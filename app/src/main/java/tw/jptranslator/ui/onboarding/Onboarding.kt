package tw.jptranslator.ui.onboarding

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.Lang
import tw.jptranslator.core.ModelPack
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelManager
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.components.rememberResumeTick
import tw.jptranslator.ui.engine.Feature
import tw.jptranslator.ui.engine.FeatureChecklist
import tw.jptranslator.ui.engine.PackChoice
import tw.jptranslator.ui.engine.PackPlan
import tw.jptranslator.ui.nav.LocalAppNav

/** 現在用什麼上網（只用來提醒「建議連 Wi-Fi」，不擋下載）。 */
internal enum class NetworkKind { WIFI, CELLULAR, NONE }

/** 看一下現在的網路。只讀狀態（ACCESS_NETWORK_STATE 是安裝時就有的一般權限，不會跳出詢問）。 */
private fun currentNetwork(context: Context): NetworkKind = runCatching {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return NetworkKind.NONE
    when {
        // 開著 VPN 時看不出底下是哪一種，當成不用提醒
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkKind.CELLULAR
        else -> NetworkKind.WIFI
    }
}.getOrDefault(NetworkKind.WIFI)

/**
 * 第一次使用（設計規格 S1）：歡迎 → 勾選要用的功能 → 選一種組合，下載後進到 App。
 * 使用者選的是「功能」和「組合」：整個流程沒有模型名稱，也不在這裡要任何權限（用到的那一頁才要）。
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val g = App.graph
    val context = LocalContext.current
    val settings by g.settings.state.collectAsState()
    val catalog by g.models.models.collectAsState()
    val states by g.models.states.collectAsState()

    var step by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable(
        stateSaver = listSaver(
            save = { set: Set<Feature> -> set.map { it.name } },
            restore = { names -> names.mapNotNull { n -> Feature.entries.firstOrNull { it.name == n } }.toSet() },
        ),
    ) { mutableStateOf(setOf(Feature.TRANSLATE, Feature.VISION)) }
    var pack by rememberSaveable { mutableStateOf(settings.pack) }

    val installed = remember(states) { states.filterValues { it == InstallState.Installed }.keys }
    // 回到 App 時重新看一次空間和網路（可能剛去清了空間、連了 Wi-Fi）
    val tick = rememberResumeTick()
    val free = remember(states, tick) { g.models.freeBytes() }
    val network = remember(tick, step) { currentNetwork(context) }

    fun finish(download: Boolean) {
        // 選了哪一種組合就記下來：之後各頁的準備卡、下載內容都照它算
        g.settings.update { it.copy(pack = pack) }
        if (download) g.models.downloadAll(Feature.ids(selected, pack))
        onDone()
    }

    BackHandler(enabled = step > 0) { step -= 1 }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        AnimatedContent(step, Modifier.safeDrawingPadding(), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "onboarding") { s ->
            when (s) {
                0 -> OnboardingWelcome(onNext = { step = 1 })
                1 -> OnboardingFeatures(
                    selected,
                    ready = Feature.entries.filter { PackPlan.ready(it, pack, catalog, installed) }.toSet(),
                    extraBytes = Feature.entries.associateWith { PackPlan.extraBytes(it, selected, pack, catalog, installed) },
                    totalBytes = PackPlan.bytes(selected, pack, catalog, installed),
                    pack = pack,
                    onToggle = { f, on -> selected = if (on) selected + f else selected - f },
                    onNext = { step = 2 },
                    onSkip = { finish(download = false) },
                    onBack = { step = 0 },
                )
                else -> OnboardingPack(
                    pack,
                    packBytes = ModelPack.entries.associateWith { PackPlan.bytes(selected, it, catalog, installed) },
                    freeBytes = free,
                    network = network,
                    onSelect = { pack = it },
                    onStart = { finish(download = true) },
                    onSkip = { finish(download = false) },
                    onBack = { step = 1 },
                )
            }
        }
    }
}

/** 第一步：歡迎。一句話說明這個 App，下面三行是能做什麼。 */
@Composable
internal fun OnboardingWelcome(onNext: () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 48.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Box(
                Modifier.size(64.dp).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Translate, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
                Text(
                    "沒有網路也能用，讀了什麼只有你知道。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Point(Icons.Outlined.Translate, "翻譯", "打字、貼上，或用說的；翻好可以念給對方聽。")
                Point(Icons.Outlined.CameraAlt, "相機與螢幕", "對著招牌和菜單拍，或直接翻其他 App 的畫面。")
                Point(Icons.Outlined.ClosedCaption, "字幕", "影片、直播的聲音即時變成字幕；也能把整部影片做成字幕檔。")
            }
            HelpText("目前支援：${Lang.entries.joinToString(" ⇄ ") { it.label }}。")
        }
        Button(onClick = onNext, Modifier.fillMaxWidth().padding(bottom = 16.dp)) { Text("開始設定") }
    }
}

@Composable
private fun Point(icon: ImageVector, title: String, body: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 後兩步共用的版面：返回＋標題、可以捲的內容、貼在底部的按鈕區。 */
@Composable
private fun StepPage(title: String, onBack: () -> Unit, bottom: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        AppTopBar(title, onBack = onBack)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
        Column(
            Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = bottom,
        )
    }
}

/**
 * 第二步：勾選要用的功能。[ready]：在 [pack] 這個組合裡已經都下載好的功能；
 * [extraBytes]：照現在勾的來算，再多勾某個功能要多下載多少（功能之間共用的不重複算）；
 * [totalBytes]：勾選的合起來要下載多少（共用的只算一次），顯示在最下面。
 */
@Composable
internal fun OnboardingFeatures(
    selected: Set<Feature>,
    ready: Set<Feature>,
    extraBytes: Map<Feature, Long>,
    totalBytes: Long,
    pack: ModelPack,
    onToggle: (Feature, Boolean) -> Unit = { _, _ -> },
    onNext: () -> Unit = {},
    onSkip: () -> Unit = {},
    onBack: () -> Unit = {},
) {
    StepPage(
        "想用哪些功能？",
        onBack,
        bottom = {
            // 合計固定在按鈕上面：每勾一項就跟著變
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("合計要下載", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        selected.isEmpty() -> "還沒勾選"
                        totalBytes > 0 -> ModelManager.formatBytes(totalBytes)
                        else -> "都下載好了"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Button(onClick = onNext, Modifier.fillMaxWidth(), enabled = selected.isNotEmpty()) { Text("下一步") }
            TextButton(onClick = onSkip) { Text("先不下載") }
        },
    ) {
        HelpText(
            "勾選後會下載需要的內容，之後不用網路也能用。沒勾的功能，之後用到時再下載也可以。",
            Modifier.padding(horizontal = PagePadding),
        )
        FeatureChecklist(selected, ready, extraBytes, onToggle)
        HelpText(
            "有些內容好幾個功能會共用，只下載一次，所以每一項的大小不能直接相加：" +
                "沒勾的那幾項寫的是「再勾它要多下載多少」，會跟著你勾的變。" +
                "合計以「${pack.label}」組合計算，下一步可以換。下載中斷會自動接著下載。",
            Modifier.padding(horizontal = PagePadding),
        )
    }
}

/**
 * 第三步：選一種組合。[packBytes]：勾選的功能在每一種組合裡還要下載多少；[freeBytes]：手機剩下的空間。
 * 空間不夠：按鈕上方提醒、建議改選輕量；用行動網路：提醒建議連 Wi-Fi，但不擋。
 */
@Composable
internal fun OnboardingPack(
    pack: ModelPack,
    packBytes: Map<ModelPack, Long>,
    freeBytes: Long,
    network: NetworkKind = NetworkKind.WIFI,
    onSelect: (ModelPack) -> Unit = {},
    onStart: () -> Unit = {},
    onSkip: () -> Unit = {},
    onBack: () -> Unit = {},
) {
    val bytes = packBytes[pack] ?: 0L
    val fits = PackPlan.fits(bytes, freeBytes)
    val lightBytes = packBytes[ModelPack.LIGHT] ?: 0L
    StepPage(
        "選一種組合",
        onBack,
        bottom = {
            when {
                !fits && pack != ModelPack.LIGHT && PackPlan.fits(lightBytes, freeBytes) -> Banner(
                    "手機只剩 ${ModelManager.formatBytes(freeBytes)}，放不下這個組合。「輕量」只要 ${ModelManager.formatBytes(lightBytes)}。",
                    tone = Tone.WARNING,
                    actionLabel = "改選輕量",
                    onAction = { onSelect(ModelPack.LIGHT) },
                )
                !fits -> Banner(
                    "手機只剩 ${ModelManager.formatBytes(freeBytes)}，放不下。先清出一些空間，或回上一步少選幾個功能。",
                    tone = Tone.WARNING,
                )
                bytes > 0 && network == NetworkKind.CELLULAR -> Banner("現在用的是行動網路。建議連上 Wi-Fi 再下載；要直接下載也可以。")
                bytes > 0 && network == NetworkKind.NONE -> Banner("現在沒有網路。連上網路再按下載，或先不下載、之後再補。")
            }
            // 沒有網路時按了也下載不了：先停用（上面的橫幅說明了原因；連上之後回到這一頁就能按）
            Button(onClick = onStart, Modifier.fillMaxWidth(), enabled = fits && !(bytes > 0 && network == NetworkKind.NONE)) {
                Text(if (bytes > 0) "下載並開始（${ModelManager.formatBytes(bytes)}）" else "開始使用")
            }
            if (bytes > 0) TextButton(onClick = onSkip) { Text("先不下載") }
        },
    ) {
        HelpText("決定翻譯的品質和要下載多少。之後可以在「更多 → 下載內容」換。", Modifier.padding(horizontal = PagePadding))
        PackChoice(pack, packBytes, onSelect, Modifier.padding(horizontal = PagePadding))
        HelpText(
            "大小是你剛才勾的功能全部加起來。手機還有 ${ModelManager.formatBytes(freeBytes)}。建議連 Wi-Fi 下載。",
            Modifier.padding(horizontal = PagePadding),
        )
    }
}

/**
 * 「2.0 改了什麼」：從 1.x 升級上來的人看一次。
 * 「去檢測」只有這支手機可能用得到 NPU 時才有（[tw.jptranslator.AppGraph.npuMaybe]）。
 */
@Composable
fun WhatsNewDialog(onDismiss: () -> Unit) {
    val nav = LocalAppNav.current
    WhatsNewContent(
        canCheckNpu = App.graph.npuMaybe,
        onCheckNpu = {
            onDismiss()
            nav.openNpu()
        },
        onDismiss = onDismiss,
    )
}

/** 「2.0 改了什麼」的畫面（拿狀態就能畫）。[canCheckNpu]：這支手機可能用得到 NPU，多一顆「去檢測」。 */
@Composable
internal fun WhatsNewContent(canCheckNpu: Boolean, onCheckNpu: () -> Unit = {}, onDismiss: () -> Unit = {}) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("2.0 改了什麼") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NewPoint("改名叫「${stringResource(R.string.app_name)}」", "已經下載的內容和原本的設定都還在。")
                NewPoint("底下變成五個分頁", "文字和對話合成「翻譯」；設定搬到「更多」。")
                NewPoint("預設是簡易模式", "畫面上不再出現模型名稱。要自己選模型，到設定最下面開「專業模式」；之前指定過的模型照樣有效。")
                NewPoint("NPU 加速預設關閉", "之前用 NPU 的話，要到「更多 → 設定 → NPU 加速」跑一次檢測，通過了才會再用。")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
        dismissButton = if (canCheckNpu) ({ TextButton(onClick = onCheckNpu) { Text("去檢測") } }) else null,
    )
}

@Composable
private fun NewPoint(title: String, body: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}
