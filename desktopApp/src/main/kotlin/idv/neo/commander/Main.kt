package idv.neo.commander

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// Theme：三套配色，之後加新配色只要多一組 CommanderColors。
// 不用 Material3 預設臉，顏色 token 全部自己定義，經 CompositionLocal 傳遞。
// ---------------------------------------------------------------------------

data class CommanderColors(
    val name: String,
    val bg: Color,
    val pane: Color,
    val header: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val accent: Color,
    val onAccent: Color,
    val selection: Color,
    val onSelection: Color,
    val progress: Color,
    val button: Color,
)

val TcClassicColors = CommanderColors(
    name = "TC 經典淺色",
    bg = Color(0xFFF0F0F0),
    pane = Color(0xFFFFFFFF),
    header = Color(0xFFE4E4E4),
    ink = Color(0xFF111111),
    muted = Color(0xFF666666),
    line = Color(0xFFC8C8C8),
    accent = Color(0xFF000080),
    onAccent = Color(0xFFFFFFFF),
    selection = Color(0xFFCCE4FF),
    onSelection = Color(0xFF000000),
    progress = Color(0xFF2E7D32),
    button = Color(0xFFE8E8E8),
)

val DarkProColors = CommanderColors(
    name = "深色專業",
    bg = Color(0xFF1E1F22),
    pane = Color(0xFF26282C),
    header = Color(0xFF2D2F33),
    ink = Color(0xFFE8E8E8),
    muted = Color(0xFF9A9DA3),
    line = Color(0xFF3A3D42),
    accent = Color(0xFF2F5AA8),
    onAccent = Color(0xFFFFFFFF),
    selection = Color(0xFF2F4A73),
    onSelection = Color(0xFFFFFFFF),
    progress = Color(0xFF4DA3FF),
    button = Color(0xFF33363B),
)

val SlateColors = CommanderColors(
    name = "青灰清爽",
    bg = Color(0xFFDFE7EE),
    pane = Color(0xFFF7FAFC),
    header = Color(0xFFC9D6E2),
    ink = Color(0xFF16303F),
    muted = Color(0xFF5B7484),
    line = Color(0xFFAEBFCC),
    accent = Color(0xFF0F766E),
    onAccent = Color(0xFFFFFFFF),
    selection = Color(0xFFBFE3DD),
    onSelection = Color(0xFF07332E),
    progress = Color(0xFF0F766E),
    button = Color(0xFFEEF4F8),
)

val AllThemes = listOf(TcClassicColors, DarkProColors, SlateColors)

val LocalCommanderColors = staticCompositionLocalOf { TcClassicColors }

// ---------------------------------------------------------------------------
// 入口：接 commander-core（JNI）。native 載入失敗不 crash，顯示錯誤狀態。
// ---------------------------------------------------------------------------

fun main() = application {
    val windowState = rememberWindowState(size = DpSize(1280.dp, 860.dp))
    var copyAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var reloadAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    Window(
        onCloseRequest = ::exitApplication,
        title = "OmniCommander",
        state = windowState,
        onPreviewKeyEvent = { event ->
            when {
                event.type == KeyEventType.KeyDown && event.key == Key.F5 -> {
                    copyAction?.invoke(); true
                }
                event.type == KeyEventType.KeyDown && event.isCtrlPressed &&
                    event.key == Key.R -> {
                    reloadAction?.invoke(); true
                }
                else -> false
            }
        },
    ) {
        var theme by remember { mutableStateOf(TcClassicColors) }
        CompositionLocalProvider(LocalCommanderColors provides theme) {
            CommanderApp(
                onThemeChange = { theme = it },
                registerActions = { copy, reload ->
                    copyAction = copy
                    reloadAction = reload
                },
            )
        }
    }
}

private class PaneState(initial: Location) {
    var location by mutableStateOf(initial)
    var files by mutableStateOf<List<FileEntryUi>>(emptyList())
    var selected by mutableStateOf<String?>(null)
}

