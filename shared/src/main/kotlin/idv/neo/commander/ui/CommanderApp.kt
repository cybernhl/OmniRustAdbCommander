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
import idv.neo.commander.ui.dialogs.NonEmptyDirDialog
import idv.neo.commander.ui.dialogs.OverwriteDecision
import idv.neo.commander.ui.dialogs.OverwriteDialog
import idv.neo.commander.ui.dialogs.OverwritePolicy
import idv.neo.commander.ui.dialogs.RenameDialog
import idv.neo.commander.ui.dialogs.TransferDialog
import idv.neo.commander.utils.kotlinAppendLocal
import idv.neo.commander.utils.kotlinCopyLocal
import idv.neo.commander.utils.kotlinListLocalDir
import idv.neo.commander.utils.kotlinLocalRoots
import idv.neo.commander.utils.matchesMask
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 已通過覆蓋檢查、等待加入佇列的一個項目。 */
private data class ApprovedTransfer(
    val entry: FileEntryUi,
    val dstName: String?,
    val append: Boolean,
)

/** 刪除非空資料夾再問一次（TC）：刪除/全部刪除/跳過/取消。 */
enum class NonEmptyDecision { Delete, DeleteAll, Skip, Cancel }

private class NonEmptyPrompt(
    val name: String,
    val deferred: CompletableDeferred<NonEmptyDecision>,
)

