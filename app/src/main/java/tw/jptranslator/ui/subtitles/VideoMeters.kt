package tw.jptranslator.ui.subtitles

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.HeatLimits
import tw.jptranslator.engine.video.HeatLevel
import tw.jptranslator.ui.theme.extended

/*
 * 影片工作的進度怎麼畫（設計規格 S7）：步驟條、時間軸、溫度和電量的量表。
 * 都是「拿數字就能畫」的元件；數字怎麼算在 VideoJobSteps.kt。
 *
 * 量表（規格 §7）：橫條；有分段時每一段都有顏色和文字，不只靠顏色。
 * 之後別的頁面（NPU 檢測的速度比較）要用時，可以搬進共用元件。
 */

/** 步驟條：四格連成一條，做完的打勾、進行中的寫百分比、還沒輪到的是空心圓。一眼看得出做到哪一步。 */
@Composable
internal fun StepBar(steps: List<JobStep>, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val ext = MaterialTheme.extended
    // 螢幕閱讀器把整條當成一句話唸，不用一格一格摸
    Row(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = stepsSpoken(steps) }) {
        steps.forEachIndexed { i, step ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(STEP_DOT), contentAlignment = Alignment.Center) {
                    // 連到前後兩格的線：前一格做完了，連過來的那一段才上色
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val before = if (i > 0 && steps[i - 1].state == StepState.DONE) ext.success else scheme.outlineVariant
                        val after = if (step.state == StepState.DONE) ext.success else scheme.outlineVariant
                        Box(Modifier.weight(1f).height(2.dp).background(if (i == 0) Color.Transparent else before))
                        Spacer(Modifier.width(STEP_DOT))
                        Box(Modifier.weight(1f).height(2.dp).background(if (i == steps.lastIndex) Color.Transparent else after))
                    }
                    StepDot(step)
                }
                Text(
                    step.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (step.state == StepState.ACTIVE) FontWeight.Bold else null,
                    color = when (step.state) {
                        StepState.TODO -> scheme.onSurfaceVariant
                        StepState.FAILED -> scheme.error
                        else -> scheme.onSurface
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
            }
        }
    }
}

private val STEP_DOT = 32.dp

/** 步驟條的一個圓：形狀和裡面的東西都不一樣（勾、數字、空心、暫停、驚嘆號），不只靠顏色分。 */
@Composable
private fun StepDot(step: JobStep) {
    val scheme = MaterialTheme.colorScheme
    val ext = MaterialTheme.extended
    val shape = CircleShape
    val base = Modifier.size(STEP_DOT)
    val number = step.percent?.toString()
    when (step.state) {
        StepState.DONE -> Box(base.background(ext.success, shape), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = ext.onSuccess)
        }
        StepState.ACTIVE -> Box(base.background(scheme.surface, shape).border(2.dp, scheme.primary, shape), contentAlignment = Alignment.Center) {
            if (number != null) {
                Text(number, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = scheme.primary, maxLines = 1)
            } else {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        }
        StepState.TODO -> Box(base.background(scheme.surface, shape).border(2.dp, scheme.outlineVariant, shape))
        StepState.STOPPED -> Box(base.background(scheme.surface, shape).border(2.dp, scheme.outline, shape), contentAlignment = Alignment.Center) {
            if (number != null) {
                Text(number, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1)
            } else {
                Icon(Icons.Outlined.Pause, null, Modifier.size(16.dp), tint = scheme.onSurfaceVariant)
            }
        }
        StepState.FAILED -> Box(base.background(scheme.error, shape), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.PriorityHigh, null, Modifier.size(18.dp), tint = scheme.onError)
        }
    }
}

