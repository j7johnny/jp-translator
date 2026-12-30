package tw.jptranslator.ui.engine

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.ModelPack
import tw.jptranslator.models.ModelManager
import tw.jptranslator.ui.theme.extended

/**
 * 選組合的三張選項卡（第一次使用的第三步、下載內容共用）：輕量／標準／漫畫・動漫，
 * 各寫一句特點，右邊是大小（[bytes]：第一次使用是「勾選的功能合起來」，下載內容是「全部功能的合計」）。
 * 單選；選中的有主色框和淺底（規格 §7「選項卡」）。這裡不出現任何模型名稱。
 */
@Composable
internal fun PackChoice(
    selected: ModelPack,
    bytes: Map<ModelPack, Long>,
    onSelect: (ModelPack) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ModelPack.entries.forEach { pack ->
            val on = pack == selected
            Surface(
                selected = on,
                onClick = { onSelect(pack) },
                modifier = Modifier.fillMaxWidth().semantics { role = Role.RadioButton },
                shape = MaterialTheme.shapes.medium,
                color = if (on) scheme.primaryContainer else scheme.surface,
                contentColor = if (on) scheme.onPrimaryContainer else scheme.onSurface,
                border = if (on) BorderStroke(2.dp, scheme.primary) else BorderStroke(1.dp, scheme.outlineVariant),
            ) {
                Row(
                    Modifier.heightIn(min = 64.dp).padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = on, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(pack.label, style = MaterialTheme.typography.titleSmall)
                            if (pack == ModelPack.STANDARD) RecommendedTag()
                        }
                        Text(
                            pack.blurb,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (on) scheme.onPrimaryContainer else scheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(ModelManager.formatBytes(bytes[pack] ?: 0L), style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

/** 「建議」的小標記（標準組合）。 */
@Composable
private fun RecommendedTag() {
    val ext = MaterialTheme.extended
    Surface(shape = MaterialTheme.shapes.extraSmall, color = ext.successContainer, contentColor = ext.onSuccessContainer) {
        Text("建議", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
    }
}
