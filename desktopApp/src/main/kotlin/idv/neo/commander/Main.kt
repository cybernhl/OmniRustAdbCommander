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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.delay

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
// UI 資料模型（骨架假資料；之後由 commander-core 的 Event 餵入）
// ---------------------------------------------------------------------------

data class FileRow(
    val name: String,
    val size: String,
    val date: String,
    val isDir: Boolean = false,
)

data class TransferTaskUi(
    val title: String,
    val progress: Float, // 0f..1f
    val status: String,
)

private val LeftFiles = listOf(
    FileRow("[照片資料夾]", "<DIR>", "12/19", isDir = true),
    FileRow("影片.mp4", "842 MB", "12/18"),
    FileRow("文件.pdf", "3.2 MB", "12/18"),
    FileRow("專案備份.zip", "1.4 GB", "12/17"),
    FileRow("資料庫.sql", "96 MB", "12/17"),
)

private val RightFiles = listOf(
    FileRow("[DCIM]", "<DIR>", "12/19", isDir = true),
    FileRow("[Documents]", "<DIR>", "12/15", isDir = true),
    FileRow("[Download]", "<DIR>", "12/20", isDir = true),
)

// ---------------------------------------------------------------------------
// 入口
// ---------------------------------------------------------------------------

fun main() = application {
    val windowState = rememberWindowState(size = DpSize(1280.dp, 860.dp))
    Window(
        onCloseRequest = ::exitApplication,
        title = "OmniCommander",
        state = windowState,
    ) {
        var theme by remember { mutableStateOf(TcClassicColors) }
        CompositionLocalProvider(LocalCommanderColors provides theme) {
            CommanderApp(onThemeChange = { theme = it })
        }
    }
}

@Composable
private fun CommanderApp(onThemeChange: (CommanderColors) -> Unit) {
    val colors = LocalCommanderColors.current
    var activePane by remember { mutableStateOf(0) } // 0 = 左, 1 = 右
    var leftSelected by remember { mutableStateOf(setOf(1, 2)) }
    var rightSelected by remember { mutableStateOf(emptySet<Int>()) }

    // 佇列假進度：第一批跑完，第二批自動接續，循環示範狀態。
    var tasks by remember {
        mutableStateOf(
            listOf(
                TransferTaskUi("影片.mp4 + 文件.pdf → /sdcard/Download", 0f, "等待中"),
                TransferTaskUi("專案備份.zip → /sdcard/Download", 0f, "佇列中"),
            )
        )
    }
    LaunchedEffect(Unit) {
        while (true) {
            for (index in tasks.indices) {
                var p = 0f
                while (p < 1f) {
                    p = (p + 0.02f).coerceAtMost(1f)
                    tasks = tasks.mapIndexed { i, task ->
                        when {
                            i == index -> task.copy(
                                progress = p,
                                status = if (p >= 1f) "完成" else "38 MB/s · ${(p * 100).toInt()}%",
                            )
                            i > index -> task.copy(progress = 0f, status = "佇列中")
                            else -> task
                        }
                    }
                    delay(70)
                }
            }
            delay(1600)
            tasks = tasks.map { it.copy(progress = 0f, status = "等待中") }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(colors.bg).padding(6.dp),
    ) {
        DriveBar(onThemeChange = onThemeChange)
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            FilePane(
                path = "C:\\來源",
                files = LeftFiles,
                selected = leftSelected,
                active = activePane == 0,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onActivate = { activePane = 0 },
                onToggleSelect = { i ->
                    leftSelected = if (i in leftSelected) leftSelected - i else leftSelected + i
                },
            )
            Spacer(Modifier.width(6.dp))
            FilePane(
                path = "ADB · Pixel 8 · /sdcard",
                files = RightFiles,
                selected = rightSelected,
                active = activePane == 1,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onActivate = { activePane = 1 },
                onToggleSelect = { i ->
                    rightSelected = if (i in rightSelected) rightSelected - i else rightSelected + i
                },
            )
        }
        Spacer(Modifier.height(6.dp))
        QueuePanel(tasks)
        Spacer(Modifier.height(6.dp))
        FKeyBar()
    }
}

