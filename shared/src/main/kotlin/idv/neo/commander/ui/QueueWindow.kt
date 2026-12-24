package idv.neo.commander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.model.TaskKindUi
import idv.neo.commander.model.TaskStatusUi
import idv.neo.commander.model.TaskUi
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.ui.dialogs.DialogButton
import idv.neo.commander.ui.dialogs.DialogScrim
import idv.neo.commander.utils.formatEta
import idv.neo.commander.utils.formatSpeed
import idv.neo.commander.utils.grouped

/** 前景傳輸批次：F5/F6 確定（或刪除確認）加入的一批任務，進度對話框追蹤它。 */
data class ForegroundBatch(
    val taskIds: Set<Long>,
    /** 動作名：複製 / 移動 / 刪除 / 上傳。 */
    val verb: String,
)

/** 批次統計：整體進度只計已知 total 的任務（資料夾展開後逐檔回報）。 */
data class BatchStats(
    val current: TaskUi?,
    val doneCount: Int,
    val totalCount: Int,
    val transferred: Long,
    val totalBytes: Long,
    val allDone: Boolean,
) {
    val overallPercent: Float?
        get() = if (totalBytes > 0) {
            (transferred.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
}

fun batchStats(batch: ForegroundBatch, tasks: List<TaskUi>): BatchStats {
    val mine = tasks.filter { it.id in batch.taskIds }
    val done = mine.count {
        it.status is TaskStatusUi.Finished ||
            it.status is TaskStatusUi.Failed ||
            it.status is TaskStatusUi.Cancelled
    }
    return BatchStats(
        current = mine.firstOrNull { it.status is TaskStatusUi.Running }
            ?: mine.firstOrNull { it.status is TaskStatusUi.Queued },
        doneCount = done,
        totalCount = batch.taskIds.size,
        transferred = mine.sumOf { it.transferred },
        totalBytes = mine.sumOf { it.total ?: 0L },
        allDone = batch.taskIds.isNotEmpty() && done >= batch.taskIds.size,
    )
}

private data class SpeedSample(val atMillis: Long, val transferred: Long, val bytesPerSec: Double)

/** 由 progress 取樣推算各任務速度（core 只回已傳量）。 */
@Composable
private fun rememberSpeedSamples(tasks: List<TaskUi>): Map<Long, Double> {
    val samples = remember { mutableStateMapOf<Long, SpeedSample>() }
    LaunchedEffect(tasks) {
        val now = System.currentTimeMillis()
        for (task in tasks) {
            if (task.status !is TaskStatusUi.Running) continue
            val prev = samples[task.id]
            if (prev == null) {
                samples[task.id] = SpeedSample(now, task.transferred, 0.0)
            } else if (now - prev.atMillis >= 200 && task.transferred >= prev.transferred) {
                val instant = (task.transferred - prev.transferred) * 1000.0 / (now - prev.atMillis)
                val ema = if (prev.bytesPerSec <= 0) instant
                else prev.bytesPerSec * 0.7 + instant * 0.3
                samples[task.id] = SpeedSample(now, task.transferred, ema)
            }
        }
        samples.keys.retainAll(tasks.mapTo(HashSet()) { it.id })
    }
    return samples.mapValues { it.value.bytesPerSec }
}

@Composable
private fun ProgressBar(percent: Float?, failed: Boolean = false, height: Dp = 14.dp) {
    val colors = LocalCommanderColors.current
    Box(
        modifier = Modifier.fillMaxWidth().height(height)
            .background(colors.header, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp)),
    ) {
        Box(
            modifier = Modifier.fillMaxHeight()
                .fillMaxWidth((percent ?: 0f).coerceIn(0f, 1f))
                .background(
                    if (failed) Color(0xFFC62828) else colors.progress,
                    RoundedCornerShape(4.dp),
                ),
        )
    }
}

/** 浮動視窗標題列：按住拖曳移動，右側 ✕ 隱藏。 */
@Composable
private fun DraggableTitleBar(title: String, onDrag: (Offset) -> Unit, onHide: () -> Unit) {
    val colors = LocalCommanderColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
            .background(colors.header, RoundedCornerShape(4.dp))
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount)
                }
            }
            .padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        BasicText(
            title,
            style = TextStyle(color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold),
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        Chip("✕", highlighted = false, onClick = onHide)
    }
}

