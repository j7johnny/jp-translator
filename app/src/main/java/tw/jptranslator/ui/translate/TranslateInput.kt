package tw.jptranslator.ui.translate

import tw.jptranslator.ui.components.PartButton
import tw.jptranslator.ui.components.ChipSurface
import tw.jptranslator.ui.theme.skin.look
import tw.jptranslator.ui.theme.skin.Part
import tw.jptranslator.ui.theme.skin.LocalSkin
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AutoMode
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Mic
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import tw.jptranslator.ui.components.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.Lang
import tw.jptranslator.core.TextDirection
import tw.jptranslator.ui.components.LevelMeter
import tw.jptranslator.ui.components.PulsingDot
import tw.jptranslator.ui.theme.forLang

// 翻譯頁貼在下面的操作區（設計規格 S2）：輸入區、麥克風列、收音中的那一列，以及情境列上的方向晶片。

/**
 * 方向：一顆晶片，平常寫「自動判斷」；點開可以固定成日文 → 中文或中文 → 日文（固定時晶片是選取的樣子）。
 */
@Composable
internal fun DirectionChip(direction: TextDirection, onSelect: (TextDirection) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        if (LocalSkin.current != null) {
            ChipSurface({ open = true }, Modifier.semantics { contentDescription = "翻譯方向：${direction.label}" }) {
                Row(Modifier.heightIn(min = 40.dp).padding(start = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(direction.label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(20.dp))
                }
            }
        } else FilterChip(
            selected = direction != TextDirection.AUTO,
            onClick = { open = true },
            label = { Text(direction.label, maxLines = 1) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(FilterChipDefaults.IconSize)) },
            modifier = Modifier.semantics { contentDescription = "翻譯方向：${direction.label}" },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            TextDirection.entries.forEach { d ->
                DropdownMenuItem(
                    text = { Text(d.label) },
                    onClick = {
                        open = false
                        onSelect(d)
                    },
                    trailingIcon = if (d == direction) ({ Icon(Icons.Outlined.Check, "已選取") }) else null,
                )
            }
        }
    }
}

/**
 * 輸入區：比一般輸入框高一點（兩行起跳，最多五行，再多就在框裡捲）；右邊上面是「貼上」、下面是送出。
 * 鍵盤的 Enter 是換行，送出只能按按鈕——打到一半不會不小心送出去。
 * 送出後輸入框由外面清空，焦點不動（鍵盤留著），可以接著打下一句。
 */
