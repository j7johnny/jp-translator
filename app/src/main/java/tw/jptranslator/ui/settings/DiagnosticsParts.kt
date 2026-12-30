package tw.jptranslator.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import tw.jptranslator.ui.components.PagePadding

/*
 * 「診斷與實驗」頁的三個區塊（測速、自我測試、實驗）共用的小零件。
 * 這一頁是開發、除錯用的，資訊比其他設定頁密；但一樣包在 SettingsGroup 裡、只用 Material 元件。
 */

/** 等寬數字：一欄數字上下才對得齊。 */
internal val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

/** SettingsGroup 裡自己排的內容（文字、按鈕列、表格）用的邊距。 */
internal val GroupContent = Modifier.padding(horizontal = PagePadding, vertical = 8.dp)

/** 區塊開頭的一句話：這是做什麼的。 */
@Composable
internal fun GroupIntro(text: String) {
    Text(
        text,
        Modifier.fillMaxWidth().then(GroupContent),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * 區塊的主要動作：沒在跑時是一顆「開始」（跑過了就是 [startLabel] 傳進來的「再測一次」）＋「複製結果」；
 * 跑的時候換成「停止」。[onCopy] 是 null 表示還沒有結果可以複製。
 */
@Composable
internal fun RunActions(
    running: Boolean,
    startLabel: String,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    enabled: Boolean = true,
    onCopy: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().then(GroupContent),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (running) {
            OutlinedButton(onClick = onCancel) {
                Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("停止")
            }
        } else {
            Button(onClick = onStart, enabled = enabled) {
                Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(startLabel)
            }
            if (onCopy != null) CopyButton("複製結果", onCopy)
        }
    }
}

@Composable
internal fun CopyButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier) {
        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

/** 執行中：一行「現在做到哪」＋進度條。[fraction] 是 null 表示不知道還要多久。 */
@Composable
internal fun RunProgress(text: String, fraction: Float?) {
    Column(Modifier.fillMaxWidth().then(GroupContent), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium.tabular)
        if (fraction == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * 結果的一列：標籤靠左、數字靠右。[note] 是數字下面小一號的補充（「比上次快 12%」）。
 * 數字太長會在右半邊換行，標籤不會被擠掉。
 */
@Composable
internal fun ValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    strong: Boolean = false,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(modifier.fillMaxWidth().padding(horizontal = PagePadding, vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium.tabular,
                fontWeight = if (strong) FontWeight.SemiBold else null,
                color = valueColor,
                textAlign = TextAlign.End,
            )
            if (!note.isNullOrEmpty()) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall.tabular,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

/** 放進剪貼簿。回饋（「已複製」）由呼叫的地方用 messenger 顯示。 */
internal fun copyToClipboard(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
}