/**
 * TC Background Transfer Manager：一個視窗，上半目前檔案進度
 * （檔名、進度條、速度、剩餘時間、百分比），下半佇列清單
 * （copy:/move: 行，依放入時間順序，不重新排序），底部
 * +（加任務選單）/ -（移除選定任務）/ 暫停（變開始）/ 速度限制。
 * 標題列顯示目前任務名；可拖曳、可拉大縮小（右下角）、可隱藏叫回。
 * 任何時間（傳輸中、暫停中）都可追加任務。
 */
@Composable
fun BtmWindow(
    tasks: List<TaskUi>,
    paused: Boolean,
    speedLimitKbps: Long?,
    failedNotice: String?,
    onPauseResume: () -> Unit,
    onAddSelected: (move: Boolean) -> Unit,
    onRemoveTask: (Long) -> Unit,
    onSetSpeedLimit: (Long?) -> Unit,
    onDismissFailed: () -> Unit,
    onHide: () -> Unit,
    onDrag: (Offset) -> Unit,
    onResize: (Offset) -> Unit,
    listHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = LocalCommanderColors.current
    val current = tasks.firstOrNull { it.status is TaskStatusUi.Running }
    val speeds = rememberSpeedSamples(tasks)
    val currentSpeed = if (paused) 0.0 else current?.let { speeds[it.id] } ?: 0.0
    val currentEta: Long? = current?.let { task ->
        val total = task.total
        if (total != null && currentSpeed > 0 && total > task.transferred) {
            ((total - task.transferred) / currentSpeed).toLong()
        } else {
            null
        }
    }
    var limitText by remember(speedLimitKbps) { mutableStateOf(speedLimitKbps?.toString() ?: "") }
    var selectedTaskId by remember { mutableStateOf<Long?>(null) }
    var showAddMenu by remember { mutableStateOf(false) }
    if (selectedTaskId != null && tasks.none { it.id == selectedTaskId }) {
        selectedTaskId = null
    }

    Box(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .background(colors.pane, RoundedCornerShape(6.dp))
                .border(1.dp, colors.line, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            DraggableTitleBar(
                title = current?.kind?.title() ?: "Background Transfer Manager",
                onDrag = onDrag,
                onHide = onHide,
            )
            Spacer(Modifier.height(4.dp))
            if (current == null) {
                BasicText(
                    if (paused) "已暫停" else "目前沒有傳輸中的檔案",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
            } else {
                BasicText(
                    current.kind.title(),
                    style = TextStyle(color = colors.ink, fontSize = 11.sp),
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                ProgressBar(current.percent)
                BasicText(
                    buildString {
                        current.percent?.let { append("${(it * 100).toInt()}%　") }
                        append("速度 ${formatSpeed(currentSpeed)}")
                        append("　剩餘 ${currentEta?.let { formatEta(it) } ?: "--:--"}")
                        append("　${grouped(current.transferred)}")
                        current.total?.let { append(" / ${grouped(it)}") }
                        append(" bytes")
                        if (paused) append("　已暫停")
                    },
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
            }
            if (failedNotice != null) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicText(
                        failedNotice,
                        style = TextStyle(color = Color(0xFFC62828), fontSize = 11.sp),
                        modifier = Modifier.weight(1f),
                    )
                    Chip("知道了", highlighted = false, onClick = onDismissFailed)
                }
            }
            Spacer(Modifier.height(4.dp))
            Column(
                modifier = Modifier.fillMaxWidth().height(listHeight)
                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                if (tasks.isEmpty()) {
                    BasicText(
                        "佇列是空的",
                        style = TextStyle(color = colors.muted, fontSize = 11.sp),
                    )
                }
                tasks.forEach { task ->
                    val selected = task.id == selectedTaskId
                    BasicText(
                        task.kind.fullTitle() +
                            if (task.status is TaskStatusUi.Running) "　（傳輸中）" else "",
                        style = TextStyle(
                            color = if (selected) colors.onSelection else colors.ink,
                            fontSize = 11.sp,
                        ),
                        maxLines = 1,
                        modifier = Modifier.fillMaxWidth()
                            .background(if (selected) colors.selection else Color.Transparent)
                            .clickable { selectedTaskId = task.id }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }
            if (showAddMenu) {
                Spacer(Modifier.height(4.dp))
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .background(colors.header, RoundedCornerShape(4.dp))
                        .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                        .padding(4.dp),
                ) {
                    BasicText(
                        "添加選定的項目進行複製",
                        style = TextStyle(color = colors.ink, fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth()
                            .clickable { showAddMenu = false; onAddSelected(false) }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                    BasicText(
                        "添加選定的項目進行移動",
                        style = TextStyle(color = colors.ink, fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth()
                            .clickable { showAddMenu = false; onAddSelected(true) }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                    BasicText(
                        "添加網址進行下載（未支援）",
                        style = TextStyle(color = colors.muted, fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Chip("+", highlighted = showAddMenu) { showAddMenu = !showAddMenu }
                Chip("−", highlighted = false) {
                    selectedTaskId?.let { onRemoveTask(it) }
                }
                Chip(
                    if (paused) "開始" else "暫停",
                    highlighted = paused,
                    onClick = onPauseResume,
                )
                Spacer(Modifier.width(4.dp))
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
                    modifier = Modifier.width(64.dp)
                        .background(colors.header, RoundedCornerShape(4.dp))
                        .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                Spacer(Modifier.width(4.dp))
                BasicText("kB/s", style = TextStyle(color = colors.muted, fontSize = 11.sp))
                Spacer(Modifier.width(4.dp))
                Chip("套用", highlighted = false) {
                    onSetSpeedLimit(limitText.toLongOrNull()?.takeIf { it > 0 })
                }
            }
        }
        // 右下角拉大縮小把手（清單高度跟著變）。
        Box(
            modifier = Modifier.align(Alignment.BottomEnd)
                .width(16.dp).height(16.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onResize(dragAmount)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            BasicText("◢", style = TextStyle(color = colors.muted, fontSize = 10.sp))
        }
    }
}

/**
 * TC 前景傳輸進度對話框（F5/F6 確定、刪除確認後）：雙進度條
 * （目前檔案＋整體）、檔案數 x/y、MB 數、暫停（變開始）/取消/後台(B)。
 */
@Composable
fun ForegroundProgressDialog(
    batch: ForegroundBatch,
    tasks: List<TaskUi>,
    paused: Boolean,
    onPauseResume: () -> Unit,
    onCancel: () -> Unit,
    onBackground: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    val stats = batchStats(batch, tasks)
    val current = stats.current
    val speeds = rememberSpeedSamples(tasks)
    val speed = if (paused) 0.0 else current?.let { speeds[it.id] } ?: 0.0
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    DialogScrim(onCancel = {}) {
        Column(
            modifier = Modifier.width(520.dp)
                .background(colors.pane, RoundedCornerShape(6.dp))
                .border(1.dp, colors.line, RoundedCornerShape(6.dp))
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.B) {
                        onBackground(); true
                    } else {
                        false
                    }
                }
                .focusRequester(focusRequester)
                .focusable()
                .clickable { }
                .padding(14.dp),
        ) {
            BasicText(
                "正在${batch.verb}",
                style = TextStyle(color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            Spacer(Modifier.height(8.dp))
            BasicText(
                current?.kind?.title() ?: "等待中…",
                style = TextStyle(color = colors.ink, fontSize = 12.sp),
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            ProgressBar(current?.percent)
            BasicText(
                buildString {
                    current?.percent?.let { append("目前檔案 ${(it * 100).toInt()}%　") }
                    append("速度 ${formatSpeed(speed)}")
                    if (paused) append("　已暫停")
                },
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
            Spacer(Modifier.height(8.dp))
            ProgressBar(stats.overallPercent)
            BasicText(
                buildString {
                    stats.overallPercent?.let { append("整體 ${(it * 100).toInt()}%　") }
                    append("${stats.doneCount}/${stats.totalCount} 個任務")
                    if (stats.totalBytes > 0) {
                        append(
                            "　${"%.1f".format(stats.transferred / 1048576.0)} / " +
                                "${"%.1f".format(stats.totalBytes / 1048576.0)} MB"
                        )
                    }
                },
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                DialogButton(if (paused) "開始" else "暫停", hot = paused, onClick = onPauseResume)
                Spacer(Modifier.width(6.dp))
                DialogButton("取消", hot = false, onClick = onCancel)
                Spacer(Modifier.weight(1f))
                DialogButton("後台 (B)", hot = false, onClick = onBackground)
            }
        }
    }
}

/**
 * 按「後台」後的小浮動視窗：標題帶百分比與動作、單進度條、暫停鈕，
 * 可拖曳；點 ⤢ 回前景對話框；批次完成自動消失（由呼叫端移除）。
 */
@Composable
fun BackgroundMiniWindow(
    batch: ForegroundBatch,
    tasks: List<TaskUi>,
    paused: Boolean,
    onPauseResume: () -> Unit,
    onExpand: () -> Unit,
    onDrag: (Offset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalCommanderColors.current
    val stats = batchStats(batch, tasks)
    val percent = stats.overallPercent ?: stats.current?.percent
    Column(
        modifier = modifier
            .background(colors.pane, RoundedCornerShape(6.dp))
            .border(1.dp, colors.line, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
                .background(colors.header, RoundedCornerShape(4.dp))
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount)
                    }
                }
                .padding(horizontal = 6.dp, vertical = 4.dp),
        ) {
            BasicText(
                buildString {
                    percent?.let { append("${(it * 100).toInt()}% ") }
                    append("（正在${batch.verb}）")
                    if (paused) append(" 已暫停")
                },
                style = TextStyle(color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            Chip("⤢", highlighted = false, onClick = onExpand)
        }
        Spacer(Modifier.height(4.dp))
        ProgressBar(percent, height = 12.dp)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Chip(
                if (paused) "開始" else "暫停",
                highlighted = paused,
                onClick = onPauseResume,
            )
            BasicText(
                "${stats.doneCount}/${stats.totalCount} 個任務",
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
        }
    }
}

/** TC 中止確認：「用戶中止！」確定/取消，確定後才停止並移除。 */
@Composable
fun AbortConfirmDialog(onConfirm: () -> Unit, onCancel: () -> Unit) {
    val colors = LocalCommanderColors.current
    DialogScrim(onCancel = onCancel) {
        Column(
            modifier = Modifier.width(320.dp)
                .background(colors.pane, RoundedCornerShape(6.dp))
                .border(1.dp, colors.line, RoundedCornerShape(6.dp))
                .clickable { }
                .padding(14.dp),
        ) {
            BasicText(
                "用戶中止！",
                style = TextStyle(color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                DialogButton("取消", hot = false, onClick = onCancel)
                Spacer(Modifier.width(6.dp))
                DialogButton("確定", hot = true, onClick = onConfirm)
            }
        }
    }
}

/** TaskKind 完整路徑行（BTM 清單 copy:src -> dst）。 */
fun TaskKindUi.fullTitle(): String = when (this) {
    is TaskKindUi.Copy -> "copy:${src.display()} -> ${dst.display()}"
    is TaskKindUi.Move -> "move:${src.display()} -> ${dst.display()}"
    is TaskKindUi.Mkdir -> "mkdir:${dst.display()}"
    is TaskKindUi.Delete -> "delete:${target.display()}"
}
