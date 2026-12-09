package tw.jptranslator.ui.conversation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AutoMode
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Phrase
import tw.jptranslator.core.Phrases
import tw.jptranslator.ui.common.BigTextDialog
import tw.jptranslator.ui.common.EngineStatusBar
import tw.jptranslator.ui.common.LevelMeter
import tw.jptranslator.ui.common.Pill
import tw.jptranslator.ui.theme.forLang

private data class BigText(val text: String, val lang: Lang, val sub: String?, val subLang: Lang?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(vm: ConversationViewModel, incomingText: String?, onIncomingConsumed: () -> Unit) {
    val context = LocalContext.current
    val messages by vm.messages.collectAsState()
    val listen by vm.listen.collectAsState()
    val toast by vm.toast.collectAsState()
    var big by remember { mutableStateOf<BigText?>(null) }
    var showPhrases by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    var pendingMode by remember { mutableStateOf<ListenMode?>(null) }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val mode = pendingMode
        pendingMode = null
        if (granted && mode != null) vm.toggleListening(mode)
        else if (!granted) Toast.makeText(context, "需要麥克風權限才能語音翻譯", Toast.LENGTH_LONG).show()
    }
    fun listen(mode: ListenMode) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            vm.toggleListening(mode)
        } else {
            pendingMode = mode
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(toast) {
        toast?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.consumeToast()
        }
    }
    LaunchedEffect(incomingText) {
        if (!incomingText.isNullOrBlank()) {
            vm.submitTyped(incomingText, null)
            onIncomingConsumed()
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, messages.lastOrNull()?.translation) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 狀態列可以用到右邊按鈕以外的全部寬度（載入中的說明比較長）
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { EngineStatusBar() }
            IconButton(onClick = { showPhrases = true }) { Icon(Icons.AutoMirrored.Outlined.TextSnippet, "常用句") }
            IconButton(onClick = { vm.clear() }, enabled = messages.isNotEmpty()) { Icon(Icons.Outlined.DeleteSweep, "清除對話") }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (messages.isEmpty()) {
                item { EmptyHint() }
            }
            items(messages, key = { it.id }) { m ->
                MessageBubble(
                    m,
                    onSpeak = { vm.speak(m.translation, m.to) },
                    onBig = { big = BigText(m.translation, m.to, m.source, m.from) },
                    onCopy = {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("翻譯", m.translation))
                    },
                    onRetry = { vm.retry(m) },
                )
            }
        }

        // 收音狀態
        if (listen.mode != ListenMode.NONE) {
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(
                        listen.status ?: "",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    if (listen.partial.isNotBlank()) {
                        Text(
                            listen.partial,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LevelMeter(listen.level, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondary)
                }
            }
        }

        // 打字輸入
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                placeholder = { Text("輸入中文或日文") },
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    vm.submitTyped(input, null); input = ""
                }),
            )
            IconButton(onClick = { vm.submitTyped(input, null); input = "" }, enabled = input.isNotBlank()) {
                Icon(Icons.AutoMirrored.Outlined.Send, "翻譯")
            }
        }

        // 收音按鈕
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TalkButton(
                label = "說中文",
                sub = "翻成日文",
                active = listen.mode == ListenMode.ZH,
                lang = Lang.ZH,
                modifier = Modifier.weight(1f),
                onClick = { listen(ListenMode.ZH) },
            )
            FilledTonalIconToggleButton(
                checked = listen.mode == ListenMode.AUTO,
                onCheckedChange = { listen(ListenMode.AUTO) },
                modifier = Modifier.size(56.dp),
            ) {
                Icon(Icons.Outlined.AutoMode, "自動對話")
            }
            TalkButton(
                label = "日本語で話す",
                sub = "中国語に翻訳",
                active = listen.mode == ListenMode.JA,
                lang = Lang.JA,
                modifier = Modifier.weight(1f),
                onClick = { listen(ListenMode.JA) },
            )
        }
    }

    big?.let { b -> BigTextDialog(b.text, b.lang, b.sub, b.subLang) { big = null } }

    if (showPhrases) {
        ModalBottomSheet(onDismissRequest = { showPhrases = false }) {
            PhraseSheet(
                onPick = { p ->
                    showPhrases = false
                    vm.speak(p.ja, Lang.JA)
                    big = BigText(p.ja, Lang.JA, "${p.zh}\n${p.romaji}", Lang.ZH)
                },
            )
        }
    }
}

