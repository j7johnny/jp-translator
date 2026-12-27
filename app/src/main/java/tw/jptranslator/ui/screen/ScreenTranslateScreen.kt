package tw.jptranslator.ui.screen

import androidx.compose.runtime.Composable
import tw.jptranslator.ui.components.FeaturePage
import tw.jptranslator.ui.components.EmptyState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Construction
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import tw.jptranslator.ui.camera.CameraViewModel

@Composable
internal fun Todo(title: String) {
    FeaturePage(title) { padding -> EmptyState(Icons.Outlined.Construction, "$title（重做中）", Modifier.padding(padding)) }
}

@Composable
fun ScreenTranslateScreen(vm: CameraViewModel, autoStart: Boolean = false, onAutoStartConsumed: () -> Unit = {}) = Todo("螢幕")
