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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ripple
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import tw.jptranslator.ui.theme.Band
import tw.jptranslator.ui.theme.Seal
import tw.jptranslator.ui.theme.SectionTitle
import tw.jptranslator.ui.theme.TitlePlate
import tw.jptranslator.ui.theme.clothGround
import tw.jptranslator.ui.theme.paper
import tw.jptranslator.ui.theme.plain
import tw.jptranslator.ui.theme.pressScale
import tw.jptranslator.ui.theme.pageGround
import tw.jptranslator.ui.theme.stampIn
import tw.jptranslator.ui.theme.deco
import tw.jptranslator.ui.theme.styleShape
import tw.jptranslator.ui.theme.forLang
import tw.jptranslator.ui.theme.langColor
import tw.jptranslator.ui.theme.stateColors

/** 從任何畫面跳到其他分頁（例如「去下載模型」）。 */
class AppNav(
    /** 翻譯模型的下載與管理 */
    val openModels: () -> Unit = {},
    /** 語音辨識模型的下載與管理 */
    val openSpeechModels: () -> Unit = {},
    /** 文字辨識引擎（相機、螢幕翻譯用）的選擇與下載 */
    val openOcrModels: () -> Unit = {},
    /** 一般設定（雲端 AI 的金鑰等） */
    val openSettings: () -> Unit = {},
    /** 各用途用哪些模型的總覽 */
    val openUses: () -> Unit = {},
    /** 影片轉字幕（看處理進度） */
    val openVideo: () -> Unit = {},
)

val LocalAppNav = staticCompositionLocalOf { AppNav() }