@Composable
private fun EmptyHint() {
    Column(Modifier.fillMaxWidth().padding(top = 40.dp, start = 16.dp, end = 16.dp)) {
        Text("面對面翻譯", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "• 按「說中文」說完一句話，會自動翻成日文並念出來\n" +
                "• 請對方按「日本語で話す」說日文，會翻成中文\n" +
                "• 中間的按鈕是自動對話：雙方輪流說，自動判斷語言\n" +
                "• 按譯文旁的 ⛶ 可以放大、翻轉給對方看\n" +
                "• 右上角有常用句，不用網路也能用",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TalkButton(label: String, sub: String, active: Boolean, lang: Lang, modifier: Modifier, onClick: () -> Unit) {
    val colors = if (lang == Lang.ZH) {
        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
    } else {
        ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
    }
    Button(
        onClick = onClick,
        modifier = modifier.height(64.dp),
        colors = colors,
        shape = RoundedCornerShape(18.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) {
        Icon(if (active) Icons.Outlined.Stop else Icons.Outlined.Mic, null)
        Column(Modifier.padding(start = 6.dp)) {
            Text(
                if (active) "說完了" else label,
                style = MaterialTheme.typography.titleMedium.forLang(lang),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
            Text(sub, style = MaterialTheme.typography.labelSmall.forLang(lang), maxLines = 1)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    m: Message,
    onSpeak: () -> Unit,
    onBig: () -> Unit,
    onCopy: () -> Unit,
    onRetry: () -> Unit,
) {
    val mine = m.from == Lang.ZH
    val bg = if (mine) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.primaryContainer
    val fg = if (mine) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onPrimaryContainer
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier
                .widthIn(max = 340.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(bg)
                .combinedClickable(onClick = onBig, onLongClick = onCopy)
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 4.dp),
        ) {
            Text(m.source, style = MaterialTheme.typography.bodyMedium.forLang(m.from), color = fg.copy(alpha = 0.75f))
            Spacer(Modifier.height(4.dp))
            when {
                m.error != null -> Text("⚠ ${m.error}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                m.translation.isEmpty() -> Text("翻譯中…", style = MaterialTheme.typography.titleMedium, color = fg.copy(alpha = 0.6f))
                else -> Text(
                    m.translation,
                    style = MaterialTheme.typography.titleLarge.forLang(m.to),
                    color = fg,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (m.pending) "" else m.engine,
                    style = MaterialTheme.typography.labelSmall,
                    color = fg.copy(alpha = 0.55f),
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (m.error != null) {
                    IconButton(onClick = onRetry) { Icon(Icons.Outlined.Refresh, "重試", tint = fg) }
                } else if (!m.pending) {
                    IconButton(onClick = onSpeak) { Icon(Icons.AutoMirrored.Outlined.VolumeUp, "朗讀", tint = fg) }
                    IconButton(onClick = onCopy) { Icon(Icons.Outlined.ContentCopy, "複製", tint = fg) }
                    IconButton(onClick = onBig) { Icon(Icons.Outlined.Fullscreen, "放大", tint = fg) }
                }
            }
        }
    }
}

@Composable
private fun PhraseSheet(onPick: (Phrase) -> Unit) {
    var category by rememberSaveable { mutableStateOf(Phrases.categories.first().name) }
    val items = Phrases.categories.first { it.name == category }.items
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Text(
            "常用句（離線可用，點一下放大並朗讀）",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(Phrases.categories) { c -> Pill(c.name, c.name == category, { category = c.name }) }
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            items(items) { p ->
                TextButton(onClick = { onPick(p) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(0.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)) {
                        Text(p.zh, style = MaterialTheme.typography.bodyMedium.forLang(Lang.ZH), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(p.ja, style = MaterialTheme.typography.titleMedium.forLang(Lang.JA), color = MaterialTheme.colorScheme.onSurface)
                        Text(p.romaji, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
    }
}
