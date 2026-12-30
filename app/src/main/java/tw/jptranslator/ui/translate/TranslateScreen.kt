package tw.jptranslator.ui.translate

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.core.TextDirection
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.ui.components.BigTextDialog
import tw.jptranslator.ui.components.ContextBar
import tw.jptranslator.ui.components.ContextEnd
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.findActivity
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.components.rememberResumeTick
import tw.jptranslator.ui.engine.EngineChip
import tw.jptranslator.ui.engine.SetupCard
import tw.jptranslator.ui.nav.LocalAppNav

/** 打字和貼上只用得到翻譯模型（缺語音辨識模型只影響麥克風列，另外處理）。 */
private val TRANSLATE_SLOTS = listOf(ModelSlot.LLM)

/**
 * 翻譯頁畫面上的全部狀態。截圖測試直接給一份就能畫（[TranslateContent]）。
 *
 * [cards]：正式卡片，舊的在前。[draft]：輸入框的草稿卡。[listening]：正在收音的狀態。
 * [hearable]：哪些語言現在有語音辨識可以用；[hearAuto]：能不能自己分辨兩種語言（自動判斷時的連續對話要它）。
 * [keyboardOpen]：鍵盤開著——麥克風列先收起來，把位置留給卡片。
 */
internal data class TranslateUi(
    val cards: List<TranslateCard> = emptyList(),
    val draft: Draft? = null,
    val listening: Listening? = null,
    val input: TextFieldValue = TextFieldValue(),
    val direction: TextDirection = TextDirection.AUTO,
    val autoSpeak: Boolean = true,
    val hearable: Set<Lang> = Lang.entries.toSet(),
    val hearAuto: Boolean = true,
    val keyboardOpen: Boolean = false,
)

/** 翻譯頁上可以做的事（都有預設值，只畫樣子時不用接）。 */
internal class TranslateActions(
    val onInput: (TextFieldValue) -> Unit = {},
    val onPaste: () -> Unit = {},
    val onSend: () -> Unit = {},
    val onDirection: (TextDirection) -> Unit = {},
    /** 按了麥克風：說哪一種語言（null 是自己判斷）、是不是連續對話。 */
    val onMic: (lang: Lang?, continuous: Boolean) -> Unit = { _, _ -> },
    val onFinishListening: () -> Unit = {},
    val onCancelListening: () -> Unit = {},
    val onPhrases: () -> Unit = {},
    val onAutoSpeak: (Boolean) -> Unit = {},
    val onClear: () -> Unit = {},
    val card: CardActions = CardActions(),
)

/** 按了麥克風、但要先處理別的事（說明、權限、下載）時，記著本來要怎麼聽。 */
private data class ListenRequest(val lang: Lang?, val continuous: Boolean)

private val ListenRequestSaver = Saver<ListenRequest?, String>(
    save = { r -> r?.let { "${it.lang?.name.orEmpty()}|${it.continuous}" } },
    restore = { s -> ListenRequest(Lang.entries.firstOrNull { it.name == s.substringBefore('|') }, s.substringAfter('|') == "true") },
)

