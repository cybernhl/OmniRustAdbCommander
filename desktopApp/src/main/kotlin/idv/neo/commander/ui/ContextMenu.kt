package idv.neo.commander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.theme.LocalCommanderColors

/** 右鍵選單動作（TC 檔案右鍵選單）。 */
enum class ContextAction {
    Copy, Move, QueueCopy, QueueMove, Rename, Delete, Mkdir, Reload
}

/**
 * 右鍵（secondary）按下偵測：在 Initial pass 攔截並 consume，
 * 不干擾左鍵 clickable 與拖放；回報按下位置（相對本元件）。
 */
fun Modifier.onSecondaryClick(onClick: (Offset) -> Unit): Modifier =
    pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Press &&
                    event.buttons.isSecondaryPressed
                ) {
                    event.changes.forEach { it.consume() }
                    event.changes.firstOrNull()?.let { onClick(it.position) }
                }
            }
        }
    }

@Composable
fun ContextMenuOverlay(
    offset: IntOffset,
    items: List<Pair<String, ContextAction?>>,
    onAction: (ContextAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    // 點外面關閉：透明全窗格層在選單下，選單自己吃點擊。
    Box(
        modifier = Modifier.fillMaxSize()
            .clickable { onDismiss() }
            .onSecondaryClick { onDismiss() },
    )
    Column(
        modifier = Modifier.offset { offset }
            .width(248.dp)
            .background(colors.pane, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .clickable { }
            .padding(vertical = 3.dp),
    ) {
        items.forEach { (label, action) ->
            if (action == null) {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp)
                        .height(1.dp).background(colors.line)
                )
            } else {
                BasicText(
                    label,
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth()
                        .clickable { onAction(action) }
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }
    }
}
