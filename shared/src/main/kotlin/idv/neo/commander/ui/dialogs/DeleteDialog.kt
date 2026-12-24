package idv.neo.commander.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.theme.LocalCommanderColors

@Composable
fun DeleteDialog(
    names: List<String>,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    DialogScrim(onCancel = onCancel) {
        Column(
            modifier = Modifier.width(420.dp)
                .background(colors.pane, RoundedCornerShape(6.dp))
                .border(1.dp, colors.line, RoundedCornerShape(6.dp))
                .onPreviewKeyEvent { event ->
                    when {
                        event.type == KeyEventType.KeyDown &&
                            (event.key == Key.Enter || event.key == Key.NumPadEnter) -> {
                            onConfirm(); true
                        }
                        event.type == KeyEventType.KeyDown && event.key == Key.Escape -> {
                            onCancel(); true
                        }
                        else -> false
                    }
                }
                .focusRequester(focusRequester)
                .focusable()
                .clickable { }
                .padding(14.dp),
        ) {
            BasicText(
                "確實要刪除這 ${names.size} 個檔案(夾)嗎？",
                style = TextStyle(color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            Spacer(Modifier.height(8.dp))
            names.take(8).forEach { name ->
                BasicText(
                    "• $name",
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                    modifier = Modifier.padding(vertical = 1.dp),
                )
            }
            if (names.size > 8) {
                BasicText(
                    "…共 ${names.size} 個項目",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
            }
            Spacer(Modifier.height(6.dp))
            BasicText(
                "非空資料夾會再逐一詢問；刪除進度可送後台。",
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                DialogButton("否 (Esc)", hot = false, onClick = onCancel)
                Spacer(Modifier.width(6.dp))
                DialogButton("是 (Enter)", hot = true, onClick = onConfirm)
            }
        }
    }
}

/** TC 非空資料夾再問：刪除/全部刪除/跳過/取消。 */
@Composable
fun NonEmptyDirDialog(
    name: String,
    onDelete: () -> Unit,
    onDeleteAll: () -> Unit,
    onSkip: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    DialogScrim(onCancel = onCancel) {
        Column(
            modifier = Modifier.width(460.dp)
                .background(colors.pane, RoundedCornerShape(6.dp))
                .border(1.dp, colors.line, RoundedCornerShape(6.dp))
                .clickable { }
                .padding(14.dp),
        ) {
            BasicText(
                "資料夾不是空的，要刪除它及其中所有檔案和子資料夾嗎？",
                style = TextStyle(color = colors.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold),
            )
            Spacer(Modifier.height(6.dp))
            BasicText(name, style = TextStyle(color = colors.muted, fontSize = 12.sp))
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                DialogButton("刪除", hot = true, onClick = onDelete)
                Spacer(Modifier.width(6.dp))
                DialogButton("全部刪除", hot = false, onClick = onDeleteAll)
                Spacer(Modifier.width(6.dp))
                DialogButton("跳過", hot = false, onClick = onSkip)
                Spacer(Modifier.weight(1f))
                DialogButton("取消", hot = false, onClick = onCancel)
            }
        }
    }
}
