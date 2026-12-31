package tw.jptranslator.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.HeatLimits
import tw.jptranslator.core.HeatLimits.Item
import tw.jptranslator.core.HeatMode
import tw.jptranslator.ui.components.ChoiceItem
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SliderItem
import tw.jptranslator.ui.components.SwitchItem
import java.util.Locale

/** 「41.5°C」。固定用小數點。 */
internal fun degrees(c: Float): String = String.format(Locale.US, "%.1f°C", c)

/**
 * 「效能」裡的發熱：提醒、手機多熱才放慢和停下來。
 * 簡易模式只有一個自負風險的開關（[HeatMode.RELAXED]）；專業模式選標準、放寬、自訂，自訂的每個溫度都能調。
 * 從標準改成別的都要先看過風險、按了同意才算。
 */
@Composable
internal fun HeatGroup(
    reminder: Boolean,
    mode: HeatMode,
    custom: HeatLimits,
    pro: Boolean,
    onReminder: (Boolean) -> Unit,
    onMode: (HeatMode) -> Unit,
    onCustom: (HeatLimits) -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf<HeatMode?>(null) }
    fun choose(m: HeatMode) {
        if (m != HeatMode.STANDARD && mode == HeatMode.STANDARD) asking = m else onMode(m)
    }
    val max = "%.0f".format(Locale.US, HeatLimits.MAX_C)

    SettingsGroup(
        "發熱",
        footer = if (pro) "不管怎麼調，電池到 $max°C 一定會停；系統自己回報過熱時也照樣放慢或停下來。" else null,
    ) {
        SwitchItem(
            "手機變熱時提醒",
            reminder,
            onReminder,
            body = "變熱時即時翻譯會自動放慢，很熱時先暫停、降溫後繼續。開著會跳提醒",
        )
        if (!pro) {
            SwitchItem(
                "允許手機更熱一點",
                mode == HeatMode.RELAXED,
                { on -> if (on) asking = HeatMode.RELAXED else onMode(HeatMode.STANDARD) },
                body = "自負風險。比平常高 2 度才放慢或暫停，影片可能翻得快一點。手機會更燙，電池也老化得比較快",
            )
        } else {
            ChoiceItem(
                "手機多熱才放慢",
                HeatMode.entries.map { it to it.label },
                mode,
                ::choose,
                body = when (mode) {
                    HeatMode.STANDARD -> "目標是電池不超過 43°C"
                    HeatMode.RELAXED -> "每個溫度都高 2 度，目標是電池不超過 45°C"
                    HeatMode.CUSTOM -> "自己調每一個溫度（電池溫度）"
                },
            )
            if (mode == HeatMode.CUSTOM) {
                Sliders("影片轉字幕和其他在背景翻譯的工作", listOf(Item.SLOW, Item.HALF, Item.STOP, Item.RESUME), custom, onCustom)
                Sliders("螢幕、相機的即時翻譯", listOf(Item.LIVE_SLOW, Item.LIVE_PAUSE), custom, onCustom)
                TextButton(
                    onClick = { onCustom(HeatLimits.STANDARD) },
                    Modifier.padding(horizontal = 4.dp),
                    enabled = custom != HeatLimits.STANDARD,
                ) { Text("數字恢復成標準") }
            } else {
                val h = if (mode == HeatMode.RELAXED) HeatLimits.RELAXED else HeatLimits.STANDARD
                HelpText(
                    "背景工作：${degrees(h.slow)} 放慢、${degrees(h.half)} 做一半休息一半、${degrees(h.stop)} 停，降到 ${degrees(h.resume)} 繼續\n" +
                        "即時翻譯：${degrees(h.liveSlow)} 放慢、${degrees(h.livePause)} 暫停",
                    Modifier.padding(start = PagePadding, end = PagePadding, bottom = 12.dp),
                )
            }
        }
    }

    asking?.let { want ->
        AlertDialog(
            onDismissRequest = { asking = null },
            icon = { Icon(Icons.Outlined.Thermostat, null) },
            title = { Text(if (want == HeatMode.CUSTOM) "自己調溫度？" else "允許手機更熱？") },
            text = {
                Text(
                    "調高之後，風險要自己承擔：\n" +
                        "・電池老化得比較快，嚴重時可能膨脹\n" +
                        "・機身會燙手，長時間貼著皮膚可能低溫燙傷\n" +
                        "・手機太熱會自己降速，不一定真的比較快\n\n" +
                        "建議不要邊充電邊翻，也不要放在棉被、口袋或太陽下。電池到 $max°C 還是一定會停。",
                )
            },
            confirmButton = { TextButton(onClick = { asking = null; onMode(want) }) { Text("我了解，開啟") } },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun Sliders(title: String, items: List<Item>, limits: HeatLimits, onChange: (HeatLimits) -> Unit) {
    Text(
        title,
        Modifier.padding(start = PagePadding, end = PagePadding, top = 12.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
    for (i in items) {
        SliderItem(
            i.title,
            limits[i],
            { v -> onChange(limits.with(i, v)) },
            i.range,
            valueLabel = degrees(limits[i]),
            // 半度一格
            steps = ((i.range.endInclusive - i.range.start) * 2).toInt() - 1,
            body = i.body,
        )
    }
}
