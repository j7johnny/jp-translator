package tw.jptranslator.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.outlined.Forum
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.Lang
import tw.jptranslator.models.ModelManager
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.engine.Feature
import tw.jptranslator.ui.engine.FeatureChecklist

/**
 * 第一次使用：歡迎 → 勾選要用的功能 → 下載需要的模型，進到 App。
 * 權限不在這裡要，用到的那一頁才要。
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = step > 0) { step = 0 }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        AnimatedContent(step, Modifier.safeDrawingPadding(), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "onboarding") { s ->
            if (s == 0) Welcome(onNext = { step = 1 }) else ChooseFeatures(onDone)
        }
    }
}

@Composable
private fun Welcome(onNext: () -> Unit) {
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
                    "看不懂、聽不懂、說不出來的時候，拿出來就能翻。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Point(Icons.Outlined.CameraAlt, "讀", "貼上文字、對著招牌和菜單，或直接翻其他 App 的畫面。")
                Point(Icons.Outlined.ClosedCaption, "聽", "影片、直播的聲音即時變成字幕；也能把整部影片轉成字幕檔。")
                Point(Icons.Outlined.Forum, "說", "面對面輪流說，翻好念給對方聽。")
            }
            HelpText("目前支援：${Lang.entries.joinToString(" ⇄ ") { it.label }}。翻譯在手機上完成，不用網路；也可以改用雲端 AI。")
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

@Composable
private fun ChooseFeatures(onDone: () -> Unit) {
    val g = App.graph
    val states by g.models.states.collectAsState()
    var selected by rememberSaveable(
        stateSaver = androidx.compose.runtime.saveable.listSaver(
            save = { set: Set<Feature> -> set.map { it.name } },
            restore = { names -> names.mapNotNull { n -> Feature.entries.firstOrNull { it.name == n } }.toSet() },
        ),
    ) { mutableStateOf(setOf(Feature.READ, Feature.TALK)) }

    val ids = Feature.ids(selected)
    val missing = remember(states, ids) { g.models.missing(ids) }
    val bytes = missing.sumOf { it.totalBytes }
    val free = remember(states) { g.models.freeBytes() }
    val enoughSpace = bytes + 200L * 1024 * 1024 <= free

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 32.dp, bottom = 16.dp)) {
            Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("想用哪些功能？", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "勾選後會下載需要的模型，之後不用網路也能翻。隨時可以在「設定 → 模型」增減。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            FeatureChecklist(
                selected,
                onToggle = { f, on -> selected = if (on) selected + f else selected - f },
                states = states,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (missing.isNotEmpty()) {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row {
                                Text("需要下載", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                Text(ModelManager.formatBytes(bytes), style = MaterialTheme.typography.titleMedium)
                            }
                            HelpText("手機剩餘空間 ${ModelManager.formatBytes(free)}・重複用到的模型只下載一次・建議連 Wi-Fi")
                        }
                    }
                }
                if (!enoughSpace) {
                    Banner("手機的空間不夠放這些模型。少選幾個功能，或先清出一些空間。", tone = Tone.WARNING)
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = PagePadding + 8.dp).padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Button(
                onClick = {
                    g.models.downloadAll(ids)
                    onDone()
                },
                Modifier.fillMaxWidth(),
                enabled = missing.isEmpty() || enoughSpace,
            ) {
                Text(if (missing.isEmpty()) "開始使用" else "下載並開始")
            }
            if (missing.isNotEmpty()) {
                TextButton(onClick = onDone) { Text("先不下載") }
            }
        }
    }
}

/** 從 1.x 升級上來的人看一次：東西搬到哪裡了。 */
@Composable
fun WhatsNewDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("2.0 的介面重新設計了") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NewPoint("多了「文字」分頁", "貼上、輸入，或從其他 App 分享文字過來就翻。")
                NewPoint("設定在每一頁的右上角", "模型、雲端服務、名詞表都在裡面，按主題分開。")
                NewPoint("換模型：點每一頁上方的引擎晶片", "每個功能各自記住自己的模型；清單裡可以直接下載。")
                HelpText("已經下載的模型和原本的設定都還在。")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
    )
}

@Composable
private fun NewPoint(title: String, body: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        Text(body, style = MaterialTheme.typography.bodyMedium)
    }
}