/**
 * 時間軸：整條是影片長度，淺色是辨識好的範圍，深色是翻好的範圍。
 * [legend]：下面寫出兩種顏色各是什麼、各到百分之幾、影片多長（收起來的卡片只畫橫條）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TimelineBar(
    timeline: Timeline,
    durationMs: Long,
    modifier: Modifier = Modifier,
    legend: Boolean = true,
    /** 字幕檔、文件：沒有「辨識」這一段，整條只有翻好多少 */
    imported: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val small = MaterialTheme.typography.labelMedium
    val dark = scheme.primary
    // 同一個顏色調淡：深色主題、跟隨系統色彩時一樣分得出深淺
    val light = scheme.primary.copy(alpha = 0.38f)
    val spoken = "已翻好 ${percent(timeline.translated)}%" + if (imported) "" else "，已辨識 ${percent(timeline.recognized)}%"
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(12.dp)
                .clip(CircleShape)
                .background(scheme.surfaceContainerHighest)
                .clearAndSetSemantics { contentDescription = spoken },
        ) {
            if (!imported) Box(Modifier.fillMaxHeight().fillMaxWidth(timeline.recognized).background(light))
            Box(Modifier.fillMaxHeight().fillMaxWidth(timeline.translated).background(dark))
        }
        if (legend) {
            // 字體放大時放不下一行就換行
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                LegendItem(dark, "翻好 ${percent(timeline.translated)}%")
                if (!imported) {
                    LegendItem(light, "辨識好 ${percent(timeline.recognized)}%")
                    Spacer(Modifier.weight(1f))
                    Text(if (durationMs > 0) "共 ${clock(durationMs)}" else "長度還不知道", style = small, color = scheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun LegendItem(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(10.dp).clip(MaterialTheme.shapes.extraSmall).background(color))
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

/** 量表的外框：圖示＋一行現在的數值，下面是橫條，再下面是說明。 */
@Composable
private fun GaugeFrame(
    icon: @Composable () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    footer: (@Composable () -> Unit)? = null,
    bar: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = scheme.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                icon()
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            bar()
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            footer?.invoke()
        }
    }
}

/**
 * 溫度量表：三段（全速｜放慢｜暫停降溫），每一段裡面寫名稱；現在在哪一段，那一段整個上色，上面有指針。
 * [footer]：量表下面多放的東西（過熱放慢時的 NPU 提示）。
 */
@Composable
internal fun HeatGauge(
    level: HeatLevel?,
    batteryC: Float?,
    modifier: Modifier = Modifier,
    charging: Boolean? = null,
    limits: HeatLimits = HeatLimits.STANDARD,
    footer: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val ext = MaterialTheme.extended
    val now = heatZone(level)
    fun colors(zone: HeatZone): Pair<Color, Color> = when (zone) {
        HeatZone.FULL -> ext.success to ext.onSuccess
        HeatZone.SLOW -> ext.warning to ext.onWarning
        HeatZone.STOP -> scheme.error to scheme.onError
    }
    val pointer = heatPointer(level, batteryC, limits)
    val pointerColor = scheme.onSurface
    val title = heatTitle(level, batteryC)
    GaugeFrame(
        icon = { Icon(Icons.Outlined.Thermostat, null, Modifier.size(20.dp), tint = colors(now).first) },
        title = title,
        modifier = modifier,
        note = heatAdvice(level, charging),
        footer = footer,
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                // 上面留給指針的三角形
                .padding(top = 8.dp)
                .drawWithContent {
                    drawContent()
                    val x = size.width * pointer
                    val w = 6.dp.toPx()
                    drawPath(
                        Path().apply {
                            moveTo(x - w, -8.dp.toPx())
                            lineTo(x + w, -8.dp.toPx())
                            lineTo(x, 0f)
                            close()
                        },
                        pointerColor,
                    )
                    drawRoundRect(
                        pointerColor,
                        topLeft = Offset(x - 1.dp.toPx(), 0f),
                        size = Size(2.dp.toPx(), size.height),
                        cornerRadius = CornerRadius(1.dp.toPx()),
                    )
                }
                .clearAndSetSemantics { contentDescription = "溫度 $title" },
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for (zone in HeatZone.entries) {
                val (bg, fg) = colors(zone)
                val here = zone == now
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 24.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(if (here) bg else bg.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        zone.label,
                        Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (here) FontWeight.Bold else null,
                        color = if (here) fg else scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 電量量表：現在幾 %、是不是在充電；橫條上標出 15% 的線，低於它（而且沒在充電）會先停。 */
@Composable
internal fun BatteryGauge(percent: Int?, charging: Boolean?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val ext = MaterialTheme.extended
    val low = batteryLow(percent, charging)
    val color = if (low) scheme.error else ext.success
    val mark = scheme.onSurface
    val title = batteryTitle(percent, charging)
    GaugeFrame(
        icon = {
            val icon = when {
                charging == true -> Icons.Outlined.BatteryChargingFull
                low -> Icons.Outlined.BatteryAlert
                else -> Icons.Outlined.BatteryStd
            }
            Icon(icon, null, Modifier.size(20.dp), tint = color)
        },
        title = title,
        modifier = modifier,
        note = if (charging == true) "充電中不會因為電量停下來。" else "低於 $LOW_BATTERY% 會先停，充電後再繼續。",
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .drawWithContent {
                    drawContent()
                    // 會停下來的那條線
                    val x = size.width * LOW_BATTERY / 100f
                    drawRect(mark, topLeft = Offset(x - 1.dp.toPx(), -2.dp.toPx()), size = Size(2.dp.toPx(), size.height + 4.dp.toPx()))
                }
                .clearAndSetSemantics { contentDescription = "電量 $title" },
        ) {
            Box(Modifier.fillMaxWidth().fillMaxHeight().clip(CircleShape).background(scheme.surfaceContainerHighest)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth((percent ?: 0).coerceIn(0, 100) / 100f).background(color))
            }
        }
    }
}
