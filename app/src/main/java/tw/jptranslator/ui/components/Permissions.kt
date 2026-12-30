package tw.jptranslator.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import tw.jptranslator.ui.theme.extended

/** 一項權限現在的狀態。 */
enum class PermissionState {
    /** 還沒允許：顯示〔去允許〕。 */
    NEEDED,
    GRANTED,

    /** 沒辦法事先允許，按開始時系統才會問（擷取螢幕）。不擋住這一頁。 */
    ASK_AT_START,

    /** 不給也能用（例如影片轉字幕的通知）。不擋住這一頁，但還是有〔去允許〕。 */
    OPTIONAL,
}

/**
 * 一項權限：名稱、為什麼需要（一句話，說的是使用者得到什麼）、現在的狀態、〔去允許〕要做的事。
 */
class PermissionNeed(
    val icon: ImageVector,
    val name: String,
    val why: String,
    val state: PermissionState,
    val onGrant: () -> Unit = {},
) {
    /** 還沒允許、而且沒有它就不能用。 */
    val blocking: Boolean get() = state == PermissionState.NEEDED
}

/** 還有沒有擋住這一頁的權限（有的話整頁換成 [PermissionGuide]，不顯示操作畫面）。 */
fun List<PermissionNeed>.blocked(): Boolean = any { it.blocking }

/**
 * 每次回到這個畫面就加一（從系統設定允許完回來時用它重新檢查權限）：
 * `val tick = rememberResumeTick(); val ok = remember(tick) { 檢查權限 }`
 */
@Composable
fun rememberResumeTick(): Int {
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return tick
}

/**
 * 權限引導（設計規格 S12）：這個功能要哪些權限，一項一張卡，寫為什麼需要、現在的狀態。
 * 全部允許之前，這一頁只顯示它（放在 [FeaturePage] 的內容裡，吃掉 [padding]）。
 *
 * [lead]：最上面一句，說允許之後可以做什麼。[footer]：最下面一句，說資料怎麼處理、這個 App 不會要哪些權限。
 */
@Composable
fun PermissionGuide(
    lead: String,
    needs: List<PermissionNeed>,
    footer: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PagePadding, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(lead, style = MaterialTheme.typography.titleMedium)
        needs.forEach { PermissionCard(it) }
        Text(footer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 一張權限卡：圖示、名稱、為什麼需要；右邊是狀態（〔去允許〕／已允許／開始時詢問）。 */
@Composable
fun PermissionCard(need: PermissionNeed, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = scheme.surfaceContainerLow) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(need.icon, null, Modifier.size(24.dp), tint = scheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(need.name, style = MaterialTheme.typography.titleSmall)
                Text(need.why, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            when (need.state) {
                PermissionState.NEEDED, PermissionState.OPTIONAL -> FilledTonalButton(onClick = need.onGrant) { Text("去允許") }
                PermissionState.GRANTED -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CheckCircle, null, Modifier.size(18.dp), tint = MaterialTheme.extended.success)
                    Spacer(Modifier.width(4.dp))
                    Text("已允許", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.extended.success)
                }
                PermissionState.ASK_AT_START -> Text("開始時詢問", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
            }
        }
    }
}
