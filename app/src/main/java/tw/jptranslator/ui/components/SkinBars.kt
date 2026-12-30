package tw.jptranslator.ui.components

import tw.jptranslator.ui.theme.skin.paint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import tw.jptranslator.ui.nav.Tab
import tw.jptranslator.ui.theme.skin.AizomeKit
import tw.jptranslator.ui.theme.skin.Decor
import tw.jptranslator.ui.theme.skin.DpShape
import tw.jptranslator.ui.theme.skin.LocalSkin
import tw.jptranslator.ui.theme.skin.Look
import tw.jptranslator.ui.theme.skin.MangaKit
import tw.jptranslator.ui.theme.skin.Peak
import tw.jptranslator.ui.theme.skin.SkinKit
import tw.jptranslator.ui.theme.skin.SumiKit
import tw.jptranslator.ui.theme.skin.TileKit
import tw.jptranslator.ui.theme.skin.blot
import tw.jptranslator.ui.theme.skin.fillPattern
import tw.jptranslator.ui.theme.skin.inkLine
import tw.jptranslator.ui.theme.skin.ironScroll
import tw.jptranslator.ui.theme.skin.look
import tw.jptranslator.ui.theme.skin.pattern
import tw.jptranslator.ui.theme.skin.ridge
import tw.jptranslator.ui.theme.skin.seigaihaCell
import tw.jptranslator.ui.theme.skin.tile
import kotlin.math.max

/*
 * 各種包裝的標題列、底部導覽列、區段小標。原味用 Material 3 原本的。
 */

/** 標題列上沒有動作（分得出來才不會畫一塊空的底）。 */
internal val NoActions: @Composable RowScope.() -> Unit = {}

/** 畫面上有幾個深色的標題列、導覽列：HomeActivity 照這個決定系統狀態列的圖示是白的還是黑的。 */
internal object DarkBars {
    var header by mutableIntStateOf(0)
    var nav by mutableIntStateOf(0)
}

/** 在 dp 畫布上畫 [decor]。 */
private fun Modifier.decor(decor: Decor) = drawWithCache {
    val k = density
    val draw = decor(size.width / k, size.height / k)
    onDrawBehind { scale(k, k, Offset.Zero) { draw() } }
}

// ── 標題列 ───────────────────────────────────────────────────

