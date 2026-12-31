package tw.jptranslator.ui.components

import androidx.compose.ui.draw.alpha
import tw.jptranslator.ui.theme.skin.LookBox
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.LocalSkin
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.Lang

/**
 * 選語言：「來源 → 目標」，中間一顆對調。App 裡所有選翻譯方向的地方都用這個。
 *
 * 選項從 [Lang] 的清單產生，加語言時這裡不用改。
 * [source] 是 null 代表「自動偵測」（[allowAuto] 要是 true 才會有這個選項）。
 * [target]：目前翻譯一定是兩種語言之間，所以預設是來源的另一邊；自動偵測時寫「自動」。
 * [swappable]：不能對調的情況（例如這一頁只支援一個方向）設成 false，對調鍵就不顯示。
 */
@Composable
fun LanguagePair(
    source: Lang?,
    onSource: (Lang?) -> Unit,
    modifier: Modifier = Modifier,
    allowAuto: Boolean = false,
    enabled: Boolean = true,
    swappable: Boolean = true,
    autoLabel: String = "自動偵測",
    autoShort: String = "自動",
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        LangButton(
            // 按鈕上用短的（情境列還要放引擎晶片），選單裡才寫完整的
            label = source?.label ?: autoShort,
            description = "來源語言：${source?.label ?: autoLabel}",
            enabled = enabled,
            options = buildList<Pair<Lang?, String>> {
                if (allowAuto) add(null to autoLabel)
                Lang.entries.forEach { add(it to it.label) }
            },
            selected = source,
            onSelect = onSource,
        )
        if (source != null && swappable) {
            IconButton(onClick = { onSource(source.other) }, Modifier.size(40.dp), enabled = enabled) {
                Icon(Icons.Outlined.SwapHoriz, "對調：改成${source.other.label}翻${source.label}")
            }
        } else {
            Icon(
                Icons.AutoMirrored.Outlined.ArrowForward, null,
                Modifier.padding(horizontal = 10.dp).size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // 目標語言：兩種語言時就是另一邊，不用選
        PartSurface(
            Part.TAG,
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.semantics { contentDescription = "翻成${source?.other?.label ?: "另一種語言"}" },
        ) {
            Box(Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text(
                    source?.other?.label ?: Lang.entries.joinToString("／") { it.short },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
                )
            }
        }
    }
}

/** 情境列上可以點開的一顆：語言、翻譯方向。 */
@Composable
internal fun ChipSurface(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val kit = LocalSkin.current
    if (kit == null) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = modifier,
            content = content,
        )
    } else {
        LookBox(kit.look(Part.CHIP), modifier.alpha(if (enabled) 1f else .42f), onClick, enabled = enabled) { content() }
    }
}

/** 一顆可以點開選單的語言按鈕。只有一個選項可換時（兩種語言、不能自動）點了直接對調。 */
@Composable
private fun <T> LangButton(
    label: String,
    description: String,
    enabled: Boolean,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        ChipSurface({ open = true }, Modifier.semantics { contentDescription = description }, enabled) {
            Row(Modifier.heightIn(min = 40.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(20.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        open = false
                        onSelect(value)
                    },
                    trailingIcon = if (value == selected) ({ Icon(Icons.Outlined.Check, "已選取") }) else null,
                )
            }
        }
    }
}
