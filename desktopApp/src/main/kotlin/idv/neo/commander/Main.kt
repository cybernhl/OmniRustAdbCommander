package idv.neo.commander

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import javax.swing.filechooser.FileSystemView
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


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
// 快捷鍵在 Window 層攔截，實際動作由 CommanderApp 經 WindowActions 註冊；
// Ctrl/Shift 狀態也在這層追蹤，供多選點選與拖放判斷（clickable 不給修飾鍵）。
// ---------------------------------------------------------------------------

private class WindowActions {
    var copy: () -> Unit = {}
    var move: () -> Unit = {}
    var mkdir: () -> Unit = {}
    var delete: () -> Unit = {}
    var reload: () -> Unit = {}
    var selectAll: () -> Unit = {}
    var dialogOpen: () -> Boolean = { false }
}

private data class Modifiers(val ctrl: Boolean, val shift: Boolean)

fun main() = application {
    val windowState = rememberWindowState(size = DpSize(1280.dp, 860.dp))
    val actions = remember { WindowActions() }
    var ctrlDown by remember { mutableStateOf(false) }
    var shiftDown by remember { mutableStateOf(false) }
    Window(
        onCloseRequest = ::exitApplication,
        title = "OmniCommander",
        state = windowState,
        onPreviewKeyEvent = { event ->
            when (event.key) {
                Key.CtrlLeft, Key.CtrlRight -> {
                    ctrlDown = event.type == KeyEventType.KeyDown; false
                }
                Key.ShiftLeft, Key.ShiftRight -> {
                    shiftDown = event.type == KeyEventType.KeyDown; false
                }
                else -> {
                    if (event.type != KeyEventType.KeyDown || actions.dialogOpen()) {
                        // 對話框開著時全域快捷鍵不攔截，讓輸入框收到按鍵；
                        // Enter/Esc 由對話框自己的 onPreviewKeyEvent 處理。
                        false
                    } else when {
                        event.key == Key.F5 -> { actions.copy(); true }
                        event.key == Key.F6 -> { actions.move(); true }
                        event.key == Key.F7 -> { actions.mkdir(); true }
                        event.key == Key.F8 -> { actions.delete(); true }
                        event.isCtrlPressed && event.key == Key.R -> { actions.reload(); true }
                        event.isCtrlPressed && event.key == Key.A -> { actions.selectAll(); true }
                        else -> false
                    }
                }
            }
        },
    ) {
        var theme by remember { mutableStateOf(TcClassicColors) }
        CompositionLocalProvider(LocalCommanderColors provides theme) {
            CommanderApp(
                onThemeChange = { theme = it },
                onExit = { exitApplication() },
                actions = actions,
                modifiers = { Modifiers(ctrlDown, shiftDown) },
            )
        }
    }
}

private class PaneState(initial: Location) {
    var location by mutableStateOf(initial)
    var files by mutableStateOf<List<FileEntryUi>>(emptyList())
    var selected by mutableStateOf<Set<String>>(emptySet())
    var anchorIndex: Int? = null

    fun selectedEntries(): List<FileEntryUi> = files.filter { it.name in selected }
}

/**
 * 本機磁碟清單直接由 Kotlin 列（Windows: C:\ D:\ …），不依賴 native：
 * native/ADB 沒起來時本機瀏覽照樣可用，跟 Total Commander 一樣先顯示
 * 本機磁碟。Unix 的 listRoots 只有 /，補上 home 在前面。
 */
private fun kotlinLocalRoots(): List<String> {
    val roots = File.listRoots().map { it.path }
    if (Location.isWindows) {
        return roots.ifEmpty { listOf("C:\\") }
    }
    val home = System.getProperty("user.home")?.takeIf { it.isNotEmpty() }
    return (listOfNotNull(home) + roots).distinct().ifEmpty { listOf("/") }
}

/** native 不可用時的本機目錄列表 fallback（java.io.File 直接列）。 */
private fun kotlinListLocalDir(path: String): List<FileEntryUi> {
    val dir = File(path)
    val children = dir.listFiles()
        ?: throw IllegalStateException("無法讀取目錄（不存在或無權限）：$path")
    return children
        .map { file ->
            FileEntryUi(
                name = file.name,
                size = if (file.isDirectory) 0L else file.length(),
                modified = file.lastModified().takeIf { it > 0 }?.div(1000),
                isDir = file.isDirectory,
                isHidden = file.isHidden,
            )
        }
        .sortedWith(
            compareByDescending<FileEntryUi> { it.isDir }
                .thenBy { it.name.lowercase() }
        )
}

/**
 * native 不可用時的本機傳輸 fallback：本機對本機複製/移動不依賴
 * commander-core，java.io.File 直接做（檔案 copyTo 覆蓋、資料夾遞迴
 * 合併複製、移動成功後刪來源）。失敗丟例外，訊息給狀態列顯示。
 */
private fun kotlinCopyLocal(src: File, dstDir: File, move: Boolean) {
    if (!src.exists()) throw IllegalStateException("來源不存在：${src.path}")
    if (!dstDir.isDirectory) throw IllegalStateException("目的不是資料夾：${dstDir.path}")
    val dst = File(dstDir, src.name)
    val srcCanon = src.canonicalFile
    val dstCanon = dst.canonicalFile
    if (srcCanon == dstCanon) throw IllegalStateException("來源與目的相同：${src.path}")
    if (src.isDirectory && dstCanon.path.startsWith(srcCanon.path + File.separator)) {
        throw IllegalStateException("不能把資料夾複製到自己裡面：${src.path}")
    }
    // 同磁碟移動先試 rename（快），失敗或目的已存在就走複製+刪除。
    if (move && !dst.exists() && src.renameTo(dst)) return
    copyRecursivelyLocal(src, dst)
    if (move && !src.deleteRecursively()) {
        throw IllegalStateException("已複製到 ${dst.path}，但刪除來源失敗：${src.path}")
    }
}