/** [overContext]：標題列下面還有情境列，水墨的遠山會往下延伸到那裡。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SkinTopBar(
    kit: SkinKit,
    title: String,
    modifier: Modifier,
    onBack: (() -> Unit)?,
    overContext: Boolean,
    actions: @Composable RowScope.() -> Unit,
) {
    if (kit.darkHeader && !kit.dark) {
        DisposableEffect(Unit) {
            DarkBars.header++
            onDispose { DarkBars.header-- }
        }
    }
    val insets = TopAppBarDefaults.windowInsets
    val status = insets.asPaddingValues().calculateTopPadding()
    val sides = Modifier.windowInsetsPadding(insets.only(WindowInsetsSides.Horizontal))
    val hasActions = actions !== NoActions
    val back: @Composable () -> Unit = {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
    }
    val start = if (onBack != null) 4.dp else 16.dp
    when (kit) {
        is MangaKit -> Box(modifier.fillMaxWidth().decor(remember(kit) { mangaHeader(kit) }).padding(top = status)) {
            Row(sides.fillMaxWidth().height(64.dp).padding(bottom = 3.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f, fill = false).fillMaxHeight().look(remember(kit) { slab(kit) }).padding(start = start, end = 38.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CompositionLocalProvider(LocalContentColor provides kit.paper) {
                        back()
                        HeaderTitle(kit, title, kit.paper)
                    }
                }
                if (hasActions) {
                    Row(Modifier.padding(start = 4.dp, end = 10.dp).look(remember(kit) { Look(CircleShape, kit.paper, kit.ink, line = kit.ink, lineWidth = 2.5f) })) {
                        HeaderActions(kit.ink, actions)
                    }
                }
            }
        }
        is AizomeKit -> Box(modifier.fillMaxWidth().decor(remember(kit) { curtain(kit) }).padding(top = status, bottom = 34.dp)) {
            Row(sides.fillMaxWidth().height(54.dp).padding(start = start, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CompositionLocalProvider(LocalContentColor provides Color.White) {
                    back()
                    HeaderTitle(kit, title, Color.White, Modifier.weight(1f), spacing = .08f)
                    HeaderActions(Color.White, actions)
                }
            }
        }
        is SumiKit -> Box(modifier.fillMaxWidth().decor(remember(kit, overContext) { mountains(kit, overContext) }).padding(top = status)) {
            Row(sides.fillMaxWidth().height(66.dp).padding(start = start, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                back()
                // 標題和印章靠左、按鈕靠右；標題太長時先縮標題
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    HeaderTitle(kit, title, kit.on, Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(10.dp))
                    if (onBack == null) Seal("飯糰", 22.dp)
                }
                if (hasActions) HeaderActions(kit.on, actions)
            }
        }
        is TileKit -> Box(modifier.fillMaxWidth().decor(remember(kit) { tiles(kit) }).padding(top = status)) {
            Row(sides.fillMaxWidth().height(74.dp).padding(horizontal = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f, fill = false).height(58.dp).look(remember(kit) { kit.plaque(Color.White, kit.teal, kit.teal, 10) }).padding(start = if (onBack != null) 4.dp else 20.dp, end = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CompositionLocalProvider(LocalContentColor provides kit.teal) {
                        back()
                        HeaderTitle(kit, title, kit.teal, spacing = .06f)
                    }
                }
                if (hasActions) {
                    Row(Modifier.padding(start = 6.dp).look(remember(kit) { kit.plaque(Color.White, kit.teal, kit.teal, 8) })) { HeaderActions(kit.teal, actions) }
                }
            }
        }
        else -> Unit
    }
}

/** 標題列上的動作：文字按鈕也要用得上標題列的顏色。選單是另外一層，不受影響。 */
@Composable
private fun RowScope.HeaderActions(color: Color, actions: @Composable RowScope.() -> Unit) {
    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = color)) {
        CompositionLocalProvider(LocalContentColor provides color, LocalHeaderColor provides color) { actions() }
    }
}

/** 標題列上文字按鈕的顏色；不在標題列裡是 null。 */
internal val LocalHeaderColor = androidx.compose.runtime.compositionLocalOf<Color?> { null }

/** 頁面標題：放不下就縮小，再放不下才截掉。系統字體放大時不跟著放大（標題列的高度是固定的）。 */
@Composable
private fun HeaderTitle(kit: SkinKit, text: String, color: Color, modifier: Modifier = Modifier, spacing: Float = 0f) {
    val own = kit.covers(text)
    val scale = 1f / max(1f, LocalDensity.current.fontScale)
    val size = kit.titleSize * scale * if (own) 1f else .7f
    Text(
        text, modifier, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
        autoSize = TextAutoSize.StepBased(minFontSize = (17 * scale).sp, maxFontSize = size.sp, stepSize = 1.sp),
        style = TextStyle(
            fontFamily = if (own) kit.font else null, fontWeight = if (own) FontWeight.Normal else FontWeight.Black,
            fontSize = size.sp, lineHeight = 1.2.em, letterSpacing = spacing.em,
        ),
    )
}

private fun mangaHeader(kit: MangaKit): Decor = { w, h ->
    val dots = kit.dots(this)
    paint {
        drawRect(kit.paper, size = Size(w, h))
        fillPattern(dots, 0f, 0f, w, h)
        drawRect(kit.ink, Offset(0f, h - 3), Size(w, 3f))
    }
}

/** 標題後面那塊斜切的黑。 */
private fun slab(kit: MangaKit) = Look(
    DpShape { w, h -> Path().apply { moveTo(0f, 0f); lineTo(w, 0f); lineTo(w - 24, h); lineTo(0f, h); close() } }, kit.ink, kit.paper,
)

