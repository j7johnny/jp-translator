package tw.jptranslator.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.App
import tw.jptranslator.R
import tw.jptranslator.core.AppLog
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.extended

/**
 * 紀錄檔（專業模式，設計規格 S14）：最近發生的事，一行一件；可以只看某個功能、只看錯誤，複製、匯出、清除。
 * [focusLine]：要捲到的那一行（錯誤卡片的「看紀錄檔」），見 [AppLog.Line.id]。
 *
 * 簡易模式沒有入口；萬一進來了（例如專業模式時開著這一頁、回去把專業模式關掉）只說明要先打開專業模式，不顯示任何紀錄。
 */
@Composable
fun LogScreen(focusLine: Long? = null) {
    val nav = LocalAppNav.current
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)
    val s by App.graph.settings.state.collectAsState()
    if (!s.proMode) {
        LogLockedPage(onBack = nav.back, onOpenSettings = { nav.openSettings() })
        return
    }

    val version by AppLog.version.collectAsState()
    // 有新的一行就重新整理；兩千行轉成畫面用的樣子放在背景做，不卡捲動
    val rows by produceState<List<LogRow>?>(null, version) {
        value = withContext(Dispatchers.Default) { currentRows(AppLog.snapshot()) }
    }
    // 上一次的只有清除時才會變（同一份清單時 remember 不會重新拆）
    val previousLines = remember(version) { AppLog.previousLines() }
    val previous = remember(previousLines) { previousRows(previousLines) }

    LogPage(
        rows = rows,
        previous = previous,
        focusLine = focusLine,
        withText = s.logText,
        onBack = nav.back,
        onCopyAll = {
            // 紀錄很長時剪貼簿可能放不下（系統一次只能傳 1 MB 左右）
            val ok = runCatching { copyToClipboard(context, "紀錄檔", AppLog.dump()) }.isSuccess
            messenger.show(if (ok) "已複製全部紀錄" else "紀錄太長，複製不了。請改用旁邊的「匯出成檔案」")
        },
        onCopyRow = { row ->
            copyToClipboard(context, "紀錄檔", row.format())
            messenger.show("已複製這一行")
        },
        onExport = {
            scope.launch {
                val shared = runCatching { DiagnosticsFiles.write(context, DiagnosticsFiles.fileName("jptranslator-log"), AppLog.dump()) }
                    .map { DiagnosticsFiles.share(context, it, "$appName 紀錄檔") }.getOrDefault(false)
                if (!shared) messenger.show("匯出不了：找不到可以接收檔案的 App")
            }
        },
        onClear = {
            AppLog.clear()
            messenger.show("已清除紀錄檔")
        },
    )
}

/** 簡易模式進到這一頁：一句話說明，不顯示紀錄。 */
@Composable
internal fun LogLockedPage(onBack: () -> Unit, onOpenSettings: () -> Unit) {
    SubPage("紀錄檔", onBack = onBack) {
        EmptyState(
            Icons.Outlined.Lock,
            "紀錄檔要先打開專業模式",
            Modifier.padding(top = 48.dp),
            body = "到「設定」最下面打開專業模式，就能回頭看剛才發生了什麼。",
            actionLabel = "去設定",
            onAction = onOpenSettings,
        )
    }
}

/**
 * 紀錄檔頁的畫面（拿狀態就能畫）。
 * [rows]：這一次開 App 的紀錄，舊的在前；還在準備是 null。[previous]：上一次開 App 留下的最後幾行（另外一段，按一下切過去看）。
 * [withText]：現在紀錄檔會不會記原文和譯文（決定最下面那句提醒怎麼寫）。[onClear]：已經確認過要清除了。
 */