@Composable
private fun CommanderApp(
    onThemeChange: (CommanderColors) -> Unit,
    registerActions: (copy: () -> Unit, reload: () -> Unit) -> Unit,
) {
    val colors = LocalCommanderColors.current
    val scope = rememberCoroutineScope()

    // native 載入失敗時 client = null，UI 顯示錯誤、窗格空，不 crash。
    val clientResult = remember { runCatching { CoreClient.create() } }
    val client = clientResult.getOrNull()
    DisposableEffect(client) {
        onDispose { client?.close() }
    }

    var status by remember {
        mutableStateOf(
            clientResult.exceptionOrNull()?.let { "native core 載入失敗：${it.message}" }
                ?: "就緒"
        )
    }
    val devicesState: androidx.compose.runtime.State<List<DeviceInfoUi>> =
        client?.devices?.collectAsState()
            ?: remember { mutableStateOf(emptyList()) }
    val devices by devicesState
    val tasksState: androidx.compose.runtime.State<List<TaskUi>> =
        client?.tasks?.collectAsState()
            ?: remember { mutableStateOf(emptyList()) }
    val tasks by tasksState

    val left = remember { PaneState(Location.home()) }
    val right = remember { PaneState(Location.home()) }
    var rightTouched by remember { mutableStateOf(false) }
    var activePane by remember { mutableStateOf(0) }

    fun pane(index: Int) = if (index == 0) left else right

    fun reload(index: Int) {
        val c = client ?: return
        val target = pane(index)
        scope.launch {
            c.listDir(target.location)
                .onSuccess { target.files = it }
                .onFailure {
                    target.files = emptyList()
                    status = "讀取 ${target.location.display()} 失敗：${it.message}"
                }
        }
    }

    fun reloadAll() {
        reload(0); reload(1)
        client?.let { c ->
            scope.launch {
                c.refreshDevices().onFailure { status = "裝置掃描失敗：${it.message}" }
            }
        }
    }

    fun navigate(index: Int, location: Location) {
        if (index == 1) rightTouched = true
        pane(index).location = location
        pane(index).selected = null
        reload(index)
    }

    fun copySelected() {
        val c = client ?: run { status = "native core 未載入，無法傳輸"; return }
        val srcPane = pane(activePane)
        val dstPane = pane(1 - activePane)
        val name = srcPane.selected ?: run { status = "先選一個檔案或資料夾再按 F5"; return }
        scope.launch {
            c.enqueueCopy(srcPane.location.join(name), dstPane.location)
                .onSuccess { status = "已加入佇列：$name → ${dstPane.location.display()}（${it.size} 個任務）" }
                .onFailure { status = "加入佇列失敗：${it.message}" }
        }
    }

    LaunchedEffect(client) {
        if (client != null) {
            reloadAll()
            client.refreshTasks()
        }
    }
    // 右窗格預設：有裝置就顯示第一台的 /sdcard（使用者手動導航後不再搶）。
    LaunchedEffect(devices) {
        val first = devices.firstOrNull()
        if (first != null && !rightTouched) {
            right.location = Location.adb(first.serial, "/sdcard")
            reload(1)
        }
    }
    // 任務完成後刷新兩邊列表。
    LaunchedEffect(client) {
        client?.events?.collect { event ->
            if (event is CoreEvent.TaskFinished) {
                reload(0); reload(1)
            }
            if (event is CoreEvent.TaskFailed) {
                status = "任務 ${event.id} 失敗：${event.message}"
            }
        }
    }
    LaunchedEffect(Unit) {
        registerActions({ copySelected() }, { reloadAll() })
    }

    Column(
        modifier = Modifier.fillMaxSize().background(colors.bg).padding(6.dp),
    ) {
        DriveBar(
            devices = devices,
            onThemeChange = onThemeChange,
            onHome = { navigate(activePane, Location.home()) },
            onDevice = { device -> navigate(activePane, Location.adb(device.serial, "/sdcard")) },
            onRefresh = { reloadAll() },
            onRestartAdb = {
                val c = client ?: run { status = "native core 未載入"; return@DriveBar }
                scope.launch {
                    status = "重啟 ADB server 中…"
                    c.restartAdb()
                        .onSuccess { status = "ADB server 已重啟"; reloadAll() }
                        .onFailure { status = "重啟 ADB server 失敗：${it.message}" }
                }
            },
        )
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            FilePane(
                state = left,
                active = activePane == 0,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onActivate = { activePane = 0 },
                onNavigate = { navigate(0, it) },
            )
            Spacer(Modifier.width(6.dp))
            FilePane(
                state = right,
                active = activePane == 1,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onActivate = { activePane = 1 },
                onNavigate = { navigate(1, it) },
            )
        }
        Spacer(Modifier.height(6.dp))
        QueuePanel(tasks)
        Spacer(Modifier.height(6.dp))
        FKeyBar(onCopy = { copySelected() })
        Spacer(Modifier.height(4.dp))
        BasicText(
            status,
            style = TextStyle(color = colors.muted, fontSize = 11.sp),
            modifier = Modifier.fillMaxWidth()
                .background(colors.header, RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

// ---------------------------------------------------------------------------
// 元件
// ---------------------------------------------------------------------------

@Composable
private fun DriveBar(
    devices: List<DeviceInfoUi>,
    onThemeChange: (CommanderColors) -> Unit,
    onHome: () -> Unit,
    onDevice: (DeviceInfoUi) -> Unit,
    onRefresh: () -> Unit,
    onRestartAdb: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Chip("本機 Home", highlighted = false, onClick = onHome)
        // 裝置插上才出現裝置槽，沒裝置就不顯示。
        devices.forEach { device ->
            Chip(
                "ADB · ${device.serial}" +
                    if (device.state != "device") "（${device.state}）" else "",
                highlighted = true,
                onClick = { onDevice(device) },
            )
        }
        Chip("Ctrl+R 重新整理", highlighted = false, onClick = onRefresh)
        Chip("重啟 ADB server", highlighted = false, onClick = onRestartAdb)
        Spacer(Modifier.weight(1f))
        AllThemes.forEach { theme ->
            Box(
                modifier = Modifier
                    .padding(start = 4.dp)
                    .background(
                        if (theme == colors) colors.accent else colors.button,
                        RoundedCornerShape(4.dp),
                    )
                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                    .clickable { onThemeChange(theme) }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                BasicText(
                    theme.name,
                    style = TextStyle(
                        color = if (theme == colors) colors.onAccent else colors.ink,
                        fontSize = 11.sp,
                    ),
                )
            }
        }
    }
}

@Composable
private fun Chip(label: String, highlighted: Boolean, onClick: () -> Unit) {
    val colors = LocalCommanderColors.current
    Box(
        modifier = Modifier
            .padding(end = 4.dp)
            .background(if (highlighted) colors.selection else colors.button, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        BasicText(
            label,
            style = TextStyle(
                color = if (highlighted) colors.onSelection else colors.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}

private fun formatSize(entry: FileEntryUi): String {
    if (entry.isDir) return "<DIR>"
    val size = entry.size
    return when {
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> "%.1f KB".format(size / 1024.0)
        size < 1024L * 1024 * 1024 -> "%.1f MB".format(size / 1048576.0)
        else -> "%.2f GB".format(size / 1073741824.0)
    }
}

private fun formatDate(modified: Long?): String =
    modified?.let { SimpleDateFormat("yyyy-MM-dd HH:mm").format(Date(it * 1000)) } ?: ""

@Composable
private fun FilePane(
    state: PaneState,
    active: Boolean,
    modifier: Modifier = Modifier,
    onActivate: () -> Unit,
    onNavigate: (Location) -> Unit,
) {
    val colors = LocalCommanderColors.current
    var lastClickName by remember { mutableStateOf<String?>(null) }
    var lastClickTime by remember { mutableStateOf(0L) }

    fun onRowClick(entry: FileEntryUi) {
        onActivate()
        val now = System.currentTimeMillis()
        val isDouble = lastClickName == entry.name && now - lastClickTime < 400
        lastClickName = entry.name
        lastClickTime = now
        if (isDouble && entry.isDir) {
            onNavigate(state.location.join(entry.name))
        } else {
            state.selected = entry.name
        }
    }

    Column(
        modifier = modifier
            .background(colors.pane, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .clickable { onActivate() },
    ) {
        Box(
            modifier = Modifier.fillMaxWidth()
                .background(if (active) colors.accent else colors.header)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            BasicText(
                state.location.display(),
                style = TextStyle(
                    color = if (active) colors.onAccent else colors.ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .border(1.dp, colors.line)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            BasicText("Name", style = TextStyle(color = colors.muted, fontSize = 11.sp), modifier = Modifier.weight(1f))
            BasicText("Size", style = TextStyle(color = colors.muted, fontSize = 11.sp), modifier = Modifier.width(80.dp))
            BasicText("Date", style = TextStyle(color = colors.muted, fontSize = 11.sp), modifier = Modifier.width(120.dp))
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            state.location.parent()?.let { parent ->
                item(key = "..") {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clickable {
                                onActivate()
                                onNavigate(parent)
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        BasicText(
                            "[..]",
                            style = TextStyle(
                                color = colors.accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        BasicText("<DIR>", style = TextStyle(color = colors.muted, fontSize = 12.sp), modifier = Modifier.width(80.dp))
                        Spacer(Modifier.width(120.dp))
                    }
                }
            }
            itemsIndexed(state.files, key = { _, entry -> entry.name }) { _, entry ->
                val isSelected = entry.name == state.selected
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(if (isSelected) colors.selection else Color.Transparent)
                        .clickable { onRowClick(entry) }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    BasicText(
                        if (entry.isDir) "[${entry.name}]" else entry.name,
                        style = TextStyle(
                            color = when {
                                isSelected -> colors.onSelection
                                entry.isDir -> colors.accent
                                else -> colors.ink
                            },
                            fontSize = 12.sp,
                            fontWeight = if (entry.isDir) FontWeight.Bold else FontWeight.Normal,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    BasicText(
                        formatSize(entry),
                        style = TextStyle(
                            color = if (isSelected) colors.onSelection else colors.muted,
                            fontSize = 12.sp,
                        ),
                        modifier = Modifier.width(80.dp),
                    )
                    BasicText(
                        formatDate(entry.modified),
                        style = TextStyle(
                            color = if (isSelected) colors.onSelection else colors.muted,
                            fontSize = 12.sp,
                        ),
                        modifier = Modifier.width(120.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun QueuePanel(tasks: List<TaskUi>) {
    val colors = LocalCommanderColors.current
    Column(
        modifier = Modifier.fillMaxWidth()
            .background(colors.pane, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        BasicText(
            "傳輸佇列（Background Transfer Manager）",
            style = TextStyle(color = colors.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold),
        )
        Spacer(Modifier.height(4.dp))
        if (tasks.isEmpty()) {
            BasicText(
                "佇列是空的，選檔案按 F5 加入",
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
        }
        tasks.takeLast(6).forEach { task ->
            val percent = task.percent
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(task.kind.title(), style = TextStyle(color = colors.ink, fontSize = 12.sp))
                    Spacer(Modifier.height(2.dp))
                    Box(
                        modifier = Modifier.fillMaxWidth().height(10.dp)
                            .background(colors.header, RoundedCornerShape(5.dp))
                            .border(1.dp, colors.line, RoundedCornerShape(5.dp)),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxHeight()
                                .fillMaxWidth((percent ?: 0f).coerceIn(0f, 1f))
                                .background(colors.progress, RoundedCornerShape(5.dp)),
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
                        else -> task.status.label()
                    },
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                    modifier = Modifier.width(160.dp),
                )
            }
        }
    }
}

@Composable
private fun FKeyBar(onCopy: () -> Unit) {
    val colors = LocalCommanderColors.current
    val keys = listOf("F3 檢視", "F4 編輯", "F5 複製", "F6 移動", "F7 新資料夾", "F8 刪除")
    Row(modifier = Modifier.fillMaxWidth()) {
        keys.forEachIndexed { index, label ->
            val hot = label.startsWith("F5")
            Box(
                modifier = Modifier.weight(1f)
                    .padding(end = if (index == keys.lastIndex) 0.dp else 4.dp)
                    .background(if (hot) colors.accent else colors.button, RoundedCornerShape(4.dp))
                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                    .clickable(enabled = hot) { onCopy() }
                    .padding(vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = TextStyle(
                        color = if (hot) colors.onAccent else colors.ink,
                        fontSize = 11.sp,
                    ),
                )
            }
        }
    }
}
