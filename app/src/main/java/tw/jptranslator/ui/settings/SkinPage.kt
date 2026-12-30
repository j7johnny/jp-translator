package tw.jptranslator.ui.settings

import tw.jptranslator.ui.theme.skin.paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.ThemeMode
import tw.jptranslator.core.UiSkin
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.HorizontalDivider
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.Seal
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.SegmentedChoice
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.components.display
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.skin.InLook
import tw.jptranslator.ui.theme.skin.LocalSkin
import tw.jptranslator.ui.theme.skin.Look
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.Peak
import tw.jptranslator.ui.theme.skin.SumiKit
import tw.jptranslator.ui.theme.skin.TileColors
import tw.jptranslator.ui.theme.skin.fillPattern
import tw.jptranslator.ui.theme.skin.look
import tw.jptranslator.ui.theme.skin.onigiriBody
import tw.jptranslator.ui.theme.skin.onigiriNori
import tw.jptranslator.ui.theme.skin.pattern
import tw.jptranslator.ui.theme.skin.ridge
import tw.jptranslator.ui.theme.skin.seigaihaCell
import tw.jptranslator.ui.theme.skin.tile

/** 換個包裝：App 裡面的樣子。點了馬上換，整個 App 跟著變，不用按套用。 */
@Composable
fun SkinScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val s by g.settings.state.collectAsState()
    SkinPage(
        s.skin, s.themeMode,
        onPick = { v -> g.settings.update { it.copy(skin = v) } },
        onMode = { v -> g.settings.update { it.copy(themeMode = v) } },
        onBack = nav.back,
    )
}

/** 這一頁的畫面（拿狀態就能畫）。 */
@Composable
internal fun SkinPage(current: UiSkin, mode: ThemeMode, onPick: (UiSkin) -> Unit, onMode: (ThemeMode) -> Unit, onBack: () -> Unit) {
    SubPage("換個包裝", onBack = onBack) {
        val text = Modifier.padding(horizontal = PagePadding + 8.dp)
        HelpText("換的是 App 裡面的樣子，按鈕的位置和功能都不變。", text)
        SettingsGroup {
            Column(Modifier.selectableGroup()) {
                UiSkin.entries.forEachIndexed { i, skin ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = PagePadding + 48.dp + 16.dp))
                    SkinRow(skin, selected = skin == current) { onPick(skin) }
                }
            }
        }
        if (current.hasDark) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("深淺色", indent = 8.dp)
                SegmentedChoice(ThemeMode.entries.map { it to it.label }, mode, onMode, Modifier.fillMaxWidth().padding(horizontal = PagePadding))
            }
        } else {
            HelpText("這種包裝只有淺色，手機切到深色時也一樣。", text)
        }
        HelpText("相機畫面上的按鈕、浮在其他 App 上的字幕和譯文不會跟著換，才不會看不清楚。", text)
    }
}

/** 一種包裝：縮圖、名稱、一句話、圓鈕。整列都可以點。 */
@Composable
private fun SkinRow(skin: UiSkin, selected: Boolean, onClick: () -> Unit) {
    val kit = LocalSkin.current
    val scheme = MaterialTheme.colorScheme
    val look = if (selected) kit?.look(if (kit is SumiKit) Part.TONAL else Part.CHOICE_ON) else null
    // 選中的那一列是自己的一塊，不貼到外框
    val gap = if (kit != null) 5.dp else 0.dp
    val row: @Composable () -> Unit = {
        Row(Modifier.heightIn(min = 72.dp - gap * 2).padding(horizontal = PagePadding - gap, vertical = 9.dp - gap), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp, 54.dp).look(remember(skin) { thumb(skin) }))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(skin.label, style = MaterialTheme.typography.titleMedium.display(skin.label, 1.3f))
                Text(skin.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            if (kit is SumiKit && selected) Seal("用", 28.dp) else RadioButton(selected = selected, onClick = null)
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(gap)
            .then(if (look != null) Modifier.look(look) else if (selected) Modifier.background(scheme.secondaryContainer.copy(alpha = .5f)) else Modifier)
            .selectable(selected, role = Role.RadioButton, onClick = onClick),
    ) { if (look != null) InLook(look, row) else row() }
}

// ── 縮圖：同一顆飯糰，放在每種包裝的底色和花紋上 ──────────────

private class Mascot(val nori: Color, val outline: Float)

private fun thumb(skin: UiSkin): Look = when (skin) {
    UiSkin.PLAIN -> card(RoundedCornerShape(12.dp), Color(0xFFD7E2FF), Mascot(Color(0xFF435E91), 0f))
    UiSkin.MANGA -> card(RectangleShape, Color.White, Mascot(Color(0xFF111113), 5f), Color(0xFF111113), 2.5f) { w, h ->
        val dots = pattern(7f, 7f) { drawCircle(Color(0xFFFFB3CF), 2f, Offset(3.5f, 3.5f)) }
        paint { fillPattern(dots, 0f, 0f, w, h) }
    }
    UiSkin.AIZOME -> card(RoundedCornerShape(3.dp), Color(0xFF14305E), Mascot(Color(0xFF14305E), 0f)) { w, h ->
        val wave = pattern(18f, 9f) { seigaihaCell(Color(0xFF14305E), Color(0xFF4F78A8), 9f, .9f) }
        paint { fillPattern(wave, 0f, 0f, w, h) }
    }
    UiSkin.SUMI -> card(RectangleShape, Color(0xFFF6F6F3), Mascot(Color(0xFF1B1B1D), 4f), Color(0xFF8E8F92), 1f) { w, h ->
        val hill = ridge(w, h, 40f, listOf(Peak(34f, 24f, 18f), Peak(12f, 12f, 14f)), 3)
        paint {
            drawPath(hill, Color(0xFFC9CACA))
            drawRect(Color(0xFFA8231A), Offset(w - 11, 5f), Size(6.5f, 6.5f))
        }
    }
    UiSkin.TILE -> card(RectangleShape, Color(0xFF0A6563), Mascot(Color(0xFF0A6563), 7f)) { w, h ->
        val yellow = Color(0xFFF3C24B)
        val tiles = pattern(24f, 27f) { scale(1f, 27f / 24f, Offset.Zero) { tile(24f, TileColors(Color(0xFF0A6563), yellow, Color(0xFFE2788A), yellow)) } }
        paint { fillPattern(tiles, 0f, 0f, w, h) }
    }
}

private fun card(
    shape: androidx.compose.ui.graphics.Shape, fill: Color, mascot: Mascot, line: Color = Color.Unspecified, width: Float = 0f,
    back: CacheDrawScope.(Float, Float) -> (DrawScope.() -> Unit) = { _, _ -> { } },
) = Look(shape, fill, Color.Black, line = line, lineWidth = width) { w, h ->
    val under = back(w, h)
    paint {
        under()
        translate((w - 34) / 2, (h - 31) / 2) { scale(.34f, .34f, Offset.Zero) { onigiri(mascot) } }
    }
}

private fun DrawScope.onigiri(m: Mascot) {
    if (m.outline > 0) drawPath(onigiriBody, m.nori, style = Stroke(m.outline * 2, join = StrokeJoin.Round))
    drawPath(onigiriBody, Color.White)
    drawPath(onigiriNori, m.nori)
    for (y in floatArrayOf(63f, 74f)) drawLine(Color.White, Offset(40f, y), Offset(64f, y), 5.5f, StrokeCap.Round)
    for (x in floatArrayOf(38f, 62f)) drawOval(m.nori, Offset(x - 3.6f, 31f), Size(7.2f, 10f))
}
