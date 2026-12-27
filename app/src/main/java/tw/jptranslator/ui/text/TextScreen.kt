package tw.jptranslator.ui.text

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.Lang
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.BigTextDialog
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.ContextEnd
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SectionHeader
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.theme.forLang

/** 文字頁只用得到翻譯模型。 */
private val TEXT_SLOTS = listOf(ModelSlot.LLM)

/**
 * 「文字」頁：輸入或貼上文字 → 譯文。從其他 App 分享、選取文字過來的也在這裡翻（[incomingText]）。
 */
@Composable
fun TextScreen(vm: TextViewModel, incomingText: String?, onIncomingConsumed: () -> Unit) {
    val current by vm.current.collectAsState()
    val history by vm.history.collectAsState()
    val message by vm.message.collectAsState()
    val messenger = LocalMessenger.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var bigText by remember { mutableStateOf<TextResult?>(null) }

    LaunchedEffect(incomingText) {
        if (!incomingText.isNullOrBlank()) {
            vm.input = incomingText
            vm.translate()
            onIncomingConsumed()
        }
    }
    LaunchedEffect(message) {
        message?.let {
            messenger.show(it)
            vm.consumeMessage()
        }
    }

    FeaturePage(
        "文字",
        context = {
            ContextBar {
                LanguagePair(vm.source, { vm.source = it }, allowAuto = true)
                ContextEnd { EngineChip(slots = TEXT_SLOTS) }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = PagePadding)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SetupCard(slots = TEXT_SLOTS)

            InputCard(
                text = vm.input,
                onText = { vm.input = it },
                lang = vm.source,
                translating = current?.pending == true,
                onTranslate = {
                    focus.clearFocus()
                    vm.translate()
                },
                onStop = vm::stop,
                onClear = vm::clear,
                onPaste = {
                    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                    val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (pasted.isBlank()) messenger.show("剪貼簿裡沒有文字") else vm.input = pasted.take(5000)
                },
            )

            current?.let { r ->
                ResultCard(
                    r,
                    onCopy = {
                        copy(context, r.translation)
                        messenger.show("已複製譯文")
                    },
                    onSpeak = { vm.speak(r.translation, r.to) },
                    onBig = { bigText = r },
                    onShare = { share(context, r.translation) },
                    onRetry = vm::translate,
                )
            }

            if (current == null && history.isEmpty()) {
                EmptyState(
                    Icons.Outlined.Translate,
                    "輸入或貼上要翻譯的文字",
                    Modifier.padding(top = 24.dp),
                    body = "在其他 App 選取文字後，也可以從選單或「分享」傳到這裡。",
                )
            }

            if (history.isNotEmpty()) {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionHeader("最近翻過", Modifier.weight(1f).padding(horizontal = 0.dp))
                    TextButton(onClick = vm::clearHistory) { Text("清除") }
                }
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column {
                        history.forEach { item ->
                            ListItem(
                                headlineContent = {
                                    Text(item.translation, style = MaterialTheme.typography.bodyLarge.forLang(item.to), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                },
                                supportingContent = {
                                    Text(item.source, style = MaterialTheme.typography.bodyMedium.forLang(item.from), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                },
                                modifier = Modifier.clickable { vm.restore(item) },
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            )
                        }
                    }
                }
            }
        }
    }

    bigText?.let { r -> BigTextDialog(r.translation, r.to, r.source, r.from) { bigText = null } }
}

@Composable
private fun InputCard(
    text: String,
    onText: (String) -> Unit,
    lang: Lang?,
    translating: Boolean,
    onTranslate: () -> Unit,
    onStop: () -> Unit,
    onClear: () -> Unit,
    onPaste: () -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
            TextField(
                value = text,
                onValueChange = { onText(it.take(5000)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
                placeholder = { Text("輸入或貼上文字") },
                textStyle = MaterialTheme.typography.bodyLarge.let { if (lang != null) it.forLang(lang) else it },
                trailingIcon = if (text.isNotEmpty()) ({ IconButton(onClick = onClear) { Icon(Icons.Outlined.Close, "清除") } }) else null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                keyboardActions = KeyboardActions.Default,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onPaste) {
                    Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("貼上")
                }
                Spacer(Modifier.weight(1f))
                if (translating) {
                    OutlinedButton(onClick = onStop) { Text("停止") }
                } else {
                    Button(onClick = onTranslate, enabled = text.isNotBlank()) { Text("翻譯") }
                }
            }
        }
    }
}

@Composable
private fun ResultCard(
    r: TextResult,
    onCopy: () -> Unit,
    onSpeak: () -> Unit,
    onBig: () -> Unit,
    onShare: () -> Unit,
    onRetry: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth()) {
            if (r.pending) LinearProgressIndicator(Modifier.fillMaxWidth())
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${r.from.label} → ${r.to.label}", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                    // 是誰翻的（本機的哪個模型，或雲端）：靠右，太長就截掉
                    Text(
                        r.engine,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                when {
                    r.translation.isNotEmpty() -> SelectionContainer {
                        Text(r.translation, style = MaterialTheme.typography.titleMedium.forLang(r.to), color = scheme.onSurface)
                    }
                    r.pending -> Text("翻譯中…", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                }
                r.error?.let {
                    Banner(it, tone = Tone.ERROR, title = "翻譯失敗", actionLabel = "再試一次", onAction = onRetry)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val ready = r.translation.isNotEmpty() && !r.pending
                IconButton(onClick = onCopy, enabled = ready) { Icon(Icons.Outlined.ContentCopy, "複製譯文") }
                IconButton(onClick = onSpeak, enabled = ready) { Icon(Icons.AutoMirrored.Outlined.VolumeUp, "朗讀譯文") }
                IconButton(onClick = onBig, enabled = ready) { Icon(Icons.Outlined.Fullscreen, "放大給對方看") }
                IconButton(onClick = onShare, enabled = ready) { Icon(Icons.Outlined.Share, "分享譯文") }
            }
        }
    }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("譯文", text))
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching { context.startActivity(Intent.createChooser(send, "分享譯文")) }
}