private fun copyRecursivelyLocal(src: File, dst: File) {
    if (src.isDirectory) {
        if (!dst.exists() && !dst.mkdirs()) {
            throw IllegalStateException("無法建立目的資料夾：${dst.path}")
        }
        val children = src.listFiles()
            ?: throw IllegalStateException("無法讀取來源資料夾：${src.path}")
        for (child in children) {
            copyRecursivelyLocal(child, File(dst, child.name))
        }
    } else {
        src.copyTo(dst, overwrite = true)
    }
}

/** 拖放幾何：root 與兩窗格在 window 座標系的位置（plain holder，不觸發重組）。 */
private class Geometry {
    var rootPos: Offset = Offset.Zero
    val paneBounds = arrayOfNulls<Rect>(2)
}

@Composable
private fun CommanderApp(
    onThemeChange: (CommanderColors) -> Unit,
    onExit: () -> Unit,
    actions: WindowActions,
    modifiers: () -> Modifiers,
) {
    val colors = LocalCommanderColors.current
    val scope = rememberCoroutineScope()

    // native 載入失敗時 client = null：ADB/傳輸不可用，但本機磁碟瀏覽
    // 走 Kotlin fallback 照常可用，不整台鎖死。
    val clientResult = remember { runCatching { CoreClient.create() } }
    val client = clientResult.getOrNull()
    val nativeError = clientResult.exceptionOrNull()
    DisposableEffect(client) {
        onDispose { client?.close() }
    }

    var status by remember {
        mutableStateOf(
            nativeError?.let {
                "native core 載入失敗（ADB 不可用，本機瀏覽與傳輸照常）：${it.message}"
            } ?: "就緒"
        )
    }
    val devicesState: androidx.compose.runtime.State<List<DeviceInfoUi>> =
        client?.devices?.collectAsState()
            ?: remember { mutableStateOf(emptyList()) }
    val devices by devicesState
    // 是否已完成至少一次裝置掃描（refreshDevices 成功）；未掃描前清單空
    // 不代表沒裝置，不顯示「未偵測到」提示。
    var devicesScanned by remember { mutableStateOf(false) }
    // 上次已提示過的裝置 serial 集合，狀態列只在清單變化時更新，
    // 避免背景掃描每輪都蓋掉其他訊息（錯誤、傳輸結果等）。
    var lastDeviceSerials by remember { mutableStateOf<Set<String>?>(null) }
    val tasksState: androidx.compose.runtime.State<List<TaskUi>> =
        client?.tasks?.collectAsState()
            ?: remember { mutableStateOf(emptyList()) }
    val tasks by tasksState
    val queuePausedState: androidx.compose.runtime.State<Boolean> =
        client?.queuePaused?.collectAsState()
            ?: remember { mutableStateOf(false) }
    val queuePaused by queuePausedState
    // 佇列浮動視窗（TC Background Transfer Manager）：有任務浮在右下角，
    // 可收合/隱藏；隱藏後有新任務進來自動再出現。清除已完成只是 UI 隱藏。
    var queueHidden by remember { mutableStateOf(false) }
    var queueCollapsed by remember { mutableStateOf(false) }
    var clearedTaskIds by remember { mutableStateOf(emptySet<Long>()) }
    var lastSeenTaskId by remember { mutableStateOf(0L) }
    val visibleTasks = tasks.filterNot { it.id in clearedTaskIds }.sortedBy { it.id }
    LaunchedEffect(tasks) {
        val maxId = tasks.maxOfOrNull { it.id } ?: 0L
        if (maxId > lastSeenTaskId) {
            lastSeenTaskId = maxId
            queueHidden = false
            queueCollapsed = false
        }
    }

    // 本機磁碟清單啟動立刻由 Kotlin 列好（不等 native）：左第一個磁碟根、
    // 右第二個（沒有就同一個）。有裝置時右窗格再自動切 /sdcard。
    val initialRoots = remember { kotlinLocalRoots() }
    val left = remember { PaneState(Location.local(initialRoots.first())) }
    val right = remember {
        PaneState(Location.local(initialRoots.getOrNull(1) ?: initialRoots.first()))
    }
    var localRoots by remember { mutableStateOf(initialRoots) }
    var leftTouched by remember { mutableStateOf(false) }
    var rightTouched by remember { mutableStateOf(false) }
    var activePane by remember { mutableStateOf(0) }

    var commandText by remember { mutableStateOf("") }
    var commandFocused by remember { mutableStateOf(false) }
    var showMkdir by remember { mutableStateOf(false) }
    var mkdirName by remember { mutableStateOf("") }
    var showDelete by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

    // 拖放狀態：來源窗格、拖的項目名、游標 window 座標、是否懸停目標窗格。
    val geometry = remember { Geometry() }
    var dragFrom by remember { mutableStateOf<Int?>(null) }
    var dragNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    var dropHover by remember { mutableStateOf(false) }

    fun pane(index: Int) = if (index == 0) left else right

    fun reload(index: Int) {
        val target = pane(index)
        val location = target.location
        val c = client
        scope.launch {
            val result = when {
                c != null -> c.listDir(location)
                location.endpoint is Endpoint.Local ->
                    withContext(Dispatchers.IO) {
                        runCatching { kotlinListLocalDir(location.path) }
                    }
                else -> Result.failure(
                    IllegalStateException(
                        "native core 未載入，ADB 目錄不可用：${nativeError?.message}"
                    )
                )
            }
            result
                .onSuccess { entries ->
                    target.files = entries
                    val names = entries.mapTo(HashSet()) { it.name }
                    target.selected = target.selected intersect names
                    if (target.selected.isEmpty()) target.anchorIndex = null
                }
                .onFailure {
                    target.files = emptyList()
                    status = "讀取 ${target.location.display()} 失敗：${it.message}"
                }
        }
    }

    /** 窗格自己的 ⟳：重讀該窗格，同時刷新裝置清單（插拔後靠這個）。 */
    fun reloadPane(index: Int) {
        // 磁碟插拔（隨身碟等）靠 ⟳ 重列本機磁碟清單。
        localRoots = kotlinLocalRoots()
        reload(index)
        client?.let { c ->
            scope.launch {
                c.refreshDevices()
                    .onSuccess { devicesScanned = true }
                    .onFailure { status = "裝置掃描失敗：${it.message}" }
            }
        }
    }

    fun reloadAll() {
        localRoots = kotlinLocalRoots()
        reload(0); reload(1)
        client?.let { c ->
            scope.launch {
                c.refreshDevices()
                    .onSuccess { devicesScanned = true }
                    .onFailure { status = "裝置掃描失敗：${it.message}" }
            }
        }
    }

    fun navigate(index: Int, location: Location) {
        if (index == 0) leftTouched = true else rightTouched = true
        activePane = index
        pane(index).location = location
        pane(index).selected = emptySet()
        pane(index).anchorIndex = null
        reload(index)
    }

    fun select(index: Int, entryIndex: Int, entry: FileEntryUi, ctrl: Boolean, shift: Boolean) {
        val target = pane(index)
        when {
            shift && target.anchorIndex != null -> {
                val anchor = target.anchorIndex!!
                val range = minOf(anchor, entryIndex)..maxOf(anchor, entryIndex)
                target.selected = range.mapNotNull { target.files.getOrNull(it)?.name }.toSet()
            }
            ctrl -> {
                target.selected =
                    if (entry.name in target.selected) target.selected - entry.name
                    else target.selected + entry.name
                target.anchorIndex = entryIndex
            }
            else -> {
                target.selected = setOf(entry.name)
                target.anchorIndex = entryIndex
            }
        }
    }

    fun selectAll() {
        val target = pane(activePane)
        target.selected = target.files.mapTo(HashSet()) { it.name }
        target.anchorIndex = 0
        status = "已選 ${target.selected.size} 個項目"
    }

    fun enqueueTransfer(fromIndex: Int, names: List<String>, move: Boolean, viaQueue: Boolean = false) {
        if (names.isEmpty()) {
            status = "先選檔案或資料夾再按 ${if (move) "F6" else "F5"}"
            return
        }
        val srcLocation = pane(fromIndex).location
        val dstLocation = pane(1 - fromIndex).location
        val c = client
        if (c == null) {
            // 本機對本機不依賴 native：Kotlin 直接複製/移動（拖放與
            // F5/F6 共用這條）。牽涉 ADB 才需要 native core。
            if (srcLocation.endpoint !is Endpoint.Local ||
                dstLocation.endpoint !is Endpoint.Local
            ) {
                status = "ADB 傳輸需要 native core，但載入失敗：${nativeError?.message}"
                return
            }
            status = "${if (move) "移動" else "複製"}中：${names.size} 個項目 → ${dstLocation.display()}"
            scope.launch {
                val failure = withContext(Dispatchers.IO) {
                    var error: String? = null
                    for (name in names) {
                        runCatching {
                            kotlinCopyLocal(
                                File(srcLocation.path, name),
                                File(dstLocation.path),
                                move,
                            )
                        }.onFailure { error = "${name}：${it.message}" }
                    }
                    error
                }
                status = failure?.let { "${if (move) "移動" else "複製"}失敗：$it" }
                    ?: "已${if (move) "移動" else "複製"}：${names.size} 個項目 → ${dstLocation.display()}"
                reload(0); reload(1)
            }
            return
        }
        scope.launch {
            var taskCount = 0
            var failure: String? = null
            for (name in names) {
                val result = if (move) {
                    c.enqueueMove(srcLocation.join(name), dstLocation)
                } else {
                    c.enqueueCopy(srcLocation.join(name), dstLocation)
                }
                result
                    .onSuccess { taskCount += it.size }
                    .onFailure { failure = it.message }
            }
            status = failure?.let { "加入佇列失敗：$it" }
                ?: (if (viaQueue) "已添加到傳輸佇列（排在現有任務之後依序傳）：" else "已加入佇列：") +
                "${names.size} 個項目${if (move) "（移動）" else ""} → " +
                "${dstLocation.display()}（$taskCount 個任務）"
        }
    }

    fun confirmMkdir() {
        val name = mkdirName.trim()
        if (name.isEmpty() || name.contains('/') || name.contains('\\')) {
            status = "資料夾名稱不合法：$name"
            return
        }
        val target = pane(activePane)
        showMkdir = false
        val c = client
        if (c == null) {
            if (target.location.endpoint !is Endpoint.Local) {
                status = "ADB 建立資料夾需要 native core，但載入失敗：${nativeError?.message}"
                return
            }
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val dir = File(target.location.path, name)
                        if (dir.exists()) throw IllegalStateException("已存在：${dir.path}")
                        if (!dir.mkdirs()) throw IllegalStateException("無法建立：${dir.path}")
                    }
                }
                result
                    .onSuccess { status = "已建立資料夾：$name"; reload(activePane) }
                    .onFailure { status = "建立資料夾失敗：${it.message}" }
            }
            return
        }
        scope.launch {
            c.mkdir(target.location.join(name))
                .onSuccess { status = "已建立資料夾：$name"; reload(activePane) }
                .onFailure { status = "建立資料夾失敗：${it.message}" }
        }
    }

    fun confirmDelete() {
        val target = pane(activePane)
        val names = target.selectedEntries().map { it.name }
        val base = target.location
        showDelete = false
        val c = client
        if (c == null) {
            if (base.endpoint !is Endpoint.Local) {
                status = "ADB 刪除需要 native core，但載入失敗：${nativeError?.message}"
                return
            }
            scope.launch {
                val failure = withContext(Dispatchers.IO) {
                    var error: String? = null
                    for (name in names) {
                        val file = File(base.path, name)
                        if (!file.deleteRecursively()) {
                            error = "無法刪除：${file.path}"
                        }
                    }
                    error
                }
                status = failure?.let { "刪除失敗：$it" }
                    ?: "已刪除：${names.size} 個項目"
                reload(activePane)
            }
            return
        }
        scope.launch {
            var failure: String? = null
            for (name in names) {
                c.delete(base.join(name)).onFailure { failure = it.message }
            }
            status = failure?.let { "刪除失敗：$it" }
                ?: "已加入刪除佇列：${names.size} 個項目"
        }
    }

    fun requestDelete() {
        if (pane(activePane).selected.isEmpty()) {
            status = "先選檔案或資料夾再按 F8"
        } else {
            showDelete = true
        }
    }

    fun confirmRename() {
        val oldName = renameTarget ?: return
        val newName = renameText.trim()
        val target = pane(activePane)
        renameTarget = null
        if (newName.isEmpty() || newName.contains('/') || newName.contains('\\')) {
            status = "新名稱不合法：$newName"
            return
        }
        if (newName == oldName) return
        if (target.location.endpoint !is Endpoint.Local) {
            // commander-core session 有 rename，但 JNI Command 尚未開出來。
            status = "ADB 重新命名尚未實作（core 有 rename，JNI command 未接）"
            return
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val src = File(target.location.path, oldName)
                    val dst = File(target.location.path, newName)
                    if (dst.exists()) throw IllegalStateException("已存在：${dst.path}")
                    if (!src.renameTo(dst)) throw IllegalStateException("無法重新命名：${src.path}")
                }
            }
            result
                .onSuccess {
                    status = "已重新命名：$oldName → $newName"
                    target.selected = setOf(newName)
                    reload(activePane)
                }
                .onFailure { status = "重新命名失敗：${it.message}" }
        }
    }

    /** 右鍵選單動作：names 是右鍵當下選取的項目（多選時全部）。 */
    fun onContextAction(index: Int, action: ContextAction, names: List<String>) {
        activePane = index
        when (action) {
            ContextAction.Copy -> enqueueTransfer(index, names, move = false)
            ContextAction.Move -> enqueueTransfer(index, names, move = true)
            ContextAction.QueueCopy ->
                enqueueTransfer(index, names, move = false, viaQueue = true)
            ContextAction.QueueMove ->
                enqueueTransfer(index, names, move = true, viaQueue = true)
            ContextAction.Rename -> {
                val name = names.singleOrNull()
                if (name == null) {
                    status = "重新命名一次只能選一個項目"
                } else {
                    renameTarget = name
                    renameText = name
                }
            }
            ContextAction.Delete -> requestDelete()
            ContextAction.Mkdir -> { mkdirName = ""; showMkdir = true }
            ContextAction.Reload -> reloadPane(index)
        }
    }

    // 每次重組都把最新 lambda 註冊給 Window 層，避免捕捉到舊狀態。
    SideEffect {
        actions.copy = { enqueueTransfer(activePane, pane(activePane).selectedEntries().map { it.name }, move = false) }
        actions.move = { enqueueTransfer(activePane, pane(activePane).selectedEntries().map { it.name }, move = true) }
        actions.mkdir = { mkdirName = ""; showMkdir = true }
        actions.delete = { requestDelete() }
        actions.reload = { reloadPane(activePane) }
        actions.selectAll = { selectAll() }
        actions.dialogOpen = { showMkdir || showDelete || renameTarget != null || commandFocused }
    }

    LaunchedEffect(client) {
        // 本機列表不等 native：client 為 null 也先把兩窗格列出來。
        reloadAll()
        if (client != null) {
            // native 磁碟清單只當備援合併（Kotlin 清單已先顯示），
            // 不再決定預設位置、失敗也不蓋掉本機瀏覽。
            client.localRoots()
                .onSuccess { roots ->
                    localRoots = (localRoots + roots).distinct()
                }
            client.refreshTasks()
        }
    }
    // 右窗格預設：有裝置就顯示第一台的 /sdcard（使用者手動導航後不再搶）。
    // 狀態列裝置提示也掛這裡：只在 serial 集合變化時更新一次，
    // 背景掃描（core 每 2 秒）清單沒變就不碰狀態列。
    LaunchedEffect(devices, devicesScanned) {
        val serials = devices.mapTo(LinkedHashSet()) { it.serial }
        if (serials != lastDeviceSerials && (devicesScanned || serials.isNotEmpty())) {
            lastDeviceSerials = serials
            status = if (serials.isEmpty()) {
                "未偵測到 ADB 裝置：確認 USB 偵錯已開、裝置已授權（看裝置畫面 RSA 提示），或按窗格 ⟳ 重掃"
            } else {
                "偵測到裝置 ${serials.joinToString("、")}"
            }
        }
        val first = devices.firstOrNull()
        if (first != null && !rightTouched &&
            right.location != Location.adb(first.serial, "/sdcard")
        ) {
            right.location = Location.adb(first.serial, "/sdcard")
            reload(1)
        }
    }
    // 任務完成後刷新兩邊列表（刪除/移動也走這條）。
    LaunchedEffect(client) {
        client?.events?.collect { event ->
            if (event is CoreEvent.TaskFinished) {
                reload(0); reload(1)
            }
            if (event is CoreEvent.TaskFailed) {
                status = "任務 ${event.id} 失敗：${event.message}"
            }
            if (event is CoreEvent.QueuePaused) status = "傳輸佇列已暫停"
            if (event is CoreEvent.QueueResumed) status = "傳輸佇列繼續傳輸"
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(colors.bg)
            .onGloballyPositioned { geometry.rootPos = it.positionInWindow() },
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(2.dp)) {
            MenuBar(
                onThemeChange = onThemeChange,
                onMenuClick = { status = "選單「$it」尚未實作" },
            )
            ToolBar(
                onReload = { reloadPane(activePane) },
                onParent = {
                    pane(activePane).location.parent()?.let { navigate(activePane, it) }
                },
                onMkdir = { actions.mkdir() },
                onDelete = { actions.delete() },
                onSwap = {
                    val tmp = left.location
                    left.location = right.location
                    right.location = tmp
                    leftTouched = true; rightTouched = true
                    reload(0); reload(1)
                },
            )
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                for (index in 0..1) {
                    if (index == 1) Spacer(Modifier.width(3.dp))
                    FilePane(
                        state = pane(index),
                        localRoots = localRoots,
                        devices = devices,
                        onReloadPane = { reloadPane(index) },
                        onNetworkNeighborhood = {
                            val first = devices.firstOrNull()
                            if (first != null) {
                                navigate(index, Location.adb(first.serial, "/sdcard"))
                            } else {
                                status = "Network Neighborhood：未偵測到 ADB 裝置"
                            }
                        },
                        active = activePane == index,
                        dropHighlighted = dragFrom != null && dragFrom != index && dropHover,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        modifiers = modifiers,
                        onActivate = { activePane = index },
                        onNavigate = { navigate(index, it) },
                        onSelect = { entryIndex, entry, ctrl, shift ->
                            select(index, entryIndex, entry, ctrl, shift)
                        },
                        onBounds = { geometry.paneBounds[index] = it },
                        onDragStart = { entry, windowPos ->
                            activePane = index
                            val target = pane(index)
                            if (entry.name !in target.selected) {
                                target.selected = setOf(entry.name)
                                target.anchorIndex =
                                    target.files.indexOfFirst { it.name == entry.name }
                            }
                            dragFrom = index
                            dragNames = target.selectedEntries().map { it.name }
                            dragPos = windowPos
                            dropHover = false
                        },
                        onDrag = { delta ->
                            dragPos += delta
                            val from = dragFrom
                            dropHover = from != null &&
                                geometry.paneBounds[1 - from]?.contains(dragPos) == true
                        },
                        onDragEnd = {
                            val from = dragFrom
                            val names = dragNames
                            val hover = dropHover
                            dragFrom = null
                            dragNames = emptyList()
                            dropHover = false
                            if (from != null && hover && names.isNotEmpty()) {
                                // 放開時按住 Shift = 移動，否則複製。
                                enqueueTransfer(from, names, move = modifiers().shift)
                            }
                        },
                        onContextAction = { action, names ->
                            onContextAction(index, action, names)
                        },
                        onDragCancel = {
                            dragFrom = null
                            dragNames = emptyList()
                            dropHover = false
                        },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    status,
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                    modifier = Modifier.weight(1f),
                )
                if (queueHidden && visibleTasks.isNotEmpty()) {
                    Chip("顯示傳輸佇列 (${visibleTasks.size})", highlighted = false) {
                        queueHidden = false
                    }
                    Spacer(Modifier.width(4.dp))
                }
                Chip("重啟 ADB server", highlighted = false) {
                    val c = client ?: run {
                        status = "native core 未載入，無法重啟 ADB server：${nativeError?.message}"
                        return@Chip
                    }
                    scope.launch {
                        status = "重啟 ADB server 中…"
                        c.restartAdb()
                            .onSuccess { status = "ADB server 已重啟"; reloadAll() }
                            .onFailure { status = "重啟 ADB server 失敗：${it.message}" }
                    }
                }
            }
            CommandLine(
                location = pane(activePane).location,
                text = commandText,
                onTextChange = { commandText = it },
                onFocusChange = { commandFocused = it },
                onSubmit = {
                    val input = commandText.trim()
                    if (input.isNotEmpty()) {
                        val current = pane(activePane).location
                        val target = when {
                            current.endpoint is Endpoint.Adb && input.startsWith("/") ->
                                Location.adb(
                                    (current.endpoint as Endpoint.Adb).serial, input
                                )
                            File(input).isDirectory -> Location.local(input)
                            else -> null
                        }
                        if (target != null) {
                            navigate(activePane, target)
                            commandText = ""
                        } else {
                            status = "命令列路徑不存在或不是資料夾：$input"
                        }
                    }
                },
            )
            FKeyBar(
                onView = { status = "F3 View 尚未實作" },
                onEdit = { status = "F4 Edit 尚未實作" },
                onCopy = { actions.copy() },
                onMove = { actions.move() },
                onMkdir = { actions.mkdir() },
                onDelete = { actions.delete() },
                onExit = onExit,
            )
        }

        // 佇列浮動視窗：overlay 在右下角，不擠壓窗格（TC BTM 風格）。
        if (!queueHidden && visibleTasks.isNotEmpty()) {
            QueueFloatingWindow(
                tasks = visibleTasks,
                paused = queuePaused,
                collapsed = queueCollapsed,
                onToggleCollapsed = { queueCollapsed = !queueCollapsed },
                onHide = { queueHidden = true },
                onPauseResume = {
                    val c = client ?: run {
                        status = "native core 未載入，無法控制佇列：${nativeError?.message}"
                        return@QueueFloatingWindow
                    }
                    scope.launch {
                        val result = if (queuePaused) c.resume() else c.pause()
                        result.onFailure {
                            status = "佇列控制失敗：${it.message}"
                        }
                    }
                },
                onCancelTask = { id ->
                    val c = client ?: return@QueueFloatingWindow
                    scope.launch {
                        c.cancel(id).onFailure { status = "取消任務 $id 失敗：${it.message}" }
                    }
                },
                onClearFinished = {
                    clearedTaskIds = clearedTaskIds + visibleTasks
                        .filter {
                            it.status is TaskStatusUi.Finished ||
                                it.status is TaskStatusUi.Failed ||
                                it.status is TaskStatusUi.Cancelled
                        }
                        .map { it.id }
                },
                modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = 64.dp)
                    .width(470.dp),
            )
        }

        if (showMkdir) {
            MkdirDialog(
                location = pane(activePane).location,
                name = mkdirName,
                onNameChange = { mkdirName = it },
                onConfirm = { confirmMkdir() },
                onCancel = { showMkdir = false },
            )
        }
        renameTarget?.let { oldName ->
            RenameDialog(
                oldName = oldName,
                text = renameText,
                onTextChange = { renameText = it },
                onConfirm = { confirmRename() },
                onCancel = { renameTarget = null },
            )
        }
        if (showDelete) {
            DeleteDialog(
                names = pane(activePane).selectedEntries().map { it.name },
                onConfirm = { confirmDelete() },
                onCancel = { showDelete = false },
            )
        }

        // 拖曳 ghost：跟著游標的浮層，顯示拖的項目數（Shift 時標移動）。
        if (dragFrom != null && dragNames.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (dragPos.x - geometry.rootPos.x + 14f).roundToInt(),
                            (dragPos.y - geometry.rootPos.y + 14f).roundToInt(),
                        )
                    }
                    .background(colors.accent, RoundedCornerShape(4.dp))
                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                BasicText(
                    "${dragNames.size} 個項目" + if (modifiers().shift) "（移動）" else "",
                    style = TextStyle(
                        color = colors.onAccent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }
}


