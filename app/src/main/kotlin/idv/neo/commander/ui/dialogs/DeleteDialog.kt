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
                "刪除 ${names.size} 個項目？",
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
                "刪除會進傳輸佇列依序執行。",
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                DialogButton("取消 (Esc)", hot = false, onClick = onCancel)
                Spacer(Modifier.width(6.dp))
                DialogButton("刪除 (Enter)", hot = true, onClick = onConfirm)
            }
        }
    }
}
