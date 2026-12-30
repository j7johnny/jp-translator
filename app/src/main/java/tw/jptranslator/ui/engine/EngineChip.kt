package tw.jptranslator.ui.engine

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tw.jptranslator.App
import tw.jptranslator.core.EngineMode
import tw.jptranslator.core.Lang
import tw.jptranslator.models.ModePlan
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.UseCase
import tw.jptranslator.service.ScreenTranslateBus
import tw.jptranslator.service.VideoSubtitleBus
import tw.jptranslator.ui.common.EngineInfo
import tw.jptranslator.ui.common.EngineNotice
import tw.jptranslator.ui.common.EngineNotices
import tw.jptranslator.ui.common.NoticeKind
import tw.jptranslator.ui.components.isProMode
import tw.jptranslator.ui.nav.LocalUseCase
import tw.jptranslator.ui.theme.OnImage
import tw.jptranslator.ui.theme.extended

/** 這一頁（[useCase]）現在的引擎狀態：會用哪個本機模型、雲端能不能用、有沒有需要提醒的事。 */
internal class EngineState(
    val mode: EngineMode,
    val local: ModelSpec?,
    val localReady: Boolean,
    val cloudOk: Boolean,
    val cloudLabel: String,
    val notice: EngineNotice?,
    val now: Long,
) {
    /** 現在能不能翻譯。 */
    val usable: Boolean
        get() = when (mode) {
            EngineMode.CLOUD_ONLY -> cloudOk
            EngineMode.LOCAL_ONLY -> local != null
            else -> local != null || cloudOk
        }

    /** 現在會先用雲端。 */
    val cloudFirst: Boolean
        get() = mode == EngineMode.CLOUD_ONLY || (mode == EngineMode.CLOUD_FIRST && cloudOk) || (local == null && cloudOk && mode != EngineMode.LOCAL_ONLY)
}

@Composable
internal fun rememberEngineState(useCase: UseCase): EngineState {
    val g = App.graph
    val settings by g.settings.state.collectAsState()
    val llm by g.llm.status.collectAsState()
    val asr by g.asr.status.collectAsState()
    val states by g.models.states.collectAsState()
    val loadedNames by g.llm.loaded.collectAsState()
    // 相機、螢幕照目前的翻譯方向挑（中文畫面不會挑只會日翻中的模型）
    val screenSource by ScreenTranslateBus.source.collectAsState()
    val local = remember(settings, states, useCase, screenSource) {
        g.translator.localModel(useCase, g.preloadDirection(useCase, screenSource))
    }
    val localReady = remember(local, loadedNames) { local != null && g.llm.isReady(g.translator.llmModel(local, useCase)) }
    // 這一頁的模型還沒載好時，先拿來翻的那個（已經載入的其他模型）
    val standIn = if (local != null && !localReady) loadedNames.firstOrNull { it != local.name } else null
    val localInUse = settings.engineMode != EngineMode.CLOUD_ONLY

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
    return EngineState(
        mode = settings.engineMode,
        local = local,
        localReady = localReady,
        cloudOk = settings.cloudReady,
        cloudLabel = settings.cloudProvider.shortName,
        notice = EngineNotices.of(llm, asr, now, localInUse, local?.name, standIn),
        now = now,
    )
}

/**
 * 引擎晶片（只有專業模式有）：情境列右邊那一顆，寫這一頁現在用什麼翻（本機的模型名稱，或雲端的服務名稱）。
 * 點一下打開這個功能的引擎面板（[EngineSheet]），在那裡換翻譯來源、換模型。
 *
 * 模型載入中、剛載好、載入失敗時，晶片會換成對應的樣子；缺模型時寫「需要下載」。
 * [slots]：這一頁用得到的項目（文字頁只用翻譯模型，就只給 [ModelSlot.LLM]）。
 * [onImage]：疊在相機畫面上的小號版本——深底白字、矮一點、字小一號，盡量不擋畫面。
 */
