package tw.jptranslator.ui.subtitles

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
 * 最上面列出每一版（字母、顏色、用什麼翻的），可以把任何一版換成正式的；模型名稱只出現在這裡，下面每一句只用字母。
 *
 * 自己是一整頁，有返回鍵。這一層讀檔案、接背景服務；畫的是 [VideoCompareView]。
 */
@Composable
internal fun VideoComparePage(job: VideoJob, onClose: () -> Unit) {
    val context = LocalContext.current
    val messenger = LocalMessenger.current
    BackHandler(onBack = onClose)

    val versions = remember(job.edition, job.versions, job.translatorName) { compareVersions(job) }
    // 換成另一份之後（edition 變了）整個重新讀
    var rows by remember(job.id, job.edition) { mutableStateOf<List<CompareRow>?>(null) }
    LaunchedEffect(job.id, job.edition, versions) {
        rows = withContext(Dispatchers.IO) {
            val store = VideoSubtitleBus.store
            compareRows(
                store.exportCues(job),
                versions.mapNotNull { v -> v.versionId?.let { store.loadTranslations(job.id, it) } },
            )
        }
    }
    var onlyDiff by rememberSaveable { mutableStateOf(true) }

    VideoCompareView(
        job, versions, rows,
        onlyDiff = onlyDiff,
        onOnlyDiff = { onlyDiff = it },
        onUse = { VideoSubtitleService.useVersion(context, job.id, it, say = messenger::show) },
        onClose = onClose,
    )
}

/**
 * 對照頁的畫面，拿狀態就能畫。[versions]、[rows] 由 [compareVersions]、[compareRows] 算出來；[rows] 是 null 表示還在讀。
 * [onlyDiff]：只看各版翻得不一樣的句子（預設）。[onUse]：把以前的某一份（[CompareVersion.versionId]）換成正式的。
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
) {
    val scheme = MaterialTheme.colorScheme
    val all = rows.orEmpty()
    val different = remember(rows) { all.count { it.differs } }
    val shown = if (onlyDiff) all.filter { it.differs } else all
    // 字母標記那一欄固定寬度，每一行的譯文才會對齊；一行最多放三個字母，再多就換行。至少要放得下時間
    val perLine = BADGES_PER_LINE.coerceAtMost(versions.size).coerceAtLeast(1)
    val badgeColumn = maxOf(BADGE * perLine + BADGE_GAP * (perLine - 1), TIME_WIDTH)

    Scaffold(modifier = modifier, topBar = { AppTopBar("對照譯文", onBack = onClose) }) { padding ->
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
                    versions.forEach { v ->
                        VersionRow(v, info = versionInfo(job, v), canUse = job.canRetranslate, onUse = onUse)
                    }
                    if (job.phase.active) {
                        Text("處理中不能換，暫停或做完之後才能換成別份。", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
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
                CompareRowView(row, versions, job.options.to, badgeColumn)
                HorizontalDivider(Modifier.padding(horizontal = PagePadding), color = scheme.outlineVariant)
            }
        }
    }
}

private val BADGE = 22.dp
private val BADGE_GAP = 4.dp
private const val BADGES_PER_LINE = 3
private val TIME_WIDTH = 52.dp

/** 這一版翻了幾句、花多久（以前的那幾份才有記）。 */
private fun versionInfo(job: VideoJob, v: CompareVersion): String {
    val old = job.versions.firstOrNull { it.id == v.versionId }
    return if (old == null) {
        "翻了 ${job.translatedCues - job.failedCues}／${job.totalCues} 句"
    } else {
        "翻了 ${old.lines - old.failed} 句" + if (old.elapsedMs >= 1000) "・花了 ${duration(old.elapsedMs)}" else ""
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
            Text(info, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val id = v.versionId
        if (id == null) {
            StatusChip(StatusKind.DONE, "使用中")
        } else {
            TextButton(onClick = { onUse(id) }, enabled = canUse) { Text("換成這份") }
        }
    }
}

/** 一句：時間＋原文一行，下面每一種譯文一行（翻得一樣的幾版合在同一行）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareRowView(row: CompareRow, versions: List<CompareVersion>, to: Lang, badgeColumn: Dp) {
    val scheme = MaterialTheme.colorScheme
    val cue = row.cue
    Column(Modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(clock(cue.startMs), Modifier.width(badgeColumn).padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, color = scheme.outline, maxLines = 1)
            Text(
                cue.source,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.forLang(Lang.fromCode(cue.lang) ?: to.other),
                color = scheme.onSurfaceVariant,
            )
        }
        for (group in row.groups) {
            val who = group.versions.mapNotNull(versions::getOrNull)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(
                    Modifier.width(badgeColumn).clearAndSetSemantics { contentDescription = who.joinToString("、") { it.letter } },
                    horizontalArrangement = Arrangement.spacedBy(BADGE_GAP),
                    verticalArrangement = Arrangement.spacedBy(BADGE_GAP),
                ) {
                    who.forEach { LetterBadge(it) }
                }
                when (group.kind) {
                    CompareGroup.Kind.TEXT ->
                        Text(group.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.forLang(to), color = scheme.onSurface)
                    CompareGroup.Kind.FAILED ->
                        Text("沒翻成功", Modifier.weight(1f).padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = scheme.error)
                    CompareGroup.Kind.MISSING ->
                        Text("沒有翻這一句", Modifier.weight(1f).padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = scheme.outline)
                }
            }
        }
    }
}
