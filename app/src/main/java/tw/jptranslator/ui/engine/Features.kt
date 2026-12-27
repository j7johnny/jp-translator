package tw.jptranslator.ui.engine

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import tw.jptranslator.App
import tw.jptranslator.models.InstallState
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.models.ModelSpec
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.CheckItem
import tw.jptranslator.ui.theme.extended

/**
 * 使用者眼中的「功能」。第一次使用時勾選要用哪些，App 就知道要下載哪些模型（[ids]）——
 * 使用者選的是功能，不用認識模型。設定 → 模型 的「建議的模型」也用同一份清單。
 */
enum class Feature(val label: String, val blurb: String, val icon: ImageVector, private val useCases: List<UseCase>) {
    READ("文字、相機、螢幕", "貼上文字、拍下來、或直接翻其他 App 的畫面", Icons.Outlined.Translate, listOf(UseCase.CAMERA, UseCase.SCREEN)),
    TALK("對話", "面對面輪流說，翻好念給對方聽", Icons.Outlined.Forum, listOf(UseCase.CONVERSATION)),
    LIVE("即時字幕", "影片、直播、現場的聲音邊聽邊翻", Icons.Outlined.ClosedCaption, listOf(UseCase.LIVE_SUBTITLE)),
    VIDEO("影片轉字幕", "把整部影片轉成字幕檔", Icons.Outlined.Movie, listOf(UseCase.VIDEO_SUBTITLE));

    /** 這個功能建議的模型 id。 */
    fun ids(): List<String> {
        val base = useCases.flatMap(Recommended::ids)
        // 文字頁用的是對話的翻譯模型
        val text = if (this == READ) listOfNotNull(Recommended.model(UseCase.CONVERSATION, ModelSlot.LLM)) else emptyList()
        return (base + text).distinct()
    }

    companion object {
        /** 這些功能合起來要的模型（重複的只算一次）。 */
        fun ids(features: Collection<Feature>): List<String> = features.flatMap { it.ids() }.distinct()
    }
}

/**
 * 功能的勾選清單：每一項寫還需要下載多少（已經下載好的寫「已就緒」）。
 * [states] 是 ModelManager.states 目前的值，下載狀態變了清單會跟著更新。
 */
@Composable
fun FeatureChecklist(
    selected: Set<Feature>,
    onToggle: (Feature, Boolean) -> Unit,
    states: Map<String, InstallState>,
    modifier: Modifier = Modifier,
) {
    val g = App.graph
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
        Feature.entries.forEach { f ->
            // 讀 states 只是為了在下載狀態改變時重新算
            val missing: List<ModelSpec> = states.let { g.models.missing(f.ids()) }
            val ready = missing.isEmpty()
            CheckItem(
                f.label,
                checked = ready || f in selected,
                onCheckedChange = { onToggle(f, it) },
                body = f.blurb,
                enabled = !ready,
                trailing = {
                    if (ready) {
                        Icon(Icons.Outlined.CheckCircle, "已就緒", tint = MaterialTheme.extended.success)
                    } else {
                        Text(
                            ModelManager.formatBytes(missing.sumOf { it.totalBytes }),
                            Modifier.padding(start = 4.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        }
    }
}
