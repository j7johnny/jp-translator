package tw.jptranslator.ui.components

import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.layout.layout
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonElevation
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import tw.jptranslator.core.UiSkin
import tw.jptranslator.ui.theme.skin.AizomeKit
import tw.jptranslator.ui.theme.skin.InLook
import tw.jptranslator.ui.theme.skin.LocalLook
import tw.jptranslator.ui.theme.skin.LocalSkin
import tw.jptranslator.ui.theme.skin.Look
import tw.jptranslator.ui.theme.skin.LookBox
import tw.jptranslator.ui.theme.skin.MangaKit
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.SkinKit
import tw.jptranslator.ui.theme.skin.SumiKit
import tw.jptranslator.ui.theme.skin.TileKit
import tw.jptranslator.ui.theme.skin.inkLine
import tw.jptranslator.ui.theme.skin.look
import tw.jptranslator.ui.theme.skin.roughRect
import androidx.compose.material3.Button as MaterialButton
import androidx.compose.material3.FilledTonalButton as MaterialTonalButton
import androidx.compose.material3.HorizontalDivider as MaterialDivider
import androidx.compose.material3.OutlinedButton as MaterialOutlinedButton
import androidx.compose.material3.Switch as MaterialSwitch
import androidx.compose.material3.TextButton as MaterialTextButton

/*
 * 會跟著「包裝」換樣子的基本元件。用法和 Material 3 的同名元件一樣，各頁只要 import 這裡的：
 * 原味直接用 Material 3 的，畫面和以前完全相同；其他包裝換成 SkinKit 裡那個零件的樣子。
 */

/** 目前是不是在貼底的主要按鈕區裡面：那裡的按鈕比較大、用標題的字體。 */
internal val LocalActionBar = compositionLocalOf { false }

/** 標題用的字：目前的包裝有自己的標題字體、而且 [text] 的每個字它都有，就用它；不然維持原本的字。 */
@Composable
internal fun TextStyle.display(text: String, scale: Float = 1.15f): TextStyle {
    val kit = LocalSkin.current ?: return this
    if (!kit.covers(text)) return this
    return copy(fontFamily = kit.font, fontWeight = FontWeight.Normal, fontSize = fontSize * scale, lineHeight = 1.3.em, letterSpacing = 0.sp)
}

/** 指定大小（sp）的標題字；字不齊時用系統的粗體，縮小一點看起來才一樣大。 */
@Composable
private fun SkinKit.displayStyle(text: String, size: Float): TextStyle =
    if (covers(text)) {
        TextStyle(fontFamily = font, fontWeight = FontWeight.Normal, fontSize = size.sp, lineHeight = 1.25.em)
    } else {
        TextStyle(fontWeight = FontWeight.Black, fontSize = (if (size > 20) size * .78f else size).sp, lineHeight = 1.25.em)
    }

/** 貼底大按鈕上的字：用包裝的標題字體。 */
@Composable
internal fun ActionText(text: String, modifier: Modifier = Modifier, maxLines: Int = 1, overflow: TextOverflow = TextOverflow.Ellipsis) {
    val kit = LocalSkin.current
    if (kit == null || !LocalActionBar.current) {
        Text(text, modifier, maxLines = maxLines, overflow = overflow)
    } else {
        // 兩顆並排時放不下就縮小
        val style = kit.displayStyle(text, kit.actionSize)
        Text(
            text, modifier, maxLines = maxLines, overflow = overflow, style = style,
            autoSize = TextAutoSize.StepBased(minFontSize = 13.sp, maxFontSize = style.fontSize, stepSize = 1.sp),
        )
    }
}

// ── 按鈕 ─────────────────────────────────────────────────────

/** 有底圖的按鈕：Material 的按鈕留著（大小、點擊範圍、無障礙），底色換成 [look]。不能按時整顆變淡。 */
@Composable
private fun LookButton(
    look: Look,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    contentPadding: PaddingValues,
    interactionSource: MutableInteractionSource?,
    content: @Composable RowScope.() -> Unit,
) {
    val big = LocalActionBar.current
    // 花樣要畫在按鈕本身（40dp）上，不是外圍 48dp 的觸控範圍：先在外面留好觸控範圍，再叫 Material 的按鈕不要重複留
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        MaterialButton(
            onClick,
            modifier.then(touch).heightIn(min = if (big) 56.dp else 40.dp).alpha(if (enabled) 1f else .42f).look(look),
            enabled = enabled,
            shape = look.shape,
            colors = ButtonDefaults.buttonColors(Color.Transparent, look.content, Color.Transparent, look.content),
            elevation = null,
            contentPadding = contentPadding,
            interactionSource = interactionSource,
        ) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 48.dp) {
                InLook(look) {
                    Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.ProvideTextStyle(LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)) { content() }
                    }
                }
            }
        }
    }
}

/** 至少 48dp 的觸控範圍，小的按鈕放在正中間。 */
private val touch = Modifier.layout { m, c ->
    val p = m.measure(c)
    val min = 48.dp.roundToPx()
    val w = p.width.coerceAtLeast(min).coerceIn(c.minWidth, c.maxWidth)
    val h = p.height.coerceAtLeast(min).coerceIn(c.minHeight, c.maxHeight)
    layout(w, h) { p.place((w - p.width) / 2, (h - p.height) / 2) }
}

