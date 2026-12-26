package tw.jptranslator.ui.common

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.engine.asr.AsrStatus
import tw.jptranslator.engine.llm.LlmStatus
import tw.jptranslator.models.UseCase
import tw.jptranslator.models.shortModelName
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.theme.stateColors
import tw.jptranslator.ui.theme.deco
import tw.jptranslator.ui.theme.styleShape

enum class NoticeKind { LOADING, DONE, ERROR }

/**
 * 需要特別提醒使用者的模型狀態（載入中、切換中、剛載入完成、載入失敗）。
 * [since] 是開始載入的時間（毫秒），只有 [NoticeKind.LOADING] 會用到。
 */
data class EngineNotice(val kind: NoticeKind, val title: String, val detail: String, val since: Long = 0)

object EngineNotices {
    /** 「已就緒」的提示顯示多久（毫秒）。 */
    const val DONE_FLASH_MS = 3500L

    /**
     * 依翻譯模型與語音模型的狀態，決定左上角要不要顯示醒目的提示。
     * [localInUse] 為 false（只用雲端）時不顯示本地翻譯模型的錯誤。
     * [relevant]：這一頁要用的翻譯模型。別的用法的模型在背景載入（例如影片轉字幕在載它的模型）時不用在這一頁提醒。
     * [standIn]：背景載入期間先拿來翻譯的模型（沒有就是 null）。
     */
    fun of(
        llm: LlmStatus,
        asr: AsrStatus,
        now: Long,
        localInUse: Boolean = true,
        relevant: String? = null,
        standIn: String? = null,
    ): EngineNotice? {
        fun mine(name: String) = relevant == null || name == relevant
        val llmLoading = (llm as? LlmStatus.Loading)?.takeIf { !it.background || mine(it.name) }
        val asrLoading = asr as? AsrStatus.Loading
        return when {
            // 背景載入：這段時間照樣可以翻（用已經載入的模型），所以只是告知
            llmLoading != null && llmLoading.background && asrLoading == null -> EngineNotice(
                NoticeKind.LOADING, "背景載入翻譯模型",
                if (standIn != null) "${shortModelName(llmLoading.name)}・載好前先用 ${shortModelName(standIn)} 翻" else llmLoading.name,
                llmLoading.since,
            )
            llmLoading != null && asrLoading != null -> EngineNotice(
                NoticeKind.LOADING, "載入模型中",
                "翻譯：${llmLoading.name}｜語音：${asrLoading.name}",
                minOf(llmLoading.since, asrLoading.since),
            )
            llmLoading != null -> when (llmLoading.previous) {
                null -> EngineNotice(NoticeKind.LOADING, "載入翻譯模型中", llmLoading.name, llmLoading.since)
                llmLoading.name -> EngineNotice(NoticeKind.LOADING, "重新載入翻譯模型中", llmLoading.name, llmLoading.since)
                else -> EngineNotice(
                    NoticeKind.LOADING, "切換翻譯模型中",
                    "${llmLoading.previous} → ${llmLoading.name}", llmLoading.since,
                )
            }
            asrLoading != null -> EngineNotice(NoticeKind.LOADING, "載入語音模型中", asrLoading.name, asrLoading.since)
            llm is LlmStatus.Error && localInUse && (llm.name == null || mine(llm.name)) ->
                EngineNotice(NoticeKind.ERROR, "翻譯模型載入失敗", llm.message)
            asr is AsrStatus.Error -> EngineNotice(NoticeKind.ERROR, "語音模型載入失敗", asr.message)
            llm is LlmStatus.Ready && justNow(llm.at, now) && mine(llm.name) ->
                EngineNotice(NoticeKind.DONE, "翻譯模型已就緒", "${llm.name}（${seconds(llm.loadMs)}）")
            asr is AsrStatus.Ready && justNow(asr.at, now) ->
                EngineNotice(NoticeKind.DONE, "語音模型已就緒", "${asr.name}（${seconds(asr.loadMs)}）")
            else -> null
        }
    }

    private fun justNow(at: Long, now: Long) = at > 0 && now - at in 0 until DONE_FLASH_MS

    /** 1234 → 「1.2 秒」 */
    fun seconds(ms: Long): String = "${ms / 1000}.${(ms % 1000) / 100} 秒"
}

