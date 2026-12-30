package tw.jptranslator.ui.engine

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import tw.jptranslator.core.ModelPack
import tw.jptranslator.models.ModelManager
import tw.jptranslator.models.Recommended
import tw.jptranslator.models.UseCase
import tw.jptranslator.ui.components.CheckItem
import tw.jptranslator.ui.theme.extended

/**
 * 使用者眼中的「功能」（2.0 的分法：翻譯、相機與螢幕、即時字幕、影片轉字幕）。
 * 第一次使用時勾選要用哪些、再選一種組合，App 就知道要下載什麼（[ids]）——使用者選的是功能和組合，不用認識模型。
 * 「下載內容」也照這四個功能列出準備好了沒。
 *
 * 這個列舉本身不碰畫面（圖示另外用 [icon] 拿），單元測試可以直接用。
 */
enum class Feature(val label: String, val blurb: String, val useCases: List<UseCase>) {
    /** 翻譯頁：打字、貼上，或用說的（語音輸入要語音辨識模型）。 */
    TRANSLATE("翻譯", "打字、貼上，或用說的", listOf(UseCase.CONVERSATION)),
    VISION("相機與螢幕", "對著字拍、選照片，或直接翻其他 App 的畫面", listOf(UseCase.CAMERA, UseCase.SCREEN)),
    LIVE("即時字幕", "影片、直播、現場的聲音邊聽邊翻", listOf(UseCase.LIVE_SUBTITLE)),
    VIDEO("影片轉字幕", "把整部影片做成字幕檔", listOf(UseCase.VIDEO_SUBTITLE));

    /** 這個功能在 [pack] 這個組合裡要的模型 id。 */
    fun ids(pack: ModelPack = Recommended.pack): List<String> = useCases.flatMap { Recommended.ids(it, pack) }.distinct()

    companion object {
        /** 這些功能合起來要的模型（重複的只算一次）。 */
        fun ids(features: Collection<Feature>, pack: ModelPack = Recommended.pack): List<String> =
            features.flatMap { it.ids(pack) }.distinct()
    }
}

val Feature.icon: ImageVector
    get() = when (this) {
        Feature.TRANSLATE -> Icons.Outlined.Translate
        Feature.VISION -> Icons.Outlined.CameraAlt
        Feature.LIVE -> Icons.Outlined.ClosedCaption
        Feature.VIDEO -> Icons.Outlined.Movie
    }

/**
 * 功能的勾選清單（第一次使用的第二步）。[ready]：已經都下載好的功能（顯示打勾，不用再選）。
 * [extra]：還沒勾的功能，照現在已經勾的來算，再勾它要「多」下載多少。功能之間會共用同一份內容，
 * 所以每一項的大小不能直接相加；合計由頁面最下面顯示，這裡只寫多勾一項的差額（會跟著勾選變）。
 */
@Composable
internal fun FeatureChecklist(
    selected: Set<Feature>,
    ready: Set<Feature>,
    extra: Map<Feature, Long>,
    onToggle: (Feature, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Feature.entries.forEach { f ->
            val ready = f in ready
            val checked = ready || f in selected
            val more = extra[f] ?: 0L
            CheckItem(
                f.label,
                checked = checked,
                onCheckedChange = { onToggle(f, it) },
                body = f.blurb,
                enabled = !ready,
                trailing = {
                    if (ready) {
                        Icon(Icons.Outlined.CheckCircle, "已就緒", tint = MaterialTheme.extended.success)
                    } else if (!checked) {
                        // 已經勾的不寫大小（算在最下面的合計裡）；沒勾的寫再勾它要多下載多少
                        Text(
                            if (more > 0) "＋${ModelManager.formatBytes(more)}" else "不用多下載",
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