/** 覆蓋確認等待中：UI 顯示對話框，使用者決定後 complete deferred。 */
private class OverwritePrompt(
    val entry: FileEntryUi,
    val dstEntry: FileEntryUi,
    val srcLabel: String,
    val dstLabel: String,
    val remainingConflicts: Int,
    val canAppend: Boolean,
    val deferred: CompletableDeferred<OverwriteDecision>,
)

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
    // TC 形態：一個 BTM 視窗（進度上、佇列清單下）+ 前景傳輸對話框
    // （F5/F6 確定）+ 按後台後的小浮動視窗。BTM 可拖曳、可拉大縮小、
    // 可隱藏叫回；有新任務進佇列自動再出現。
    // 完成/取消/失敗任務自動從清單移除（TC 行為）；失敗留一條可關閉
    // 的錯誤提示在 BTM 與狀態列，不卡清單、不需清除完成。
    var btmHidden by remember { mutableStateOf(false) }
    var btmOffset by remember { mutableStateOf(IntOffset.Zero) }
    var btmWidth by remember { mutableStateOf(470.dp) }
    var btmListHeight by remember { mutableStateOf(160.dp) }
    var foregroundBatch by remember { mutableStateOf<ForegroundBatch?>(null) }
    var foregroundInBackground by remember { mutableStateOf(false) }
    var miniOffset by remember { mutableStateOf(IntOffset.Zero) }
    // 中止確認等待中：要取消的任務 id 集合（前景整批或 BTM 選定一筆）。
    var abortTaskIds by remember { mutableStateOf<Set<Long>?>(null) }
    var failedNotice by remember { mutableStateOf<String?>(null) }
    var lastSeenTaskId by remember { mutableStateOf(0L) }
    // 清單只留佇列中/傳輸中，順序＝放入時間（core pending 順序）。
    val visibleTasks = tasks.filter {
        it.status is TaskStatusUi.Queued || it.status is TaskStatusUi.Running
    }
    LaunchedEffect(tasks) {
        val maxId = tasks.maxOfOrNull { it.id } ?: 0L
        if (maxId > lastSeenTaskId) {
            lastSeenTaskId = maxId
            btmHidden = false
        }
        // 前景批次全部結束（完成/失敗/取消）→ 對話框/小視窗自動消失。
        val batch = foregroundBatch
        if (batch != null && batchStats(batch, tasks).allDone) {
            foregroundBatch = null
            foregroundInBackground = false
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
    // F5/F6 傳輸對話框與覆蓋確認、佇列速度限制。
    var speedLimitKbps by remember { mutableStateOf<Long?>(null) }
    var transferFrom by remember { mutableStateOf<Int?>(null) }
    var transferEntries by remember { mutableStateOf<List<FileEntryUi>>(emptyList()) }
    var transferMove by remember { mutableStateOf(false) }
    var transferDstEndpoint by remember { mutableStateOf<Endpoint>(Endpoint.Local) }
    var transferDstText by remember { mutableStateOf("") }
    var transferMask by remember { mutableStateOf("*.*") }
    var transferPolicy by remember { mutableStateOf(OverwritePolicy.Ask) }
    var overwritePrompt by remember { mutableStateOf<OverwritePrompt?>(null) }
    var nonEmptyPrompt by remember { mutableStateOf<NonEmptyPrompt?>(null) }
    var overwriteRenameText by remember { mutableStateOf("") }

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
                    target.selected = target.selected.filterTo(LinkedHashSet()) { it in names }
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
                target.selected = range.mapNotNullTo(LinkedHashSet()) {
                    target.files.getOrNull(it)?.name
                }
            }
            ctrl -> {
                target.selected = if (entry.name in target.selected) {
                    target.selected.filterTo(LinkedHashSet()) { it != entry.name }
                } else {
                    LinkedHashSet(target.selected).apply { add(entry.name) }
                }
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
        target.selected = target.files.mapTo(LinkedHashSet()) { it.name }
        target.anchorIndex = 0
        status = "已選 ${target.selected.size} 個項目"
    }

    /** 覆蓋檢查通過後真正加入佇列（附加走本機直接執行，不進佇列）。 */
    suspend fun enqueueApproved(
        fromIndex: Int,
        srcLocation: Location,
        dstLocation: Location,
        approved: List<ApprovedTransfer>,
        move: Boolean,
        viaQueue: Boolean,
        skipped: Int,
        overwriteCheckSkipped: Boolean,
    ) {
        val verb = if (move) "移動" else "複製"
        if (approved.isEmpty()) {
            status = "沒有要${verb}的項目（跳過 $skipped 個）"
            return
        }
        val appendItems = approved.filter { it.append }
        val normalItems = approved.filterNot { it.append }
        var failure: String? = null
        if (appendItems.isNotEmpty()) {
            failure = withContext(Dispatchers.IO) {
                var error: String? = null
                for (item in appendItems) {
                    runCatching {
                        kotlinAppendLocal(
                            File(srcLocation.path, item.entry.name),
                            File(dstLocation.path, item.entry.name),
                            move,
                        )
                    }.onFailure { error = "${item.entry.name}：${it.message}" }
                }
                error
            }
        }
        val c = client
        if (c == null) {
            // 本機對本機不依賴 native：Kotlin 直接複製/移動。
            // 牽涉 ADB 才需要 native core。
            if (normalItems.isNotEmpty() &&
                (srcLocation.endpoint !is Endpoint.Local ||
                    dstLocation.endpoint !is Endpoint.Local)
            ) {
                status = "ADB 傳輸需要 native core，但載入失敗：${nativeError?.message}"
                return
            }
            if (normalItems.isNotEmpty()) {
                val copyFailure = withContext(Dispatchers.IO) {
                    var error: String? = null
                    for (item in normalItems) {
                        runCatching {
                            kotlinCopyLocal(
                                File(srcLocation.path, item.entry.name),
                                File(dstLocation.path),
                                move,
                                item.dstName,
                            )
                        }.onFailure { error = "${item.entry.name}：${it.message}" }
                    }
                    error
                }
                if (failure == null) failure = copyFailure
            }
            pane(fromIndex).selected = emptySet()
            pane(fromIndex).anchorIndex = null
            status = failure?.let { "${verb}失敗：$it" }
                ?: "已${verb}：${approved.size} 個項目 → ${dstLocation.display()}" +
                (if (skipped > 0) "（跳過 $skipped 個）" else "")
            reload(0); reload(1)
            return
        }
        val taskIds = mutableListOf<Long>()
        for (item in normalItems) {
            val result = if (move) {
                c.enqueueMove(srcLocation.join(item.entry.name), dstLocation, item.dstName)
            } else {
                c.enqueueCopy(srcLocation.join(item.entry.name), dstLocation, item.dstName)
            }
            result
                .onSuccess { taskIds += it }
                .onFailure { if (failure == null) failure = it.message }
        }
        // TC：進佇列後選取自動清除。F2 隊列顯示 BTM；確定走前景
        // 進度對話框追蹤這批任務（同一 core 佇列依序執行）。
        pane(fromIndex).selected = emptySet()
        pane(fromIndex).anchorIndex = null
        if (taskIds.isNotEmpty()) {
            if (viaQueue) {
                btmHidden = false
            } else {
                foregroundBatch = ForegroundBatch(
                    taskIds.toSet(),
                    verb = when {
                        dstLocation.endpoint is Endpoint.Adb && !move -> "上傳"
                        else -> verb
                    },
                )
                foregroundInBackground = false
            }
        }
        status = failure?.let { "加入佇列失敗：$it" }
            ?: (if (viaQueue) "已添加到傳輸佇列（排在現有任務之後依序傳）：" else "開始${verb}：") +
            "${normalItems.size} 個項目${if (move) "（移動）" else ""} → " +
            "${dstLocation.display()}（${taskIds.size} 個任務）" +
            (if (appendItems.isNotEmpty()) "，附加 ${appendItems.size} 個（本機直接執行）" else "") +
            (if (skipped > 0) "，跳過 $skipped 個" else "") +
            (if (overwriteCheckSkipped) "；目的清單讀不到，覆蓋檢查略過" else "")
        if (appendItems.isNotEmpty()) {
            reload(0); reload(1)
        }
    }

    /**
     * 覆蓋檢查 + 逐一詢問，通過的才一次加入佇列；取消 = 全部不加入。
     * 只檢查頂層同名（資料夾對資料夾合併不詢問，內部同名檔案目前
     * 直接覆蓋，不逐一詢問）。
     */
    fun startTransfer(
        fromIndex: Int,
        entries: List<FileEntryUi>,
        move: Boolean,
        dst: Location,
        viaQueue: Boolean,
        initialPolicy: OverwritePolicy,
    ) {
        val srcLocation = pane(fromIndex).location
        if (srcLocation.endpoint == dst.endpoint &&
            srcLocation.path.trimEnd('/', '\\') == dst.path.trimEnd('/', '\\')
        ) {
            status = "來源與目的相同（${dst.display()}），不傳輸"
            return
        }
        scope.launch {
            val c = client
            val dstEntries: List<FileEntryUi>? = when {
                c != null -> c.listDir(dst).getOrNull()
                dst.endpoint is Endpoint.Local -> withContext(Dispatchers.IO) {
                    runCatching { kotlinListLocalDir(dst.path) }.getOrNull()
                }
                else -> null
            }
            var policy = initialPolicy
            val approved = mutableListOf<ApprovedTransfer>()
            var skipped = 0
            var cancelled = false
            val conflictsTotal = entries.count { entry ->
                dstEntries?.any {
                    it.name == entry.name && !(entry.isDir && it.isDir)
                } == true
            }
            var conflictsSeen = 0
            for (entry in entries) {
                val dstEntry = dstEntries?.firstOrNull { it.name == entry.name }
                val isConflict = dstEntry != null && !(entry.isDir && dstEntry.isDir)
                if (!isConflict) {
                    approved += ApprovedTransfer(entry, null, append = false)
                    continue
                }
                conflictsSeen++
                when (policy) {
                    OverwritePolicy.ReplaceAll ->
                        approved += ApprovedTransfer(entry, null, append = false)
                    OverwritePolicy.SkipAll -> skipped++
                    OverwritePolicy.Ask -> {
                        val deferred = CompletableDeferred<OverwriteDecision>()
                        overwriteRenameText = entry.name
                        overwritePrompt = OverwritePrompt(
                            entry = entry,
                            dstEntry = dstEntry,
                            srcLabel = srcLocation.join(entry.name).display(),
                            dstLabel = dst.join(entry.name).display(),
                            remainingConflicts = conflictsTotal - conflictsSeen,
                            canAppend = srcLocation.endpoint is Endpoint.Local &&
                                dst.endpoint is Endpoint.Local &&
                                !entry.isDir && !dstEntry.isDir,
                            deferred = deferred,
                        )
                        val decision = deferred.await()
                        overwritePrompt = null
                        when (decision) {
                            OverwriteDecision.Replace ->
                                approved += ApprovedTransfer(entry, null, append = false)
                            OverwriteDecision.ReplaceAll -> {
                                policy = OverwritePolicy.ReplaceAll
                                approved += ApprovedTransfer(entry, null, append = false)
                            }
                            OverwriteDecision.Skip -> skipped++
                            OverwriteDecision.SkipAll -> {
                                policy = OverwritePolicy.SkipAll
                                skipped++
                            }
                            OverwriteDecision.Cancel -> {
                                cancelled = true
                                break
                            }
                            OverwriteDecision.Rename -> {
                                val newName = overwriteRenameText.trim()
                                if (newName.isEmpty() || newName.contains('/') ||
                                    newName.contains('\\')
                                ) {
                                    status = "重新命名不合法：$newName，已取消本次傳輸"
                                    cancelled = true
                                    break
                                }
                                approved += ApprovedTransfer(entry, newName, append = false)
                            }
                            OverwriteDecision.Append ->
                                approved += ApprovedTransfer(entry, null, append = true)
                        }
                    }
                }
            }
            if (cancelled) {
                if (!status.contains("重新命名不合法")) {
                    status = "已取消${if (move) "移動" else "複製"}，未加入任何任務"
                }
                return@launch
            }
            enqueueApproved(
                fromIndex, srcLocation, dst, approved, move, viaQueue, skipped,
                overwriteCheckSkipped = dstEntries == null,
            )
        }
    }

    /**
     * 直接傳輸（拖放、右鍵複製/移動/添加到佇列）：目的固定另一窗格，
     * 但一樣先做覆蓋檢查（TC 行為），衝突逐一跳對話框。
     */
    fun enqueueTransfer(fromIndex: Int, names: List<String>, move: Boolean, viaQueue: Boolean = false) {
        if (names.isEmpty()) {
            status = "先選檔案或資料夾再按 ${if (move) "F6" else "F5"}"
            return
        }
        val byName = pane(fromIndex).files.associateBy { it.name }
        val entries = names.mapNotNull { byName[it] }
        startTransfer(
            fromIndex, entries, move,
            pane(1 - fromIndex).location, viaQueue, OverwritePolicy.Ask,
        )
    }

    /** F5/F6：先開 TC 傳輸對話框（目的可編輯、遮罩、選項），確定才傳。 */
    fun requestTransferDialog(fromIndex: Int, move: Boolean) {
        val entries = pane(fromIndex).selectedEntries()
        if (entries.isEmpty()) {
            status = "先選檔案或資料夾再按 ${if (move) "F6" else "F5"}"
            return
        }
        val dst = pane(1 - fromIndex).location
        transferFrom = fromIndex
        transferEntries = entries
        transferMove = move
        transferDstEndpoint = dst.endpoint
        transferDstText = dst.path
        transferMask = "*.*"
        transferPolicy = OverwritePolicy.Ask
    }

    fun confirmTransferDialog(viaQueue: Boolean) {
        val fromIndex = transferFrom ?: return
        val dstPath = transferDstText.trim()
        if (dstPath.isEmpty()) {
            status = "目的路徑不能空白"
            return
        }
        val filtered = transferEntries.filter {
            matchesMask(it.name, it.isDir, transferMask)
        }
        if (filtered.isEmpty()) {
            status = "檔案類型遮罩「$transferMask」沒有符合的檔案，改一下再確定"
            return
        }
        transferFrom = null
        startTransfer(
            fromIndex, filtered, transferMove,
            Location(transferDstEndpoint, dstPath), viaQueue, transferPolicy,
        )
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
        val entries = target.selectedEntries()
        val base = target.location
        showDelete = false
        val c = client
        if (c == null && base.endpoint !is Endpoint.Local) {
            status = "ADB 刪除需要 native core，但載入失敗：${nativeError?.message}"
            return
        }
        scope.launch {
            // TC：非空資料夾逐一再問（刪除/全部刪除/跳過/取消）。
            var deleteAll = false
            var cancelled = false
            val approved = mutableListOf<FileEntryUi>()
            for (entry in entries) {
                if (!entry.isDir || deleteAll) {
                    approved += entry
                    continue
                }
                val childCount: Int? = when {
                    c != null -> c.listDir(base.join(entry.name)).getOrNull()?.size
                    else -> withContext(Dispatchers.IO) {
                        File(base.path, entry.name).listFiles()?.size
                    }
                }
                if (childCount == null || childCount == 0) {
                    approved += entry
                    continue
                }
                val deferred = CompletableDeferred<NonEmptyDecision>()
                nonEmptyPrompt = NonEmptyPrompt(entry.name, deferred)
                val decision = deferred.await()
                nonEmptyPrompt = null
                when (decision) {
                    NonEmptyDecision.Delete -> approved += entry
                    NonEmptyDecision.DeleteAll -> {
                        deleteAll = true
                        approved += entry
                    }
                    NonEmptyDecision.Skip -> Unit
                    NonEmptyDecision.Cancel -> {
                        cancelled = true
                        break
                    }
                }
            }
            if (cancelled) {
                status = "已取消刪除，未刪除任何項目"
                return@launch
            }
            if (approved.isEmpty()) {
                status = "沒有要刪除的項目"
                return@launch
            }
            target.selected = emptySet()
            target.anchorIndex = null
            if (c == null) {
                // native 未載入的本機 fallback：同步刪除，無進度對話框。
                val failure = withContext(Dispatchers.IO) {
                    var error: String? = null
                    for (entry in approved) {
                        val file = File(base.path, entry.name)
                        if (!file.deleteRecursively()) {
                            error = "無法刪除：${file.path}"
                        }
                    }
                    error
                }
                status = failure?.let { "刪除失敗：$it" }
                    ?: "已刪除：${approved.size} 個項目"
                reload(activePane)
                return@launch
            }
            // 刪除走前景進度對話框（正在刪除，可按後台縮小）。
            val taskIds = mutableListOf<Long>()
            var failure: String? = null
            for (entry in approved) {
                c.delete(base.join(entry.name))
                    .onSuccess { taskIds += it }
                    .onFailure { failure = it.message }
            }
            if (taskIds.isNotEmpty()) {
                foregroundBatch = ForegroundBatch(taskIds.toSet(), verb = "刪除")
                foregroundInBackground = false
            }
            status = failure?.let { "刪除失敗：$it" }
                ?: "開始刪除：${approved.size} 個項目"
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
        actions.copy = { requestTransferDialog(activePane, move = false) }
        actions.move = { requestTransferDialog(activePane, move = true) }
        actions.mkdir = { mkdirName = ""; showMkdir = true }
        actions.delete = { requestDelete() }
        actions.reload = { reloadPane(activePane) }
        actions.selectAll = { selectAll() }
        actions.dialogOpen = {
            showMkdir || showDelete || renameTarget != null || commandFocused ||
                transferFrom != null || overwritePrompt != null ||
                nonEmptyPrompt != null || abortTaskIds != null ||
                (foregroundBatch != null && !foregroundInBackground)
        }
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
                // 失敗任務自動離開清單，錯誤留狀態列 + BTM 可關閉提示。
                status = "任務 ${event.id} 失敗：${event.message}"
                failedNotice = "任務 ${event.id} 失敗：${event.message}"
                btmHidden = false
            }
            if (event is CoreEvent.TaskCancelled) {
                status = "任務 ${event.id} 已取消"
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
                if (btmHidden && (visibleTasks.isNotEmpty() || failedNotice != null)) {
                    Chip("顯示傳輸佇列 (${visibleTasks.size})", highlighted = false) {
                        btmHidden = false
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

        // TC 形態：一個 BTM 視窗（進度上、清單下）+ 前景進度對話框
        // 或按後台後的小浮動視窗。暫停/續傳是佇列層級，三處共用。
        val onPauseResume: () -> Unit = {
            val c = client
            if (c == null) {
                status = "native core 未載入，無法控制佇列：${nativeError?.message}"
            } else {
                scope.launch {
                    val result = if (queuePaused) c.resume() else c.pause()
                    result.onFailure { status = "佇列控制失敗：${it.message}" }
                }
            }
        }
        if ((visibleTasks.isNotEmpty() || failedNotice != null) && !btmHidden) {
            BtmWindow(
                tasks = visibleTasks,
                paused = queuePaused,
                speedLimitKbps = speedLimitKbps,
                failedNotice = failedNotice,
                onPauseResume = onPauseResume,
                onAddSelected = { move ->
                    // + 選單：把 active 窗格選定項目追加到佇列（任何時間）。
                    val names = pane(activePane).selectedEntries().map { it.name }
                    if (names.isEmpty()) {
                        status = "先在窗格選檔案，再用 + 添加到佇列"
                    } else {
                        enqueueTransfer(activePane, names, move = move, viaQueue = true)
                    }
                },
                onRemoveTask = { id -> abortTaskIds = setOf(id) },
                onSetSpeedLimit = { kbps ->
                    val c = client
                    if (c == null) {
                        status = "native core 未載入，本機 fallback 傳輸不支援速度限制"
                    } else {
                        scope.launch {
                            c.setSpeedLimit(kbps)
                                .onSuccess {
                                    speedLimitKbps = kbps
                                    status = if (kbps == null) "速度限制已解除"
                                    else "速度限制：$kbps kB/s"
                                }
                                .onFailure { status = "設定速度限制失敗：${it.message}" }
                        }
                    }
                },
                onDismissFailed = { failedNotice = null },
                onHide = { btmHidden = true },
                onDrag = { drag ->
                    btmOffset = IntOffset(
                        btmOffset.x + drag.x.toInt(),
                        btmOffset.y + drag.y.toInt(),
                    )
                },
                onResize = { drag ->
                    btmWidth = (btmWidth + drag.x.dp).coerceIn(360.dp, 900.dp)
                    btmListHeight = (btmListHeight + drag.y.dp).coerceIn(60.dp, 520.dp)
                },
                listHeight = btmListHeight,
                modifier = Modifier.align(Alignment.BottomStart)
                    .offset { btmOffset }
                    .padding(start = 10.dp, bottom = 64.dp)
                    .width(btmWidth),
            )
        }
        foregroundBatch?.let { batch ->
            if (foregroundInBackground) {
                BackgroundMiniWindow(
                    batch = batch,
                    tasks = tasks,
                    paused = queuePaused,
                    onPauseResume = onPauseResume,
                    onExpand = { foregroundInBackground = false },
                    onDrag = { drag ->
                        miniOffset = IntOffset(
                            miniOffset.x + drag.x.toInt(),
                            miniOffset.y + drag.y.toInt(),
                        )
                    },
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .offset { miniOffset }
                        .padding(end = 10.dp, bottom = 64.dp)
                        .width(320.dp),
                )
            } else {
                ForegroundProgressDialog(
                    batch = batch,
                    tasks = tasks,
                    paused = queuePaused,
                    onPauseResume = onPauseResume,
                    onCancel = { abortTaskIds = batch.taskIds },
                    onBackground = { foregroundInBackground = true },
                )
            }
        }
        abortTaskIds?.let { ids ->
            AbortConfirmDialog(
                onConfirm = {
                    abortTaskIds = null
                    val c = client
                    if (c != null) {
                        scope.launch {
                            for (id in ids) {
                                c.cancel(id).onFailure {
                                    status = "取消任務 $id 失敗：${it.message}"
                                }
                            }
                        }
                    }
                },
                onCancel = { abortTaskIds = null },
            )
        }
        nonEmptyPrompt?.let { prompt ->
            NonEmptyDirDialog(
                name = prompt.name,
                onDelete = { prompt.deferred.complete(NonEmptyDecision.Delete) },
                onDeleteAll = { prompt.deferred.complete(NonEmptyDecision.DeleteAll) },
                onSkip = { prompt.deferred.complete(NonEmptyDecision.Skip) },
                onCancel = { prompt.deferred.complete(NonEmptyDecision.Cancel) },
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

        if (transferFrom != null) {
            TransferDialog(
                move = transferMove,
                names = transferEntries.map { it.name },
                dstEndpointLabel = when (val e = transferDstEndpoint) {
                    Endpoint.Local -> "本機"
                    is Endpoint.Adb -> "ADB · ${e.serial}"
                },
                dstText = transferDstText,
                onDstTextChange = { transferDstText = it },
                mask = transferMask,
                onMaskChange = { transferMask = it },
                policy = transferPolicy,
                onPolicyChange = { transferPolicy = it },
                hotlist = buildList {
                    add("左窗格：${left.location.display()}" to left.location)
                    add("右窗格：${right.location.display()}" to right.location)
                    localRoots.forEach { root -> add("本機：$root" to Location.local(root)) }
                    add("家目錄：${Location.home().path}" to Location.home())
                    devices.forEach { device ->
                        add(
                            "ADB · ${device.serial} · /sdcard" to
                                Location.adb(device.serial, "/sdcard")
                        )
                    }
                },
                onPickHotlist = { location ->
                    transferDstEndpoint = location.endpoint
                    transferDstText = location.path
                },
                onConfirm = { viaQueue -> confirmTransferDialog(viaQueue) },
                onCancel = { transferFrom = null },
                uploadMode = transferDstEndpoint is Endpoint.Adb && !transferMove,
            )
        }
        overwritePrompt?.let { prompt ->
            OverwriteDialog(
                srcEntry = prompt.entry,
                dstEntry = prompt.dstEntry,
                srcLabel = prompt.srcLabel,
                dstLabel = prompt.dstLabel,
                remainingConflicts = prompt.remainingConflicts,
                canAppend = prompt.canAppend,
                renameText = overwriteRenameText,
                onRenameTextChange = { overwriteRenameText = it },
                onDecision = { decision -> prompt.deferred.complete(decision) },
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
