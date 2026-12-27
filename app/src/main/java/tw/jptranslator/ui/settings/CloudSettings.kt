package tw.jptranslator.ui.settings

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import tw.jptranslator.core.Settings


@Composable
internal fun CloudSection(s: Settings) { Text("雲端服務（重做中）") }

@Composable
internal fun CloudAsrSection(s: Settings) { Text("雲端語音辨識（重做中）") }