/** 暖簾：五片布，下緣微微垂下去；下面一段是青海波，中間一條縫線。 */
private fun curtain(kit: AizomeKit): Decor = { w, h ->
    val each = w / 5
    val cloth = Path().apply {
        repeat(5) { i ->
            val x = each * i
            moveTo(x, 0f)
            lineTo(x + each, 0f)
            lineTo(x + each, h - 42)
            lineTo(x + each - 1.5f, h - 8)
            quadraticTo(x + each / 2, h - if (i % 2 == 1) 5f else 2.5f, x + 1.5f, h - 8)
            lineTo(x, h - 42)
            close()
        }
    }
    val wave = pattern(38f, 19f) { seigaihaCell(kit.kon, Color(0xFF5F86B4), 19f, 1.3f) }
    val thread = PathEffect.dashPathEffect(floatArrayOf(7f, 5f))
    paint {
        drawRect(kit.scheme.surface, size = Size(w, h))
        drawPath(cloth, kit.kon)
        clipPath(cloth) { fillPattern(wave, 0f, h - 34, w, 34f) }
        drawLine(Color.White, Offset(0f, h - 34), Offset(w, h - 34), 1.5f, pathEffect = thread)
    }
}

/** 三層遠山，越遠越淡，山腳化在霧裡。 */
private fun mountains(kit: SumiKit, overContext: Boolean): Decor = { w, h ->
    val k = w / 390f
    val bottom = if (overContext) h + 46 else h
    val strength = if (overContext) 1f else .6f
    fun layer(base: Float, alpha: Float, seed: Int, vararg peaks: Peak): Pair<Path, Brush> {
        val all = peaks.map { Peak(it.x * k, it.height, it.half * k) }
        val foot = bottom - base
        return ridge(w, bottom, foot, all, seed) to Brush.verticalGradient(
            listOf(kit.ink.copy(alpha = alpha * strength), kit.ink.copy(alpha = 0f)), foot - all.maxOf { it.height }, bottom - 4,
        )
    }
    val layers = listOf(
        layer(22f, .20f, 5, Peak(300f, 70f, 120f), Peak(210f, 34f, 80f), Peak(385f, 44f, 70f)),
        layer(12f, .36f, 9, Peak(350f, 58f, 95f), Peak(255f, 28f, 70f), Peak(120f, 14f, 90f)),
        layer(4f, .62f, 14, Peak(395f, 42f, 90f), Peak(318f, 22f, 60f), Peak(190f, 12f, 80f)),
    )
    paint { layers.forEach { (path, brush) -> drawPath(path, brush) } }
}

/** 整排花磚，從下緣往上鋪到狀態列後面。 */
private fun tiles(kit: TileKit): Decor = { w, h ->
    val z = w / (w / 48f).toInt().coerceAtLeast(1)
    val brush = pattern(z, z) { tile(z, kit.tealTile) }
    val rows = (h / z).toInt() + 1
    paint {
        drawRect(kit.teal, size = Size(w, h))
        fillPattern(brush, 0f, h - rows * z, w, rows * z)
    }
}

// ── 區段小標 ─────────────────────────────────────────────────

@Composable
internal fun SkinSectionHeader(kit: SkinKit, text: String, modifier: Modifier) {
    val own = kit.covers(text)
    val style = TextStyle(
        fontFamily = if (own && kit !is MangaKit) kit.font else null,
        fontWeight = if (own && kit !is MangaKit) FontWeight.Normal else FontWeight.Black,
        fontSize = if (own || kit is MangaKit) kit.sectionSize.sp else (kit.sectionSize * .8f).coerceAtLeast(15f).sp,
        lineHeight = 1.3.em,
    )
    Row(modifier.padding(horizontal = PagePadding), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        when (kit) {
            is MangaKit -> Text(
                text,
                Modifier.look(remember(kit) { Look(androidx.compose.ui.graphics.RectangleShape, kit.ink, kit.paper) }).padding(horizontal = 12.dp, vertical = 3.dp),
                color = kit.paper, style = style,
            )
            is AizomeKit -> {
                Box(Modifier.size(16.dp).decor(remember(kit) { diamond(kit) }))
                Text(text, color = kit.on, style = style)
                Box(Modifier.weight(1f).height(2.dp).decor(remember(kit) { dashes(kit) }))
            }
            is TileKit -> {
                Text(text, color = kit.teal, style = style)
                Box(Modifier.weight(1f).height(22.dp).decor(remember(kit) { iron(kit) }))
            }
            else -> Text(text, color = kit.scheme.onSurface, style = style)
        }
    }
}

