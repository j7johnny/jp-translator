package tw.jptranslator.ui.translate

import tw.jptranslator.ui.components.display
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import tw.jptranslator.ui.components.Button
import androidx.compose.material3.MaterialTheme
import tw.jptranslator.ui.components.OutlinedButton
import androidx.compose.material3.Text
import tw.jptranslator.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import tw.jptranslator.models.ModelSlot
import tw.jptranslator.ui.components.PagePadding
import tw.jptranslator.ui.components.PermissionCard
import tw.jptranslator.ui.components.PermissionNeed
import tw.jptranslator.ui.components.PermissionState
import tw.jptranslator.ui.engine.SetupCard

// 按了麥克風之後可能出現的三種面板（設計規格 S2、S12）。打字和貼上都不會碰到它們。

/** 按麥克風時先要處理的事。 */
internal enum class SpeechSheet {
    /** 第一次用說的：說明語音還是 Beta，順便講為什麼要麥克風權限，一次講完。 */
    INTRO,

    /** 沒有麥克風權限（拒絕過，或說明看過了但還沒允許）。 */
    PERMISSION,

    /** 還缺語音辨識模型。 */
    MODEL,
}

/** 用說的要用到的模型：兩種語言的語音辨識。 */
internal val SPEECH_SLOTS = listOf(ModelSlot.ASR_JA, ModelSlot.ASR_ZH)

/**
 * 麥克風權限那一張卡（設計規格 S12）。[cloudSpeech]：使用者自己開了雲端語音辨識——聲音會送出去，說明要照實寫。
 */
internal fun micNeed(state: PermissionState, cloudSpeech: Boolean, onGrant: () -> Unit = {}) = PermissionNeed(
    icon = Icons.Outlined.Mic,
    name = "麥克風",
    why = if (cloudSpeech) {
        "聽你和對方說的話。你開了雲端語音辨識，聲音會送到你設定的服務辨識；App 不會錄下來。"
    } else {
        "聽你和對方說的話。聲音只在手機裡辨識，不會錄下來。"
    },
    state = state,
    onGrant = onGrant,
)

@Composable
private fun SheetColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = PagePadding).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

/**
 * 第一次按麥克風：說明語音輸入還是 Beta，以及為什麼要麥克風權限。
 * [micGranted]：權限已經有了（以前別的功能要過），按鈕就只寫「開始」。
 */
@Composable
internal fun SpeechIntroContent(micGranted: Boolean, cloudSpeech: Boolean, onLater: () -> Unit, onStart: () -> Unit) {
    SheetColumn {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("用說的", style = MaterialTheme.typography.titleLarge.display("用說的"))
            BetaBadge()
        }
        Text(
            "語音輸入還沒有經過足夠的實際對話驗證，聽錯、翻錯都有可能。重要的事請再確認一次。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PermissionCard(micNeed(if (micGranted) PermissionState.GRANTED else PermissionState.ASK_AT_START, cloudSpeech))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            OutlinedButton(onClick = onLater) { Text("先不要") }
            Button(onClick = onStart) { Text(if (micGranted) "開始" else "允許並開始") }
        }
    }
}

/** 沒有麥克風權限時按了麥克風：說明少了它會怎樣，[onGrant] 去允許（系統不再詢問時由外面帶去系統設定）。 */
@Composable
internal fun MicPermissionContent(cloudSpeech: Boolean, onGrant: () -> Unit, onLater: () -> Unit) {
    SheetColumn {
        Text("用說的需要麥克風", style = MaterialTheme.typography.titleLarge.display("用說的需要麥克風"))
        Text(
            "沒有麥克風權限就聽不到說話。打字、貼上和常用句照樣可以用。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PermissionCard(micNeed(PermissionState.NEEDED, cloudSpeech, onGrant))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onLater) { Text("先不要") }
        }
    }
}

/** 還缺語音辨識模型時按了麥克風：說明缺什麼，當場下載（準備卡）；也可以去「下載內容」看全部。 */
@Composable
internal fun SpeechModelContent(onDownloads: () -> Unit, onClose: () -> Unit) {
    SheetColumn {
        Text("還缺語音辨識模型", style = MaterialTheme.typography.titleLarge.display("還缺語音辨識模型"))
        Text(
            "用說的要先下載語音辨識模型，下載後不用網路也聽得懂。打字和貼上不受影響。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SetupCard(slots = SPEECH_SLOTS)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = onDownloads) { Text("去下載內容") }
            TextButton(onClick = onClose) { Text("關閉") }
        }
    }
}