// 元件
// ---------------------------------------------------------------------------

@Composable
private fun MenuBar(
    onThemeChange: (CommanderColors) -> Unit,
    onMenuClick: (String) -> Unit,
) {
    val colors = LocalCommanderColors.current
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.bg)
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf("File", "Mark", "Commands", "Net", "Show", "Configuration", "Start")
            .forEach { menu ->
                BasicText(
                    menu,
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                    modifier = Modifier.clickable { onMenuClick(menu) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        Spacer(Modifier.weight(1f))
        AllThemes.forEach { theme ->
            Box(
                modifier = Modifier
                    .padding(start = 3.dp)
                    .background(
                        if (theme == colors) colors.accent else colors.button,
                    )
                    .border(1.dp, colors.line)
                    .clickable { onThemeChange(theme) }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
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

/** TC 工具列：只放真的有功能的符號按鈕。 */
@Composable
private fun ToolBar(
    onReload: () -> Unit,
    onParent: () -> Unit,
    onMkdir: () -> Unit,
    onDelete: () -> Unit,
    onSwap: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    val buttons = listOf(
        "⟳" to onReload,
        "↑" to onParent,
        "＋" to onMkdir,
        "✕" to onDelete,
        "⇄" to onSwap,
    )
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.bg)
            .border(1.dp, colors.line)
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        buttons.forEach { (label, action) ->
            Box(
                modifier = Modifier.padding(end = 2.dp)
                    .background(colors.button)
                    .border(1.dp, colors.line)
                    .clickable { action() }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = TextStyle(color = colors.ink, fontSize = 13.sp),
                )
            }
        }
    }
}

/** TC 命令列：active 路徑 + > 輸入框，Enter 跳到輸入路徑。 */
@Composable
private fun CommandLine(
    location: Location,
    text: String,
    onTextChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, colors.line)
            .background(colors.pane)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            tcPath(location) + ">",
            style = TextStyle(color = colors.ink, fontSize = 12.sp),
        )
        BasicTextField(
            value = text,
            onValueChange = onTextChange,
            singleLine = true,
            textStyle = TextStyle(color = colors.ink, fontSize = 12.sp),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.weight(1f)
                .onFocusChanged { onFocusChange(it.isFocused) }
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown &&
                        (event.key == Key.Enter || event.key == Key.NumPadEnter)
                    ) {
                        onSubmit(); true
                    } else {
                        false
                    }
                }
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

