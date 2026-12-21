package idv.neo.commander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.Modifiers
import idv.neo.commander.PaneState
import idv.neo.commander.model.DeviceInfoUi
import idv.neo.commander.model.FileEntryUi
import idv.neo.commander.model.Location
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.utils.attrText
import idv.neo.commander.utils.formatDate
import idv.neo.commander.utils.formatSize
import idv.neo.commander.utils.grouped
import idv.neo.commander.utils.splitExt
import idv.neo.commander.utils.tcPathMask
import kotlin.math.roundToInt

/**
 * 五欄共用欄寬：表頭、[..] 列、檔案列都用同一份定義，保證對齊。
 * Name 用 weight 吃剩餘寬度（視窗窄時只有它縮），其餘固定寬不擠壓；
 * 欄間以細分隔線 + 間距分開，Size 右對齊才不會跟 Date 黏在一起。
 */
object PaneColumns {
    val ext = 56.dp
    val size = 108.dp
    val date = 126.dp
    val attr = 48.dp
}

@Composable
fun ColumnDivider() {
    val colors = LocalCommanderColors.current
    Spacer(Modifier.width(4.dp))
    Box(Modifier.width(1.dp).height(14.dp).background(colors.line))
    Spacer(Modifier.width(4.dp))
}

@Composable
fun FilePane(
    state: PaneState,
    localRoots: List<String>,
    devices: List<DeviceInfoUi>,
    onReloadPane: () -> Unit,
    onNetworkNeighborhood: () -> Unit,
    active: Boolean,
    dropHighlighted: Boolean,
    modifier: Modifier = Modifier,
    modifiers: () -> Modifiers,
    onActivate: () -> Unit,
    onNavigate: (Location) -> Unit,
    onSelect: (index: Int, entry: FileEntryUi, ctrl: Boolean, shift: Boolean) -> Unit,
    onBounds: (Rect) -> Unit,
    onDragStart: (entry: FileEntryUi, windowPos: Offset) -> Unit,
    onDrag: (delta: Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
    onContextAction: (ContextAction, List<String>) -> Unit,
) {
    val colors = LocalCommanderColors.current
    var lastClickName by remember { mutableStateOf<String?>(null) }
    var lastClickTime by remember { mutableStateOf(0L) }
    val rowPositions = remember { HashMap<String, Offset>() }
    var paneBounds by remember { mutableStateOf<Rect?>(null) }
    var listPos by remember { mutableStateOf(Offset.Zero) }
    // 右鍵選單：開啟位置（窗格內座標）、作用項目、是否空白處選單。
    var menuPos by remember { mutableStateOf<Offset?>(null) }
    var menuNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var menuBlank by remember { mutableStateOf(false) }

    fun openMenu(windowPos: Offset, names: List<String>, blank: Boolean) {
        val bounds = paneBounds
        menuPos = if (bounds != null) {
            // 夾在窗格內，選單約 248x280，避免溢出右下。
            Offset(
                (windowPos.x - bounds.left).coerceIn(0f, (bounds.width - 260f).coerceAtLeast(0f)),
                (windowPos.y - bounds.top).coerceIn(0f, (bounds.height - 290f).coerceAtLeast(0f)),
            )
        } else {
            Offset.Zero
        }
        menuNames = names
        menuBlank = blank
    }

    fun onRowSecondaryClick(index: Int, entry: FileEntryUi, windowPos: Offset) {
        onActivate()
        // TC 行為：右鍵點未選取的先選它；已多選則作用於全部選取。
        if (entry.name !in state.selected) {
            state.selected = setOf(entry.name)
            state.anchorIndex = index
        }
        openMenu(windowPos, state.selectedEntries().map { it.name }, blank = false)
    }

    fun onRowClick(index: Int, entry: FileEntryUi) {
        onActivate()
        val mods = modifiers()
        val now = System.currentTimeMillis()
        val isDouble = lastClickName == entry.name && now - lastClickTime < 400
        lastClickName = entry.name
        lastClickTime = now
        if (isDouble && entry.isDir && !mods.ctrl && !mods.shift) {
            onNavigate(state.location.join(entry.name))
        } else {
            onSelect(index, entry, mods.ctrl, mods.shift)
        }
    }

    val selectedEntries = state.selectedEntries()
    Box(modifier = modifier) {
    Column(
        modifier = Modifier.fillMaxSize()
            .background(colors.pane)
            .border(
                if (dropHighlighted) 2.dp else 1.dp,
                if (dropHighlighted) colors.accent else colors.line,
            )
            .onGloballyPositioned {
                paneBounds = it.boundsInWindow()
                onBounds(it.boundsInWindow())
            }
            .clickable { onActivate() },
    ) {
        PaneDriveBar(
            location = state.location,
            localRoots = localRoots,
            devices = devices,
            onNavigate = { onActivate(); onNavigate(it) },
            onNetworkNeighborhood = { onActivate(); onNetworkNeighborhood() },
            onReload = { onActivate(); onReloadPane() },
        )
        // 路徑列：e:\新增資料夾 (3)\*.*，active 深藍底白字。
        Row(
            modifier = Modifier.fillMaxWidth()
                .background(
                    when {
                        dropHighlighted -> colors.progress
                        active -> colors.accent
                        else -> colors.header
                    }
                )
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                tcPathMask(state.location),
                style = TextStyle(
                    color = if (active || dropHighlighted) colors.onAccent else colors.ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = Modifier.weight(1f),
            )
            BasicText(
                "*.*",
                style = TextStyle(
                    color = if (active || dropHighlighted) colors.onAccent else colors.muted,
                    fontSize = 12.sp,
                ),
            )
        }
        // 欄位標題 Name / Ext / Size / Date / Attr
        Row(
            modifier = Modifier.fillMaxWidth()
                .background(colors.header)
                .border(1.dp, colors.line)
                .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            val head = TextStyle(color = colors.ink, fontSize = 12.sp)
            BasicText("↑Name", style = head, modifier = Modifier.weight(1f), maxLines = 1)
            ColumnDivider()
            BasicText("Ext", style = head, modifier = Modifier.width(PaneColumns.ext), maxLines = 1)
            ColumnDivider()
            BasicText(
                "Size", style = head.copy(textAlign = TextAlign.End),
                modifier = Modifier.width(PaneColumns.size), maxLines = 1,
            )
            ColumnDivider()
            BasicText("Date", style = head, modifier = Modifier.width(PaneColumns.date), maxLines = 1)
            ColumnDivider()
            BasicText("Attr", style = head, modifier = Modifier.width(PaneColumns.attr), maxLines = 1)
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth()
                .onGloballyPositioned { listPos = it.positionInWindow() }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            if (event.type == PointerEventType.Press &&
                                event.buttons.isSecondaryPressed &&
                                event.changes.none { it.isConsumed }
                            ) {
                                onActivate()
                                val pos = event.changes.firstOrNull()?.position
                                    ?: Offset.Zero
                                openMenu(
                                    listPos + pos,
                                    emptyList(),
                                    blank = true,
                                )
                            }
                        }
                    }
                },
        ) {
            state.location.parent()?.let { parent ->
                item(key = "..") {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .onSecondaryClick { offset ->
                                onActivate()
                                openMenu(
                                    (rowPositions[".."] ?: Offset.Zero) + offset,
                                    emptyList(),
                                    blank = true,
                                )
                            }
                            .onGloballyPositioned {
                                rowPositions[".."] = it.positionInWindow()
                            }
                            .clickable {
                                onActivate()
                                onNavigate(parent)
                            }
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        BasicText(
                            "[..]",
                            style = TextStyle(color = colors.ink, fontSize = 12.sp),
                            modifier = Modifier.weight(1f),
                        )
                        ColumnDivider()
                        Spacer(Modifier.width(PaneColumns.ext))
                        ColumnDivider()
                        BasicText(
                            "<DIR>",
                            style = TextStyle(
                                color = colors.ink, fontSize = 12.sp,
                                textAlign = TextAlign.End,
                            ),
                            modifier = Modifier.width(PaneColumns.size),
                            maxLines = 1,
                        )
                        ColumnDivider()
                        Spacer(Modifier.width(PaneColumns.date))
                        ColumnDivider()
                        Spacer(Modifier.width(PaneColumns.attr))
                    }
                }
            }
            itemsIndexed(state.files, key = { _, entry -> entry.name }) { index, entry ->
                val isSelected = entry.name in state.selected
                val (baseName, ext) = splitExt(entry)
                val rowColor = if (isSelected) colors.onSelection else colors.ink
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(if (isSelected) colors.selection else Color.Transparent)
                        .onGloballyPositioned { rowPositions[entry.name] = it.positionInWindow() }
                        .onSecondaryClick { offset ->
                            onRowSecondaryClick(
                                index,
                                entry,
                                (rowPositions[entry.name] ?: Offset.Zero) + offset,
                            )
                        }
                        .pointerInput(entry.name) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    onDragStart(
                                        entry,
                                        (rowPositions[entry.name] ?: Offset.Zero) + offset,
                                    )
                                },
                                onDragEnd = { onDragEnd() },
                                onDragCancel = { onDragCancel() },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    onDrag(dragAmount)
                                },
                            )
                        }
                        .clickable { onRowClick(index, entry) }
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    BasicText(
                        if (entry.isDir) "[$baseName]" else baseName,
                        style = TextStyle(color = rowColor, fontSize = 12.sp),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    ColumnDivider()
                    BasicText(
                        ext,
                        style = TextStyle(color = rowColor, fontSize = 12.sp),
                        modifier = Modifier.width(PaneColumns.ext),
                        maxLines = 1,
                    )
                    ColumnDivider()
                    BasicText(
                        formatSize(entry),
                        style = TextStyle(
                            color = rowColor, fontSize = 12.sp,
                            textAlign = TextAlign.End,
                        ),
                        modifier = Modifier.width(PaneColumns.size),
                        maxLines = 1,
                    )
                    ColumnDivider()
                    BasicText(
                        formatDate(entry.modified),
                        style = TextStyle(color = rowColor, fontSize = 12.sp),
                        modifier = Modifier.width(PaneColumns.date),
                        maxLines = 1,
                    )
                    ColumnDivider()
                    BasicText(
                        attrText(state.location, entry),
                        style = TextStyle(color = rowColor, fontSize = 12.sp),
                        modifier = Modifier.width(PaneColumns.attr),
                        maxLines = 1,
                    )
                }
            }
        }
        // 窗格底部狀態列（TC 形式）。
        val totalFiles = state.files.count { !it.isDir }
        val totalDirs = state.files.count { it.isDir }
        val selFiles = selectedEntries.count { !it.isDir }
        val selDirs = selectedEntries.count { it.isDir }
        val totalK = state.files.filter { !it.isDir }.sumOf { it.size } / 1024
        val selK = selectedEntries.filter { !it.isDir }.sumOf { it.size } / 1024
        BasicText(
            "${grouped(selK)} k / ${grouped(totalK)} k in " +
                "$selFiles / $totalFiles file(s), $selDirs / $totalDirs dir(s)",
            style = TextStyle(color = colors.ink, fontSize = 12.sp),
            modifier = Modifier.fillMaxWidth()
                .background(colors.header)
                .border(1.dp, colors.line)
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
    // 右鍵選單 overlay（跟著滑鼠、點外面關閉）。
    menuPos?.let { pos ->
        val count = menuNames.size
        val items: List<Pair<String, ContextAction?>> = if (menuBlank) {
            listOf(
                "新資料夾 (F7)" to ContextAction.Mkdir,
                "重新整理 (Ctrl+R)" to ContextAction.Reload,
            )
        } else {
            listOf(
                "複製到另一窗格 (F5)" to ContextAction.Copy,
                "移動到另一窗格 (F6)" to ContextAction.Move,
                "" to null,
                "添加到傳輸佇列（複製）" to ContextAction.QueueCopy,
                "添加到傳輸佇列（移動）" to ContextAction.QueueMove,
                "" to null,
                "重新命名" to ContextAction.Rename,
                "新資料夾 (F7)" to ContextAction.Mkdir,
                "刪除 $count 個項目 (F8)" to ContextAction.Delete,
            )
        }
        ContextMenuOverlay(
            offset = IntOffset(pos.x.roundToInt(), pos.y.roundToInt()),
            items = items,
            onAction = { action ->
                val names = menuNames
                menuPos = null
                onContextAction(action, names)
            },
            onDismiss = { menuPos = null },
        )
    }
    }
}
