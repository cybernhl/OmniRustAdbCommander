package idv.neo.commander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import idv.neo.commander.Geometry
import idv.neo.commander.Modifiers
import idv.neo.commander.PaneState
import idv.neo.commander.WindowActions
import idv.neo.commander.client.CoreClient
import idv.neo.commander.model.CoreEvent
import idv.neo.commander.model.DeviceInfoUi
import idv.neo.commander.model.Endpoint
import idv.neo.commander.model.FileEntryUi
import idv.neo.commander.model.Location
import idv.neo.commander.model.TaskStatusUi
import idv.neo.commander.model.TaskUi
import idv.neo.commander.theme.CommanderColors
import idv.neo.commander.theme.LocalCommanderColors
import idv.neo.commander.ui.dialogs.DeleteDialog
import idv.neo.commander.ui.dialogs.MkdirDialog
import idv.neo.commander.ui.dialogs.RenameDialog
import idv.neo.commander.utils.kotlinCopyLocal
import idv.neo.commander.utils.kotlinListLocalDir
import idv.neo.commander.utils.kotlinLocalRoots
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CommanderApp(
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