// ---------------------------------------------------------------------------
// 元件
// ---------------------------------------------------------------------------

@Composable
private fun DriveBar(onThemeChange: (CommanderColors) -> Unit) {
    val colors = LocalCommanderColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        DriveChip("C:", active = true)
        DriveChip("D:", active = false)
        DriveChip("E:", active = false)
        // 裝置插上才出現的 ADB 裝置槽（骨架先固定顯示範例）。
        Box(
            modifier = Modifier
                .padding(start = 4.dp)
                .background(colors.selection, RoundedCornerShape(4.dp))
                .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            BasicText(
                "ADB · Pixel 8",
                style = TextStyle(color = colors.onSelection, fontSize = 12.sp, fontWeight = FontWeight.Bold),
            )
        }
        Spacer(Modifier.weight(1f))
        BasicText(
            "Ctrl+R 重新整理 · 重啟 ADB server",
            style = TextStyle(color = colors.muted, fontSize = 11.sp),
        )
        Spacer(Modifier.width(10.dp))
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
private fun DriveChip(label: String, active: Boolean) {
    val colors = LocalCommanderColors.current
    Box(
        modifier = Modifier
            .padding(end = 4.dp)
            .background(if (active) colors.accent else colors.button, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        BasicText(
            label,
            style = TextStyle(
                color = if (active) colors.onAccent else colors.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}

@Composable
private fun FilePane(
    path: String,
    files: List<FileRow>,
    selected: Set<Int>,
    active: Boolean,
    modifier: Modifier = Modifier,
    onActivate: () -> Unit,
    onToggleSelect: (Int) -> Unit,
) {
    val colors = LocalCommanderColors.current
    Column(
        modifier = modifier
            .background(colors.pane, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .clickable { onActivate() },
    ) {
        // 路徑列：active 窗格用 accent 色（TC 風格）。
        Box(
            modifier = Modifier.fillMaxWidth()
                .background(if (active) colors.accent else colors.header)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            BasicText(
                path,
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
            BasicText("Size", style = TextStyle(color = colors.muted, fontSize = 11.sp), modifier = Modifier.width(70.dp))
            BasicText("Date", style = TextStyle(color = colors.muted, fontSize = 11.sp), modifier = Modifier.width(60.dp))
        }
        files.forEachIndexed { index, file ->
            val isSelected = index in selected
            Row(
                modifier = Modifier.fillMaxWidth()
                    .background(if (isSelected) colors.selection else Color.Transparent)
                    .clickable {
                        onActivate()
                        onToggleSelect(index)
                    }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                BasicText(
                    file.name,
                    style = TextStyle(
                        color = when {
                            isSelected -> colors.onSelection
                            file.isDir -> colors.accent
                            else -> colors.ink
                        },
                        fontSize = 12.sp,
                        fontWeight = if (file.isDir) FontWeight.Bold else FontWeight.Normal,
                    ),
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    file.size,
                    style = TextStyle(
                        color = if (isSelected) colors.onSelection else colors.muted,
                        fontSize = 12.sp,
                    ),
                    modifier = Modifier.width(70.dp),
                )
                BasicText(
                    file.date,
                    style = TextStyle(
                        color = if (isSelected) colors.onSelection else colors.muted,
                        fontSize = 12.sp,
                    ),
                    modifier = Modifier.width(60.dp),
                )
            }
        }
    }
}

@Composable
private fun QueuePanel(tasks: List<TransferTaskUi>) {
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
        tasks.forEach { task ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(task.title, style = TextStyle(color = colors.ink, fontSize = 12.sp))
                    Spacer(Modifier.height(2.dp))
                    Box(
                        modifier = Modifier.fillMaxWidth().height(10.dp)
                            .background(colors.header, RoundedCornerShape(5.dp))
                            .border(1.dp, colors.line, RoundedCornerShape(5.dp)),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxHeight()
                                .fillMaxWidth(task.progress.coerceIn(0f, 1f))
                                .background(colors.progress, RoundedCornerShape(5.dp)),
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                BasicText(
                    task.status,
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                    modifier = Modifier.width(110.dp),
                )
            }
        }
    }
}

@Composable
private fun FKeyBar() {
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