private fun diamond(kit: AizomeKit): Decor = { w, h ->
    fun rhombus(m: Float) = Path().apply { moveTo(w / 2, m); lineTo(w - m, h / 2); lineTo(w / 2, h - m); lineTo(m, h / 2); close() }
    val outer = rhombus(0f)
    val inner = rhombus(4f)
    paint {
        drawPath(outer, kit.kon)
        drawPath(inner, Color.White, style = Stroke(1.4f))
    }
}

private fun dashes(kit: AizomeKit): Decor = { w, _ ->
    paint { drawLine(kit.han, Offset(0f, 1f), Offset(w, 1f), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))) }
}

/** 鐵窗花：一朵捲線接一條直線。 */
private fun iron(kit: TileKit): Decor = { w, _ ->
    paint {
        if (w > 74) drawPath(ironScroll, kit.teal, style = Stroke(2.4f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        val x = if (w > 74) 72f else 0f
        if (w > x) drawLine(kit.teal, Offset(x, 11f), Offset(w, 11f), 2.4f)
    }
}

// ── 底部導覽列 ───────────────────────────────────────────────

/** 底部導覽列：[current] 是目前這一格，[running] 是哪幾格有事正在進行（右上角一個點）。 */
@Composable
internal fun AppNavigationBar(current: Tab, running: Set<Tab>, onSelect: (Tab) -> Unit) {
    val kit = LocalSkin.current
    if (kit == null) {
        NavigationBar {
            Tab.entries.forEach { t ->
                NavigationBarItem(
                    selected = t == current,
                    onClick = { onSelect(t) },
                    icon = {
                        BadgedBox(badge = { if (t in running) Badge(Modifier.semantics { contentDescription = "執行中" }) }) {
                            Icon(if (t == current) t.selectedIcon else t.icon, null)
                        }
                    },
                    label = { Text(t.label) },
                )
            }
        }
        return
    }
    if (kit.darkNav && !kit.dark) {
        DisposableEffect(Unit) {
            DarkBars.nav++
            onDispose { DarkBars.nav-- }
        }
    }
    val index = current.ordinal
    Row(
        Modifier
            .fillMaxWidth()
            .decor(remember(kit, index) { navBack(kit, index, Tab.entries.size) })
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .height(80.dp)
            .selectableGroup(),
    ) {
        Tab.entries.forEach { t ->
            val on = t == current
            val c = navColors(kit, on)
            Column(
                Modifier.weight(1f).fillMaxHeight().selectable(on, role = Role.Tab) { onSelect(t) },
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(38.dp, 34.dp), contentAlignment = Alignment.Center) {
                    Icon(if (on) t.selectedIcon else t.icon, null, tint = c.icon)
                    if (t in running) {
                        RunningDot(
                            c.dot, c.back, if (kit is SumiKit) RoundedCornerShape(2.dp) else CircleShape,
                            Modifier.align(Alignment.Center).padding(start = 16.dp, bottom = 16.dp).semantics { contentDescription = "執行中" },
                        )
                    }
                }
                Spacer(Modifier.height(if (kit is AizomeKit || kit is SumiKit) 5.dp else 1.dp))
                Text(
                    t.label, color = c.label, maxLines = 1,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (on || kit is MangaKit) FontWeight.Black else FontWeight.Medium),
                )
            }
        }
    }
}

private class NavColors(val icon: Color, val label: Color, val dot: Color, val back: Color)