@Composable
internal fun InputArea(
    value: TextFieldValue,
    onValue: (TextFieldValue) -> Unit,
    lang: Lang,
    onPaste: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val kit = LocalSkin.current
    val field = kit?.look(Part.FIELD)
    val fill = if (field != null) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHighest
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
        TextField(
            value = value,
            onValueChange = onValue,
            // 至少和右邊兩顆按鈕一樣高（兩行多一點），上下才對得齊
            modifier = Modifier.weight(1f).heightIn(min = 96.dp).then(if (field != null) Modifier.look(field) else Modifier),
            placeholder = { Text("輸入文字…") },
            textStyle = MaterialTheme.typography.bodyLarge.forLang(lang),
            trailingIcon = if (value.text.isNotEmpty()) {
                { IconButton(onClick = { onValue(TextFieldValue()) }) { Icon(Icons.Outlined.Close, "清空輸入框") } }
            } else null,
            minLines = 2,
            maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
            shape = MaterialTheme.shapes.medium,
            colors = TextFieldDefaults.colors(
                focusedContainerColor = fill,
                unfocusedContainerColor = fill,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        Column(horizontalAlignment = Alignment.End) {
            FilledTonalButton(onClick = onPaste, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("貼上", maxLines = 1)
            }
            if (kit != null) {
                PartButton(Part.SEND, onSend, Modifier.size(48.dp), enabled = value.text.isNotBlank(), contentPadding = PaddingValues(0.dp)) {
                    Icon(Icons.Outlined.ArrowUpward, "送出")
                }
            } else FilledIconButton(onClick = onSend, modifier = Modifier.size(48.dp), enabled = value.text.isNotBlank()) {
                Icon(Icons.Outlined.ArrowUpward, "送出")
            }
        }
    }
}

/** 「Beta」小標：只標在語音輸入。 */
@Composable
internal fun BetaBadge(modifier: Modifier = Modifier) {
    Surface(modifier, shape = MaterialTheme.shapes.extraSmall, color = MaterialTheme.colorScheme.tertiaryContainer) {
        Text(
            "Beta",
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            maxLines = 1,
        )
    }
}

/** 「Beta」縮成一個符號：放在麥克風列最後面，不佔位置。完整的說明在第一次按麥克風時的那一頁。 */
@Composable
internal fun BetaMark(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .semantics { contentDescription = "語音輸入還是 Beta" },
        contentAlignment = Alignment.Center,
    ) {
        Text("β", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
    }
}

/**
 * 麥克風列：[langs] 每種語言一顆（自動判斷時兩顆、固定方向時一顆），右邊是連續對話，最後面一個小小的 β。
 * 連續對話那一顆一定寫字：兩顆麥克風時位置小，寫「自動」（自己分辨是誰在說、說完一句接著聽）；只有一顆時寫「連續對話」。
 * [hearable]：哪些語言有語音辨識可以用；沒有的那一顆是灰的，點了由外面說明並帶去下載（[onMic] 照樣會叫）。
 * [continuousReady]：連續對話能不能用（自動判斷時要有能自己分辨兩種語言的語音辨識模型）。
 */
@Composable
internal fun MicRow(
    langs: List<Lang>,
    hearable: Set<Lang>,
    continuousReady: Boolean,
    onMic: (Lang) -> Unit,
    onContinuous: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    // 灰的樣子（缺語音辨識模型）：看起來是停用的，但點得下去
    val grayContainer = scheme.onSurface.copy(alpha = 0.12f)
    val grayContent = scheme.onSurface.copy(alpha = 0.38f)
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        langs.forEach { lang ->
            val ready = lang in hearable
            // 顏色和卡片同一邊：我這一方是主色，對方是第二色
            val mine = lang == MY_LANG
            val label: @Composable RowScope.() -> Unit = {
                Icon(Icons.Outlined.Mic, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                // 按鈕上的字用那個語言寫：按的人（對方）要看得懂
                Text(lang.label, style = MaterialTheme.typography.labelLarge.forLang(lang), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val base = Modifier.weight(1f).height(48.dp).semantics {
                contentDescription = "用${lang.label}說"
                if (!ready) stateDescription = "還缺語音辨識模型"
            }
            if (LocalSkin.current != null) {
                PartButton(if (mine) Part.MIC_MINE else Part.MIC_THEIRS, { onMic(lang) }, base, dimmed = !ready, content = label)
            } else FilledTonalButton(
                onClick = { onMic(lang) },
                modifier = base,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = if (!ready) grayContainer else if (mine) scheme.primaryContainer else scheme.secondaryContainer,
                    contentColor = if (!ready) grayContent else if (mine) scheme.onPrimaryContainer else scheme.onSecondaryContainer,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp),
                content = label,
            )
        }
        // 連續對話：一定把名稱寫出來（只有圖示看不出來是什麼）。兩顆麥克風時位置小，寫「自動」
        val auto = langs.size > 1
        val label: @Composable RowScope.() -> Unit = {
            Icon(Icons.Outlined.AutoMode, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (auto) "自動" else "連續對話", maxLines = 1)
        }
        val base = Modifier.height(48.dp).semantics {
            if (auto) contentDescription = "連續對話：自動分辨是誰在說"
            if (!continuousReady) stateDescription = "還缺語音辨識模型"
        }
        if (LocalSkin.current != null) {
            PartButton(Part.TONAL, onContinuous, base, dimmed = !continuousReady, content = label)
        } else FilledTonalButton(
            onClick = onContinuous,
            modifier = base,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = if (continuousReady) scheme.secondaryContainer else grayContainer,
                contentColor = if (continuousReady) scheme.onSecondaryContainer else grayContent,
            ),
            contentPadding = PaddingValues(horizontal = 12.dp),
            content = label,
        )
        BetaMark()
    }
}

/** 收音列主要按鈕上的字：「日本語・聆聽中」「連續對話中」「辨識中…」。 */
internal fun listenLabel(listening: Listening): String = when {
    listening.recognizing -> "辨識中…"
    listening.continuous -> listOfNotNull(listening.lang?.label, "連續對話中").joinToString("・")
    else -> listOfNotNull(listening.lang?.label, "聆聽中").joinToString("・")
}

/**
 * 收音中：整個操作區換成這一列。上面是音量條（還沒開口時多一句提示要說什麼語言），
 * 下面只剩「取消」和一顆大按鈕——再按一次就是說完了（連續對話是「停止」）。聽到的字顯示在卡片串最下面的草稿卡。
 */
@Composable
internal fun ListeningBar(listening: Listening, onCancel: () -> Unit, onFinish: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LevelMeter(listening.level, Modifier.fillMaxWidth())
        if (listening.partial.isBlank() && !listening.speaking && !listening.recognizing) {
            Text(
                listenHint(listening),
                style = MaterialTheme.typography.bodyMedium.forLang(listening.lang ?: MY_LANG),
                color = scheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            // 連續對話只有「停止」：已經說出口的那一句照樣辨識完
            if (!listening.continuous) {
                OutlinedButton(onClick = onCancel, modifier = Modifier.height(48.dp)) { Text("取消", maxLines = 1) }
            }
            Button(
                onClick = onFinish,
                modifier = Modifier.weight(1f).height(48.dp).semantics { stateDescription = "收音中" },
                enabled = !listening.recognizing,
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    when {
                        listening.recognizing -> CircularProgressIndicator(Modifier.size(16.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                        listening.speaking -> PulsingDot(LocalContentColor.current)
                        else -> Icon(Icons.Outlined.Mic, null, Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(listenLabel(listening), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!listening.recognizing) {
                    Spacer(Modifier.width(16.dp))
                    Text(if (listening.continuous) "停止" else "完成", style = MaterialTheme.typography.titleSmall, maxLines = 1)
                }
            }
        }
    }
}
