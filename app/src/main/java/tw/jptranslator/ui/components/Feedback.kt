package tw.jptranslator.ui.components

import tw.jptranslator.ui.theme.skin.LookBox
import tw.jptranslator.ui.theme.skin.SkinKit
import tw.jptranslator.ui.theme.skin.SumiKit
import tw.jptranslator.ui.theme.skin.MangaKit
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.LocalSkin
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.ScreenRotation
import androidx.compose.material.icons.outlined.WarningAmber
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.ui.theme.OnImage
import tw.jptranslator.ui.theme.extended
import tw.jptranslator.ui.theme.forLang

/** 訊息的語氣：決定 [Banner] 的顏色和圖示。 */
enum class Tone { INFO, SUCCESS, WARNING, ERROR }

/**
 * 橫幅：頁面上「需要知道或處理的事」。可以帶一顆主要動作、一顆次要動作，或可以關掉。
 * - INFO：建議、說明、還沒準備好（不是錯誤）。
 * - WARNING：要注意（發熱、會比較慢）。
 * - ERROR：真的出錯了。
 * - SUCCESS：完成。
 * 暫時性的訊息（「已複製」）用 [LocalMessenger]，不要用這個。
 */
@Composable
fun Banner(
    text: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.INFO,
    title: String? = null,
    icon: ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    content: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val ext = MaterialTheme.extended
    val (bg, fg) = when (tone) {
        Tone.INFO -> scheme.secondaryContainer to scheme.onSecondaryContainer
        Tone.SUCCESS -> ext.successContainer to ext.onSuccessContainer
        Tone.WARNING -> ext.warningContainer to ext.onWarningContainer
        Tone.ERROR -> scheme.errorContainer to scheme.onErrorContainer
    }
    val mark = icon ?: when (tone) {
        Tone.INFO -> Icons.Outlined.Info
        Tone.SUCCESS -> Icons.Outlined.CheckCircle
        Tone.WARNING -> Icons.Outlined.WarningAmber
        Tone.ERROR -> Icons.Outlined.ErrorOutline
    }
    val kit = LocalSkin.current
    // 一般的說明、提醒用包裝的橫幅；警告、錯誤、完成維持固定的顏色，才一眼看得出來
    val skinned = kit != null && tone == Tone.INFO
    val textColor = if (kit != null && skinned) kit.look(Part.BANNER).content else fg
    BannerSurface(skinned, modifier.fillMaxWidth(), bg, fg) {
        Column(Modifier.padding(start = 16.dp, end = if (onDismiss != null) 4.dp else 16.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(mark, null, Modifier.padding(top = 2.dp).size(20.dp))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(top = 1.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (title != null) Text(title, style = MaterialTheme.typography.titleSmall.let { if (skinned) it.display(title, if (kit is MangaKit) 1.1f else 1.3f) else it })
                    if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium)
                    content?.invoke()
                }
                if (onDismiss != null) {
                    IconButton(onClick = onDismiss, Modifier.size(40.dp)) { Icon(Icons.Outlined.Close, "關閉", Modifier.size(20.dp)) }
                }
            }
            if (actionLabel != null || secondaryLabel != null) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp, end = if (onDismiss != null) 12.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    if (secondaryLabel != null && onSecondary != null) {
                        TextButton(onClick = onSecondary) { Text(secondaryLabel, color = textColor) }
                    }
                    if (actionLabel != null && onAction != null) {
                        when (tone) {
                            Tone.ERROR, Tone.WARNING -> FilledTonalButton(onClick = onAction) { Text(actionLabel) }
                            else -> Button(onClick = onAction) { Text(actionLabel) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BannerSurface(skinned: Boolean, modifier: Modifier, color: Color, contentColor: Color, content: @Composable () -> Unit) {
    if (skinned) {
        PartSurface(Part.BANNER, modifier, MaterialTheme.shapes.medium, color, contentColor, content)
    } else {
        Surface(modifier, shape = MaterialTheme.shapes.medium, color = color, contentColor = contentColor, content = content)
    }
}

/** 狀態的種類：待命、進行中（即時、聆聽）、處理中、完成、出錯。 */
enum class StatusKind { IDLE, LIVE, BUSY, DONE, ERROR }

/**
 * 狀態晶片：一個記號＋一小段文字（「聆聽中」「翻譯中 3/8」「完成」）。
 * [onImage]：疊在相機畫面、照片上時用（深色半透明底）。
 */
@Composable
fun StatusChip(kind: StatusKind, text: String, modifier: Modifier = Modifier, onImage: Boolean = false) {
    val kit = LocalSkin.current
    if (kit != null && kind == StatusKind.LIVE && !onImage) {
        LiveStatus(kit, text, modifier)
        return
    }
    val scheme = MaterialTheme.colorScheme
    val ext = MaterialTheme.extended
    val bg: Color
    val fg: Color
    val accent: Color
    if (onImage) {
        bg = OnImage.scrim
        fg = OnImage.content
        accent = when (kind) {
            StatusKind.IDLE -> OnImage.contentDim
            StatusKind.LIVE -> OnImage.live
            StatusKind.BUSY -> OnImage.busy
            StatusKind.DONE -> OnImage.done
            StatusKind.ERROR -> OnImage.error
        }
    } else {
        when (kind) {
            StatusKind.IDLE -> { bg = scheme.surfaceContainerHigh; fg = scheme.onSurfaceVariant; accent = scheme.outline }
            StatusKind.LIVE -> { bg = scheme.primaryContainer; fg = scheme.onPrimaryContainer; accent = scheme.primary }
            StatusKind.BUSY -> { bg = scheme.secondaryContainer; fg = scheme.onSecondaryContainer; accent = scheme.secondary }
            StatusKind.DONE -> { bg = ext.successContainer; fg = ext.onSuccessContainer; accent = ext.success }
            StatusKind.ERROR -> { bg = scheme.errorContainer; fg = scheme.onErrorContainer; accent = scheme.error }
        }
    }
    Row(
        modifier
            .clip(MaterialTheme.shapes.small)
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
            when (kind) {
                StatusKind.IDLE -> Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
                StatusKind.LIVE -> PulsingDot(accent, Modifier.size(8.dp))
                StatusKind.BUSY -> CircularProgressIndicator(Modifier.size(12.dp), color = accent, strokeWidth = 2.dp)
                StatusKind.DONE -> Icon(Icons.Outlined.CheckCircle, null, Modifier.size(14.dp), tint = accent)
                StatusKind.ERROR -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(14.dp), tint = accent)
            }
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
    }
}

/** 進行中的狀態（包裝用）。水墨是一顆朱印：聆聽中蓋「聽」、其他蓋「譯」。 */
@Composable
private fun LiveStatus(kit: SkinKit, text: String, modifier: Modifier) {
    val look = kit.look(Part.STATUS)
    // 外面多包一層：放在 Column 裡時不會被撐成整列寬
    Row(modifier) {
        LookBox(look) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kit is SumiKit) Seal(if ("聽" in text) "聽" else "譯", 28.dp) else PulsingDot(look.dim, Modifier.size(9.dp))
                Text(text, style = MaterialTheme.typography.labelLarge, color = look.content, maxLines = 1)
            }
        }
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

/** 說話時的音量條。 */
@Composable
fun LevelMeter(level: Float, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    val v by animateFloatAsState((level * 8f).coerceIn(0.05f, 1f), label = "level")
    Box(
        modifier
            .height(4.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Box(Modifier.fillMaxWidth(v).height(4.dp).clip(CircleShape).background(color))
    }
}

/**
 * 空白狀態、整頁的說明：大圖示、標題、一兩句說明、（可選）一顆動作。放在頁面中間。
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (body != null) {
            Text(
                body,
                Modifier.widthIn(max = 320.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            Button(onClick = onAction) { Text(actionLabel) }
        }
        if (secondaryLabel != null && onSecondary != null) {
            TextButton(onClick = onSecondary) { Text(secondaryLabel) }
        }
    }
}

/**
 * 暫時的訊息（Snackbar）。取代 Toast：`LocalMessenger.current.show("已複製")`。
 * 可以帶一顆動作（例如「復原」「去設定」）。
 */
class Messenger(private val post: (text: String, actionLabel: String?, onAction: (() -> Unit)?) -> Unit = { _, _, _ -> }) {
    fun show(text: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) = post(text, actionLabel, onAction)
}

val LocalMessenger = staticCompositionLocalOf { Messenger() }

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
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "關閉") }
                    IconButton(onClick = { scope.launch { g.speaker.speak(text, lang) } }) {
                        Icon(Icons.AutoMirrored.Outlined.VolumeUp, "朗讀")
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
                    Icon(Icons.Outlined.ScreenRotation, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (flipped) "轉回來" else "轉 180° 給對面的人看")
                }
            }
        }
    }
}
