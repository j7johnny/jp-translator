package tw.jptranslator.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tw.jptranslator.core.AppStyle

/*
 * 各個畫面共用的裝飾零件。每個零件依目前的風格（和風、車站、HUD、雜誌）決定自己的長相，
 * 畫面的程式不用知道現在是哪一種。各風格自己的畫法在 Style*.kt。
 */

// ── 底和卡片 ──────────────────────────────────────────────────────

/**
 * 頁面的底：底色加上這個風格的質感（和風是和紙的纖維，HUD 是很淡的格線，其餘是素面）。
 * [pattern]：再加一層比較明顯的紋樣（和風的麻葉），用在全螢幕大字那種空曠的頁面。
 */
@Composable
fun Modifier.pageGround(pattern: Boolean = false): Modifier {
    val d = deco
    val ground = background(MaterialTheme.colorScheme.background)
    return when (appStyle) {
        AppStyle.WAFU -> ground.washi(isAppDark).then(if (pattern) Modifier.asanoha(d.paperLine, 56.dp) else Modifier)
        AppStyle.HUD -> ground.hudGrid(d.paperLine)
        AppStyle.STATION, AppStyle.MAGAZINE -> ground
    }
}

/** 卡片：比底色亮一點的一塊。和風是細框的紙，車站是大圓角的看板，HUD 是斜切角的面板，雜誌是上緣一條墨線的直角方塊。 */
@Composable
fun Modifier.paper(
    color: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    border: Color = MaterialTheme.colorScheme.outlineVariant,
    corner: Dp = 6.dp,
): Modifier {
    val shape = styleShape(corner)
    val d = deco
    val base = clip(shape).background(color).border(1.dp, border, shape)
    return when (appStyle) {
        AppStyle.WAFU, AppStyle.STATION -> base
        // 左上角一小段亮線
        AppStyle.HUD -> base.drawBehind { drawRect(d.accent, Offset.Zero, Size(22.dp.toPx(), 2.dp.toPx())) }
        AppStyle.MAGAZINE -> base.drawBehind { drawRect(d.ink, Offset.Zero, Size(size.width, 2.dp.toPx())) }
    }
}

/** 大按鈕、說話鈕的底：和風是有青海波的布，HUD 有斜條紋，其餘是素色。[line] 是紋樣的顏色（會畫得很淡）。 */
@Composable
fun Modifier.clothGround(ground: Color, line: Color): Modifier = when (appStyle) {
    AppStyle.WAFU -> seigaiha(line = line.copy(alpha = line.alpha * 0.10f), ground = ground, radius = 18.dp)
    AppStyle.HUD -> background(ground).hazard(line.copy(alpha = line.alpha * 0.07f))
    AppStyle.STATION, AppStyle.MAGAZINE -> background(ground)
}

/** 對話的泡泡：靠說話的人（[mine] 是自己）那一側的下角不一樣。 */
@Composable
@ReadOnlyComposable
fun bubbleShape(mine: Boolean): Shape = when (appStyle) {
    AppStyle.WAFU -> if (mine) RoundedCornerShape(8.dp, 8.dp, 0.dp, 8.dp) else RoundedCornerShape(8.dp, 8.dp, 8.dp, 0.dp)
    AppStyle.STATION -> if (mine) RoundedCornerShape(16.dp, 16.dp, 3.dp, 16.dp) else RoundedCornerShape(16.dp, 16.dp, 16.dp, 3.dp)
    AppStyle.HUD -> if (mine) CutCornerShape(topStart = 12.dp) else CutCornerShape(topEnd = 12.dp)
    AppStyle.MAGAZINE -> RoundedCornerShape(0.dp)
}

// ── 每頁頂端的橫條、分頁列 ────────────────────────────────────────

/** 橫條的哪一邊要收邊。頂端的橫條收下緣，分頁列收上緣。 */
enum class Hem { TOP, BOTTOM, NONE }

/** 每頁最上面的橫條、最下面的分頁列。裡面的文字、圖示預設用橫條上的顏色。 */
@Composable
fun Band(
    modifier: Modifier = Modifier,
    hem: Hem = Hem.BOTTOM,
    content: @Composable BoxScope.() -> Unit,
) {
    when (appStyle) {
        AppStyle.WAFU -> WafuBand(modifier, hem, content)
        AppStyle.STATION -> StationBand(modifier, hem, content)
        AppStyle.HUD -> HudBand(modifier, hem, content)
        AppStyle.MAGAZINE -> MagazineBand(modifier, hem, content)
    }
}

/** 頁名牌，放在頂端橫條的最左邊。各風格都做得窄窄的，把寬度留給旁邊的引擎狀態。 */
@Composable
fun TitlePlate(text: String, modifier: Modifier = Modifier) {
    when (appStyle) {
        AppStyle.WAFU -> WafuTitle(text, modifier)
        AppStyle.STATION -> StationTitle(text, modifier)
        AppStyle.HUD -> HudTitle(text, modifier)
        AppStyle.MAGAZINE -> MagazineTitle(text, modifier)
    }
}

/**
 * 分頁列上每個分頁的記號。[mark] 是代表這個分頁的一個字，[icon] 是它的圖示，[index] 是第幾個分頁；
 * 和風、雜誌用字，車站、HUD 用圖示。
 */
@Composable
fun TabMark(mark: String, icon: ImageVector, index: Int, selected: Boolean, size: Dp = 36.dp) {
    when (appStyle) {
        AppStyle.WAFU -> Kamon(mark, selected, size = size)
        AppStyle.STATION -> StationTabMark(icon, index, selected, size)
        AppStyle.HUD -> HudTabMark(icon, selected, size)
        AppStyle.MAGAZINE -> MagazineTabMark(mark, selected, size)
    }
}