/** 主要按鈕。 */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val kit = LocalSkin.current
    if (kit == null || colors != null) {
        MaterialButton(
            onClick, modifier, enabled, colors = colors ?: ButtonDefaults.buttonColors(),
            contentPadding = contentPadding, interactionSource = interactionSource, content = content,
        )
    } else {
        LookButton(kit.look(if (LocalActionBar.current) Part.ACTION else Part.PRIMARY), onClick, modifier, enabled, contentPadding, interactionSource, content)
    }
}

/** 次要按鈕。[stop]：停止進行中的事（紅色系）。 */
@Composable
fun FilledTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    stop: Boolean = false,
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val kit = LocalSkin.current
    if (kit == null || colors != null) {
        val scheme = MaterialTheme.colorScheme
        MaterialTonalButton(
            onClick, modifier, enabled,
            colors = colors
                ?: if (stop) ButtonDefaults.filledTonalButtonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer)
                else ButtonDefaults.filledTonalButtonColors(),
            contentPadding = contentPadding, interactionSource = interactionSource, content = content,
        )
    } else {
        val part = when {
            !stop -> Part.TONAL
            LocalActionBar.current -> Part.ACTION_STOP
            else -> Part.STOP
        }
        LookButton(kit.look(part), onClick, modifier, enabled, contentPadding, interactionSource, content)
    }
}

/** 外框按鈕。 */
@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors? = null,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val kit = LocalSkin.current
    if (kit == null || colors != null) {
        MaterialOutlinedButton(
            onClick, modifier, enabled, colors = colors ?: ButtonDefaults.outlinedButtonColors(),
            border = border ?: ButtonDefaults.outlinedButtonBorder(enabled),
            contentPadding = contentPadding, interactionSource = interactionSource, content = content,
        )
    } else {
        LookButton(kit.look(Part.OUTLINED), onClick, modifier, enabled, contentPadding, interactionSource, content)
    }
}

/** 文字按鈕。在深色的卡片裡面時跟著卡片的字色。 */
@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = ButtonDefaults.textShape,
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val kit = LocalSkin.current
    if (kit == null || colors != null) {
        MaterialTextButton(
            onClick, modifier, enabled, shape, colors ?: ButtonDefaults.textButtonColors(),
            contentPadding = contentPadding, interactionSource = interactionSource, content = content,
        )
    } else {
        val look = LocalLook.current
        val color = LocalHeaderColor.current ?: if (look == null || look.content == kit.scheme.onSurface) kit.link else look.content
        MaterialTextButton(
            onClick, modifier, enabled, kit.shapes.small, ButtonDefaults.textButtonColors(contentColor = color),
            contentPadding = contentPadding, interactionSource = interactionSource,
        ) {
            androidx.compose.material3.ProvideTextStyle(LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)) { content() }
        }
    }
}

/** 在指定的零件樣子上的按鈕（麥克風、送出）；原味不會走到這裡。[dimmed]：看起來是停用的，但點得下去。 */
@Composable
internal fun PartButton(
    part: Part,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    dimmed: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val kit = LocalSkin.current ?: return
    LookButton(kit.look(part), onClick, modifier.alpha(if (dimmed) .42f else 1f), enabled, contentPadding, null, content)
}

/** 次要的圖示按鈕。 */
@Composable
fun FilledTonalIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    if (LocalSkin.current == null) {
        androidx.compose.material3.FilledTonalIconButton(onClick, modifier, enabled, content = content)
    } else {
        CompositionLocalProvider(LocalActionBar provides false) {
            PartButton(Part.TONAL, onClick, modifier.size(48.dp), enabled, contentPadding = PaddingValues(0.dp)) { content() }
        }
    }
}

// ── 開關、分隔線、圖示 ────────────────────────────────────────

@Composable
fun Switch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    MaterialSwitch(checked, onCheckedChange, modifier, enabled = enabled, colors = switchColors(LocalSkin.current))
}

@Composable
private fun switchColors(kit: SkinKit?): SwitchColors = when (kit) {
    is MangaKit -> SwitchDefaults.colors(checkedThumbColor = kit.onPink, checkedTrackColor = kit.pink, checkedBorderColor = kit.ink)
    is SumiKit -> SwitchDefaults.colors(checkedThumbColor = kit.seal)
    is TileKit -> SwitchDefaults.colors(checkedThumbColor = kit.yellow)
    else -> SwitchDefaults.colors()
}

