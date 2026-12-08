package tw.jptranslator.ui.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.ui.theme.forLang

/** 頁面頂端的引擎狀態：目前會用本地哪個模型、或雲端。 */
@Composable
fun EngineStatusBar(modifier: Modifier = Modifier) {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val llm by g.llm.status.collectAsState()
    val states by g.models.states.collectAsState()
    val local = remember(settings, states) { g.translator.localModel() }
    val cloudOk = settings.claudeApiKey.isNotBlank()

    val (icon, text) = when {
        settings.engineMode == EngineMode.CLOUD_ONLY ->
            Icons.Outlined.Cloud to if (cloudOk) "雲端・${settings.cloudModel.label}" else "雲端（尚未設定 API Key）"
        settings.engineMode == EngineMode.CLOUD_FIRST && cloudOk ->
            Icons.Outlined.Cloud to "雲端優先・${settings.cloudModel.label}"
        local == null ->
            if (cloudOk && settings.engineMode != EngineMode.LOCAL_ONLY) Icons.Outlined.Cloud to "尚未下載本地模型，使用雲端"
            else Icons.Outlined.CloudOff to "尚未下載翻譯模型"
        else -> Icons.Outlined.Memory to when (val s = llm) {
            is LlmStatus.Loading -> "載入中：${s.name}"
            is LlmStatus.Ready -> "本地・${s.name}"
            is LlmStatus.Error -> "本地模型錯誤：${s.message}"
            LlmStatus.Idle -> "本地・${local.name}"
        }
    }
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (llm is LlmStatus.Loading) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        } else {
            Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 全螢幕大字，拿給對方看；可以翻轉 180° 讓坐在對面的人閱讀。 */
@Composable
fun BigTextDialog(
    text: String,
    lang: Lang,
    subText: String?,
    subLang: Lang?,
    onDismiss: () -> Unit,
) {
    val g = App.graph
    val scope = rememberCoroutineScope()
    var flipped by remember { mutableStateOf(false) }
    val angle by animateFloatAsState(if (flipped) 180f else 0f, label = "flip")
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().padding(20.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "關閉") }
                    Row {
                        IconButton(onClick = { scope.launch { g.speaker.speak(text, lang) } }) {
                            Icon(Icons.AutoMirrored.Outlined.VolumeUp, "朗讀")
                        }
                        IconButton(onClick = { flipped = !flipped }) {
                            Icon(Icons.Outlined.ScreenRotation, "翻轉給對方看")
                        }
                    }
                }
                Box(
                    Modifier.weight(1f).fillMaxWidth().rotate(angle).verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text,
                            style = MaterialTheme.typography.displayMedium.forLang(lang).copy(lineHeight = 56.sp),
                            textAlign = TextAlign.Center,
                        )
                        if (!subText.isNullOrBlank() && subLang != null) {
                            Spacer(Modifier.height(24.dp))
                            Text(
                                subText,
                                style = MaterialTheme.typography.titleLarge.forLang(subLang),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
                FilledTonalButton(onClick = { flipped = !flipped }, Modifier.fillMaxWidth()) {
                    Text(if (flipped) "轉回來" else "翻轉 180°（給對面的人看）")
                }
            }
        }
    }
}

/** 說話時的音量條。 */
@Composable
fun LevelMeter(level: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val v by animateFloatAsState((level * 8f).coerceIn(0.05f, 1f), label = "level")
    Box(
        modifier
            .height(6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(Modifier.fillMaxWidth(v).height(6.dp).clip(CircleShape).background(color))
    }
}

/** 可點的小標籤。 */
@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text,
        modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        color = fg,
        style = MaterialTheme.typography.labelLarge,
    )
}
