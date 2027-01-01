package tw.jptranslator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import tw.jptranslator.ui.components.Switch
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import tw.jptranslator.App
import tw.jptranslator.core.Glossaries
import tw.jptranslator.core.Glossary
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import java.util.UUID

/**
 * 設定 → 語言與用語 →「名詞表」：角色名、地名、招式名的固定翻法。可以有好幾份（例如一部作品一份），各自開關。
 * 清單一份一列（點了編輯、右邊開關）；新增、編輯是全螢幕的編輯頁。
 */
@Composable
internal fun GlossarySection() {
    val g = App.graph
    val lists by g.glossary.lists.collectAsState()
    // 正在編輯的名詞表；[isNew]：按「儲存」才加進去，取消就不留下空的名詞表
    var editing by remember { mutableStateOf<Pair<Glossary, Boolean>?>(null) }

    SettingsGroup(
        "名詞表",
        footer = "角色名、地名、招式名的固定翻法，每個功能翻譯時都會照著用。可以有好幾份（例如一部作品一份），各自開關。",
    ) {
        if (lists.isEmpty()) {
            Text(
                "還沒有名詞表",
                Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        for (list in lists) {
            val terms = remember(list.text) { list.terms }
            SettingsItem(
                list.name,
                body = if (terms.isEmpty()) "還沒有詞" else
                    "${terms.size} 條：" + terms.take(2).joinToString("、") { "${it.source}→${it.target}" } + if (terms.size > 2) "…" else "",
                onClick = { editing = list to false },
                trailing = {
                    Switch(
                        checked = list.enabled,
                        onCheckedChange = { on -> g.glossary.update { ls -> ls.map { if (it.id == list.id) it.copy(enabled = on) else it } } },
                        // 開關和整列分開點（整列是編輯），所以要自己說它是開關誰
                        modifier = Modifier.semantics { contentDescription = "使用「${list.name}」" },
                    )
                },
            )
        }
        OutlinedButton(
            onClick = { editing = Glossary(UUID.randomUUID().toString(), "") to true },
            Modifier.padding(horizontal = PagePadding, vertical = 8.dp),
        ) {
            Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("新增名詞表")
        }
    }

    editing?.let { (list, isNew) -> GlossaryEditor(list, isNew) { editing = null } }
}

/** 全螢幕的編輯頁（包一層 Dialog）：儲存、刪除（要確認）、改過沒存就離開（要確認）。 */
@Composable
private fun GlossaryEditor(initial: Glossary, isNew: Boolean, onDone: () -> Unit) {
    val g = App.graph
    val messenger = LocalMessenger.current
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var text by rememberSaveable { mutableStateOf(initial.text) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    fun save() {
        val saved = initial.copy(name = name.trim().ifEmpty { "名詞表" }, text = text.trim())
        g.glossary.update { ls -> if (isNew) ls + saved else ls.map { if (it.id == saved.id) saved else it } }
        onDone()
    }
    // 全螢幕的頁面很容易按到返回；打了一堆詞不能就這樣不見
    fun close() {
        if (name != initial.name || text != initial.text) confirmDiscard = true else onDone()
    }

    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlossaryEditorContent(
            isNew = isNew,
            name = name,
            onName = { name = it },
            text = text,
            onText = { text = it },
            onSave = ::save,
            onDelete = if (isNew) null else ({ confirmDelete = true }),
            onClose = ::close,
        )
    }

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
                    messenger.show("已刪除「${initial.name}」")
                }) { Text("刪除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("不儲存就離開？") },
            text = { Text("剛才改的內容不會留下來。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onDone()
                }) { Text("不儲存") }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("繼續編輯") } },
        )
    }
}

/**
 * 編輯頁的內容：標題列（返回、刪除、儲存）＋名稱＋一行一條的詞。
 * [onDelete] 是 null（新增時）就沒有刪除。
 */
@Composable
internal fun GlossaryEditorContent(
    isNew: Boolean,
    name: String,
    onName: (String) -> Unit,
    text: String,
    onText: (String) -> Unit,
    onSave: () -> Unit,
    onDelete: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val parsed = remember(text) { Glossaries.parse(text) }
    // 有寫東西的行數（空行、# 開頭的備註行不算），和讀到的條數比，就知道有幾行格式不對
    val lines = remember(text) { text.lines().count { it.isNotBlank() && !it.trim().startsWith("#") && !it.trim().startsWith("＃") } }
    val bad = lines - parsed.size

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            AppTopBar(if (isNew) "新增名詞表" else "編輯名詞表", onBack = onClose) {
                if (onDelete != null) {
                    IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, "刪除這份名詞表") }
                }
                TextButton(onClick = onSave) { Text("儲存") }
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = PagePadding)
                    .padding(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = onName,
                    label = { Text("名稱（例如作品名）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = onText,
                    label = { Text("一行一條：原文=譯文 #備註") },
                    placeholder = { Text("リムル=利姆路 #主角\nテンペスト=坦派斯特\n魔素=魔素") },
                    supportingText = {
                        // 打到一半的那一行也算「看不懂」，所以只把這行字標紅，不把整個輸入框變成錯誤的樣子
                        Text(
                            "讀到 ${parsed.size} 條" + if (bad > 0) "（有 $bad 行看不懂：要寫成「原文=譯文」）" else "",
                            color = if (bad > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    minLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                HelpText("後面可以加「#備註」給模型參考（例如「#主角，男生」）。反方向翻譯時會反過來用。")
            }
        }
    }
}
