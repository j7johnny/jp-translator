package tw.jptranslator.ui.subtitles

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tw.jptranslator.core.Lang
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.service.VideoSubtitleService
import tw.jptranslator.ui.components.AppTopBar
import tw.jptranslator.ui.components.ChipChoice
import tw.jptranslator.ui.components.EmptyState
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.StatusChip
import tw.jptranslator.ui.components.StatusKind
import tw.jptranslator.ui.theme.extended
import tw.jptranslator.ui.theme.forLang

/**
 * 對照所有版本（設計規格 S7，專業模式）：同一部影片用不同模型翻出來的每一份譯文，一句一句排在一起看。
 * 最上面列出每一版（字母、顏色、用什麼翻的、花多久），可以把任何一版換成正式的；模型名稱只出現在這裡，下面每一句只用字母。
 *
 * 也可以自己組一份：點別份的譯文，那一句就改用它；選好幾句可以一次換，或另外請別的模型重翻那幾句。
 * 第一次這樣做的時候，原本那一份會另外留著（見 [tw.jptranslator.engine.video.VideoJobStore.pick]）。
 *
 * 自己是一整頁，有返回鍵。這一層讀檔案、接背景服務；畫的是 [VideoCompareView]。
 */
@Composable
internal fun VideoComparePage(job: VideoJob, onClose: () -> Unit) {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    var selected by remember(job.id) { mutableStateOf(emptySet<Int>()) }
    var redo by remember { mutableStateOf(false) }
    BackHandler { if (selected.isNotEmpty()) selected = emptySet() else onClose() }

    val versions = remember(job.edition, job.versions, job.translatorName, job.mixBase) { compareVersions(job) }
    // 挑了一句、翻好一句都重新讀；讀的時候舊的先留著，清單才不會跳回最上面
    var loaded by remember(job.id) { mutableStateOf<Pair<List<CompareRow>, Int>?>(null) }
    LaunchedEffect(job.id, job.edition, versions, job.translatedCues, job.phase) {
        loaded = withContext(Dispatchers.IO) {
            val store = VideoSubtitleBus.store
            val mine = if (job.mixBase != null) store.loadTranslations(job.id) else emptyMap()
            compareRows(
                store.exportCues(job),
                versions.mapNotNull { v -> v.versionId?.let { store.loadTranslations(job.id, it) } },
                mixed = job.mixBase != null,
                by = mine.mapNotNull { (i, line) -> line.by?.takeIf { line.ok }?.let { i to it } }.toMap(),
            ) to changedLines(mine, job.mixBase)
        }
    }
    var onlyDiff by rememberSaveable { mutableStateOf(true) }
    // 處理中不能挑：選起來的先放掉
    LaunchedEffect(job.canRetranslate) { if (!job.canRetranslate) selected = emptySet() }

    VideoCompareView(
        job, versions, loaded?.first,
        onlyDiff = onlyDiff,
        onOnlyDiff = { onlyDiff = it },
        onUse = { VideoSubtitleService.useVersion(context, job.id, it, say = messenger::show) },
        onClose = onClose,
        changed = loaded?.second ?: 0,
        selected = selected,
        onSelect = { selected = it },
        onPick = { picks ->
            VideoSubtitleService.pick(context, job.id, picks, say = messenger::show)
            if (picks.size > 1) selected = emptySet()
        },
        onRedo = { redo = true },
    )
    if (redo) {
        RetranslateSheet(job, onDismiss = { redo = false }, lines = selected, onStarted = { selected = emptySet() })
    }
}

/**
 * 對照頁的畫面，拿狀態就能畫。[versions]、[rows] 由 [compareVersions]、[compareRows] 算出來；[rows] 是 null 表示還在讀。
 * [onlyDiff]：只看各版翻得不一樣的句子（預設）。[onUse]：把以前的某一份（[CompareVersion.versionId]）換成正式的。
 *
 * [selected]：選起來的句子（字幕序號）。[onPick]：這幾句改用別份的譯文（字幕序號 → [CompareVersion.versionId]）。
 * [onRedo]：選起來的句子另外請別的模型翻。[changed]：自己挑的這一份有幾句不是原本的。
 */