private fun navColors(kit: SkinKit, on: Boolean): NavColors = when (kit) {
    is MangaKit -> (if (on) kit.paper else kit.ink).let { NavColors(it, it, kit.pink, if (on) kit.ink else kit.paper) }
    is AizomeKit -> NavColors(if (on) kit.kon else Color.White, Color.White, Color(0xFFF0954F), kit.kon)
    is SumiKit -> NavColors(if (on) kit.onInk else kit.on, if (on) kit.on else kit.dim, kit.seal, kit.bg)
    is TileKit -> (if (on) Color.White else kit.on).let { NavColors(it, it, if (on) kit.yellow else kit.brick, if (on) kit.teal else Color.White) }
    else -> NavColors(Color.Unspecified, Color.Unspecified, Color.Unspecified, Color.Unspecified)
}

private const val BAR = 80f

/** 導覽列的底和選中那一格的記號。上面 80dp 是導覽列，再下面是系統的手勢列。 */
private fun navBack(kit: SkinKit, index: Int, count: Int): Decor = { w, h ->
    val each = w / count
    val cx = each * (index + .5f)
    when (kit) {
        is MangaKit -> comicNav(kit, index, count, w, h)
        is AizomeKit -> {
            paint {
                drawRect(kit.kon, size = Size(w, h))
                drawRect(kit.han, size = Size(w, 4f))
                // 家紋：白圓外面一圈細線
                drawCircle(Color.White, 18f, Offset(cx, ICON_Y))
                drawCircle(Color.White, 21f, Offset(cx, ICON_Y), style = Stroke(1.5f))
            }
        }
        is SumiKit -> {
            val c = Offset(cx, ICON_Y)
            val drop = blot(c, 21f, 2f, 17 + index)
            val line = inkLine(w, 3f, 8, 3.6f)
            paint {
                drawRect(kit.bg, size = Size(w, h))
                drawPath(line, kit.ink)
                drawPath(drop, kit.ink)
                drawCircle(kit.ink, 1.6f, c + Offset(24f, 14f))
                drawCircle(kit.ink, 1.2f, c - Offset(25f, 13f))
            }
        }
        is TileKit -> {
            val on = kit.plaque(kit.teal, Color.White, kit.yellow, 9)
            val cell = Path().apply {
                addPath(outlineOf(on, each - 5, 70f))
                translate(Offset(each * index + 2.5f, 4f))
            }
            paint {
                drawRect(kit.grout, size = Size(w, h))
                repeat(count) { i -> if (i != index) drawRect(Color.White, Offset(each * i + 2.5f, 4f), Size(each - 5, 70f)) }
                drawPath(cell, kit.teal)
                drawPath(cell, kit.yellow, style = Stroke(2f))
            }
        }
        else -> ({ })
    }
}

/** 圖示的中心離導覽列上緣多遠（要和上面 Column 排出來的位置一致）。 */
private const val ICON_Y = 29.5f

private fun outlineOf(look: Look, w: Float, h: Float): Path = Path().apply {
    val o = look.shape.createOutline(Size(w, h), androidx.compose.ui.unit.LayoutDirection.Ltr, androidx.compose.ui.unit.Density(1f))
    addPath((o as androidx.compose.ui.graphics.Outline.Generic).path)
}

/** 漫畫：斜線分格，選中的那一格反黑。 */
private fun CacheDrawScope.comicNav(kit: MangaKit, index: Int, count: Int, w: Float, h: Float): DrawScope.() -> Unit {
    val each = w / count
    val lean = 7f
    fun top(i: Int) = when (i) { 0 -> 0f; count -> w; else -> each * i + lean }
    fun bottom(i: Int) = when (i) { 0 -> 0f; count -> w; else -> each * i - lean }
    val on = Path().apply {
        moveTo(top(index), 0f)
        lineTo(top(index + 1), 0f)
        lineTo(bottom(index + 1), BAR)
        lineTo(bottom(index + 1), h)
        lineTo(bottom(index), h)
        lineTo(bottom(index), BAR)
        close()
    }
    return {
        drawRect(kit.paper, size = Size(w, h))
        drawPath(on, kit.ink)
        for (i in 1 until count) if (i != index && i != index + 1) drawLine(kit.ink, Offset(top(i), 0f), Offset(bottom(i), BAR), 2.5f)
        drawRect(kit.ink, size = Size(w, 3f))
    }
}
