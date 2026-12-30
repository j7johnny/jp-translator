package tw.jptranslator.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.jptranslator.App
import tw.jptranslator.core.AppLog
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.OnImage

// 專業模式的「找問題用的資訊」（設計規格 S14）。
// 這個檔案裡的元件自己看設定：簡易模式、或關掉「在各頁顯示除錯資訊」時什麼都不畫，
// 各頁直接放上去就好，不用每個地方都判斷一次（也就不會有哪一頁漏掉）。

/** 現在是不是專業模式（模型名稱、各功能指定模型、引擎晶片）。 */
@Composable
fun isProMode(): Boolean {
    val s by App.graph.settings.state.collectAsState()
    return s.proMode
}

/** 要不要顯示除錯資訊：專業模式，而且沒有關掉「在各頁顯示除錯資訊」。 */
@Composable
fun showsDebug(): Boolean {
    val s by App.graph.settings.state.collectAsState()
    return s.showDebug
}

/**
 * 一行除錯資訊的小字（例如「Hy-MT3 1.8B・CPU｜翻譯 0.58s｜新翻」）。簡易模式不會畫出來。
 * [onImage]：疊在相機畫面、影片上面時用白字。[onClick] 有給就可以點（通常是展開完整資訊）。
 * [maxLines]：預設一行，放不下截掉；展開後給大一點。
 */
@Composable
fun DebugLine(
    text: String?,
    modifier: Modifier = Modifier,
    onImage: Boolean = false,
    maxLines: Int = 1,
    onClick: (() -> Unit)? = null,
) {
    if (text.isNullOrBlank() || !showsDebug()) return
    Text(
        text,
        modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        color = if (onImage) OnImage.contentDim else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * 一塊可以收起來的除錯資訊（好幾行）。簡易模式不會畫出來。
 * 疊在影像上（[onImage]）時有半透明的底；點一下收成只剩第一行。
 */
@Composable
fun DebugBlock(lines: List<String>, modifier: Modifier = Modifier, onImage: Boolean = false) {
    if (lines.isEmpty() || !showsDebug()) return
    // 疊在畫面上的那一種預設只露一行：整塊攤開會蓋住下面的譯文，要看再點開
    var open by rememberSaveable { mutableStateOf(!onImage) }
    Column(
        modifier
            // 底要夠深：下面是相機畫面和譯文，半透明的話字疊字看不清楚
            .then(if (onImage) Modifier.background(Color.Black.copy(alpha = 0.86f), MaterialTheme.shapes.small) else Modifier)
            .clickable { open = !open }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        if (open || lines.size == 1) {
            lines.forEach { DebugLine(it, onImage = onImage) }
        } else {
            DebugLine(lines.first() + "　▸ 還有 ${lines.size - 1} 行", onImage = onImage, maxLines = 1)
        }
    }
}

/**
 * 失敗時的卡片。簡易模式：一句話＋〔重試〕。
 * 專業模式多一塊「詳細」：哪一步、哪個模型、程式回報的原始錯誤、當時的溫度和記憶體（從紀錄檔找這句話對應的那一筆），
 * 以及〔複製詳細資訊〕〔看紀錄檔〕。
 *
 * [message] 是顯示給使用者看的那句話；紀錄錯誤時要用同一句（`AppLog.e(…, user = message)`）才找得到詳細資訊。
 */
@Composable
fun FailureCard(
    message: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    retryLabel: String = "重試",
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val debug = showsDebug()
    val nav = LocalAppNav.current
    val clipboard = LocalClipboardManager.current
    val messenger = LocalMessenger.current
    val line = remember(message, debug) { if (debug) AppLog.findError(message) else null }
    var open by rememberSaveable(message) { mutableStateOf(false) }
    Banner(
        message,
        modifier,
        tone = Tone.ERROR,
        title = title,
        actionLabel = if (onRetry != null) retryLabel else null,
        onAction = onRetry,
        onDismiss = onDismiss,
        content = if (line == null) null else {
            {
                Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { open = !open }) { Text(if (open) "收起詳細" else "詳細") }
                        TextButton(onClick = {
                            clipboard.setText(AnnotatedString(line.format()))
                            messenger.show("已複製詳細資訊")
                        }) { Text("複製") }
                        TextButton(onClick = { nav.openLog(line.id) }) { Text("看紀錄檔") }
                    }
                    AnimatedVisibility(open) {
                        SelectionContainer {
                            Text(
                                line.format(),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        },
    )
}