/** 清單裡一列一列之間的線。包裝有自己的線時從頭到尾畫滿，不留圖示那一段（[modifier] 只給原味用）。 */
@Composable
fun HorizontalDivider(modifier: Modifier = Modifier, thickness: Dp = DividerDefaults.Thickness, color: Color = Color.Unspecified) {
    val kit = LocalSkin.current
    if (kit == null) {
        MaterialDivider(modifier, thickness, if (color == Color.Unspecified) DividerDefaults.color else color)
        return
    }
    val inset = when (kit.skin) {
        UiSkin.MANGA -> 2.5f
        UiSkin.SUMI -> 0f
        else -> 14f
    }
    Box(
        Modifier.fillMaxWidth().padding(horizontal = inset.dp).height(if (kit is SumiKit) 4.dp else 2.dp).drawWithCache {
            val w = size.width / density
            val ink = if (kit is SumiKit) inkLine(w, 2f, 10 + (w / 7).toInt(), 1.8f) else null
            onDrawBehind {
                scale(density, density, Offset.Zero) {
                    when (kit) {
                        is MangaKit -> drawLine(kit.ink, Offset(0f, 1f), Offset(w, 1f), 1.5f)
                        is AizomeKit -> drawLine(kit.line, Offset(0f, 1f), Offset(w, 1f), 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f)))
                        is SumiKit -> drawPath(ink!!, kit.ink.copy(alpha = .55f))
                        is TileKit -> drawLine(kit.grout, Offset(0f, 1f), Offset(w, 1f), 2f)
                    }
                }
            }
        },
    )
}

/** 清單每一列最前面的圖示：藍染是圓的家紋、花磚是一塊小牌子，其他照原樣。 */
@Composable
internal fun RowIcon(icon: ImageVector, alpha: Float = 1f) {
    val kit = LocalSkin.current
    val look = (kit as? AizomeKit)?.let { crest } ?: (kit as? TileKit)?.let { plate(it) }
    if (look == null) {
        Icon(icon, null, tint = (if (kit == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface).copy(alpha = alpha))
    } else {
        Box(Modifier.size(38.dp).alpha(alpha).look(look), contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(21.dp), tint = look.content) }
    }
}

private val crest = Look(androidx.compose.foundation.shape.CircleShape, Color(0xFF14305E), Color.White)
private var platCache: Look? = null
private fun plate(kit: TileKit): Look = platCache ?: kit.plaque(kit.teal, Color.White).also { platCache = it }

// ── 朱印 ─────────────────────────────────────────────────────

/** 朱紅的印章，字直的排。只是裝飾，朗讀時跳過。[filled] 是白字（陰刻），不然是紅框紅字。 */
@Composable
internal fun Seal(text: String, size: Dp, modifier: Modifier = Modifier, filled: Boolean = true) {
    val kit = LocalSkin.current as? SumiKit ?: return
    val each = size * if (text.length > 1) .86f else 1f
    val glyph = with(LocalDensity.current) { (size * .68f).toSp() }
    val color = if (filled) Color.White else kit.link
    Column(
        modifier
            .size(size, each * text.length)
            .drawWithCache {
                val path = roughRect(this.size.width / density, this.size.height / density, .9f, text.length + 7, 6f, 1f, 2f)
                onDrawBehind {
                    scale(density, density, Offset.Zero) {
                        drawPath(path, if (filled) kit.seal else kit.bg)
                        if (!filled) drawPath(path, kit.link, style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f))
                    }
                }
            }
            .padding(vertical = if (text.length > 1) 2.dp else 0.dp)
            .clearAndSetSemantics { },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        text.forEach {
            // 每個字放在自己的一格正中間；字的行高比格子大，不能讓它把下一格往下擠
            Text(
                it.toString(), Modifier.weight(1f).wrapContentSize(unbounded = true), color = color, maxLines = 1, softWrap = false,
                style = TextStyle(fontFamily = kit.font, fontSize = glyph, lineHeight = 1.18.em, textAlign = TextAlign.Center),
            )
        }
    }
}

/** 單選的一格（圖示＋字），翻譯方式的四格、分段選擇用。原味不會走到這裡。 */
@Composable
internal fun PartChoice(look: Look, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, side: Dp = 14.dp, content: @Composable RowScope.() -> Unit) {
    LookBox(look, modifier.alpha(if (enabled) 1f else .42f), onClick, selected, enabled) {
        Row(Modifier.padding(horizontal = side, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/** 一塊底：原味是 Material 的 Surface（用後面那幾個參數），有包裝時換成 [part] 的樣子。 */
@Composable
internal fun PartSurface(part: Part, modifier: Modifier, shape: Shape, color: Color, contentColor: Color = Color.Unspecified, content: @Composable () -> Unit) {
    val kit = LocalSkin.current
    if (kit == null) {
        androidx.compose.material3.Surface(
            modifier, shape, color,
            if (contentColor == Color.Unspecified) androidx.compose.material3.contentColorFor(color) else contentColor,
            content = content,
        )
    } else {
        LookBox(kit.look(part), modifier) { content() }
    }
}

/** 執行中的小點，疊在導覽列圖示的右上角。 */
@Composable
internal fun RunningDot(color: Color, ring: Color, shape: Shape, modifier: Modifier = Modifier) {
    Box(modifier.offset(8.dp, (-3).dp).size(11.dp).look(remember2(color, ring, shape)))
}

@Composable
private fun remember2(color: Color, ring: Color, shape: Shape): Look =
    androidx.compose.runtime.remember(color, ring, shape) { Look(shape, color, color, line = ring, lineWidth = 2f) }