// ── 文字的零件 ────────────────────────────────────────────────────

/** 直書：一個字一行往下排。 */
@Composable
fun VerticalText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val tight = style.copy(
        lineHeight = style.fontSize * 1.12f,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
    Column(
        modifier.semantics(mergeDescendants = true) { contentDescription = text },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (ch in text) {
            Text(ch.toString(), Modifier.clearAndSetSemantics { }, style = tight, color = color)
        }
    }
}

/**
 * 標籤（推薦、完成、選取…）：和風是朱印，車站是黃色出口牌，HUD 是斜切角的標籤，雜誌是小色塊或畫底線的字。
 * [filled] 是整塊填滿，否則只有框（或底線）和字。[color] 沒指定時用這個風格標籤的代表色。
 * [tilt]：歪幾度，只有和風的印章會歪。
 */
@Composable
fun Seal(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    filled: Boolean = false,
    onColor: Color = Color.Unspecified,
    tilt: Float = 0f,
    style: TextStyle = MaterialTheme.typography.labelLarge,
) {
    val given = if (color.isSpecified) color else null
    val onGiven = if (onColor.isSpecified) onColor else null
    when (appStyle) {
        AppStyle.WAFU -> WafuSeal(text, modifier, given ?: deco.seal, filled, onGiven ?: deco.onSeal, tilt, style)
        AppStyle.STATION -> StationSeal(text, modifier, given, filled, onGiven, style)
        AppStyle.HUD -> HudSeal(text, modifier, given, filled, onGiven, style)
        AppStyle.MAGAZINE -> MagazineSeal(text, modifier, given, filled, onGiven, style)
    }
}

/** 分隔線。 */
@Composable
fun InkRule(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.outlineVariant) {
    when (appStyle) {
        AppStyle.WAFU -> WafuRule(modifier, color)
        AppStyle.HUD -> HudRule(modifier, color)
        AppStyle.STATION, AppStyle.MAGAZINE -> Box(modifier.fillMaxWidth().height(1.dp).background(color))
    }
}

/** 小節的標題。 */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    when (appStyle) {
        AppStyle.WAFU -> WafuSectionTitle(text, modifier)
        AppStyle.STATION -> StationSectionTitle(text, modifier)
        AppStyle.HUD -> HudSectionTitle(text, modifier)
        AppStyle.MAGAZINE -> MagazineSectionTitle(text, modifier)
    }
}

// ── 風格的縮圖 ────────────────────────────────────────────────────

/** 某個風格的縮圖（設定裡選風格用）：頂端的橫條、頁名牌、一張卡片、一顆大按鈕，用那個風格自己的顏色和形狀畫。 */
@Composable
fun StylePreview(style: AppStyle, modifier: Modifier = Modifier) {
    val p = specOf(style).palette(isAppDark)
    val d = p.deco
    val hem = when (style) {
        AppStyle.WAFU -> d.accent
        AppStyle.STATION -> StationLines[0]
        AppStyle.HUD -> d.title
        AppStyle.MAGAZINE -> d.ink
    }
    Column(modifier.background(p.scheme.background).clearAndSetSemantics { }) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(24.dp)
                .background(d.band)
                .drawBehind { drawRect(hem, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx())) }
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val title = if (style == AppStyle.MAGAZINE) d.seal else d.title
            Box(Modifier.width(if (style == AppStyle.MAGAZINE) 3.dp else 9.dp).height(15.dp).background(title, shapeFor(style, 1.5.dp)))
            Box(
                Modifier
                    .padding(start = 6.dp)
                    .width(46.dp)
                    .height(11.dp)
                    .background(d.chip, shapeFor(style, 2.dp))
                    .border(0.75.dp, d.chipEdge, shapeFor(style, 2.dp)),
            )
        }
        Column(Modifier.padding(start = 7.dp, end = 7.dp, top = 7.dp, bottom = 7.dp)) {
            val card = shapeFor(style, 3.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(22.dp)
                    .background(p.scheme.surfaceContainerLowest, card)
                    .border(0.75.dp, p.scheme.outlineVariant, card)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(38.dp).height(4.dp).background(p.scheme.onSurface.copy(alpha = 0.75f)))
                Box(Modifier.weight(1f))
                Box(Modifier.width(16.dp).height(9.dp).background(d.seal, shapeFor(style, 1.5.dp)))
            }
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .height(13.dp)
                    .background(d.action, shapeFor(style, 3.dp)),
            )
        }
    }
}

// ── 動態 ──────────────────────────────────────────────────────────

/** 蓋印章的動作：從大一點的地方「啪」地落下來。[key] 變了就再蓋一次。 */
@Composable
fun Modifier.stampIn(key: Any? = Unit): Modifier {
    val scale = remember(key) { Animatable(1.45f) }
    val alpha = remember(key) { Animatable(0f) }
    LaunchedEffect(key) {
        launch { alpha.animateTo(1f, tween(110)) }
        scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium))
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
        this.alpha = alpha.value
    }
}

/** 按下去時微微縮小，放開彈回來。 */
@Composable
fun Modifier.pressScale(source: InteractionSource, pressed: Float = 0.96f): Modifier {
    val isPressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
        label = "press",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** 一閃一閃的圓點旁邊常用的圓形底。 */
internal val Dot = CircleShape
