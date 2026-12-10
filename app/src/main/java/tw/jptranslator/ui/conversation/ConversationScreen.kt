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
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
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
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import tw.jptranslator.App
import tw.jptranslator.ui.common.BigTextDialog
import tw.jptranslator.ui.common.LevelMeter
import tw.jptranslator.ui.common.Pill
import tw.jptranslator.ui.common.ScreenHeader
import tw.jptranslator.ui.common.StateKind
import tw.jptranslator.ui.common.StatePill
import tw.jptranslator.ui.theme.forLang
import tw.jptranslator.ui.theme.langColor
import tw.jptranslator.ui.theme.stateColors

private data class BigText(val text: String, val lang: Lang, val sub: String?, val subLang: Lang?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(vm: ConversationViewModel, incomingText: String?, onIncomingConsumed: () -> Unit) {
    val context = LocalContext.current
    val g = App.graph
    val settings by g.settings.state.collectAsState()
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
        // 最後一項是「清除對話」，捲到最底才看得到最新的那一句
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader("對話") {
            // 說中文後要不要自動把日文念出來：常用，放在最上面一眼看得到
            FilledTonalIconToggleButton(
                checked = settings.autoSpeak,
                onCheckedChange = { v ->
                    g.settings.update { it.copy(autoSpeak = v) }
                    if (!v) g.speaker.stop()
                    Toast.makeText(context, if (v) "說中文後會自動念出日文" else "已關閉自動朗讀", Toast.LENGTH_SHORT).show()
                },
            ) {
                Icon(
                    if (settings.autoSpeak) Icons.AutoMirrored.Outlined.VolumeUp else Icons.AutoMirrored.Outlined.VolumeOff,
                    if (settings.autoSpeak) "自動朗讀：開" else "自動朗讀：關",
                )
            }
            FilledTonalIconButton(onClick = { showPhrases = true }) { Icon(Icons.AutoMirrored.Outlined.TextSnippet, "常用句") }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (messages.isEmpty()) {
                item { EmptyHint(settings.autoSpeak) }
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
            if (messages.isNotEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = { vm.clear() }) {
                            Icon(Icons.Outlined.DeleteSweep, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("清除對話")
                        }
                    }
                }
            }
        }

        // 收音狀態：朱色＝正在聽，琥珀色＝辨識中
        if (listen.mode != ListenMode.NONE) {
            val recognizing = listen.status?.startsWith("辨識中") == true
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                StatePill(if (recognizing) StateKind.BUSY else StateKind.LIVE, listen.status ?: "聆聽中…")
                if (listen.partial.isNotBlank()) {
                    Text(
                        listen.partial,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                LevelMeter(listen.level, Modifier.fillMaxWidth(), color = stateColors.live)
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
                shape = RoundedCornerShape(26.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    vm.submitTyped(input, null); input = ""
                }),
            )
            Spacer(Modifier.width(6.dp))
            FilledIconButton(onClick = { vm.submitTyped(input, null); input = "" }, enabled = input.isNotBlank()) {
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
                sub = if (listen.mode == ListenMode.ZH) "按一下送出翻譯" else "翻成日文",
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
                label = "日本語",
                sub = if (listen.mode == ListenMode.JA) "タップで翻訳" else "タップして話す",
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
private fun EmptyHint(autoSpeak: Boolean) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp, start = 4.dp, end = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("面對面翻譯", style = MaterialTheme.typography.headlineSmall)
        HintRow(Lang.ZH, "說中文", "按一下開始說，說完自動翻成日文" + if (autoSpeak) "並念給對方聽。" else "。（自動朗讀已關閉）")
        HintRow(Lang.JA, "日本語", "請對方按這顆說日文，翻成中文給你看。")
        HintRow(null, "自動對話", "中間的按鈕：雙方輪流說，自動判斷語言。")
        Text(
            "點對話泡泡可以放大、翻轉給對方看；右上角有離線常用句和自動朗讀的開關。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 說明裡的一行：前面的色塊和下面對應按鈕的顏色一樣。 */
@Composable
private fun HintRow(lang: Lang?, title: String, body: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (lang == null) MaterialTheme.colorScheme.surfaceContainerHighest else langColor(lang)),
            contentAlignment = Alignment.Center,
        ) {
            if (lang == null) {
                Icon(Icons.Outlined.AutoMode, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(
                    lang.short,
                    color = if (lang == Lang.JA) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall.forLang(lang ?: Lang.ZH))
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TalkButton(label: String, sub: String, active: Boolean, lang: Lang, modifier: Modifier, onClick: () -> Unit) {
    val color = langColor(lang)
    Button(
        onClick = onClick,
        modifier = modifier.height(64.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = if (lang == Lang.JA) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary,
        ),
        shape = RoundedCornerShape(20.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) {
        Icon(if (active) Icons.Outlined.Stop else Icons.Outlined.Mic, null)
        Column(Modifier.padding(start = 6.dp)) {
            Text(
                if (active) (if (lang == Lang.JA) "完了" else "說完了") else label,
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
    val bg = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer
    val fg = if (mine) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer
    // 泡泡靠自己那一側的下角是尖的，看得出是誰說的
    val shape = if (mine) RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp) else RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)
    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Column(
            Modifier
                .widthIn(max = 320.dp)
                .clip(shape)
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