@Composable
internal fun VideoCompareView(
    job: VideoJob,
    versions: List<CompareVersion>,
    rows: List<CompareRow>?,
    modifier: Modifier = Modifier,
    onlyDiff: Boolean = true,
    onOnlyDiff: (Boolean) -> Unit = {},
    onUse: (Int) -> Unit = {},
    onClose: () -> Unit = {},
    changed: Int = 0,
    selected: Set<Int> = emptySet(),
    onSelect: (Set<Int>) -> Unit = {},
    onPick: (Map<Int, Int>) -> Unit = {},
    onRedo: () -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val all = rows.orEmpty()
    val different = remember(rows) { all.count { it.differs } }
    val shown = if (onlyDiff) all.filter { it.differs } else all
    val canPick = job.canRetranslate
    // 字母標記那一欄固定寬度，每一行的譯文才會對齊；一行最多放三個字母，再多就換行。至少要放得下時間
    val perLine = BADGES_PER_LINE.coerceAtMost(versions.size).coerceAtLeast(1)
    val badgeColumn = maxOf(BADGE * perLine + BADGE_GAP * (perLine - 1), TIME_WIDTH)

    Scaffold(
        modifier = modifier,
        topBar = { AppTopBar("對照譯文", onBack = onClose) },
        bottomBar = {
            if (selected.isNotEmpty()) {
                SelectionBar(
                    count = selected.size,
                    listed = shown.size,
                    versions = versions.filter { !it.current },
                    onAll = { onSelect(shown.map { it.cue.index }.toSet()) },
                    onClear = { onSelect(emptySet()) },
                    onUse = { versionId -> onPick(selected.associateWith { versionId }) },
                    onRedo = onRedo,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "versions") {
                Column(Modifier.fillMaxWidth().padding(horizontal = PagePadding)) {
                    Text(job.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "字幕檔用的是「使用中」的那一份。換成別份，原本的也會留著。",
                        Modifier.padding(top = 2.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    job.mixBase?.let { MixRow(versionName(it), changed) }
                    versions.forEach { v ->
                        VersionRow(v, info = versionInfo(job, v), canUse = job.canRetranslate, onUse = onUse)
                    }
                    Text(
                        if (job.phase.active) "處理中不能換，暫停或做完之後才能換成別份。"
                        else "點別份的譯文，那一句就改用它（打勾的是字幕檔用的）。右邊的圓圈可以選好幾句，一次換掉或請別的模型重翻。",
                        Modifier.padding(top = 2.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    ChipChoice(
                        listOf(true to "只看不一樣的 $different 句", false to "全部 ${all.size} 句"),
                        onlyDiff,
                        onOnlyDiff,
                        Modifier.padding(top = 8.dp),
                    )
                }
                HorizontalDivider(Modifier.padding(top = 8.dp), color = scheme.outlineVariant)
            }

            if (rows != null && shown.isEmpty()) {
                item(key = "empty") {
                    if (all.isEmpty()) {
                        EmptyState(Icons.Outlined.DoneAll, "還沒有內容", Modifier.padding(top = 24.dp))
                    } else {
                        EmptyState(
                            Icons.Outlined.DoneAll,
                            "每一句都翻得一樣",
                            Modifier.padding(top = 24.dp),
                            body = "各版沒有不一樣的句子。",
                            actionLabel = "看全部 ${all.size} 句",
                            onAction = { onOnlyDiff(false) },
                        )
                    }
                }
            }
            items(shown, key = { it.cue.index }) { row ->
                val index = row.cue.index
                CompareRowView(
                    row, versions, job.options.to, badgeColumn,
                    mixed = job.mixBase != null,
                    canPick = canPick,
                    selected = index in selected,
                    onSelect = { onSelect(if (index in selected) selected - index else selected + index) },
                    onPick = { versionId -> onPick(mapOf(index to versionId)) },
                )
                HorizontalDivider(Modifier.padding(horizontal = PagePadding), color = scheme.outlineVariant)
            }
        }
    }
}

/** 選了幾句之後底下的那一條：一次換成別份，或另外請別的模型翻。 */
@Composable
private fun SelectionBar(
    count: Int,
    listed: Int,
    versions: List<CompareVersion>,
    onAll: () -> Unit,
    onClear: () -> Unit,
    onUse: (Int) -> Unit,
    onRedo: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = PagePadding).padding(top = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("已選 $count 句", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (count < listed) TextButton(onClick = onAll) { Text("全選 $listed 句") }
                TextButton(onClick = onClear) { Text("取消") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    OutlinedButton(onClick = { menu = true }, enabled = versions.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("換成別份") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        versions.forEach { v ->
                            DropdownMenuItem(
                                text = { Text(v.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingIcon = { LetterBadge(v) },
                                onClick = { menu = false; v.versionId?.let(onUse) },
                            )
                        }
                    }
                }
                Button(onClick = onRedo, modifier = Modifier.weight(1f)) { Text("請別的模型翻") }
            }
        }
    }
}

private val BADGE = 22.dp
private val BADGE_GAP = 4.dp
private const val BADGES_PER_LINE = 3
private val TIME_WIDTH = 52.dp

/** 這一版翻了幾句、花多久。 */
internal fun versionInfo(job: VideoJob, v: CompareVersion): String {
    val old = job.versions.firstOrNull { it.id == v.versionId }
    return if (old == null) {
        listOfNotNull(
            "翻了 ${job.translatedCues - job.failedCues}／${job.totalCues} 句",
            versionTime(job.stats.translateMs, job.stats.lines, job.elapsedMs),
        ).joinToString("・")
    } else {
        listOfNotNull(
            "翻了 ${old.lines - old.failed} 句",
            // 自己挑的那一份沒有「翻了多久」
            if (old.mixBase != null) "以 ${versionName(old.mixBase)} 為底" else versionTime(old.translateMs, old.timedLines, old.elapsedMs),
        ).joinToString("・")
    }
}

/** 每一版的顏色。只用主題裡的顏色；字母才是主要的辨別方式，顏色是幫忙。 */
@Composable
private fun versionColors(index: Int): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    val ext = MaterialTheme.extended
    return when (index % 6) {
        0 -> scheme.primary to scheme.onPrimary
        1 -> scheme.tertiary to scheme.onTertiary
        2 -> ext.success to ext.onSuccess
        3 -> ext.warning to ext.onWarning
        4 -> scheme.secondary to scheme.onSecondary
        else -> scheme.inverseSurface to scheme.inverseOnSurface
    }
}

/** 字母標記：固定大小的色塊，裡面一個字母。 */
@Composable
private fun LetterBadge(version: CompareVersion, modifier: Modifier = Modifier) {
    val (bg, fg) = versionColors(version.index)
    Box(modifier.size(BADGE).clip(MaterialTheme.shapes.extraSmall).background(bg), contentAlignment = Alignment.Center) {
        Text(version.letter, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = fg, maxLines = 1)
    }
}

/** 最上面的一版：字母、用什麼翻的、翻了幾句；右邊是「使用中」或〔換成這份〕。 */
@Composable
private fun VersionRow(v: CompareVersion, info: String, canUse: Boolean, onUse: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LetterBadge(v)
        Column(Modifier.weight(1f)) {
            Text(v.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(info, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val id = v.versionId
        if (id == null) {
            StatusChip(StatusKind.DONE, "使用中")
        } else {
            TextButton(onClick = { onUse(id) }, enabled = canUse) { Text("換成這份") }
        }
    }
}

/** 自己挑的那一份（使用中，不佔字母）：以哪一份為底、換了幾句。 */
@Composable
private fun MixRow(base: String, changed: Int) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Outlined.Check, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(BADGE))
        Column(Modifier.weight(1f)) {
            Text(VideoJob.MIX_NAME, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "以 $base 為底" + if (changed > 0) "・換了 $changed 句" else "",
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        StatusChip(StatusKind.DONE, "使用中")
    }
}

/**
 * 一句：時間＋原文一行，下面每一種譯文一行（翻得一樣的幾版合在同一行）。字幕檔用的那一行後面打勾。
 * [canPick]：可以點別的那幾行把這一句換過去（[onPick] 拿到的是那一行第一份的 [CompareVersion.versionId]），也可以選起來。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareRowView(
    row: CompareRow,
    versions: List<CompareVersion>,
    to: Lang,
    badgeColumn: Dp,
    mixed: Boolean,
    canPick: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val cue = row.cue
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (selected) scheme.secondaryContainer.copy(alpha = 0.45f) else Color.Transparent)
            .padding(vertical = 6.dp),
    ) {
        Row(Modifier.padding(start = PagePadding, end = if (canPick) 4.dp else PagePadding), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(clock(cue.startMs), Modifier.width(badgeColumn).padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = scheme.outline, maxLines = 1)
            Text(
                cue.source,
                Modifier.weight(1f).padding(vertical = 6.dp),
                style = MaterialTheme.typography.bodyMedium.forLang(Lang.fromCode(cue.lang) ?: to.other),
                color = scheme.onSurfaceVariant,
            )
            if (canPick) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Checkbox, onClick = onSelect),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                        contentDescription = if (selected) "取消選這一句" else "選這一句",
                        tint = if (selected) scheme.primary else scheme.outline,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        row.groups.forEachIndexed { n, group ->
            val who = group.versions.mapNotNull(versions::getOrNull)
            val used = n == row.used
            val target = who.firstOrNull()?.versionId?.takeIf { canPick && !used && group.kind == CompareGroup.Kind.TEXT }
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (target != null) Modifier.clickable(onClickLabel = "這一句改用這份譯文") { onPick(target) } else Modifier)
                    .padding(horizontal = PagePadding, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(
                    Modifier.width(badgeColumn).clearAndSetSemantics { contentDescription = who.joinToString("、") { it.letter } },
                    horizontalArrangement = Arrangement.spacedBy(BADGE_GAP),
                    verticalArrangement = Arrangement.spacedBy(BADGE_GAP),
                ) {
                    who.forEach { LetterBadge(it) }
                }
                Column(Modifier.weight(1f)) {
                    when (group.kind) {
                        CompareGroup.Kind.TEXT ->
                            Text(group.text, style = MaterialTheme.typography.bodyLarge.forLang(to), color = scheme.onSurface)
                        CompareGroup.Kind.FAILED ->
                            Text("沒翻成功", Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = scheme.error)
                        CompareGroup.Kind.MISSING ->
                            Text(
                                if (mixed && used) "等著重翻" else "沒有翻這一句",
                                Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = scheme.outline,
                            )
                    }
                    // 自己挑的那一份裡，不是從別份拿的句子：是誰另外翻的
                    if (mixed && used && who.isEmpty() && group.kind == CompareGroup.Kind.TEXT && row.by != null) {
                        Text("${versionName(row.by)} 另外翻的", style = MaterialTheme.typography.labelSmall, color = scheme.outline)
                    }
                }
                if (used) {
                    Icon(Icons.Outlined.Check, contentDescription = "字幕檔用的", tint = scheme.primary, modifier = Modifier.padding(top = 2.dp).size(18.dp))
                }
            }
        }
    }
}
