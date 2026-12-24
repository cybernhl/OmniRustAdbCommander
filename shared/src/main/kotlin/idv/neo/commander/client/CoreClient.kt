package idv.neo.commander.client

import idv.neo.commander.NativeCore
import idv.neo.commander.model.CoreEvent
import idv.neo.commander.model.DeviceInfoUi
import idv.neo.commander.model.FileEntryUi
import idv.neo.commander.model.Location
import idv.neo.commander.model.TaskStatusUi
import idv.neo.commander.model.TaskUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * 包住 native handle，對 UI 提供 StateFlow / SharedFlow。
 * 建構失敗（native 載入不了）由呼叫端 catch，UI 顯示錯誤狀態不 crash。
 */
class CoreClient private constructor(private val handle: Long) : AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _devices = MutableStateFlow<List<DeviceInfoUi>>(emptyList())
    val devices: StateFlow<List<DeviceInfoUi>> = _devices.asStateFlow()

    private val _tasks = MutableStateFlow<List<TaskUi>>(emptyList())
    val tasks: StateFlow<List<TaskUi>> = _tasks.asStateFlow()

    private val _queuePaused = MutableStateFlow(false)
    val queuePaused: StateFlow<Boolean> = _queuePaused.asStateFlow()

    private val _events = MutableSharedFlow<CoreEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<CoreEvent> = _events.asSharedFlow()

    @Volatile
    private var closed = false

    init {
        scope.launch(Dispatchers.IO) { pollLoop() }
    }

    private fun pollLoop() {
        while (!closed) {
            val raw = try {
                NativeCore.nativePollEvent(handle, 200)
            } catch (e: Throwable) {
                if (!closed) _events.tryEmit(CoreEvent.TaskFailed(-1, "poll 失敗：${e.message}"))
                break
            } ?: continue
            val event = try {
                parseEvent(unwrapOk(raw))
            } catch (e: Throwable) {
                continue
            }
            applyEvent(event)
            _events.tryEmit(event)
        }
    }

    private fun applyEvent(event: CoreEvent) {
        when (event) {
            is CoreEvent.DevicesChanged -> _devices.value = event.devices
            is CoreEvent.TaskQueued -> _tasks.value =
                _tasks.value.filterNot { it.id == event.task.id } + event.task
            is CoreEvent.TaskStarted -> updateTask(event.id) {
                it.copy(status = TaskStatusUi.Running)
            }
            is CoreEvent.TaskProgress -> updateTask(event.id) {
                it.copy(
                    status = TaskStatusUi.Running,
                    transferred = event.transferred,
                    total = event.total ?: it.total,
                )
            }
            is CoreEvent.TaskFinished -> updateTask(event.id) {
                it.copy(status = TaskStatusUi.Finished, transferred = it.total ?: it.transferred)
            }
            is CoreEvent.TaskFailed -> updateTask(event.id) {
                it.copy(status = TaskStatusUi.Failed(event.message))
            }
            is CoreEvent.TaskCancelled -> updateTask(event.id) {
                it.copy(status = TaskStatusUi.Cancelled)
            }
            CoreEvent.QueuePaused -> _queuePaused.value = true
            CoreEvent.QueueResumed -> _queuePaused.value = false
        }
    }

    private fun updateTask(id: Long, transform: (TaskUi) -> TaskUi) {
        _tasks.value = _tasks.value.map { if (it.id == id) transform(it) else it }
    }

    private suspend fun <T> call(block: () -> T): Result<T> =
        withContext(Dispatchers.IO) { runCatching(block) }

    suspend fun listDir(location: Location): Result<List<FileEntryUi>> = call {
        val payload = unwrapOk(NativeCore.nativeListDir(handle, location.toJson().toString()))
        (payload as JsonArray).map(::parseFileEntry)
    }

    /** 本機根目錄：Windows 為存在的磁碟機（C:\\、D:\\…），Unix 為 home 與 /。 */
    suspend fun localRoots(): Result<List<String>> = call {
        val payload = unwrapOk(NativeCore.nativeLocalRoots(handle))
        (payload as JsonArray).map { it.jsonPrimitive.content }
    }

    suspend fun refreshDevices(): Result<List<DeviceInfoUi>> = call {
        val payload = unwrapOk(NativeCore.nativeDevices(handle))
        (payload as JsonArray).map(::parseDevice).also { _devices.value = it }
    }

    suspend fun refreshTasks(): Result<List<TaskUi>> = call {
        val payload = unwrapOk(NativeCore.nativeTasks(handle))
        (payload as JsonArray).map(::parseTask).also { _tasks.value = it }
    }

    private suspend fun execute(command: JsonElement): Result<List<Long>> = call {
        val payload = unwrapOk(NativeCore.nativeExecute(handle, command.toString()))
        (payload as JsonArray).map { it.jsonPrimitive.long }
    }

    suspend fun enqueueCopy(
        src: Location,
        dstDir: Location,
        dstName: String? = null,
    ): Result<List<Long>> =
        execute(
            buildJsonObject {
                put("EnqueueCopy", buildJsonObject {
                    put("src", src.toJson())
                    put("dst_dir", dstDir.toJson())
                    if (dstName != null) put("dst_name", dstName)
                })
            }
        )

    suspend fun enqueueMove(
        src: Location,
        dstDir: Location,
        dstName: String? = null,
    ): Result<List<Long>> =
        execute(
            buildJsonObject {
                put("EnqueueMove", buildJsonObject {
                    put("src", src.toJson())
                    put("dst_dir", dstDir.toJson())
                    if (dstName != null) put("dst_name", dstName)
                })
            }
        )

    /** BTM +/-：佇列中任務往上/往下移一格，之後 refreshTasks 拿新順序。 */
    suspend fun moveTask(id: Long, up: Boolean): Result<List<Long>> =
        execute(
            buildJsonObject {
                put("MoveTask", buildJsonObject {
                    put("id", id)
                    put("up", up)
                })
            }
        )

    /** 速度限制 KB/秒；null 或 0 = 不限速。傳輸中改也即時生效。 */
    suspend fun setSpeedLimit(kbps: Long?): Result<List<Long>> =
        execute(
            buildJsonObject {
                put("SetSpeedLimit", buildJsonObject {
                    if (kbps == null) {
                        put("kbps", kotlinx.serialization.json.JsonNull)
                    } else {
                        put("kbps", kbps)
                    }
                })
            }
        )

    /** 同步建立資料夾（core 直接執行，不進佇列），成功回空陣列。 */
    suspend fun mkdir(location: Location): Result<List<Long>> =
        execute(buildJsonObject { put("Mkdir", buildJsonObject { put("location", location.toJson()) }) })

    /** 刪除進佇列（Delete 任務），完成事件觸發 UI 刷新。 */
    suspend fun delete(location: Location): Result<List<Long>> =
        execute(buildJsonObject { put("Delete", buildJsonObject { put("location", location.toJson()) }) })

    suspend fun cancel(id: Long): Result<List<Long>> =
        execute(buildJsonObject { put("CancelTask", buildJsonObject { put("id", id) }) })

    suspend fun pause(): Result<List<Long>> =
        execute(JsonPrimitive("PauseQueue")).onSuccess { _queuePaused.value = true }

    suspend fun resume(): Result<List<Long>> =
        execute(JsonPrimitive("ResumeQueue")).onSuccess { _queuePaused.value = false }
    suspend fun restartAdb(): Result<List<Long>> = execute(JsonPrimitive("RestartAdbServer"))

    override fun close() {
        closed = true
        NativeCore.nativeDestroy(handle)
    }

    companion object {
        /** 載入 native library 並建立 core session；失敗丟例外給 UI 顯示。 */
        fun create(): CoreClient {
            NativeCore.ensureLoaded()
            val handle = NativeCore.nativeCreate()
            require(handle != 0L) { "nativeCreate 回傳 0，commander-core 建立失敗" }
            return CoreClient(handle)
        }
    }
}
