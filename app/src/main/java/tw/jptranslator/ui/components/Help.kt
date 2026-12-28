package tw.jptranslator.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** 詳細說明的一段：小標題＋幾點。 */
class HelpTopic(val title: String, val points: List<String>)

/**
 * 一頁的使用說明，每一頁都是同一個樣子（螢幕、字幕、影片轉字幕）：
 *
 * 先是簡單版——[steps] 幾個編號步驟，照著做就能用；[notes] 是「常遇到的事」，知道了就不會卡住。
 * 下面是詳細版 [topics]，一段一列收著，想知道哪一段再點開（全部攤開太長，讀起來很累）。
 *
 * 只有內容（一欄，自己帶左右邊距）；bottom sheet 和捲動由外面包。[expanded]：一開始就展開的段落（截圖用）。
 */
@Composable
fun HelpGuide(
    title: String,
    steps: List<String>,
    notes: List<String>,
    topics: List<HelpTopic>,
    modifier: Modifier = Modifier,
    expanded: Set<Int> = emptySet(),
) {
    val scheme = MaterialTheme.colorScheme
    var open by rememberSaveable { mutableStateOf(expanded.toList()) }
    Column(modifier.fillMaxWidth()) {
        Text(
            title,
            Modifier.padding(horizontal = PagePadding).padding(bottom = 12.dp),
            style = MaterialTheme.typography.titleLarge,
        )
        Column(Modifier.padding(horizontal = PagePadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            steps.forEachIndexed { i, step ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(scheme.primary), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = MaterialTheme.typography.labelMedium, color = scheme.onPrimary)
                    }
                    Text(step, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                }
            }
        }
        if (notes.isNotEmpty()) {
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(top = 16.dp),
                shape = MaterialTheme.shapes.medium,
                color = scheme.surfaceContainerHigh,
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("常遇到的事", style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
                    notes.forEach { HelpPoint(it) }
                }
            }
        }
        if (topics.isEmpty()) return@Column

        Text(
            "詳細說明",
            Modifier.padding(horizontal = PagePadding).padding(top = 20.dp, bottom = 4.dp),
            style = MaterialTheme.typography.titleSmall,
            color = scheme.primary,
        )
        topics.forEachIndexed { i, topic ->
            val shown = i in open
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = if (shown) "收起來" else "展開", role = Role.Button) { open = if (shown) open - i else open + i }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = PagePadding),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(topic.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                Icon(if (shown) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = scheme.onSurfaceVariant)
            }
            if (shown) {
                Column(
                    Modifier.padding(horizontal = PagePadding).padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { topic.points.forEach { HelpPoint(it) } }
            }
            if (i < topics.lastIndex) HorizontalDivider(Modifier.padding(horizontal = PagePadding), color = scheme.outlineVariant)
        }
    }
}

@Composable
private fun HelpPoint(text: String) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row {
        Text("・", style = MaterialTheme.typography.bodyMedium, color = color)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}
