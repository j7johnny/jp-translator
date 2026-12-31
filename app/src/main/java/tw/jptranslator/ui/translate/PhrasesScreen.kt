package tw.jptranslator.ui.translate

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import tw.jptranslator.ui.components.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import tw.jptranslator.App
import tw.jptranslator.core.Lang
import tw.jptranslator.core.Phrase
import tw.jptranslator.core.Phrases
import tw.jptranslator.ui.components.BigTextDialog
import tw.jptranslator.ui.components.HelpText
import tw.jptranslator.ui.components.LocalMessenger
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.SettingsGroup
import tw.jptranslator.ui.components.SubPage
import tw.jptranslator.ui.nav.LocalAppNav
import tw.jptranslator.ui.theme.forLang

/** 常用句的資料是「中文＋外語＋拼音」，外語目前是這個語言（見 [Phrases]）。 */
private val PHRASE_LANG = Lang.JA

/**
 * 常用句（「更多 → 常用句」，翻譯頁標題列也有捷徑）：選分類，點一句就放大給對方看並念出來。
 * 內容是內建的，不用模型、不用網路、不用任何權限。
 */
@Composable
fun PhrasesScreen() {
    val nav = LocalAppNav.current
    val g = App.graph
    val messenger = LocalMessenger.current
    val scope = rememberCoroutineScope()
    var category by rememberSaveable { mutableStateOf(Phrases.categories.first().name) }
    var shown by remember { mutableStateOf<Phrase?>(null) }
    var speaking by remember { mutableStateOf<Job?>(null) }

    SubPage("常用句", onBack = nav.back) {
        PhrasesContent(
            category = category,
            onCategory = { category = it },
            onPick = { p ->
                shown = p
                // 換一句時前一句不用念完
                speaking?.cancel()
                speaking = scope.launch {
                    // 只有真的沒有語音資料時才提示；放大的字照樣看得到
                    if (!g.speaker.isAvailable(PHRASE_LANG)) {
                        messenger.show("手機沒有${PHRASE_LANG.label}的語音，請到系統設定的「文字轉語音」下載語音資料")
                    } else {
                        g.speaker.speak(p.ja, PHRASE_LANG)
                    }
                }
            },
        )
    }

    shown?.let { p ->
        BigTextDialog(p.ja, PHRASE_LANG, "${p.zh}\n${p.romaji}", PHRASE_LANG.other) {
            shown = null
            speaking?.cancel()
        }
    }
}

/**
 * 常用句頁的內容：上面一排分類（放不下可以左右滑），下面一句一列。[category] 是選中的分類名稱。
 */
@Composable
internal fun PhrasesContent(category: String, onCategory: (String) -> Unit, onPick: (Phrase) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val current = Phrases.categories.firstOrNull { it.name == category } ?: Phrases.categories.first()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HelpText("點一句會放大給對方看並念出來，不用網路也能用。", Modifier.padding(horizontal = PagePadding))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = PagePadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Phrases.categories.forEach { c ->
                FilterChip(selected = c.name == current.name, onClick = { onCategory(c.name) }, label = { Text(c.name) })
            }
        }
        SettingsGroup {
            current.items.forEachIndexed { i, p ->
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                ListItem(
                    // 找句子的人看中文，所以中文在上；給對方看的外語在下面
                    headlineContent = { Text(p.zh, style = MaterialTheme.typography.bodyLarge.forLang(PHRASE_LANG.other)) },
                    supportingContent = {
                        Column {
                            Text(p.ja, style = MaterialTheme.typography.titleMedium.forLang(PHRASE_LANG), color = scheme.onSurface)
                            Text(p.romaji, style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        }
                    },
                    modifier = Modifier.clickable(onClickLabel = "放大並念出來") { onPick(p) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
    }
}