/** 這一頁是哪一種用法（決定狀態列和快速切換面板顯示哪些模型）；設定頁是 null。 */
val LocalUseCase = staticCompositionLocalOf<tw.jptranslator.models.UseCase?> { null }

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
            Column(Modifier.fillMaxSize().pageGround(pattern = true).padding(20.dp)) {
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
            .height(5.dp)
            .clip(styleShape(1.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Box(Modifier.fillMaxWidth(v).height(5.dp).background(color))
    }
}

/** 可點的小標籤（像一張小紙籤）：選到的染成藍色。 */
@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = styleShape(4.dp)
    val bg by animateColorAsState(if (selected) scheme.primary else scheme.surfaceContainerLowest, label = "pill")
    Text(
        text,
        modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, if (selected) scheme.primary else scheme.outlineVariant, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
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
        StateKind.LIVE -> if (onImage) Color(0xFFFF8A70) else sc.onLive
        StateKind.BUSY -> if (onImage) Color(0xFFFFC870) else sc.busy
        StateKind.DONE -> if (onImage) Color(0xFF8AD6AE) else sc.ok
        StateKind.ERROR -> if (onImage) Color(0xFFFFB4AB) else scheme.error
    }
    val bg = when {
        onImage -> Color(0xFF0A101C).copy(alpha = 0.78f)
        kind == StateKind.IDLE -> scheme.surfaceContainerLowest
        // 進行中：整塊朱色，像蓋上去的印
        kind == StateKind.LIVE -> sc.live
        kind == StateKind.BUSY -> sc.busyContainer
        kind == StateKind.DONE -> sc.okContainer
        else -> scheme.errorContainer
    }
    val fg = when {
        onImage -> Color.White
        kind == StateKind.IDLE -> scheme.onSurfaceVariant
        kind == StateKind.LIVE -> sc.onLive
        kind == StateKind.BUSY -> sc.onBusyContainer
        kind == StateKind.DONE -> sc.onOkContainer
        else -> scheme.onErrorContainer
    }
    val shape = styleShape(4.dp)
    Row(
        modifier
            // 變成「進行中」時像蓋章一樣落下來
            .then(if (kind == StateKind.LIVE) Modifier.stampIn(kind) else Modifier)
            .clip(shape)
            .background(bg)
            .then(if (kind == StateKind.IDLE && !onImage) Modifier.border(1.dp, scheme.outlineVariant, shape) else Modifier)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (kind) {
            StateKind.IDLE -> Box(Modifier.size(7.dp).rotate(45f).background(accent.copy(alpha = 0.6f)))
            StateKind.LIVE -> PulsingDot(accent)
            StateKind.BUSY -> CircularProgressIndicator(Modifier.size(14.dp), color = accent, strokeWidth = 2.dp)
            StateKind.DONE -> Icon(Icons.Outlined.CheckCircle, null, Modifier.size(16.dp), tint = accent)
            StateKind.ERROR -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(16.dp), tint = accent)
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            color = fg,
            style = MaterialTheme.typography.labelLarge.let { if (kind == StateKind.LIVE) it.copy(fontWeight = FontWeight.Bold) else it },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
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

/** 二選一（或少數幾個選項）的切換條，選到的那格染成藍色。 */
@Composable
fun <T> SegmentedChoice(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    fill: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val outer = styleShape(6.dp)
    val inner = styleShape(4.dp)
    Row(
        modifier
            .clip(outer)
            .background(scheme.surfaceContainerLowest)
            .border(1.dp, scheme.outlineVariant, outer)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for ((value, label) in options) {
            val on = value == selected
            val bg by animateColorAsState(if (on) scheme.primary else Color.Transparent, label = "segment")
            Text(
                label,
                (if (fill) Modifier.weight(1f) else Modifier)
                    .clip(inner)
                    .background(bg)
                    .clickable(role = Role.RadioButton) { onSelect(value) }
                    // 平均分配寬度時，文字可以用到整格
                    .padding(horizontal = if (fill) 4.dp else 18.dp, vertical = 9.dp),
                color = if (on) scheme.onPrimary else scheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 可以選取的大卡片（圖示、標題、一兩行說明），用在「選一種方式」的地方。選到的那張右上角蓋一個朱印。 */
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
    val shape = styleShape(6.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (selected) scheme.surfaceContainerLowest else scheme.surfaceContainerLow)
            .border(BorderStroke(if (selected) 2.dp else 1.dp, if (selected) scheme.primary else scheme.outlineVariant), shape)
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
                color = scheme.onSurface,
                maxLines = 1,
            )
            if (selected) {
                Seal(
                    "選",
                    Modifier.stampIn().semantics { contentDescription = "已選取" },
                    filled = true,
                    tilt = -6f,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
}

/** 每頁最主要的那顆大按鈕：一塊藍染的布；執行中變成朱色的「停止」。 */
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
    val w = deco
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val source = remember { MutableInteractionSource() }
    val ground by animateColorAsState(
        when {
            !enabled -> scheme.onSurface.copy(alpha = 0.12f).compositeOver(scheme.surface)
            running -> sc.live
            else -> w.action
        },
        label = "action",
    )
    val content = when {
        !enabled -> scheme.onSurface.copy(alpha = 0.38f)
        running -> sc.onLive
        else -> w.onAction
    }
    val shape = styleShape(8.dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(60.dp)
            .pressScale(source)
            .clip(shape)
            .clothGround(ground, if (enabled) content else Color.Transparent)
            .border(1.dp, if (enabled && !running) w.actionEdge else Color.Transparent, shape)
            .clickable(interactionSource = source, indication = ripple(color = content), enabled = enabled, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(if (running) Icons.Outlined.Stop else icon, null, Modifier.size(24.dp), tint = content)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, color = content)
    }
}

/** 翻譯方向：點一下就對調（日→中 ⇄ 中→日）。像布條上的一張紙籤。 */
@Composable
fun DirectionSwitch(source: Lang, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val target = source.other
    val w = deco
    val shape = styleShape(4.dp)
    val turn by animateFloatAsState(if (source == Lang.JA) 0f else 180f, label = "swap")
    Row(
        modifier
            .clip(shape)
            .background(w.chip)
            .border(1.dp, w.chipEdge, shape)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { contentDescription = "翻譯方向：${source.label}翻成${target.label}，點一下對調" }
            .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(source.short, color = langColor(source), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
        Text("→", Modifier.padding(horizontal = 3.dp), color = w.onChip.copy(alpha = 0.6f), style = MaterialTheme.typography.titleMedium.plain())
        Text(target.short, color = langColor(target), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Outlined.SwapHoriz, null, Modifier.size(18.dp).rotate(turn), tint = w.onChip.copy(alpha = 0.6f))
    }
}

/**
 * 每頁最上面那一條藍染的布：左邊是朱色的直書頁名和引擎狀態（點了可以快速切換），右邊放這一頁自己的按鈕。
 * [engineNotice]：還沒有任何可用的翻譯引擎時，在下面多一張提醒（設定分頁本身就在管模型，不用顯示）。
 */
@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    engineNotice: Boolean = true,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Column(modifier.fillMaxWidth()) {
        Band(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    // 布條一路鋪到狀態列後面
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 10.dp)
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TitlePlate(title)
                // 狀態可以用到右邊按鈕以外的全部寬度（載入中的說明比較長）
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { EngineStatusBar() }
                trailing()
            }
        }
        if (engineNotice) EngineMissingNotice(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp))
    }
}

/** 布條上的圓形圖示按鈕（紙色的圖示）。 */
@Composable
fun BandIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(40.dp)) {
        Icon(icon, description, tint = deco.onBand)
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
    val shape = styleShape(6.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.errorContainer)
            .border(1.dp, scheme.error.copy(alpha = 0.35f), shape)
            // 左邊一條臙脂色的粗線
            .drawBehind { drawRect(scheme.error, size = Size(4.dp.toPx(), size.height)) }
            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.WarningAmber, null, tint = scheme.error)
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
    val gold = deco.accent
    Row(
        modifier
            .fillMaxWidth()
            .paper()
            .drawBehind { drawRect(gold, size = Size(4.dp.toPx(), size.height)) }
            .padding(start = 16.dp, end = if (actionLabel.isBlank()) 14.dp else 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.TipsAndUpdates, null, Modifier.size(22.dp), tint = gold)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        // 沒有動作的提示就只有說明文字
        if (actionLabel.isNotBlank()) TextButton(onClick = onAction) { Text(actionLabel, fontWeight = FontWeight.Bold) }
    }
}

/** 小標題（卡片外面的分組名稱）。 */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    SectionTitle(text, modifier.padding(start = 2.dp))
}