/**
 * 「翻譯」分頁：打字、貼上、用說的，都進同一串卡片（設計規格 S2）。
 * [incomingText]：其他 App 分享或選取送進來的文字，直接變成正式卡片並翻譯；處理完叫 [onIncomingConsumed]。
 *
 * 打字和貼上不需要任何權限。按麥克風時才依序處理：缺語音辨識模型 → 第一次的 Beta 說明 → 麥克風權限，
 * 都用下方滑出的面板，不會把整頁換掉。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslateScreen(incomingText: String?, onIncomingConsumed: () -> Unit) {
    // Activity 層級：切到別的分頁再回來，卡片和輸入框裡的字都還在
    val vm: TranslateViewModel = viewModel()
    val g = App.graph
    val context = LocalContext.current
    val nav = LocalAppNav.current
    val messenger = LocalMessenger.current
    val focus = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val cards by vm.cards.collectAsState()
    val draft by vm.draft.collectAsState()
    val listening by vm.listening.collectAsState()
    val message by vm.message.collectAsState()

    var big by remember { mutableStateOf<TranslateCard?>(null) }
    var sheet by rememberSaveable { mutableStateOf<SpeechSheet?>(null) }
    var wanted by rememberSaveable(stateSaver = ListenRequestSaver) { mutableStateOf<ListenRequest?>(null) }
    var askedAt by remember { mutableLongStateOf(0L) }

    // 讀 states、settings 只是為了在模型下載好、換了模型或雲端設定時重新算
    val hearable = remember(states, settings) { Lang.entries.filter { vm.speechReady(it) }.toSet() }
    val hearAuto = remember(states, settings) { vm.speechReady(null) }

    fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun begin(r: ListenRequest) {
        sheet = null
        wanted = null
        // 用說的時候鍵盤收起來，位置留給卡片和收音列
        focus.clearFocus()
        vm.startListening(r.lang, r.continuous)
    }

    // 麥克風權限：按麥克風時才要。被拒絕就把面板換成說明（可以再試、或去系統設定開）
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val r = wanted
        when {
            granted -> if (r != null) begin(r) else sheet = null
            // 馬上就回來＝系統已經不再詢問了，只能到系統設定裡開
            sheet == SpeechSheet.PERMISSION && SystemClock.elapsedRealtime() - askedAt < 500 -> openAppSettings(context)
            else -> sheet = SpeechSheet.PERMISSION
        }
    }

    fun askMic() {
        askedAt = SystemClock.elapsedRealtime()
        micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun talk(lang: Lang?, continuous: Boolean) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val r = ListenRequest(lang, continuous)
        when {
            !vm.speechReady(lang) -> {
                wanted = r
                sheet = SpeechSheet.MODEL
            }
            !settings.speechBetaSeen -> {
                wanted = r
                sheet = SpeechSheet.INTRO
            }
            !hasMic() -> {
                wanted = r
                sheet = SpeechSheet.PERMISSION
            }
            else -> begin(r)
        }
    }

    // 離開這一頁（換分頁、開別的頁、App 退到背景）就停止收音：看不到收音列時不能還在聽。只是旋轉螢幕的話繼續
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(vm, lifecycle) {
        fun leave() {
            if (context.findActivity()?.isChangingConfigurations != true) vm.leave()
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) leave() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            leave()
        }
    }

    // 從系統設定開了權限再回來：面板收掉，直接開始聽
    val tick = rememberResumeTick()
    LaunchedEffect(tick) {
        if (sheet == SpeechSheet.PERMISSION && hasMic()) wanted?.let(::begin) ?: run { sheet = null }
    }
    // 語音辨識模型在面板裡下載好了：面板收掉
    LaunchedEffect(hearable, hearAuto) {
        val r = wanted
        if (sheet == SpeechSheet.MODEL && r != null && vm.speechReady(r.lang)) {
            sheet = null
            wanted = null
            messenger.show("語音辨識模型準備好了，可以用說的了")
        }
    }
    LaunchedEffect(incomingText) {
        if (!incomingText.isNullOrBlank()) {
            vm.submitIncoming(incomingText)
            onIncomingConsumed()
        }
    }
    LaunchedEffect(message) {
        message?.let {
            messenger.show(it)
            vm.consumeMessage()
        }
    }

    val actions = remember(vm) {
        TranslateActions(
            onInput = vm::onInput,
            onPaste = {
                val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (pasted.isBlank()) messenger.show("剪貼簿裡沒有文字") else vm.paste(pasted)
            },
            onSend = vm::send,
            onDirection = vm::setDirection,
            onMic = ::talk,
            onFinishListening = vm::finishListening,
            onCancelListening = vm::cancelListening,
            onPhrases = { nav.openPhrases() },
            onAutoSpeak = { on ->
                vm.setAutoSpeak(on)
                messenger.show(if (on) "${MY_LANG.label}翻成${MY_LANG.other.label}後會自動念出來" else "已關閉自動朗讀")
            },
            onClear = {
                // 不跳確認視窗：清掉之後幾秒內可以復原
                val removed = vm.clear()
                if (removed.isNotEmpty()) messenger.show("已清除 ${removed.size} 張卡片", "復原") { vm.restore(removed) }
            },
            card = CardActions(
                onSpeak = { vm.speak(it.translation, it.to) },
                onCopy = {
                    copy(context, it.translation)
                    messenger.show("已複製譯文")
                },
                onBig = { big = it },
                onRetry = { vm.retranslate(it.id) },
                onSwap = { vm.retranslate(it.id, swap = true) },
                onEdit = vm::edit,
                onShare = { share(context, it.translation) },
                onStop = { vm.stop(it.id) },
                onDelete = { card -> vm.delete(card.id)?.let { removed -> messenger.show("已刪除這一張", "復原") { vm.restore(listOf(removed)) } } },
            ),
        )
    }

    TranslateContent(
        TranslateUi(
            cards = cards,
            draft = draft,
            listening = listening,
            input = vm.input,
            direction = settings.textDirection,
            autoSpeak = settings.autoSpeak,
            hearable = hearable,
            hearAuto = hearAuto,
            keyboardOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0,
        ),
        actions = actions,
    )

    big?.let { c -> BigTextDialog(c.translation, c.to, c.source, c.from) { big = null } }

    sheet?.let { which ->
        ModalBottomSheet(
            onDismissRequest = {
                sheet = null
                wanted = null
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            val later = {
                sheet = null
                wanted = null
            }
            when (which) {
                SpeechSheet.INTRO -> SpeechIntroContent(
                    micGranted = hasMic(),
                    cloudSpeech = settings.cloudAsrUsable,
                    onLater = later,
                    onStart = {
                        g.settings.update { it.copy(speechBetaSeen = true) }
                        if (hasMic()) wanted?.let(::begin) ?: later() else askMic()
                    },
                )
                SpeechSheet.PERMISSION -> MicPermissionContent(cloudSpeech = settings.cloudAsrUsable, onGrant = ::askMic, onLater = later)
                SpeechSheet.MODEL -> SpeechModelContent(
                    onDownloads = {
                        later()
                        nav.openDownloads()
                    },
                    onClose = later,
                )
            }
        }
    }
}

/**
 * 翻譯頁的樣子（不碰 ViewModel）：標題列（常用句、自動朗讀、清除全部）＋方向晶片＋卡片串＋貼底的輸入區和麥克風列。
 * 鍵盤開著時整頁（含輸入區）讓到鍵盤上面。
 */
