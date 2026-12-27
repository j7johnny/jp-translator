package tw.jptranslator.ui.conversation

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AutoMode
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardHide
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Phrase
import tw.jptranslator.core.Phrases
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.BigTextDialog
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.ContextEnd
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LanguagePair
import tw.jptranslator.ui.components.LevelMeter
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PulsingDot
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.components.Tone
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.theme.forLang

private data class BigText(val text: String, val lang: Lang, val sub: String?, val subLang: Lang?)

/**
 * 「我」這一方說的語言（拿手機的人）：泡泡靠右、說話按鈕用主色；
 * 說完翻好會自動念給對方聽的也是這一方（見 [ConversationViewModel.submit]）。
 */
private val MY_LANG = Lang.ZH

/** 常用句的資料是「中文＋外語＋拼音」，外語目前是這個語言（見 [Phrases]）。 */
private val PHRASE_LANG = Lang.JA

/**
 * 每個語言一顆說話按鈕，對到 ViewModel 裡同名的收音模式；還沒有對應模式的語言不會出按鈕。
 * 順序照 [Lang] 的清單，「我」這一方在右邊，和泡泡同一側。
 */
private val TALK_MODES: List<Pair<Lang, ListenMode>> = Lang.entries
    .mapNotNull { lang -> ListenMode.entries.firstOrNull { it.name == lang.name }?.let { lang to it } }
    .sortedBy { it.first == MY_LANG }

/** 說話按鈕上的字用那個語言寫：按的人（對方）要看得懂。加語言時在這裡補一行。 */
private fun talkLabel(lang: Lang): String = when (lang) {
    Lang.ZH -> "說中文"
    Lang.JA -> "日本語で話す"
}

/** 收音中再按一次＝說完了，馬上送去辨識。 */
private fun doneLabel(lang: Lang): String = when (lang) {
    Lang.ZH -> "說完了"
    Lang.JA -> "完了"
}

