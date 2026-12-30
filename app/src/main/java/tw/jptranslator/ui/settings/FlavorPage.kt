package tw.jptranslator.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.jptranslator.R
import tw.jptranslator.core.AppLog
import tw.jptranslator.core.Flavor
import tw.jptranslator.core.Flavors
import tw.jptranslator.service.AppShortcuts
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PrimaryActionBar
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.nav.LocalAppNav

/** 換個口味：桌面圖示和桌面名稱一起換。選好按「套用」才會換；「恢復櫻粉梅子」一按就換回預設。 */
@Composable
fun FlavorScreen() {
    val context = LocalContext.current.applicationContext
    val nav = LocalAppNav.current
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf(Flavors.current(context)) }
    var picked by rememberSaveable { mutableStateOf(current ?: Flavor.DEFAULT) }
    var busy by remember { mutableStateOf(false) }

    fun switchTo(next: Flavor) {
        busy = true
        scope.launch {
            // 換到一半離開這一頁也要做完：入口和捷徑要一起換好
            val result = withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    Flavors.apply(context, next)
                    AppShortcuts.publish(context)
                }
            }
            // 不管成不成功都以系統回報的為準
            current = Flavors.current(context)
            picked = current ?: next
            busy = false
            result.onSuccess {
                AppLog.i("設定", "桌面圖示換成 ${next.name}")
                messenger.show(context.getString(R.string.bento_success, context.getString(next.title)))
            }.onFailure {
                AppLog.e("設定", "換桌面圖示失敗", it)
                messenger.show(context.getString(R.string.bento_error))
            }
        }
    }
    FlavorPage(current, picked, busy, onPick = { picked = it }, onApply = { switchTo(picked) }, onReset = { switchTo(Flavor.DEFAULT) }, onBack = nav.back)
}

/** 這一頁的畫面（拿狀態就能畫）。[current]：現在用的口味，看不出來是 null。[picked]：選了還沒套用的那一個。 */
@Composable
internal fun FlavorPage(
    current: Flavor?,
    picked: Flavor,
    busy: Boolean,
    onPick: (Flavor) -> Unit,
    onApply: () -> Unit,
    onReset: () -> Unit,
    onBack: () -> Unit,
) {
    SubPage(
        stringResource(R.string.bento_title),
        onBack = onBack,
        bottomBar = {
            PrimaryActionBar(aboveNavBar = true) {
                OutlinedButton(onReset, Modifier.weight(1f), enabled = !busy && current != Flavor.DEFAULT) {
                    Text(stringResource(R.string.bento_reset), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(onApply, Modifier.weight(1f), enabled = !busy && picked != current) { Text(stringResource(R.string.bento_apply)) }
            }
        },
    ) {
        HelpText(stringResource(R.string.bento_hint), Modifier.padding(horizontal = PagePadding + 8.dp))
        SettingsGroup(
            footer = "有些手機的桌面要等幾秒才會更新。如果原本放在桌面上的圖示不見了，從所有應用程式的清單再拉一次就好。",
        ) {
            Column(Modifier.selectableGroup()) {
                Flavor.entries.forEachIndexed { i, flavor ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = PagePadding + 56.dp + 16.dp))
                    FlavorRow(flavor, selected = flavor == picked, inUse = flavor == current, enabled = !busy, onClick = { onPick(flavor) })
                }
            }
        }
    }
}

/** 一種口味：圖示、名稱（使用中的加標記）、一句說明、桌面上會顯示的名稱、圓鈕。整列都可以點。 */
@Composable
private fun FlavorRow(flavor: Flavor, selected: Boolean, inUse: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.background(scheme.secondaryContainer.copy(alpha = 0.5f)) else Modifier)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = PagePadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlavorIcon(flavor, 56.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(flavor.title), style = MaterialTheme.typography.titleMedium)
                if (inUse) {
                    Surface(color = scheme.primary, contentColor = scheme.onPrimary, shape = CircleShape) {
                        Text(
                            stringResource(R.string.bento_current),
                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
            Text(stringResource(flavor.note), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            Text("桌面名稱：${stringResource(flavor.launcherName)}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
}

/** 照啟動器的畫法畫出圖示：108dp 的圖層只露出中間 72dp，裁成圓形。 */
@Composable
internal fun FlavorIcon(flavor: Flavor, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(colorResource(flavor.background)), contentAlignment = Alignment.Center) {
        Image(painterResource(flavor.foreground), null, Modifier.requiredSize(size * 1.5f))
    }
}
