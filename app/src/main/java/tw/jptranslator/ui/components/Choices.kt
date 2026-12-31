package tw.jptranslator.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import tw.jptranslator.ui.theme.skin.LookBox
import tw.jptranslator.ui.theme.skin.MangaKit
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.LocalSkin
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 幾個選項選一個（Material 3 的 segmented button）。選項 2～4 個、標籤很短時用；
 * 選項多或標籤長用 [ChipChoice]，需要說明用 [RadioItem] 或 [ChoiceCard]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> SegmentedChoice(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    LocalSkin.current?.let { kit ->
        // 漫畫的格子邊線疊在一起，其他的一格一格分開。四格時每格很窄，左右留白少一點，「高效能」三個字才放得下
        val gap = if (kit is MangaKit) (-MangaKit.LINE).dp else if (options.size > 3) 6.dp else 8.dp
        Row(modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            options.forEach { (value, label) ->
                val on = value == selected
                PartChoice(kit.look(if (on) Part.CHIP else Part.OUTLINED).let { if (kit is MangaKit) kit.segment(on) else it }, on, { onSelect(value) }, Modifier.weight(1f).heightIn(min = 46.dp), enabled, side = 6.dp) {
                    Text(
                        label, Modifier.weight(1f), textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        return
    }
    SingleChoiceSegmentedButtonRow(modifier) {
        options.forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onSelect(value) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                enabled = enabled,
                // 位置不夠時不要顯示勾勾，把寬度留給文字
                icon = {},
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

/** 幾個選項選一個，用一排可以換行的晶片：選項多、或標籤長短不一時用。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChipChoice(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FlowRow(modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = { Text(label) },
                enabled = enabled,
            )
        }
    }
}

/** 清單裡的單選項：圓鈕＋標題＋一行說明。整列都可以點。 */
@Composable
fun RadioItem(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    body: String? = null,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = PagePadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f))
            if (!body.isNullOrEmpty()) {
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f))
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

/** 清單裡的複選項：勾選框＋標題＋說明。 */
@Composable
fun CheckItem(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    body: String? = null,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
            .heightIn(min = 56.dp)
            .padding(horizontal = PagePadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!body.isNullOrEmpty()) {
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

/**
 * 並排的大選項（例如「即時／按住」、「手機聲音／麥克風」）：圖示、標題、一行說明。
 * 選取的用 secondaryContainer 填滿，沒選的只有外框。放在 Row 裡各給 `Modifier.weight(1f)`。
 */
@Composable
fun ChoiceCard(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    ChoiceSurface(
        selected, onClick, modifier, enabled,
        color = if (selected) scheme.secondaryContainer else scheme.surface,
        contentColor = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
        border = if (selected) null else BorderStroke(1.dp, scheme.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(24.dp))
            }
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (!body.isNullOrEmpty()) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (LocalSkin.current != null) MaterialTheme.colorScheme.onSurfaceVariant else if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 單選卡片的底：原味是 Material 的 Surface，有包裝時換成包裝的樣子。整張都可以點。 */
@Composable
internal fun ChoiceSurface(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean = true,
    color: Color,
    contentColor: Color,
    border: BorderStroke?,
    content: @Composable () -> Unit,
) {
    val kit = LocalSkin.current
    if (kit == null) {
        Surface(selected, onClick, modifier, enabled, MaterialTheme.shapes.medium, color, contentColor, border = border, content = content)
    } else {
        LookBox(kit.look(if (selected) Part.CHOICE_ON else Part.CHOICE_OFF), modifier, onClick, selected, enabled) { content() }
    }
}
