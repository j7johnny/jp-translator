package tw.jptranslator.ui.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.jptranslator.core.CrashReporter

/** 顯示當機紀錄，可以複製或分享給開發者。 */
@Composable
fun CrashReportDialog(
    reports: List<CrashReporter.Report>,
    title: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val text = reports.joinToString("\n\n──────────\n\n") { "【${it.title}】\n${it.text}" }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(
                    "請按「複製」或「分享」，把下面的內容傳給開發者，方便找出問題。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                SelectionContainer {
                    // 畫面上只顯示前面一段，太長的文字會讓對話框卡住；複製、分享時給完整內容
                    Text(
                        if (text.length > 12_000) text.take(12_000) + "\n…（以下省略，按「複製」可取得完整內容）" else text,
                        modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                    )
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { copy(context, text) }) { Text("複製") }
                TextButton(onClick = { share(context, text) }) { Text("分享") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("關閉") } },
    )
}

private fun copy(context: Context, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText("旅日翻譯當機紀錄", text.take(100_000)))
    Toast.makeText(context, "已複製", Toast.LENGTH_SHORT).show()
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "旅日翻譯當機紀錄")
        putExtra(Intent.EXTRA_TEXT, text.take(100_000))
    }
    runCatching { context.startActivity(Intent.createChooser(send, "分享當機紀錄").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
