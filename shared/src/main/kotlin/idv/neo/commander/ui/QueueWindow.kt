package idv.neo.commander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.model.TaskStatusUi
import idv.neo.commander.model.TaskUi
import idv.neo.commander.theme.LocalCommanderColors

/**
 * 非同步背景傳輸佇列浮動視窗：顯示正在進行與佇列中的任務、進度條、取消
 * 單一任務、清除已完成、收合或隱藏（有新任務自動再出現）。
 */
@Composable
fun QueueFloatingWindow(
    tasks: List<TaskUi>,
    paused: Boolean,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onHide: () -> Unit,
    onPauseResume: () -> Unit,
    onCancelTask: (Long) -> Unit,
    onClearFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalCommanderColors.current
    val running = tasks.count { it.status is TaskStatusUi.Running }
    val queued = tasks.count { it.status is TaskStatusUi.Queued }
    val failed = tasks.count { it.status is TaskStatusUi.Failed }
    Column(
        modifier = modifier
            .background(colors.pane, RoundedCornerShape(6.dp))
            .border(1.dp, colors.line, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                "Background Transfer Manager",
                style = TextStyle(
                    color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                ),
                modifier = Modifier.weight(1f),
            )
            Chip(if (collapsed) "展開" else "收合", highlighted = false, onClick = onToggleCollapsed)
            Chip("✕", highlighted = false, onClick = onHide)
        }
        BasicText(
            buildString {
                append("傳輸中 $running · 佇列中 $queued")
                if (failed > 0) append(" · 失敗 $failed")
                if (paused) append(" · 已暫停")
            },
            style = TextStyle(color = colors.muted, fontSize = 11.sp),
        )
        if (!collapsed) {
            Spacer(Modifier.height(4.dp))
            Column(
                modifier = Modifier.heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                tasks.forEach { task -> QueueTaskRow(task, onCancelTask) }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Chip(
                    if (paused) "▶ 繼續傳輸" else "⏸ 暫停佇列",
                    highlighted = paused,
                    onClick = onPauseResume,
                )
                Chip("清除已完成", highlighted = false, onClick = onClearFinished)
            }
        }
    }
}

@Composable
fun QueueTaskRow(task: TaskUi, onCancelTask: (Long) -> Unit) {
    val colors = LocalCommanderColors.current
    val percent = task.percent
    val failedMessage = (task.status as? TaskStatusUi.Failed)?.message
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            BasicText(
                "#${task.id} ${task.kind.title()}",
                style = TextStyle(color = colors.ink, fontSize = 12.sp),
                maxLines = 1,
            )
            Spacer(Modifier.height(2.dp))
            Box(
                modifier = Modifier.fillMaxWidth().height(10.dp)
                    .background(colors.header, RoundedCornerShape(5.dp))
                    .border(1.dp, colors.line, RoundedCornerShape(5.dp)),
            ) {
                Box(
                    modifier = Modifier.fillMaxHeight()
                        .fillMaxWidth((percent ?: 0f).coerceIn(0f, 1f))
                        .background(
                            if (failedMessage != null) Color(0xFFC62828) else colors.progress,
                            RoundedCornerShape(5.dp),
                        ),
                )
            }
            if (failedMessage != null) {
                BasicText(
                    "失敗：$failedMessage",
                    style = TextStyle(color = Color(0xFFC62828), fontSize = 11.sp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        BasicText(
            when {
                task.status is TaskStatusUi.Running && percent != null ->
                    "${(percent * 100).toInt()}%"
                task.status is TaskStatusUi.Running ->
                    "${task.transferred} bytes"
                task.status is TaskStatusUi.Failed -> "失敗"
                else -> task.status.label()
            },
            style = TextStyle(
                color = if (failedMessage != null) Color(0xFFC62828) else colors.muted,
                fontSize = 11.sp,
            ),
            modifier = Modifier.width(72.dp),
        )
        if (task.status is TaskStatusUi.Queued || task.status is TaskStatusUi.Running) {
            Chip("取消", highlighted = false, onClick = { onCancelTask(task.id) })
        }
    }
}
