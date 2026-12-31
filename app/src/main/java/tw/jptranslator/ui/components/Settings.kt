package tw.jptranslator.ui.components

import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.LocalSkin
import androidx.compose.ui.unit.Dp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/*
 * 設定頁（以及功能頁裡的選項面板）用的清單元件。
 * 一組相關的設定包在 [SettingsGroup] 裡；裡面放 [SettingsItem]、[SwitchItem]、[SliderItem]、[ChoiceItem]，
 * 或 Choices.kt 的 [RadioItem]、[CheckItem]。
 */

/** 小標題（一組設定、清單的一段）。[indent]：對齊圓角卡片裡的字再往內縮多少（只有原味需要）。 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, indent: Dp = 0.dp) {
    LocalSkin.current?.let { kit ->
        SkinSectionHeader(kit, text, modifier)
        return
    }
    Text(
        text,
        modifier.padding(horizontal = PagePadding + indent),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** 補充說明的小字。 */
@Composable
fun HelpText(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color)
}

/**
 * 一組設定：小標題＋一張圓角的底，裡面一列一列排。[footer] 是這一組下面的補充說明。
 * 自己帶左右邊距，直接放在 [SubPage] 或可捲動的 Column 裡。
 */
@Composable
fun SettingsGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) SectionHeader(title, indent = 8.dp)
        PartSurface(
            Part.GROUP,
            Modifier.fillMaxWidth().padding(horizontal = PagePadding),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.padding(vertical = 4.dp), content = content)
        }
        if (footer != null) HelpText(footer, Modifier.padding(horizontal = PagePadding + 8.dp))
    }
}

/**
 * 設定的一列：標題、說明、（右邊）目前的值。[onClick] 有給就整列可以點，右邊多一個箭頭。
 * [trailing] 可以換成自己的東西（按鈕、進度…）。
 */
@Composable
fun SettingsItem(
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: ImageVector? = null,
    value: String? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val alpha = if (enabled) 1f else 0.38f
    val scheme = MaterialTheme.colorScheme
    ListItem(
        headlineContent = { Text(title, color = scheme.onSurface.copy(alpha = alpha)) },
        modifier = modifier.then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier),
        supportingContent = body?.takeIf { it.isNotEmpty() }?.let { { Text(it, color = scheme.onSurfaceVariant.copy(alpha = alpha)) } },
        leadingContent = icon?.let { { RowIcon(it, alpha) } },
        trailingContent = when {
            trailing != null -> trailing
            value != null || onClick != null -> {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (value != null) {
                            Text(
                                value,
                                style = MaterialTheme.typography.bodyMedium,
                                color = scheme.onSurfaceVariant.copy(alpha = alpha),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (onClick != null) Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = scheme.onSurfaceVariant.copy(alpha = alpha))
                    }
                }
            }
            else -> null
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/**
 * 可以展開的一列：收著時只有標題和現在的狀態（[value]、[body]），點了在原地展開 [content]。
 * 設定很多的頁面用它，一眼看得完有哪些項目。
 */
@Composable
fun ExpandItem(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: ImageVector? = null,
    value: String? = null,
    /** 狀態用重點色（例如「使用中」）。 */
    highlight: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        SettingsItem(
            title,
            Modifier
                .clickable(role = Role.Button, onClickLabel = if (expanded) "收起" else "展開", onClick = onToggle)
                .semantics { stateDescription = if (expanded) "已展開" else "已收起" },
            body = body,
            icon = icon,
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (value != null) {
                        Text(
                            value,
                            style = if (highlight) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium,
                            color = if (highlight) scheme.primary else scheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = scheme.onSurfaceVariant)
                }
            },
        )
        AnimatedVisibility(expanded) { Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), content = content) }
    }
}

/** 開關的一列。整列都可以點。 */
@Composable
fun SwitchItem(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val alpha = if (enabled) 1f else 0.38f
    val scheme = MaterialTheme.colorScheme
    ListItem(
        headlineContent = { Text(title, color = scheme.onSurface.copy(alpha = alpha)) },
        modifier = modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        supportingContent = body?.takeIf { it.isNotEmpty() }?.let { { Text(it, color = scheme.onSurfaceVariant.copy(alpha = alpha)) } },
        leadingContent = icon?.let { { RowIcon(it, alpha) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

/**
 * 滑桿的一列：標題在左、目前的值（[valueLabel]）在右，下面是滑桿。
 * [steps]：中間有幾個刻度（Material 的 Slider 定義：不含兩端）。
 */
@Composable
fun SliderItem(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    body: String? = null,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(valueLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (!body.isNullOrEmpty()) HelpText(body)
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            onValueChangeFinished = onValueChangeFinished,
        )
    }
}

/** 幾個短選項選一個的一列：標題、說明，下面一排 [SegmentedChoice]。 */
@Composable
fun <T> ChoiceItem(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    body: String? = null,
    enabled: Boolean = true,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!body.isNullOrEmpty()) HelpText(body)
        }
        SegmentedChoice(options, selected, onSelect, Modifier.fillMaxWidth(), enabled)
    }
}