/** TC 路徑列形式：e:\\新增資料夾 (3)\\*.*，ADB 用 \\\\serial\\path\\*.*。 */
private fun tcPath(location: Location): String = when (val e = location.endpoint) {
    Endpoint.Local -> location.path.trimEnd('\\', '/') + "\\"
    is Endpoint.Adb -> "\\\\" + e.serial + location.path.replace('/', '\\') + "\\"
}

private fun tcPathMask(location: Location): String = tcPath(location) + "*.*"

/** 磁碟根目錄短名：C:\\ -> C:，/ -> /，home 路徑 -> ~。 */
private fun rootLabel(root: String): String = when {
    root.length >= 2 && root[1] == ':' -> root.substring(0, 2)
    root == "/" -> "/"
    else -> "~"
}

/**
 * 每個窗格自己的磁碟下拉框（TC 形式）：顯示目前磁碟字母，點開清單
 * 各磁碟字母+標籤、ADB 裝置、最後 Network Neighborhood；旁邊顯示
 * 該磁碟可用空間，最右邊 ⟳ 重讀該窗格。
 */
@Composable
private fun PaneDriveBar(
    location: Location,
    localRoots: List<String>,
    devices: List<DeviceInfoUi>,
    onNavigate: (Location) -> Unit,
    onNetworkNeighborhood: () -> Unit,
    onReload: () -> Unit,
) {
    val colors = LocalCommanderColors.current
    var expanded by remember { mutableStateOf(false) }
    val currentRoot = if (location.endpoint is Endpoint.Local) {
        localRoots
            .filter { location.path.startsWith(it, ignoreCase = true) }
            .maxByOrNull { it.length }
    } else {
        null
    }
    val driveLetter = when (val e = location.endpoint) {
        Endpoint.Local -> currentRoot?.let { rootLabel(it).lowercase() } ?: "?"
        is Endpoint.Adb -> "\\"
    }
    val volumeLabels = remember(localRoots) {
        localRoots.associateWith { root ->
            runCatching {
                FileSystemView.getFileSystemView()
                    .getSystemDisplayName(File(root))
                    .substringBefore(" (")
                    .trim()
            }.getOrDefault("")
        }
    }
    val spaceText = when (val e = location.endpoint) {
        Endpoint.Local -> currentRoot?.let { root ->
            val file = File(root)
            val freeK = file.usableSpace / 1024
            val totalK = file.totalSpace / 1024
            val label = volumeLabels[root].orEmpty()
            (if (label.isNotEmpty()) "[$label] " else "") +
                "${grouped(freeK)} k of ${grouped(totalK)} k free"
        } ?: ""
        is Endpoint.Adb -> "ADB · ${e.serial}"
    }
    Box(modifier = Modifier.fillMaxWidth().zIndex(2f)) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .background(colors.header)
                .padding(horizontal = 3.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.background(colors.pane)
                    .border(1.dp, colors.line)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    driveLetter,
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                    modifier = Modifier.width(28.dp),
                )
                BasicText(
                    "▾",
                    style = TextStyle(color = colors.muted, fontSize = 11.sp),
                )
            }
            Spacer(Modifier.width(6.dp))
            BasicText(
                spaceText,
                style = TextStyle(color = colors.ink, fontSize = 12.sp),
                modifier = Modifier.weight(1f),
            )
            Chip("⟳", highlighted = false, onClick = onReload)
        }
        if (expanded) {
            Column(
                modifier = Modifier.offset(y = 26.dp)
                    .width(260.dp)
                    .background(colors.pane)
                    .border(1.dp, colors.line)
                    .padding(vertical = 2.dp),
            ) {
                localRoots.forEach { root ->
                    val label = volumeLabels[root].orEmpty()
                    val selected = root == currentRoot
                    BasicText(
                        rootLabel(root).lowercase().removeSuffix(":") +
                            if (label.isNotEmpty()) "  $label" else "",
                        style = TextStyle(
                            color = if (selected) colors.onAccent else colors.ink,
                            fontSize = 12.sp,
                        ),
                        modifier = Modifier.fillMaxWidth()
                            .background(
                                if (selected) colors.accent else Color.Transparent
                            )
                            .clickable {
                                expanded = false
                                onNavigate(Location.local(root))
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                devices.forEach { device ->
                    BasicText(
                        "\\  ADB · ${device.serial}" +
                            if (device.state != "device") " (${device.state})" else "",
                        style = TextStyle(color = colors.ink, fontSize = 12.sp),
                        modifier = Modifier.fillMaxWidth()
                            .clickable {
                                expanded = false
                                onNavigate(Location.adb(device.serial, "/sdcard"))
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                BasicText(
                    "\\  Network Neighborhood",
                    style = TextStyle(color = colors.ink, fontSize = 12.sp),
                    modifier = Modifier.fillMaxWidth()
                        .clickable {
                            expanded = false
                            onNetworkNeighborhood()
                        }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

/** 千分位整數（TC Size/空間欄）。 */
private fun grouped(value: Long): String =
    value.toString().reversed().chunked(3).joinToString(",").reversed()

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

/** TC Size 欄：資料夾 <DIR>，檔案千分位 bytes。 */
private fun formatSize(entry: FileEntryUi): String =
    if (entry.isDir) "<DIR>" else grouped(entry.size)

private fun formatDate(modified: Long?): String =
    modified?.let { SimpleDateFormat("yyyy/MM/dd HH:mm").format(Date(it * 1000)) } ?: ""

/** Ext 欄：副檔名拆出來（資料夾與 dotfile 無副檔名）。 */
private fun splitExt(entry: FileEntryUi): Pair<String, String> {
    if (entry.isDir) return entry.name to ""
    val idx = entry.name.lastIndexOf('.')
    return if (idx > 0) {
        entry.name.substring(0, idx) to entry.name.substring(idx + 1)
    } else {
        entry.name to ""
    }
}

/** Attr 欄：本機 d/r/h 簡化，ADB ---。 */
private fun attrText(location: Location, entry: FileEntryUi): String {
    if (location.endpoint !is Endpoint.Local) return "---"
    val file = File(location.path, entry.name)
    val attrs = buildString {
        if (entry.isDir) append('d')
        if (file.exists() && !file.canWrite()) append('r')
        if (entry.isHidden) append('h')
    }
    return attrs.ifEmpty { "---" }
}

/**
 * 五欄共用欄寬：表頭、[..] 列、檔案列都用同一份定義，保證對齊。
 * Name 用 weight 吃剩餘寬度（視窗窄時只有它縮），其餘固定寬不擠壓；
 * 欄間以細分隔線 + 間距分開，Size 右對齊才不會跟 Date 黏在一起。
 */
private object PaneColumns {
    val ext = 56.dp
    val size = 108.dp
    val date = 126.dp
    val attr = 48.dp
}

@Composable
private fun ColumnDivider() {
    val colors = LocalCommanderColors.current
    Spacer(Modifier.width(4.dp))
    Box(Modifier.width(1.dp).height(14.dp).background(colors.line))
    Spacer(Modifier.width(4.dp))
}

/** 右鍵選單動作（TC 檔案右鍵選單）。 */
private enum class ContextAction {
    Copy, Move, QueueCopy, QueueMove, Rename, Delete, Mkdir, Reload
}

/**
 * 右鍵（secondary）按下偵測：在 Initial pass 攔截並 consume，
 * 不干擾左鍵 clickable 與拖放；回報按下位置（相對本元件）。
 */
private fun Modifier.onSecondaryClick(onClick: (Offset) -> Unit): Modifier =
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
private fun ContextMenuOverlay(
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

@Composable
private fun FilePane(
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
        // 路徑列：e:\\新增資料夾 (3)\\*.*，active 深藍底白字。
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




/**
 * TC Background Transfer Manager 風格浮動視窗：overlay 在主視窗右下角，
 * 任務照 id 依序顯示（core 單 worker 循序執行），可暫停/繼續、取消
 * 單一任務、清除已完成、收合或隱藏（有新任務自動再出現）。
 */
@Composable
private fun QueueFloatingWindow(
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
private fun QueueTaskRow(task: TaskUi, onCancelTask: (Long) -> Unit) {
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


@Composable
private fun FKeyBar(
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

// ---------------------------------------------------------------------------
// 對話框：自刻、配合 Theme，不用 Material3。Enter 確認、Esc 取消。
// ---------------------------------------------------------------------------

@Composable
private fun DialogScrim(onCancel: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable { onCancel() },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun DialogButton(label: String, hot: Boolean, onClick: () -> Unit) {
    val colors = LocalCommanderColors.current
    Box(
        modifier = Modifier
            .background(if (hot) colors.accent else colors.button, RoundedCornerShape(4.dp))
            .border(1.dp, colors.line, RoundedCornerShape(4.dp))
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            label,
            style = TextStyle(
                color = if (hot) colors.onAccent else colors.ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}

@Composable
private fun MkdirDialog(
    location: Location,
    name: String,
    onNameChange: (String) -> Unit,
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
                .clickable { }
                .padding(14.dp),
        ) {
            BasicText(
                "新資料夾",
                style = TextStyle(color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                "建立在 ${location.display()}",
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
            Spacer(Modifier.height(10.dp))
            BasicTextField(
                value = name,
                onValueChange = onNameChange,
                singleLine = true,
                textStyle = TextStyle(color = colors.ink, fontSize = 13.sp),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth()
                    .background(colors.header, RoundedCornerShape(4.dp))
                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 7.dp)
                    .focusRequester(focusRequester),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                DialogButton("取消 (Esc)", hot = false, onClick = onCancel)
                Spacer(Modifier.width(6.dp))
                DialogButton("建立 (Enter)", hot = true, onClick = onConfirm)
            }
        }
    }
}

@Composable
private fun RenameDialog(
    oldName: String,
    text: String,
    onTextChange: (String) -> Unit,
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
                .clickable { }
                .padding(14.dp),
        ) {
            BasicText(
                "重新命名",
                style = TextStyle(color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                oldName,
                style = TextStyle(color = colors.muted, fontSize = 11.sp),
            )
            Spacer(Modifier.height(10.dp))
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                singleLine = true,
                textStyle = TextStyle(color = colors.ink, fontSize = 13.sp),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth()
                    .background(colors.header, RoundedCornerShape(4.dp))
                    .border(1.dp, colors.line, RoundedCornerShape(4.dp))
                    .padding(horizontal = 8.dp, vertical = 7.dp)
                    .focusRequester(focusRequester),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                Spacer(Modifier.weight(1f))
                DialogButton("取消 (Esc)", hot = false, onClick = onCancel)
                Spacer(Modifier.width(6.dp))
                DialogButton("確定 (Enter)", hot = true, onClick = onConfirm)
            }
        }
    }
}

@Composable
private fun DeleteDialog(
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
