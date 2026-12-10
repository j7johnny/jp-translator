package tw.jptranslator.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.core.Glossaries
import tw.jptranslator.core.Glossary
import tw.jptranslator.ui.common.OutlinedButton
import tw.jptranslator.ui.common.TextButton
import java.util.UUID

/**
 * 設定 →「名詞表」：角色名、地名、招式名的固定翻法。可以有好幾份（例如一部作品一份），各自開關。
 */
@Composable
internal fun GlossarySection() {
    val g = App.graph
    val lists by g.glossary.lists.collectAsState()
    // 正在編輯的名詞表；[isNew]：按「儲存」才加進去，取消就不留下空的名詞表
    var editing by remember { mutableStateOf<Pair<Glossary, Boolean>?>(null) }

    Section("名詞表") {
        Text(
            "角色名、地名、招式名的固定翻法，對話、相機、螢幕、字幕、影片轉字幕都會用。" +
                "每一行一條：原文=譯文，後面可以加「#備註」（例如「#主角，男生」）。中文翻日文時反過來用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for (list in lists) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { editing = list to false }.padding(vertical = 4.dp)) {
                    Text(list.name, style = MaterialTheme.typography.bodyLarge)
                    val terms = list.terms
                    Text(
                        if (terms.isEmpty()) "還沒有詞" else "${terms.size} 條：" + terms.take(3).joinToString("、") { "${it.source}→${it.target}" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = { editing = list to false }) { Text("編輯") }
                Switch(
                    checked = list.enabled,
                    onCheckedChange = { on -> g.glossary.update { ls -> ls.map { if (it.id == list.id) it.copy(enabled = on) else it } } },
                )
            }
        }
        OutlinedButton(onClick = { editing = Glossary(UUID.randomUUID().toString(), "") to true }) { Text("新增名詞表") }
    }

    editing?.let { (list, isNew) -> GlossaryEditor(list, isNew) { editing = null } }
}

@Composable
private fun GlossaryEditor(initial: Glossary, isNew: Boolean, onDone: () -> Unit) {
    val g = App.graph
    var name by remember { mutableStateOf(initial.name) }
    var text by remember { mutableStateOf(initial.text) }
    var confirmDelete by remember { mutableStateOf(false) }
    val parsed = remember(text) { Glossaries.parse(text) }
    val lines = remember(text) { text.lines().count { it.isNotBlank() && !it.trim().startsWith("#") && !it.trim().startsWith("＃") } }

    fun save() {
        val saved = initial.copy(name = name.trim().ifEmpty { "名詞表" }, text = text.trim())
        g.glossary.update { ls -> if (isNew) ls + saved else ls.map { if (it.id == saved.id) saved else it } }
        onDone()
    }

    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (isNew) "新增名詞表" else "編輯名詞表") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名稱（例如作品名）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("一行一條：原文=譯文 #備註") },
                    placeholder = { Text("リムル=利姆路 #主角\nテンペスト=坦派斯特\n魔素=魔素") },
                    minLines = 6,
                    maxLines = 14,
                    modifier = Modifier.fillMaxWidth(),
                )
                val bad = lines - parsed.size
                Text(
                    "讀到 ${parsed.size} 條" + if (bad > 0) "（有 $bad 行看不懂：要寫成「原文=譯文」）" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (bad > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = ::save) { Text("儲存") } },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = { confirmDelete = true }) { Text("刪除") }
                TextButton(onClick = onDone) { Text("取消") }
            }
        },
    )
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("刪除「${initial.name}」？") },
            text = { Text("裡面的 ${initial.terms.size} 條詞都會刪掉。") },
            confirmButton = {
                TextButton(onClick = {
                    g.glossary.update { ls -> ls.filter { it.id != initial.id } }
                    confirmDelete = false
                    onDone()
                }) { Text("刪除") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}
