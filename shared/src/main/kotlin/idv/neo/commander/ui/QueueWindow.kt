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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.model.TaskStatusUi
import idv.neo.commander.model.TaskUi
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.utils.formatEta
import idv.neo.commander.utils.formatSpeed
import idv.neo.commander.utils.grouped

/** 速度取樣：上次時間/已傳量 + EMA 平滑後的 bytes/秒。 */
private data class SpeedSample(
    val atMillis: Long,
    val transferred: Long,
    val bytesPerSec: Double,
)

/**
 * 非同步背景傳輸佇列浮動視窗（TC Background Transfer Manager）：
 * 目前檔案、速度（KB/秒）、剩餘時間、百分比、copy:/move: 任務清單、
 * +/- 調整佇列順序、暫停/繼續、速度限制、取消單一任務、清除已完成、
 * 收合或隱藏（有新任務自動再出現）。
 */
@Composable
fun QueueFloatingWindow(
    tasks: List<TaskUi>,
    paused: Boolean,
    collapsed: Boolean,
    speedLimitKbps: Long?,
    onToggleCollapsed: () -> Unit,
    onHide: () -> Unit,
    onPauseResume: () -> Unit,
    onCancelTask: (Long) -> Unit,
    onMoveTask: (Long, Boolean) -> Unit,
    onSetSpeedLimit: (Long?) -> Unit,
    onClearFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalCommanderColors.current
    val running = tasks.count { it.status is TaskStatusUi.Running }
    val queued = tasks.count { it.status is TaskStatusUi.Queued }
    val failed = tasks.count { it.status is TaskStatusUi.Failed }
    val current = tasks.firstOrNull { it.status is TaskStatusUi.Running }

    // 速度/剩餘時間由 progress 取樣推算（core 只回已傳量）。
    val samples = remember { mutableStateMapOf<Long, SpeedSample>() }
    LaunchedEffect(tasks) {
        val now = System.currentTimeMillis()
        for (task in tasks) {
            if (task.status !is TaskStatusUi.Running) continue
            val prev = samples[task.id]
            if (prev == null) {
                samples[task.id] = SpeedSample(now, task.transferred, 0.0)
            } else if (now - prev.atMillis >= 200 && task.transferred >= prev.transferred) {
                val instant = (task.transferred - prev.transferred) * 1000.0 /
                    (now - prev.atMillis)
                val ema = if (prev.bytesPerSec <= 0) instant
                else prev.bytesPerSec * 0.7 + instant * 0.3
                samples[task.id] = SpeedSample(now, task.transferred, ema)
            }
        }
        samples.keys.retainAll(tasks.mapTo(HashSet()) { it.id })
    }
    val currentSpeed = current?.let { samples[it.id]?.bytesPerSec } ?: 0.0
    val currentEta: Long? = current?.let { task ->
        val total = task.total
        if (total != null && currentSpeed > 0 && total > task.transferred) {
            ((total - task.transferred) / currentSpeed).toLong()
        } else {
            null
        }
    }

    var limitText by remember(speedLimitKbps) {
        mutableStateOf(speedLimitKbps?.toString() ?: "")
    }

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
                if (speedLimitKbps != null) append(" · 限速 ${grouped(speedLimitKbps)} KB/秒")
            },
            style = TextStyle(color = colors.muted, fontSize = 11.sp),
        )
        if (current != null) {
            val percent = current.percent
            BasicText(
                buildString {
                    append("目前：${current.kind.title()}")
                    append("　速度 ${formatSpeed(currentSpeed)}")
                    append("　剩餘 ${currentEta?.let { formatEta(it) } ?: "--:--"}")
                    if (percent != null) append("　${(percent * 100).toInt()}%")
                    append("（${grouped(current.transferred)}")
                    current.total?.let { append(" / ${grouped(it)}") }
                    append(" bytes）")
                },
                style = TextStyle(color = colors.ink, fontSize = 11.sp),
                maxLines = 2,
            )
        }
        if (!collapsed) {
            Spacer(Modifier.height(4.dp))
            Column(
                modifier = Modifier.heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                tasks.forEach { task ->
                    QueueTaskRow(
                        task = task,
                        speedBytesPerSec = samples[task.id]?.bytesPerSec ?: 0.0,
                        onCancelTask = onCancelTask,
                        onMoveTask = onMoveTask,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Chip(
                    if (paused) "▶ 繼續傳輸" else "⏸ 暫停",
                    highlighted = paused,
                    onClick = onPauseResume,
                )
                Chip("清除已完成", highlighted = false, onClick = onClearFinished)
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Chip(
                    if (speedLimitKbps != null) "☑ 速度限制" else "☐ 速度限制",
                    highlighted = speedLimitKbps != null,
                    onClick = {
                        if (speedLimitKbps != null) {
                            onSetSpeedLimit(null)
                        } else {
                            limitText.toLongOrNull()?.takeIf { it > 0 }
                                ?.let { onSetSpeedLimit(it) }
                        }
                    },
                )
                BasicTextField(
                    value = limitText,
                    onValueChange = { limitText = it.filter { ch -> ch.isDigit() } },
                    singleLine = true,
                    textStyle = TextStyle(color = colors.ink, fontSize = 12.sp),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.width(80.dp)
                        .background(colors.header, RoundedCornerShape(4.dp))
                        .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                Spacer(Modifier.width(4.dp))
                BasicText(
                    "KB/秒",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
                Spacer(Modifier.width(4.dp))
                Chip("套用", highlighted = false) {
                    onSetSpeedLimit(limitText.toLongOrNull()?.takeIf { it > 0 })
                }
            }
        }
    }
}

@Composable
fun QueueTaskRow(
    task: TaskUi,
    speedBytesPerSec: Double,
    onCancelTask: (Long) -> Unit,
    onMoveTask: (Long, Boolean) -> Unit,
) {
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
                    "${(percent * 100).toInt()}%\n${formatSpeed(speedBytesPerSec)}"
                task.status is TaskStatusUi.Running ->
                    "${grouped(task.transferred)} bytes"
                task.status is TaskStatusUi.Failed -> "失敗"
                else -> task.status.label()
            },
            style = TextStyle(
                color = if (failedMessage != null) Color(0xFFC62828) else colors.muted,
                fontSize = 11.sp,
            ),
            modifier = Modifier.width(86.dp),
        )
        if (task.status is TaskStatusUi.Queued) {
            Chip("+", highlighted = false) { onMoveTask(task.id, true) }
            Chip("−", highlighted = false) { onMoveTask(task.id, false) }
        }
        if (task.status is TaskStatusUi.Queued || task.status is TaskStatusUi.Running) {
            Chip("取消", highlighted = false, onClick = { onCancelTask(task.id) })
        }
    }
}
