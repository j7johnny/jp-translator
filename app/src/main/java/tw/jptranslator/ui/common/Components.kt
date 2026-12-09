package tw.jptranslator.ui.common

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.TipsAndUpdates
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.ui.theme.forLang
import tw.jptranslator.ui.theme.langColor
import tw.jptranslator.ui.theme.stateColors

/** 從任何畫面跳到其他分頁（例如「去下載模型」）。 */
class AppNav(
    /** 翻譯模型的下載與管理 */
    val openModels: () -> Unit = {},
    /** 語音辨識模型的下載與管理 */
    val openSpeechModels: () -> Unit = {},
    /** 一般設定（雲端 AI 的金鑰等） */
    val openSettings: () -> Unit = {},
)

val LocalAppNav = staticCompositionLocalOf { AppNav() }

/** 從 Compose 拿到的 Context 找出所在的 Activity。 */
fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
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
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text,
        modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        color = fg,
        style = MaterialTheme.typography.labelLarge,
    )
}

// ── 「現在在做什麼」的標示 ─────────────────────────────────────────

/** 各個功能共用的狀態種類：顏色與圖示在每一頁都一樣。 */
enum class StateKind {
    /** 待命，沒有在做事 */
    IDLE,

    /** 進行中：正在聽、即時翻譯開著 */
    LIVE,

    /** 忙碌：辨識中、翻譯中、載入中 */
    BUSY,

    /** 完成 */
    DONE,

    /** 出錯 */
    ERROR,
}

/**
 * 狀態標示。[onImage] 用在相機、照片上面：固定深色半透明底，任何畫面上都看得清楚。
 */