@Composable
fun EngineChip(
    modifier: Modifier = Modifier,
    useCase: UseCase = LocalUseCase.current ?: UseCase.CONVERSATION,
    slots: List<ModelSlot> = ModePlan.slots(useCase),
    onImage: Boolean = false,
) {
    // 簡易模式不用認得任何一個模型的名字：不顯示晶片（缺模型時由頁面上的準備卡說明、換組合在「下載內容」）
    if (!isProMode()) return
    val state = rememberEngineState(useCase)
    // 處理影片時不能換模型
    val videoRunning by VideoSubtitleBus.running.collectAsState()
    var showSheet by remember { mutableStateOf(false) }

    val scheme = MaterialTheme.colorScheme
    val ext = MaterialTheme.extended
    val notice = state.notice
    val local = state.local

    val icon: ImageVector?
    val text: String
    val bg: Color
    val fg: Color
    var tint: Color? = null
    when {
        notice?.kind == NoticeKind.LOADING -> {
            icon = null
            val sec = if (notice.since > 0) " ${((state.now - notice.since) / 1000).coerceAtLeast(0)} 秒" else ""
            text = "載入中$sec"
            bg = scheme.secondaryContainer
            fg = scheme.onSecondaryContainer
        }
        notice?.kind == NoticeKind.ERROR -> {
            icon = Icons.Outlined.ErrorOutline
            text = "載入失敗"
            bg = scheme.errorContainer
            fg = scheme.onErrorContainer
        }
        notice?.kind == NoticeKind.DONE -> {
            icon = Icons.Outlined.CheckCircle
            text = "已就緒"
            bg = ext.successContainer
            fg = ext.onSuccessContainer
        }
        !state.usable -> {
            icon = Icons.Outlined.Download
            text = if (state.mode == EngineMode.CLOUD_ONLY) "未設定雲端" else "需要模型"
            bg = scheme.tertiaryContainer
            fg = scheme.onTertiaryContainer
        }
        state.cloudFirst -> {
            icon = Icons.Outlined.Cloud
            text = state.cloudLabel
            bg = if (onImage) OnImage.scrim else scheme.surfaceContainerHigh
            fg = if (onImage) OnImage.content else scheme.onSurface
        }
        else -> {
            icon = Icons.Outlined.Memory
            text = local?.shortName.orEmpty()
            bg = if (onImage) OnImage.scrim else scheme.surfaceContainerHigh
            fg = if (onImage) OnImage.content else scheme.onSurface
            if (state.localReady && !onImage) tint = ext.success
        }
    }
    val description = buildString {
        append("翻譯引擎：")
        append(notice?.let { "${it.title}，${it.detail}" } ?: text)
        if (!videoRunning) append("。點一下更換")
    }

    Surface(
        onClick = { showSheet = true },
        modifier = modifier.animateContentSize().semantics { contentDescription = description },
        enabled = !videoRunning,
        shape = MaterialTheme.shapes.small,
        color = bg,
        contentColor = fg,
    ) {
        val iconSize = if (onImage) 14.dp else 18.dp
        Row(
            Modifier.heightIn(min = if (onImage) 28.dp else 40.dp).padding(start = if (onImage) 8.dp else 10.dp, end = if (onImage) 2.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(iconSize), contentAlignment = Alignment.Center) {
                if (icon != null) {
                    Icon(icon, null, Modifier.size(iconSize), tint = tint ?: fg)
                } else {
                    CircularProgressIndicator(Modifier.size(iconSize - 2.dp), color = fg, strokeWidth = 2.dp)
                }
            }
            Spacer(Modifier.width(if (onImage) 4.dp else 6.dp))
            Text(
                text,
                Modifier.weight(1f, fill = false),
                style = if (onImage) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(if (onImage) 16.dp else 20.dp))
        }
    }

    if (showSheet) EngineSheet(useCase, slots, onDismiss = { showSheet = false })
}

/** 目前的翻譯方向下，[useCase] 會用哪個硬體算（給引擎面板寫「Hy-MT3 1.8B・NPU」）。 */
internal fun engineLine(spec: ModelSpec, useCase: UseCase): String = "${spec.shortName}・${EngineInfo.hardwareLabel(spec, useCase)}"

/** 選項上的名稱：只會一個方向的翻譯模型標出來。 */
internal fun optionLabel(spec: ModelSpec): String {
    val oneWay: Lang? = spec.promptStyle.onlyFrom.takeIf { spec.kind == tw.jptranslator.models.ModelKind.LLM }
    return if (oneWay != null) "${spec.shortName}（只${oneWay.short}→${oneWay.other.short}）" else spec.shortName
}