@Composable
internal fun LogPage(
    rows: List<LogRow>?,
    previous: List<LogRow>,
    focusLine: Long?,
    withText: Boolean,
    onBack: () -> Unit,
    onCopyAll: () -> Unit,
    onCopyRow: (LogRow) -> Unit,
    onExport: () -> Unit,
    onClear: () -> Unit,
) {
    var showPrevious by rememberSaveable { mutableStateOf(false) }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var errorsOnly by rememberSaveable { mutableStateOf(false) }
    // 展開了詳細資訊的那幾行；要跳過去的那一行一開始就展開
    var expanded by remember { mutableStateOf(setOfNotNull(focusLine)) }
    var confirming by rememberSaveable { mutableStateOf(false) }

    val viewingPrevious = showPrevious && previous.isNotEmpty()
    val source = if (viewingPrevious) previous else rows.orEmpty()
    val tags = remember(source) { tagsOf(source) }
    // 選著的功能已經不在清單裡（清除了、切到另一段）：當成沒選
    val activeTag = tag?.takeIf { it in tags }
    val shown = remember(source, activeTag, errorsOnly, focusLine) { filterRows(source, activeTag, errorsOnly, keepId = focusLine) }
    val empty = rows != null && shown.isEmpty()

    val listState = rememberLazyListState()
    // 停在最下面時，有新的一行就跟著往下；使用者往上捲去看舊的就不要拉回來
    var follow by remember { mutableStateOf(true) }
    var focusPlaced by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listState) {
        // 每次捲動停下來時看一次是不是在最下面。一開始那一次不算（清單還沒排好，會被當成「不在最下面」）
        snapshotFlow { listState.isScrollInProgress }.drop(1).collect { scrolling -> if (!scrolling) follow = !listState.canScrollForward }
    }
    // 看最後一行是哪一行，不看行數：紀錄滿了之後每多一行就丟掉最舊的一行，行數不會變
    LaunchedEffect(shown.lastOrNull()?.id, viewingPrevious, activeTag, errorsOnly) {
        if (shown.isEmpty()) return@LaunchedEffect
        val focusIndex = if (focusLine != null && !focusPlaced && !viewingPrevious) shown.indexOfFirst { it.id == focusLine } else -1
        if (focusIndex >= 0) {
            focusPlaced = true
            follow = false
            listState.scrollToItem(focusIndex)
        } else if (follow) {
            // 最後一項是清單下面那句說明，捲到它才是真的到底
            listState.scrollToItem(shown.size)
        }
    }

    Scaffold(
        topBar = {
            AppTopBar("紀錄檔", onBack = onBack) {
                // 完全沒有紀錄時三顆都不能按
                val any = !rows.isNullOrEmpty() || previous.isNotEmpty()
                IconButton(onClick = onCopyAll, enabled = any) { Icon(Icons.Outlined.ContentCopy, "複製全部") }
                IconButton(onClick = onExport, enabled = any) { Icon(Icons.Outlined.IosShare, "匯出成檔案") }
                IconButton(onClick = { confirming = true }, enabled = any) { Icon(Icons.Outlined.DeleteOutline, "清除") }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            LogFilters(
                tags = tags,
                tag = activeTag,
                errorsOnly = errorsOnly,
                onTag = {
                    tag = it
                    follow = true
                },
                onErrorsOnly = {
                    errorsOnly = it
                    follow = true
                },
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = PagePadding, end = PagePadding - 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    (if (viewingPrevious) "上一次開 App 的最後 ${source.size} 行" else "這一次 ${source.size} 行") +
                        if (shown.size != source.size) "・符合 ${shown.size} 行" else "",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (previous.isNotEmpty()) {
                    TextButton(onClick = {
                        showPrevious = !viewingPrevious
                        follow = true
                    }) { Text(if (viewingPrevious) "回到這一次" else "看上一次") }
                }
            }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.id }, contentType = { "row" }) { row ->
                    val open = row.id in expanded
                    LogRowItem(
                        row,
                        expanded = open,
                        focused = row.id == focusLine && !viewingPrevious,
                        onToggle = { expanded = if (open) expanded - row.id else expanded + row.id },
                        onCopy = { onCopyRow(row) },
                    )
                }
                item(key = "end", contentType = "end") {
                    Column(Modifier.fillMaxWidth()) {
                        if (empty) {
                            EmptyState(
                                Icons.Outlined.Description,
                                if (source.isEmpty()) "還沒有紀錄" else "沒有符合的紀錄",
                                body = if (source.isEmpty()) "開始和停止、載入模型、每一輪花多久、出了什麼錯，都會記在這裡。" else "換一個功能，或關掉「只看錯誤」。",
                            )
                        }
                        HelpText(
                            if (withText) {
                                "現在紀錄檔會連原文和譯文一起記。複製、匯出之前留意：裡面有你看過、聽過的內容。"
                            } else {
                                "預設不記原文和譯文，只記長度（例如「41 字」）。要連文字一起記，到「診斷與實驗」打開。"
                            },
                            Modifier.padding(horizontal = PagePadding, vertical = 16.dp),
                        )
                    }
                }
            }
        }
    }

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("清除紀錄檔？") },
            text = { Text("這一次和上一次開 App 的紀錄都會刪掉，不能復原。") },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    expanded = emptySet()
                    onClear()
                }) { Text("清除") }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
        )
    }
}