/**
 * 「對話」頁：面對面輪流說，每一句翻成對方的語言。也可以打字、或拿內建的常用句給對方看。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationScreen(vm: ConversationViewModel) {
    val context = LocalContext.current
    val g = App.graph
    val messenger = LocalMessenger.current
    val settings by g.settings.state.collectAsState()
    val messages by vm.messages.collectAsState()
    val listen by vm.listen.collectAsState()
    val toast by vm.toast.collectAsState()
    var big by remember { mutableStateOf<BigText?>(null) }
    var showPhrases by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    // 打字的語言：null＝自動偵測
    var typedLang by rememberSaveable { mutableStateOf<Lang?>(null) }
    var pendingMode by rememberSaveable { mutableStateOf<ListenMode?>(null) }
    var micDenied by rememberSaveable { mutableStateOf(false) }

    // 麥克風權限：按說話按鈕時才要。被拒絕就在頁面上留一條說明（可以再試、或去系統設定開）
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micDenied = !granted
        if (granted) {
            pendingMode?.let(vm::toggleListening)
            pendingMode = null
        }
    }
    fun talk(mode: ListenMode) {
        if (hasMicPermission(context)) {
            micDenied = false
            vm.toggleListening(mode)
        } else {
            pendingMode = mode
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    // 從系統設定開了權限再回來：說明可以收掉了
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (micDenied && hasMicPermission(context)) micDenied = false
    }

    LaunchedEffect(toast) {
        toast?.let {
            messenger.show(it)
            vm.consumeToast()
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, messages.lastOrNull()?.translation) {
        // 新的一句、或最後一句的譯文變長了：捲到最底
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    fun send() {
        if (input.isBlank()) return
        vm.submitTyped(input, typedLang)
        input = ""
        typing = false
    }
    // 輸入框開著時，返回鍵先把它收起來
    BackHandler(enabled = typing) { typing = false }

    FeaturePage(
        "對話",
        // 打字時整頁（含貼底的操作區）要讓到鍵盤上面
        modifier = Modifier.imePadding(),
        actions = {
            // 「清除」放在左邊：它出現、消失時「常用句」的位置才不會跑掉
            if (messages.isNotEmpty()) {
                IconButton(onClick = { confirmClear = true }) { Icon(Icons.Outlined.DeleteSweep, "清除對話") }
            }
            IconButton(onClick = { showPhrases = true }) { Icon(Icons.AutoMirrored.Outlined.MenuBook, "常用句") }
        },
        context = {
            ContextBar {
                // 我說完後要不要自動念給對方聽：常用，放在最上面一眼看得到
                FilterChip(
                    selected = settings.autoSpeak,
                    onClick = {
                        val on = !settings.autoSpeak
                        g.settings.update { it.copy(autoSpeak = on) }
                        if (!on) g.speaker.stop()
                        messenger.show(if (on) "說${MY_LANG.label}後會自動念出${MY_LANG.other.label}" else "已關閉自動朗讀")
                    },
                    label = { Text("自動朗讀") },
                    leadingIcon = {
                        Icon(
                            if (settings.autoSpeak) Icons.AutoMirrored.Outlined.VolumeUp else Icons.AutoMirrored.Outlined.VolumeOff,
                            null,
                            Modifier.size(FilterChipDefaults.IconSize),
                        )
                    },
                )
                ContextEnd { EngineChip() }
            }
        },
        bottomBar = {
            TalkBar(
                listen = listen,
                typing = typing,
                input = input,
                onInput = { input = it },
                typedLang = typedLang,
                onTypedLang = { typedLang = it },
                onSend = ::send,
                onListen = ::talk,
                onTyping = { open ->
                    // 改用打字：收音先停掉，鍵盤彈出來後位置留給輸入框
                    if (open && listen.mode != ListenMode.NONE) vm.cancelListening()
                    typing = open
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.padding(horizontal = PagePadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SetupCard()
                if (micDenied) {
                    Banner(
                        "沒有麥克風權限，聽不到說話。打字和常用句照樣可以用。",
                        tone = Tone.WARNING,
                        actionLabel = "再試一次",
                        onAction = { micPermission.launch(Manifest.permission.RECORD_AUDIO) },
                        secondaryLabel = "開啟設定",
                        onSecondary = { openAppSettings(context) },
                        onDismiss = { micDenied = false },
                    )
                }
            }
            if (messages.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    EmptyState(
                        Icons.Outlined.Forum,
                        "開始對話",
                        body = "按一下下面的按鈕再說話，說完會自動翻譯給對方看。",
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = PagePadding, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(messages, key = { it.id }) { m ->
                        MessageBubble(
                            m,
                            onSpeak = { vm.speak(m.translation, m.to) },
                            onBig = { big = BigText(m.translation, m.to, m.source, m.from) },
                            onCopy = {
                                copy(context, m.translation)
                                messenger.show("已複製譯文")
                            },
                            onRetry = { vm.retry(m) },
                        )
                    }
                }
            }
        }
    }

    big?.let { b -> BigTextDialog(b.text, b.lang, b.sub, b.subLang) { big = null } }

    if (showPhrases) {
        ModalBottomSheet(onDismissRequest = { showPhrases = false }) {
            PhraseContent(
                onPick = { p ->
                    showPhrases = false
                    vm.speak(p.ja, PHRASE_LANG)
                    big = BigText(p.ja, PHRASE_LANG, "${p.zh}\n${p.romaji}", PHRASE_LANG.other)
                },
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清除對話？") },
            text = { Text("這次對話的 ${messages.size} 句都會刪掉，不能復原。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    vm.clear()
                }) { Text("清除") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
}

private fun hasMicPermission(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** 打開系統設定裡這個 App 的頁面（權限被拒絕到不再詢問時，只能從那裡開）。 */
private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("譯文", text))
}

/**
 * 貼底的操作區：收音中的狀態，下面是每個語言一顆說話按鈕，再下面是「自動對話」和「打字」。
 * 打字時換成輸入框（說話按鈕先收起來，鍵盤上面才放得下）。
 */
