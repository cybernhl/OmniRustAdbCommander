package idv.neo.commander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.theme.LocalCommanderColors

@Composable
fun FKeyBar(
    onView: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onMkdir: () -> Unit,
    onDelete: () -> Unit,
    onExit: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    val keys = listOf(
        "F3 View" to onView,
        "F4 Edit" to onEdit,
        "F5 Copy" to onCopy,
        "F6 Move" to onMove,
        "F7 NewFolder" to onMkdir,
        "F8 Delete" to onDelete,
        "Alt+F4 Exit" to onExit,
    )
    Row(modifier = Modifier.fillMaxWidth().background(colors.bg)) {
        keys.forEachIndexed { index, (label, action) ->
            Box(
                modifier = Modifier.weight(1f)
                    .padding(end = if (index == keys.lastIndex) 0.dp else 2.dp)
                    .background(colors.button)
                    .border(1.dp, colors.line)
                    .clickable { action() }
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                )
            }
        }
    }
}