/**
 * 頁面左上角的引擎狀態。平常顯示目前會用本地哪個模型（或雲端）；
 * 模型正在載入、切換、剛載入完成或載入失敗時，換成醒目的兩行提示。
 *
 * [interactive]：點一下打開快速切換面板（換翻譯模式、翻譯模型、語音模型），不用跑到設定分頁。
 */
@Composable
fun EngineStatusBar(modifier: Modifier = Modifier, interactive: Boolean = true) {
    // 處理影片時不能換模型
    val videoRunning by VideoSubtitleBus.running.collectAsState()
    EngineStatusBarContent(modifier, interactive && !videoRunning)
}

@Composable
private fun EngineStatusBarContent(modifier: Modifier, interactive: Boolean) {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val llm by g.llm.status.collectAsState()
    val asr by g.asr.status.collectAsState()
    val states by g.models.states.collectAsState()
    val loadedNames by g.llm.loaded.collectAsState()
    // 每一頁顯示的是「這一頁的用法」要用的模型
    val useCase = LocalUseCase.current ?: UseCase.CONVERSATION
    // 相機、螢幕照目前的翻譯方向挑（中文畫面不會挑只會日翻中的模型）
    val screenSource by ScreenTranslateBus.source.collectAsState()
    val local = remember(settings, states, useCase, screenSource) {
        g.translator.localModel(useCase, g.preloadDirection(useCase, screenSource))
    }
    val localReady = remember(local, loadedNames) { local != null && g.llm.isReady(g.translator.llmModel(local, useCase)) }
    // 這一頁的模型還沒載好時，先拿來翻的那個（已經載入的其他模型）
    val standIn = if (local != null && !localReady) loadedNames.firstOrNull { it != local.name } else null
    val cloudOk = settings.cloudReady
    val localInUse = settings.engineMode != EngineMode.CLOUD_ONLY
    var showSheet by remember { mutableStateOf(false) }

    // 載入中要一直更新秒數；「已就緒」的提示過幾秒要自己消失
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(llm, asr, localInUse, local) {
        while (true) {
            now = System.currentTimeMillis()
            val n = EngineNotices.of(llm, asr, now, localInUse, local?.name, standIn)
            if (n == null || n.kind == NoticeKind.ERROR) break
            delay(200)
        }
    }

    val click = if (interactive) Modifier.clickable(role = Role.Button, onClickLabel = "切換這一頁的翻譯引擎") { showSheet = true } else Modifier
    val notice = EngineNotices.of(llm, asr, now, localInUse, local?.name, standIn)
    if (notice != null) {
        NoticeChip(notice, now, modifier, click)
    } else {
        val ready = localReady && localInUse
        val usable = when {
            settings.engineMode == EngineMode.CLOUD_ONLY -> cloudOk
            settings.engineMode == EngineMode.LOCAL_ONLY -> local != null
            else -> local != null || cloudOk
        }
        val (icon, text) = when {
            settings.engineMode == EngineMode.CLOUD_ONLY ->
                Icons.Outlined.Cloud to if (cloudOk) "雲端・${settings.cloudLabel}" else "雲端（尚未設定 API Key）"
            settings.engineMode == EngineMode.CLOUD_FIRST && cloudOk ->
                Icons.Outlined.Cloud to "雲端優先・${settings.cloudLabel}"
            local == null ->
                if (cloudOk && settings.engineMode != EngineMode.LOCAL_ONLY) Icons.Outlined.Cloud to "尚未下載本地模型，使用雲端"
                else Icons.Outlined.CloudOff to "尚未下載翻譯模型"
            else -> {
                // 只會一個方向的模型要標出來（放前面，字太長被截掉時還看得到），不然看起來像兩個方向都能翻
                val lead = local.promptStyle.onlyFrom?.let { "只${it.short}→${it.other.short}" } ?: "本地"
                Icons.Outlined.Memory to when {
                    // 寫出在哪個硬體上算（NPU 不能用、自動改 CPU 時也寫出來）
                    localReady -> "$lead・${local.shortName}・${EngineInfo.hardwareLabel(local, useCase)}"
                    // 還沒載入（例如上次閃退後暫停自動載入）：第一次翻譯時才會載入
                    else -> "$lead・${local.shortName}・${EngineInfo.hardwareLabel(local, useCase)}（尚未載入）"
                }
            }
        }
        val scheme = MaterialTheme.colorScheme
        val w = deco
        val shape = styleShape(4.dp)
        Row(
            modifier
                .clip(shape)
                .background(if (usable) w.chip else scheme.errorContainer)
                .border(1.dp, if (usable) w.chipEdge else Color.Transparent, shape)
                .then(click)
                .padding(start = 11.dp, end = if (interactive) 5.dp else 11.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                icon, null, Modifier.size(18.dp),
                tint = when {
                    !usable -> scheme.onErrorContainer
                    ready -> stateColors.ok
                    else -> w.onChip.copy(alpha = 0.7f)
                },
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text,
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelLarge,
                color = if (usable) w.onChip else scheme.onErrorContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (interactive) {
                Icon(Icons.Outlined.ExpandMore, null, Modifier.size(20.dp), tint = w.onChip.copy(alpha = 0.6f))
            }
        }
    }

    if (showSheet) EngineSheet(useCase, onDismiss = { showSheet = false })
}

/**
 * 還沒有任何可用的翻譯引擎（沒下載模型、也沒設定雲端）時的提醒，附一顆直接去處理的按鈕。
 * 有引擎可用時不顯示任何東西。
 */
@Composable
fun EngineMissingNotice(modifier: Modifier = Modifier) {
    val g = App.graph
    val nav = LocalAppNav.current
    val settings by g.settings.state.collectAsState()
    val states by g.models.states.collectAsState()
    val useCase = LocalUseCase.current ?: UseCase.CONVERSATION
    val local = remember(settings, states, useCase) { g.translator.localModel(useCase) }
    val cloudOk = settings.cloudReady
    when {
        settings.engineMode == EngineMode.CLOUD_ONLY -> if (!cloudOk) {
            NoticeCard(
                "目前是「只用雲端」，但還沒有填雲端 AI 的 API Key。",
                modifier,
                title = "還不能翻譯",
                actionLabel = "去設定",
                onAction = nav.openSettings,
            )
        }
        local != null -> Unit
        settings.engineMode == EngineMode.LOCAL_ONLY || !cloudOk -> NoticeCard(
            "先下載一個翻譯模型（建議 Hy-MT3 1.8B，約 1.3 GB），之後完全離線可用。",
            modifier,
            title = "還不能翻譯",
            actionLabel = "去下載",
            onAction = nav.openModels,
        )
        else -> Unit
    }
}

/** 兩行的醒目提示：第一行是「正在做什麼」（載入中會加上經過的秒數），第二行是模型名稱或錯誤原因。 */
@Composable
internal fun NoticeChip(notice: EngineNotice, now: Long, modifier: Modifier, click: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val sc = stateColors
    val (bg, fg) = when (notice.kind) {
        NoticeKind.LOADING -> sc.busyContainer to sc.onBusyContainer
        NoticeKind.DONE -> sc.okContainer to sc.onOkContainer
        NoticeKind.ERROR -> scheme.errorContainer to scheme.onErrorContainer
    }
    Row(
        modifier
            .animateContentSize()
            .clip(styleShape(4.dp))
            .background(bg)
            .then(click)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            when (notice.kind) {
                NoticeKind.LOADING -> CircularProgressIndicator(Modifier.size(18.dp), color = sc.busy, strokeWidth = 2.5.dp)
                NoticeKind.DONE -> Icon(Icons.Outlined.CheckCircle, null, Modifier.size(22.dp), tint = sc.ok)
                NoticeKind.ERROR -> Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(22.dp), tint = scheme.error)
            }
        }
        Spacer(Modifier.width(10.dp))
        Column {
            val elapsed = if (notice.kind == NoticeKind.LOADING && notice.since > 0) {
                "…${((now - notice.since) / 1000).coerceAtLeast(0)} 秒"
            } else {
                ""
            }
            // 位置不夠時縮短的是標題，秒數一定看得到
            Row {
                Text(
                    notice.title,
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (elapsed.isNotEmpty()) {
                    Text(
                        elapsed,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = fg,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            Text(
                notice.detail,
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                maxLines = if (notice.kind == NoticeKind.ERROR) 3 else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