@Composable
internal fun TranslateContent(state: TranslateUi, modifier: Modifier = Modifier, actions: TranslateActions = TranslateActions()) {
    val pro = isProMode()
    FeaturePage(
        "翻譯",
        modifier = modifier.imePadding(),
        actions = {
            IconButton(onClick = actions.onPhrases) { Icon(Icons.AutoMirrored.Outlined.MenuBook, "常用句") }
            // 我說的話翻好後要不要自動念給對方聽
            IconToggleButton(checked = state.autoSpeak, onCheckedChange = actions.onAutoSpeak) {
                if (state.autoSpeak) Icon(Icons.AutoMirrored.Outlined.VolumeUp, "自動朗讀：開著")
                else Icon(Icons.AutoMirrored.Outlined.VolumeOff, "自動朗讀：關著")
            }
            IconButton(onClick = actions.onClear, enabled = state.cards.isNotEmpty()) { Icon(Icons.Outlined.DeleteSweep, "清除全部") }
        },
        context = {
            ContextBar {
                DirectionChip(state.direction, actions.onDirection)
                // 自動判斷時旁邊寫是哪兩種語言；專業模式這個位置讓給引擎晶片
                if (state.direction == TextDirection.AUTO && !pro) {
                    Text(
                        Lang.entries.joinToString(" ⇄ ") { it.label },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                ContextEnd { EngineChip() }
            }
        },
        bottomBar = { BottomArea(state, actions) },
    ) { padding ->
        CardList(state, actions.card, Modifier.fillMaxSize().padding(padding))
    }
}

/** 卡片串：最新的在最下面（貼著輸入區），再下面是草稿卡。空白時是一句用法。 */
@Composable
private fun CardList(state: TranslateUi, actions: CardActions, modifier: Modifier) {
    // 收音時聽到的字：和打字的草稿一樣進草稿卡
    val heard = state.listening?.takeIf { it.partial.isNotBlank() }
    if (state.cards.isEmpty() && state.draft == null && heard == null) {
        Box(modifier.verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            val fixed = state.direction.fixedSource
            EmptyState(
                Icons.Outlined.Translate,
                "打字、貼上，或用說的",
                body = (if (fixed == null) "不用選語言，會自己判斷是日文還是中文。" else "現在固定把${fixed.label}翻成${fixed.other.label}。") +
                    "\n在其他 App 選取或分享的文字也會送到這裡。",
            )
        }
        return
    }
    // 由下往上排：最新的一張固定貼在底部，鍵盤彈出來、譯文變長時都還看得到
    val listState = rememberLazyListState()
    val last = state.cards.lastOrNull()
    LaunchedEffect(state.cards.size, last?.translation, last?.error, state.draft, heard?.partial, state.keyboardOpen) {
        listState.animateScrollToItem(0)
    }
    LazyColumn(
        modifier,
        state = listState,
        reverseLayout = true,
        contentPadding = PaddingValues(horizontal = PagePadding, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
    ) {
        if (heard != null) {
            item(key = "heard") {
                DraftBubble(
                    heard.partial,
                    heard.lang ?: detectSource(heard.partial),
                    note = if (heard.recognizing) "辨識中…" else "聆聽中・說完自動翻譯",
                )
            }
        }
        state.draft?.let { d ->
            item(key = "draft") { DraftBubble(d.text, d.from, draftNote(d), translation = d.translation, stale = d.stale) }
        }
        items(state.cards.asReversed(), key = { it.id }) { card ->
            CardBubble(card, actions = actions, direction = state.direction)
        }
    }
}

/**
 * 貼底的操作區。平常：（缺翻譯模型時的準備卡）＋輸入區＋麥克風列；鍵盤開著時麥克風列收起來；
 * 收音中整塊換成收音列（只剩「取消」和「完成」）。
 */
@Composable
private fun BottomArea(state: TranslateUi, actions: TranslateActions) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier.padding(horizontal = PagePadding, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val listening = state.listening
            if (listening != null) {
                ListeningBar(listening, onCancel = actions.onCancelListening, onFinish = actions.onFinishListening)
            } else {
                // 缺翻譯模型：輸入區上方說明缺什麼、多大，可以當場下載（沒有要處理的事時它什麼都不畫）
                SetupCard(slots = TRANSLATE_SLOTS)
                InputArea(
                    state.input,
                    actions.onInput,
                    lang = state.direction.sourceFor(state.input.text),
                    onPaste = actions.onPaste,
                    onSend = actions.onSend,
                )
                if (!state.keyboardOpen) {
                    val fixed = state.direction.fixedSource
                    MicRow(
                        langs = state.direction.micLangs(),
                        hearable = state.hearable,
                        // 自動判斷時的連續對話要能自己分辨兩種語言；固定方向時只聽那一種
                        continuousReady = if (fixed == null) state.hearAuto else fixed in state.hearable,
                        onMic = { lang -> actions.onMic(lang, false) },
                        onContinuous = { actions.onMic(fixed, true) },
                    )
                }
            }
        }
    }
}

/** 打開系統設定裡這個 App 的頁面（權限被拒絕到不再詢問時，只能從那裡開）。 */
private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("譯文", text))
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching { context.startActivity(Intent.createChooser(send, "分享譯文")) }
}
