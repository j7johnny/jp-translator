package tw.jptranslator.ui.translate

import androidx.compose.foundation.layout.offset
import tw.jptranslator.ui.components.Seal
import tw.jptranslator.ui.components.PartSurface
import tw.jptranslator.ui.theme.skin.look
import tw.jptranslator.ui.theme.skin.SumiKit
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.LocalSkin
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.Lang
import tw.jptranslator.core.TextDirection
import tw.jptranslator.ui.components.DebugLine
import tw.jptranslator.ui.components.FailureCard
import tw.jptranslator.ui.theme.forLang

/** 一張卡片上可以做的事（都給了預設值，截圖測試只畫樣子時不用接）。 */
internal class CardActions(
    val onSpeak: (TranslateCard) -> Unit = {},
    val onCopy: (TranslateCard) -> Unit = {},
    val onBig: (TranslateCard) -> Unit = {},
    val onRetry: (TranslateCard) -> Unit = {},
    val onSwap: (TranslateCard) -> Unit = {},
    val onEdit: (TranslateCard) -> Unit = {},
    val onShare: (TranslateCard) -> Unit = {},
    val onStop: (TranslateCard) -> Unit = {},
    val onDelete: (TranslateCard) -> Unit = {},
)

/** 卡片最寬多寬（大螢幕上不要拉成一長條）。 */
private val BubbleMaxWidth = 360.dp

/**
 * 譯文用的字：短句用大字（22，拿給對方看的就是它）；貼進來的一大段用內文的大小，不然一張卡片要捲好幾頁。
 */
@Composable
private fun translationStyle(text: String, lang: Lang): TextStyle =
    (if (text.length > 80 || '\n' in text) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleLarge).forLang(lang)

/** 卡片靠哪一邊：「我」這一方（[mine]）靠右、對方靠左；另一側留一點空，面對面時一眼分得出是誰說的。 */
@Composable
private fun BubbleSide(mine: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.fillMaxWidth().padding(start = if (mine) 32.dp else 0.dp, end = if (mine) 0.dp else 32.dp),
        contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
    ) { content() }
}

/**
 * 一張正式卡片：上面是原文（小字），下面是譯文（大字，這是重點），再下面一排動作：朗讀、複製、放大。
 * 點卡片也是放大；長按是選單：重翻、對調方向重翻、編輯原文、分享譯文、刪除。
 * 打字、貼上、用說的產生的卡片都是這一個，長得一樣；專業模式最下面多一行除錯資訊，點了展開。
 */