@Composable
private fun TalkBar(
    listen: ListenState,
    typing: Boolean,
    input: String,
    onInput: (String) -> Unit,
    typedLang: Lang?,
    onTypedLang: (Lang?) -> Unit,
    onSend: () -> Unit,
    onListen: (ListenMode) -> Unit,
    onTyping: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), color = scheme.surfaceContainer) {
        Column(
            Modifier.padding(horizontal = PagePadding, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (listen.mode != ListenMode.NONE) ListeningStatus(listen)
            if (typing) {
                TypingPanel(input, onInput, typedLang, onTypedLang, onSend, onClose = { onTyping(false) })
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TALK_MODES.forEach { (lang, mode) ->
                        TalkButton(lang, active = listen.mode == mode, Modifier.weight(1f)) { onListen(mode) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    // 自動對話：雙方輪流說，自動判斷語言；開著時是「停止」的樣子
                    val auto = listen.mode == ListenMode.AUTO
                    FilledTonalButton(
                        onClick = { onListen(ListenMode.AUTO) },
                        modifier = Modifier.weight(1f),
                        colors = if (auto) {
                            ButtonDefaults.filledTonalButtonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer)
                        } else {
                            ButtonDefaults.filledTonalButtonColors()
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                            if (auto) PulsingDot(scheme.error) else Icon(Icons.Outlined.AutoMode, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (auto) "停止自動對話" else "自動對話", maxLines = 1)
                    }
                    FilledTonalButton(
                        onClick = { onTyping(true) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(Icons.Outlined.Keyboard, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("打字", maxLines = 1)
                    }
                }
            }
        }
    }
}

/** 收音中：狀態＋音量，下面是目前聽到的字（還沒聽到時是一句提示）。 */
@Composable
private fun ListeningStatus(listen: ListenState) {
    val scheme = MaterialTheme.colorScheme
    val recognizing = listen.status?.startsWith("辨識中") == true
    val lang = TALK_MODES.firstOrNull { it.second == listen.mode }?.first
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusChip(
                if (recognizing) StatusKind.BUSY else StatusKind.LIVE,
                when {
                    recognizing -> "辨識中"
                    listen.mode == ListenMode.AUTO -> "自動對話中"
                    else -> "聆聽中"
                },
            )
            LevelMeter(listen.level, Modifier.weight(1f))
        }
        when {
            listen.partial.isNotBlank() -> Text(
                listen.partial,
                style = MaterialTheme.typography.titleMedium.let { if (lang != null) it.forLang(lang) else it },
                color = scheme.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            // 還沒開口：提示要說什麼語言（ViewModel 用那個語言寫的）
            !listen.speaking && !recognizing && !listen.status.isNullOrBlank() -> Text(
                listen.status,
                style = MaterialTheme.typography.bodyMedium.let { if (lang != null) it.forLang(lang) else it },
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 說話的大按鈕。「我」這一方是主色，對方是第三色；正在收音的那顆變成「停止」的樣子，再按一次就是說完了。
 */
@Composable
private fun TalkButton(lang: Lang, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val mine = lang == MY_LANG
    val container by animateColorAsState(
        when {
            active -> scheme.errorContainer
            mine -> scheme.primary
            else -> scheme.tertiary
        },
        label = "talk",
    )
    val content = when {
        active -> scheme.onErrorContainer
        mine -> scheme.onPrimary
        else -> scheme.onTertiary
    }
    Button(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        },
        modifier = modifier.height(64.dp).semantics { if (active) stateDescription = "收音中" },
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (active) PulsingDot(scheme.error, Modifier.size(12.dp)) else Icon(Icons.Outlined.Mic, null)
        }
        Spacer(Modifier.width(8.dp))
        Text(
            if (active) doneLabel(lang) else talkLabel(lang),
            Modifier.weight(1f, fill = false),
            // 窄的手機、字體放大時縮一點，不要截掉
            autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 16.sp, stepSize = 1.sp),
            style = MaterialTheme.typography.titleMedium.forLang(lang),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 打字：上面選打的是哪個語言（或自動偵測），下面輸入框＋送出。送出後由外面收起來。 */
@Composable
private fun TypingPanel(
    input: String,
    onInput: (String) -> Unit,
    lang: Lang?,
    onLang: (Lang?) -> Unit,
    onSend: () -> Unit,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    // 一展開就可以打字，不用再點一次輸入框
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        LanguagePair(lang, onLang, allowAuto = true)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onClose) { Icon(Icons.Outlined.KeyboardHide, "收起輸入框") }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = input,
            onValueChange = onInput,
            modifier = Modifier.weight(1f).focusRequester(focus),
            placeholder = { Text("輸入要翻譯的話") },
            textStyle = MaterialTheme.typography.bodyLarge.let { if (lang != null) it.forLang(lang) else it },
            maxLines = 4,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
        )
        FilledIconButton(onClick = onSend, modifier = Modifier.size(48.dp), enabled = input.isNotBlank()) {
            Icon(Icons.AutoMirrored.Outlined.Send, "翻譯")
        }
    }
}

/**
 * 一句話的泡泡：上面是原文（小），下面是譯文（大，這是重點），再下面一排小動作和引擎小字。
 * 「我」這一方靠右，對方靠左。點泡泡放大給對方看，長按複製。
 */
@Composable
private fun MessageBubble(
    m: Message,
    onSpeak: () -> Unit,
    onBig: () -> Unit,
    onCopy: () -> Unit,
    onRetry: () -> Unit,
) {
    val mine = m.from == MY_LANG
    val scheme = MaterialTheme.colorScheme
    val container = if (mine) scheme.primaryContainer else scheme.surfaceContainerHigh
    val main = if (mine) scheme.onPrimaryContainer else scheme.onSurface
    val dim = if (mine) scheme.onPrimaryContainer.copy(alpha = 0.75f) else scheme.onSurfaceVariant
    // 靠說話的人那一側的下角是尖的，看得出是誰說的
    val shape = MaterialTheme.shapes.large.let {
        if (mine) it.copy(bottomEnd = CornerSize(4.dp)) else it.copy(bottomStart = CornerSize(4.dp))
    }
    val ready = !m.pending && m.error == null
    Box(
        // 另一側留一點空，左右才分得出來
        Modifier.fillMaxWidth().padding(start = if (mine) 32.dp else 0.dp, end = if (mine) 0.dp else 32.dp),
        contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Surface(Modifier.widthIn(max = 360.dp), shape = shape, color = container, contentColor = main) {
            Column(
                Modifier
                    .combinedClickable(
                        enabled = ready,
                        onClickLabel = "放大給對方看",
                        onLongClickLabel = "複製譯文",
                        onLongClick = onCopy,
                        onClick = onBig,
                    )
                    .padding(top = 10.dp, bottom = 6.dp),
            ) {
                Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(m.source, style = MaterialTheme.typography.bodyMedium.forLang(m.from), color = dim)
                    // 翻譯中譯文會一段一段出來，所以有字就先顯示
                    if (m.translation.isNotEmpty()) {
                        Text(m.translation, style = MaterialTheme.typography.titleLarge.forLang(m.to), color = main)
                    }
                    m.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.error) }
                }
                when {
                    m.pending -> Row(
                        Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = main, strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("翻譯中…", style = MaterialTheme.typography.labelLarge, color = dim)
                    }
                    m.error != null -> TextButton(onClick = onRetry, Modifier.padding(horizontal = 2.dp)) {
                        Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("重試")
                    }
                    else -> Row(Modifier.padding(horizontal = 2.dp)) {
                        IconButton(onClick = onSpeak) { Icon(Icons.AutoMirrored.Outlined.VolumeUp, "朗讀譯文", Modifier.size(20.dp)) }
                        IconButton(onClick = onBig) { Icon(Icons.Outlined.Fullscreen, "放大給對方看", Modifier.size(20.dp)) }
                        IconButton(onClick = onCopy) { Icon(Icons.Outlined.ContentCopy, "複製譯文", Modifier.size(20.dp)) }
                    }
                }
                // 用哪個引擎辨識、翻譯的，花了多久
                if (!m.pending && m.engine.isNotBlank()) {
                    Text(
                        m.engine,
                        Modifier.padding(start = 14.dp, end = 14.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = dim,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 常用句（放在 bottom sheet 裡）：上面選分類，下面一句一列；點一句就放大並念出來（[onPick]）。
 * 內容是內建的，不用模型、不用網路。
 */
@Composable
internal fun PhraseContent(onPick: (Phrase) -> Unit) {
    var category by rememberSaveable { mutableStateOf(Phrases.categories.first().name) }
    val phrases = Phrases.categories.first { it.name == category }.items
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        Column(Modifier.padding(horizontal = PagePadding), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("常用句", style = MaterialTheme.typography.titleLarge)
            HelpText("點一句會放大並念出來，不用網路也能用。")
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = PagePadding, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(Phrases.categories) { c ->
                FilterChip(selected = c.name == category, onClick = { category = c.name }, label = { Text(c.name) })
            }
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            items(phrases) { p ->
                ListItem(
                    // 找句子的人看中文，所以中文在上；給對方看的外語在下面
                    headlineContent = { Text(p.zh, style = MaterialTheme.typography.bodyLarge.forLang(PHRASE_LANG.other)) },
                    supportingContent = {
                        Column {
                            Text(p.ja, style = MaterialTheme.typography.titleMedium.forLang(PHRASE_LANG), color = scheme.onSurface)
                            Text(p.romaji, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        }
                    },
                    modifier = Modifier.clickable { onPick(p) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }
}
