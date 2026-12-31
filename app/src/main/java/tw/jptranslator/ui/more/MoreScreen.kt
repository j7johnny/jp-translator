package tw.jptranslator.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Settings
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.BuildConfig
import tw.jptranslator.core.Phrases
import tw.jptranslator.core.Settings
import tw.jptranslator.engine.video.VideoJob
import tw.jptranslator.engine.video.VideoJobPhase
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.Recommended
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.engine.video.JobKind
import tw.jptranslator.ui.subtitles.text
import tw.jptranslator.ui.components.Banner
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SettingsItem
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.nav.Page
import tw.jptranslator.ui.nav.Route

/**
 * 「更多」（設計規格 S6）：不需要天天用的工具，以及所有管理項目唯一的入口。
 * 每一列的第二行寫現在的狀態，不寫功能說明。之後新增工具，只要在「工具」加一列。
 */
@Composable
fun MoreScreen() {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val jobs by VideoSubtitleBus.jobs.collectAsState()
    // 讀 states 只是為了在下載狀態改變時重新算
    val catalog by g.models.models.collectAsState()
    val update by g.catalog.update.collectAsState()
    val downloads = remember(states, settings.pack, catalog, update) {
        downloadsLine(settings, states, g.models) + if (update != null) "・有新的推薦" else ""
    }

    FeaturePage("更多") { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 提醒區：有才出現，一次最多一張
            if (settings.npuNudge(g.npuMaybe)) {
                Banner(
                    "這支手機可能支援 NPU 加速，做一次 3 分鐘的檢測就知道。",
                    Modifier.padding(horizontal = PagePadding),
                    title = "翻譯可以更快",
                    icon = Icons.Outlined.Memory,
                    actionLabel = "檢測",
                    onAction = { nav.openNpu() },
                    onDismiss = { g.settings.update { it.copy(npuNudgeOff = true) } },
                )
            }
            SettingsGroup("工具") {
                // 這四個用的是同一條背景佇列，每一列寫自己那一種現在的狀況
                JobKind.entries.forEach { kind ->
                    SettingsItem(
                        kind.text.title,
                        body = toolLine(kind, jobs),
                        icon = kind.text.icon,
                        onClick = { nav.openTool(kind) },
                    )
                    HorizontalDivider(Modifier.padding(start = 56.dp))
                }
                SettingsItem(
                    "常用句",
                    body = "${Phrases.categories.size} 類・${Phrases.categories.sumOf { it.items.size }} 句",
                    icon = Icons.Outlined.FormatQuote,
                    onClick = { nav.openPhrases() },
                )
            }
            SettingsGroup("管理") {
                SettingsItem("下載內容", body = downloads, icon = Icons.Outlined.Download, onClick = { nav.openDownloads() })
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsItem(
                    "設定",
                    body = if (settings.proMode) "專業模式" else "簡易模式",
                    icon = Icons.Outlined.Settings,
                    onClick = { nav.openSettings() },
                )
                HorizontalDivider(Modifier.padding(start = 56.dp))
                SettingsItem(
                    "關於",
                    body = "版本 ${BuildConfig.VERSION_NAME}",
                    icon = Icons.Outlined.Info,
                    onClick = { nav.open(Route(Page.ABOUT)) },
                )
            }
        }
    }
}

/** 工具那幾列的狀態：「2 部處理中・第 1 部 62%」「3 個做好了」；還沒用過就寫它是做什麼的。 */
internal fun toolLine(kind: JobKind, all: List<VideoJob>): String {
    val words = kind.text
    val jobs = all.filter { it.kind == kind }
    val active = jobs.filter { it.phase.running || it.phase == VideoJobPhase.QUEUED }
    val running = jobs.firstOrNull { it.phase.running }
    val paused = jobs.count { it.phase == VideoJobPhase.PAUSED }
    val done = jobs.count { it.phase == VideoJobPhase.DONE }
    val finished = when (kind) {
        JobKind.VIDEO, JobKind.SUBTITLE -> "$done 個字幕檔"
        JobKind.RECORDING -> "$done 份逐字稿"
        JobKind.DOCUMENT -> "$done 份翻好了"
    }
    return when {
        running != null -> {
            val percent = "${(running.overallProgress.coerceIn(0f, 1f) * 100).toInt()}%"
            if (active.size > 1) "${active.size} ${words.unit}處理中・第 1 ${words.unit} $percent" else "處理中・$percent"
        }
        active.isNotEmpty() -> "${active.size} ${words.unit}排隊中"
        paused > 0 -> "$paused ${words.unit}已暫停" + if (done > 0) "・$finished" else ""
        done > 0 -> finished
        else -> when (kind) {
            JobKind.VIDEO -> "還沒有轉過影片"
            JobKind.SUBTITLE -> "把現成的 .srt 翻成中文"
            JobKind.RECORDING -> "現場錄音或選錄音檔"
            JobKind.DOCUMENT -> "txt、epub、Word、PDF"
        }
    }
}

/** 影片轉字幕那一列的狀態（舊的名字，測試還在用）。 */
internal fun videoLine(jobs: List<VideoJob>): String = toolLine(JobKind.VIDEO, jobs)

/** 下載內容那一列的狀態：「標準・已下載 3.9 GB」「標準・還缺 1.4 GB」「正在下載 42%」「1 個下載失敗」。 */
internal fun downloadsLine(settings: Settings, states: Map<String, InstallState>, models: ModelManager): String {
    val failed = states.values.count { it is InstallState.Failed }
    val downloading = states.values.filterIsInstance<InstallState.Downloading>()
    val ids = Recommended.allIds(settings.pack)
    val missing = models.missing(ids)
    val have = ids.mapNotNull(models::spec).filter { it !in missing && !it.bundled }.sumOf { it.totalBytes }
    return when {
        failed > 0 -> "$failed 個下載失敗"
        downloading.isNotEmpty() -> {
            val total = downloading.sumOf { it.total }
            val percent = if (total > 0) (downloading.sumOf { it.downloaded } * 100 / total).toInt() else 0
            "${settings.pack.label}・正在下載 $percent%"
        }
        missing.isNotEmpty() -> "${settings.pack.label}・還缺 ${ModelManager.formatBytes(missing.sumOf { it.totalBytes })}"
        else -> "${settings.pack.label}・已下載 ${ModelManager.formatBytes(have)}"
    }
}