/** 篩選列：只看錯誤，以及只看某個功能（出現過的功能各一顆晶片）。晶片多了可以左右捲。 */
@Composable
private fun LogFilters(
    tags: List<String>,
    tag: String?,
    errorsOnly: Boolean,
    onTag: (String?) -> Unit,
    onErrorsOnly: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PagePadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = errorsOnly,
            onClick = { onErrorsOnly(!errorsOnly) },
            label = { Text("只看錯誤") },
            leadingIcon = { Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(18.dp)) },
        )
        VerticalDivider(Modifier.height(24.dp))
        FilterChip(selected = tag == null, onClick = { onTag(null) }, label = { Text("全部") })
        tags.forEach { t ->
            FilterChip(selected = tag == t, onClick = { onTag(t) }, label = { Text(t) })
        }
    }
}

/**
 * 一行紀錄：時間、功能、發生什麼。警告和錯誤除了顏色，前面還有圖示（不只靠顏色分）。
 * 有詳細資訊的（錯誤的完整原因）整列可以點，展開後可以選取、複製。
 */
@Composable
private fun LogRowItem(row: LogRow, expanded: Boolean, focused: Boolean, onToggle: () -> Unit, onCopy: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val color = when (row.level) {
        AppLog.Level.INFO -> scheme.onSurface
        AppLog.Level.WARN -> MaterialTheme.extended.warning
        AppLog.Level.ERROR -> scheme.error
    }
    val hasDetail = row.detail != null
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (focused) Modifier.background(scheme.secondaryContainer) else Modifier)
            .then(if (hasDetail) Modifier.clickable(onClickLabel = if (expanded) "收起詳細資訊" else "展開詳細資訊", onClick = onToggle).heightIn(min = 48.dp) else Modifier)
            .padding(horizontal = PagePadding, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (row.time.isNotEmpty()) {
            Text(
                row.time,
                Modifier.padding(top = 1.dp),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = scheme.onSurfaceVariant,
            )
        }
        when (row.level) {
            AppLog.Level.INFO -> {}
            AppLog.Level.WARN -> Icon(Icons.Outlined.WarningAmber, "警告", Modifier.size(16.dp), tint = color)
            AppLog.Level.ERROR -> Icon(Icons.Outlined.ErrorOutline, "錯誤", Modifier.size(16.dp), tint = color)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                buildAnnotatedString {
                    if (row.tag.isNotEmpty()) {
                        withStyle(SpanStyle(color = if (row.level == AppLog.Level.INFO) scheme.primary else color, fontWeight = FontWeight.Medium)) { append(row.tag) }
                        append("　")
                    }
                    append(row.text)
                },
                style = MaterialTheme.typography.bodySmall,
                color = color,
            )
            if (hasDetail && expanded) {
                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small, color = scheme.surfaceContainerHigh) {
                    SelectionContainer {
                        Text(
                            row.detail.orEmpty(),
                            Modifier.padding(8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    CopyButton("複製這一行", onCopy)
                }
            }
        }
        if (hasDetail) {
            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(20.dp), tint = scheme.onSurfaceVariant)
        }
    }
}