@Composable
internal fun CardBubble(
    card: TranslateCard,
    modifier: Modifier = Modifier,
    actions: CardActions = CardActions(),
    direction: TextDirection? = null,
) {
    val mine = card.from == MY_LANG
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val look = LocalSkin.current?.look(if (mine) Part.MINE else Part.THEIRS)
    val container = if (mine) scheme.primaryContainer else scheme.surfaceContainerHigh
    val main = look?.content ?: if (mine) scheme.onPrimaryContainer else scheme.onSurface
    val dim = look?.dim ?: if (mine) scheme.onPrimaryContainer.copy(alpha = 0.75f) else scheme.onSurfaceVariant
    var menu by remember { mutableStateOf(false) }
    var detail by rememberSaveable(card.id) { mutableStateOf(false) }

    BubbleSide(mine, modifier) {
        Box {
            PartSurface(if (mine) Part.MINE else Part.THEIRS, Modifier.widthIn(max = BubbleMaxWidth), MaterialTheme.shapes.medium, container, main) {
                Column(
                    Modifier
                        .combinedClickable(
                            onClickLabel = if (card.ready) "放大給對方看" else null,
                            onLongClickLabel = "更多動作",
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menu = true
                            },
                            onClick = { if (card.ready) actions.onBig(card) },
                        )
                        .padding(top = 8.dp),
                ) {
                    // 水墨的卡片右上角蓋一個印，字讓開
                    val sealed = LocalSkin.current is SumiKit
                    Column(Modifier.padding(start = 12.dp, end = if (sealed) 30.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // 原文：貼進來的一大段只露出前幾行（放大可以看全部）
                        Text(
                            card.source,
                            style = MaterialTheme.typography.bodyMedium.forLang(card.from),
                            color = dim,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // 翻譯中譯文會一段一段出來，所以有字就先顯示
                        if (card.translation.isNotEmpty()) {
                            Text(card.translation, style = translationStyle(card.translation, card.to), color = main)
                        }
                    }
                    when {
                        card.pending -> Row(
                            Modifier.heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = main, strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("翻譯中…", style = MaterialTheme.typography.labelLarge, color = dim)
                            // 一大段要翻很久，給一顆看得到的「停止」；一般的短句一下就好，停止放在長按選單裡
                            if ('\n' in card.source) {
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = { actions.onStop(card) }) { Text("停止") }
                            }
                        }
                        card.error != null -> FailureCard(
                            card.error,
                            Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            title = "沒翻出來",
                            onRetry = { actions.onRetry(card) },
                        )
                        card.translation.isNotEmpty() -> Row(Modifier.padding(horizontal = 2.dp)) {
                            IconButton(onClick = { actions.onSpeak(card) }) { Icon(Icons.AutoMirrored.Outlined.VolumeUp, "朗讀譯文", Modifier.size(20.dp)) }
                            IconButton(onClick = { actions.onCopy(card) }) { Icon(Icons.Outlined.ContentCopy, "複製譯文", Modifier.size(20.dp)) }
                            IconButton(onClick = { actions.onBig(card) }) { Icon(Icons.Outlined.Fullscreen, "放大給對方看", Modifier.size(20.dp)) }
                        }
                        // 停下來時還沒翻出任何字：只剩原文，留一點底邊（長按可以重翻）
                        else -> Spacer(Modifier.height(8.dp))
                    }
                    // 專業模式：這一句用哪個模型、在哪裡算、花多久；點一下展開完整資訊
                    DebugLine(
                        if (detail) debugDetail(card, direction) else debugLine(card),
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                        maxLines = if (detail) 12 else 1,
                        onClick = { detail = !detail },
                    )
                }
            }
            Seal(if (card.from == Lang.ZH) "中" else "日", 26.dp, Modifier.align(Alignment.TopEnd).offset((-9).dp, (-5).dp), filled = mine)
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val pick = { action: (TranslateCard) -> Unit ->
                    menu = false
                    action(card)
                }
                if (card.pending) MenuAction("停止翻譯", Icons.Outlined.Stop) { pick(actions.onStop) }
                MenuAction("重翻", Icons.Outlined.Refresh) { pick(actions.onRetry) }
                // 自動判斷猜錯語言（只有漢字的日文會被當成中文）時用
                MenuAction("對調方向重翻", Icons.Outlined.SwapHoriz) { pick(actions.onSwap) }
                MenuAction("編輯原文", Icons.Outlined.Edit) { pick(actions.onEdit) }
                MenuAction("分享譯文", Icons.Outlined.Share, enabled = card.ready) { pick(actions.onShare) }
                MenuAction("刪除", Icons.Outlined.Delete) { pick(actions.onDelete) }
            }
        }
    }
}

@Composable
private fun MenuAction(text: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, null) }, enabled = enabled, onClick = onClick)
}

/**
 * 草稿卡：虛線框，表示還沒定稿（送出後變成實心的正式卡片）。沒有動作、不朗讀。
 * 打字的草稿和收音時聽到的字都用這一個：[source] 是目前的文字，[translation] 是草稿的譯文（[stale]：是舊的，變淡），
 * [note] 是最下面那一行小字（「還沒送出・停止輸入 0.5 秒後自動翻」「聆聽中」）。
 */
@Composable
internal fun DraftBubble(
    source: String,
    from: Lang,
    note: String,
    modifier: Modifier = Modifier,
    translation: String = "",
    stale: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val look = LocalSkin.current?.look(Part.DRAFT)
    val line = LocalSkin.current?.link ?: scheme.primary
    BubbleSide(from == MY_LANG, modifier) {
        Column(
            Modifier
                .widthIn(max = BubbleMaxWidth)
                .then(if (look != null) Modifier.look(look).padding(look.pad) else Modifier.drawBehind {
                    // 虛線框：照卡片的圓角畫，線往裡面縮半條線寬才不會被切掉
                    val w = 1.5.dp.toPx()
                    val outline = shape.createOutline(Size(size.width - w, size.height - w), layoutDirection, this)
                    translate(w / 2, w / 2) {
                        drawOutline(outline, line, style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
                    }
                })
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // 太長的草稿（貼進來的一大段）只露出前幾行：完整的在輸入框裡
            Text(
                source,
                style = MaterialTheme.typography.bodyMedium.forLang(from),
                color = look?.dim ?: scheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (translation.isNotEmpty()) {
                Text(
                    translation,
                    // 舊譯文（之後又改了字）留著但變淡
                    Modifier.alpha(if (stale) 0.45f else 1f),
                    style = translationStyle(translation, from.other),
                    color = look?.content ?: scheme.onSurface,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(note, style = MaterialTheme.typography.labelMedium, color = line, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