@Composable
fun StatePill(kind: StateKind, text: String, modifier: Modifier = Modifier, onImage: Boolean = false) {
    val sc = stateColors
    val scheme = MaterialTheme.colorScheme
    val accent = when (kind) {
        StateKind.IDLE -> if (onImage) Color.White else scheme.onSurfaceVariant
        StateKind.LIVE -> if (onImage) Color(0xFFFF8A70) else sc.live
        StateKind.BUSY -> if (onImage) Color(0xFFFFC870) else sc.busy
        StateKind.DONE -> if (onImage) Color(0xFF8AD6AE) else sc.ok
        StateKind.ERROR -> if (onImage) Color(0xFFFFB4AB) else scheme.error
    }
    val bg = when {
        onImage -> Color.Black.copy(alpha = 0.72f)
        kind == StateKind.IDLE -> scheme.surfaceContainerHigh
        kind == StateKind.LIVE -> sc.liveContainer
        kind == StateKind.BUSY -> sc.busyContainer
        kind == StateKind.DONE -> sc.okContainer
        else -> scheme.errorContainer
    }
    val fg = when {
        onImage -> Color.White
        kind == StateKind.IDLE -> scheme.onSurfaceVariant
        kind == StateKind.LIVE -> sc.onLiveContainer
        kind == StateKind.BUSY -> sc.onBusyContainer
        kind == StateKind.DONE -> sc.onOkContainer
        else -> scheme.onErrorContainer
    }
    Row(
        modifier
            // 一行時是膠囊形，文字換成兩行時是圓角方塊
            .clip(RoundedCornerShape(18.dp))
            .background(bg)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (kind) {
            StateKind.IDLE -> Box(Modifier.size(8.dp).clip(CircleShape).background(accent.copy(alpha = 0.6f)))
            StateKind.LIVE -> PulsingDot(accent)
            StateKind.BUSY -> CircularProgressIndicator(Modifier.size(14.dp), color = accent, strokeWidth = 2.dp)
            StateKind.DONE -> Icon(Icons.Outlined.CheckCircle, null, Modifier.size(16.dp), tint = accent)
            StateKind.ERROR -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(16.dp), tint = accent)
        }
        Spacer(Modifier.width(8.dp))
        Text(text, color = fg, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** 一閃一閃的小圓點：表示「正在進行」。 */
@Composable
fun PulsingDot(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val a by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "pulse",
    )
    Box(modifier.size(10.dp).alpha(a).clip(CircleShape).background(color))
}

// ── 選擇用的元件 ──────────────────────────────────────────────────

/** 二選一（或少數幾個選項）的切換條，選到的那格會填滿主色。 */
@Composable
fun <T> SegmentedChoice(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    fill: Boolean = false,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((value, label) in options) {
            val on = value == selected
            Text(
                label,
                (if (fill) Modifier.weight(1f) else Modifier)
                    .clip(RoundedCornerShape(50))
                    .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .clickable(role = Role.RadioButton) { onSelect(value) }
                    // 平均分配寬度時，文字可以用到整格
                    .padding(horizontal = if (fill) 4.dp else 18.dp, vertical = 9.dp),
                color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 可以選取的大卡片（圖示、標題、一兩行說明），用在「選一種方式」的地方。 */
@Composable
fun ChoiceCard(
    icon: ImageVector,
    title: String,
    body: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    Column(
        modifier
            .clip(shape)
            .background(if (selected) scheme.primaryContainer else scheme.surfaceContainerLow)
            .border(
                BorderStroke(if (selected) 2.dp else 1.dp, if (selected) scheme.primary else scheme.outlineVariant),
                shape,
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(22.dp), tint = if (selected) scheme.primary else scheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(
                title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
                maxLines = 1,
            )
            if (selected) Icon(Icons.Outlined.CheckCircle, "已選取", Modifier.size(20.dp), tint = scheme.primary)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
        )
    }
}

/** 每頁最主要的那顆大按鈕：開始時是主色，執行中變成朱色的「停止」。 */
@Composable
fun BigActionButton(
    text: String,
    icon: ImageVector,
    running: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val sc = stateColors
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().height(60.dp),
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        colors = if (running) {
            ButtonDefaults.buttonColors(containerColor = sc.live, contentColor = Color.White)
        } else {
            ButtonDefaults.buttonColors()
        },
    ) {
        Icon(if (running) Icons.Outlined.Stop else icon, null, Modifier.size(24.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

/** 翻譯方向：點一下就對調（日→中 ⇄ 中→日）。 */
@Composable
fun DirectionSwitch(source: Lang, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val target = source.other
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { contentDescription = "翻譯方向：${source.label}翻成${target.label}，點一下對調" }
            .padding(start = 14.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(source.short, color = langColor(source), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(" → ", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
        Text(target.short, color = langColor(target), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Outlined.SwapHoriz, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * 每頁最上面那一列：左邊是引擎狀態（點了可以快速切換），右邊放這一頁自己的按鈕。
 * [engineNotice]：還沒有任何可用的翻譯引擎時，在下面多一張提醒（設定分頁本身就在管模型，不用顯示）。
 */
@Composable
fun ScreenHeader(
    modifier: Modifier = Modifier,
    engineNotice: Boolean = true,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 6.dp).heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 狀態列可以用到右邊按鈕以外的全部寬度（載入中的說明比較長）
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { EngineStatusBar() }
            trailing()
        }
        if (engineNotice) EngineMissingNotice(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp))
    }
}

/** 需要使用者處理的提醒（缺權限、缺模型），右邊可以放一顆「去處理」的按鈕。 */
@Composable
fun NoticeCard(
    text: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(scheme.errorContainer)
            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.WarningAmber, null, tint = scheme.onErrorContainer)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.onErrorContainer)
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = scheme.onErrorContainer)
        }
        if (actionLabel != null) {
            TextButton(onClick = onAction, colors = ButtonDefaults.textButtonColors(contentColor = scheme.error)) {
                Text(actionLabel, fontWeight = FontWeight.Bold)
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

/** 小提示（不是問題，只是告訴使用者有更方便的用法），右邊可以放一顆按鈕。 */
@Composable
fun TipCard(text: String, actionLabel: String, onAction: () -> Unit, modifier: Modifier = Modifier, title: String? = null) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(scheme.surfaceContainerLow)
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.TipsAndUpdates, null, Modifier.size(22.dp), tint = scheme.primary)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        TextButton(onClick = onAction) { Text(actionLabel, fontWeight = FontWeight.Bold) }
    }
}

/** 小標題（卡片外面的分組名稱）。 */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
