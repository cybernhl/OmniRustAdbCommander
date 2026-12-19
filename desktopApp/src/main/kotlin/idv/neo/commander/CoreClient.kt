package idv.neo.commander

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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// ---------------------------------------------------------------------------
// 資料模型：鏡射 commander-core 的 serde JSON（externally tagged enum）
// ---------------------------------------------------------------------------

sealed interface Endpoint {
    data object Local : Endpoint
    data class Adb(val serial: String) : Endpoint
}

data class Location(val endpoint: Endpoint, val path: String) {
    fun join(name: String): Location {
        val sep = if (endpoint is Endpoint.Local && isWindows) '\\' else '/'
        return copy(path = path.trimEnd('/', '\\') + sep + name)
    }

    fun parent(): Location? {
        val trimmed = path.trimEnd('/', '\\')
        // Windows 磁碟根目錄 "C:" / "C:\" 沒有上一層。
        if (trimmed.length == 2 && trimmed.getOrNull(1) == ':') return null
        val idx = trimmed.lastIndexOfAny(charArrayOf('/', '\\'))
        if (idx < 0) return null
        val parentPath = when {
            idx == 0 -> trimmed.substring(0, 1)
            // Windows drive root "C:\foo" -> "C:\"
            idx == 2 && trimmed.getOrNull(1) == ':' -> trimmed.substring(0, 3)
            else -> trimmed.substring(0, idx)
        }
        return if (parentPath == path) null else copy(path = parentPath)
    }

    fun display(): String = when (val e = endpoint) {
        Endpoint.Local -> path
        is Endpoint.Adb -> "ADB · ${e.serial} · $path"
    }

    companion object {
        val isWindows: Boolean =
            System.getProperty("os.name").orEmpty().lowercase().contains("win")

        fun local(path: String) = Location(Endpoint.Local, path)
        fun adb(serial: String, path: String) = Location(Endpoint.Adb(serial), path)
        fun home(): Location =
            local(System.getProperty("user.home") ?: if (isWindows) "C:\\" else "/")
    }
}

data class FileEntryUi(
    val name: String,
    val size: Long,
    val modified: Long?,
    val isDir: Boolean,
    val isHidden: Boolean,
)

data class DeviceInfoUi(val serial: String, val state: String)

sealed interface TaskKindUi {
    data class Copy(val src: Location, val dst: Location) : TaskKindUi
    data class Move(val src: Location, val dst: Location) : TaskKindUi
    data class Mkdir(val dst: Location) : TaskKindUi
    data class Delete(val target: Location) : TaskKindUi

    fun title(): String = when (this) {
        is Copy -> "${src.path.substringAfterLast('/').substringAfterLast('\\')} → ${dst.display()}"
        is Move -> "移動 ${src.path.substringAfterLast('/').substringAfterLast('\\')} → ${dst.display()}"
        is Mkdir -> "建立資料夾 ${dst.display()}"
        is Delete -> "刪除 ${target.display()}"
    }
}

sealed interface TaskStatusUi {
    data object Queued : TaskStatusUi
    data object Running : TaskStatusUi
    data object Finished : TaskStatusUi
    data object Cancelled : TaskStatusUi
    data class Failed(val message: String) : TaskStatusUi

    fun label(): String = when (this) {
        Queued -> "佇列中"
        Running -> "傳輸中"
        Finished -> "完成"
        Cancelled -> "已取消"
        is Failed -> "失敗：$message"
    }
}

data class TaskUi(
    val id: Long,
    val kind: TaskKindUi,
    val status: TaskStatusUi,
    val transferred: Long,
    val total: Long?,
) {
    val percent: Float?
        get() = when {
            total == null -> null
            total == 0L -> 1f
            else -> (transferred.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }
}

sealed interface CoreEvent {
    data class DevicesChanged(val devices: List<DeviceInfoUi>) : CoreEvent
    data class TaskQueued(val task: TaskUi) : CoreEvent
    data class TaskStarted(val id: Long) : CoreEvent
    data class TaskProgress(val id: Long, val transferred: Long, val total: Long?) : CoreEvent
    data class TaskFinished(val id: Long) : CoreEvent
    data class TaskFailed(val id: Long, val message: String) : CoreEvent
    data class TaskCancelled(val id: Long) : CoreEvent
    data object QueuePaused : CoreEvent
    data object QueueResumed : CoreEvent
}

// ---------------------------------------------------------------------------
// JSON 解析（手寫，externally tagged enum 不靠 @Serializable 猜）
// ---------------------------------------------------------------------------

private val json = Json { ignoreUnknownKeys = true }

private fun unwrapOk(raw: String): JsonElement {
    val root = json.parseToJsonElement(raw).jsonObject
    root["error"]?.let { throw IllegalStateException(it.jsonPrimitive.content) }
    return root["ok"] ?: throw IllegalStateException("core 回傳缺少 ok：$raw")
}

private fun parseEndpoint(element: JsonElement): Endpoint = when {
    element is JsonPrimitive && element.content == "Local" -> Endpoint.Local
    element is JsonObject -> Endpoint.Adb(
        element.getValue("Adb").jsonObject.getValue("serial").jsonPrimitive.content
    )
    else -> throw IllegalStateException("無法解析 Endpoint：$element")
}

private fun parseLocation(element: JsonElement): Location {
    val obj = element.jsonObject
    return Location(
        endpoint = parseEndpoint(obj.getValue("endpoint")),
        path = obj.getValue("path").jsonPrimitive.content,
    )
}

private fun Location.toJson(): JsonObject = buildJsonObject {
    put(
        "endpoint",
        when (val e = endpoint) {
            Endpoint.Local -> JsonPrimitive("Local")
            is Endpoint.Adb -> buildJsonObject {
                put("Adb", buildJsonObject { put("serial", e.serial) })
            }
        },
    )
    put("path", path)
}

private fun parseFileEntry(element: JsonElement): FileEntryUi {
    val obj = element.jsonObject
    return FileEntryUi(
        name = obj.getValue("name").jsonPrimitive.content,
        size = obj.getValue("size").jsonPrimitive.long,
        modified = obj["modified"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull,
        isDir = obj.getValue("is_dir").jsonPrimitive.content.toBoolean(),
        isHidden = obj.getValue("is_hidden").jsonPrimitive.content.toBoolean(),
    )
}

private fun parseDevice(element: JsonElement): DeviceInfoUi {
    val obj = element.jsonObject
    return DeviceInfoUi(
        serial = obj.getValue("serial").jsonPrimitive.content,
        state = obj.getValue("state").jsonPrimitive.content,
    )
}

private fun parseTaskKind(element: JsonElement): TaskKindUi {
    val obj = element.jsonObject
    return when {
        obj.containsKey("Copy") -> {
            val copy = obj.getValue("Copy").jsonObject
            TaskKindUi.Copy(
                src = parseLocation(copy.getValue("src")),
                dst = parseLocation(copy.getValue("dst")),
            )
        }
        obj.containsKey("Move") -> {
            val move = obj.getValue("Move").jsonObject
            TaskKindUi.Move(
                src = parseLocation(move.getValue("src")),
                dst = parseLocation(move.getValue("dst")),
            )
        }
        obj.containsKey("Mkdir") -> TaskKindUi.Mkdir(
            dst = parseLocation(obj.getValue("Mkdir").jsonObject.getValue("dst"))
        )
        obj.containsKey("Delete") -> TaskKindUi.Delete(
            target = parseLocation(obj.getValue("Delete").jsonObject.getValue("target"))
        )
        else -> throw IllegalStateException("無法解析 TaskKind：$element")
    }
}

private fun parseTaskStatus(element: JsonElement): TaskStatusUi = when {
    element is JsonPrimitive -> when (element.content) {
        "Queued" -> TaskStatusUi.Queued
        "Running" -> TaskStatusUi.Running
        "Finished" -> TaskStatusUi.Finished
        "Cancelled" -> TaskStatusUi.Cancelled
        else -> throw IllegalStateException("無法解析 TaskStatus：$element")
    }
    element is JsonObject && element.containsKey("Failed") ->
        TaskStatusUi.Failed(element.getValue("Failed").jsonPrimitive.content)
    else -> throw IllegalStateException("無法解析 TaskStatus：$element")
}

private fun parseTask(element: JsonElement): TaskUi {
    val obj = element.jsonObject
    return TaskUi(
        id = obj.getValue("id").jsonPrimitive.long,
        kind = parseTaskKind(obj.getValue("kind")),
        status = parseTaskStatus(obj.getValue("status")),
        transferred = obj.getValue("transferred").jsonPrimitive.long,
        total = obj["total"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull,
    )
}

private fun parseEvent(element: JsonElement): CoreEvent {
    if (element is JsonPrimitive) {
        return when (element.content) {
            "QueuePaused" -> CoreEvent.QueuePaused
            "QueueResumed" -> CoreEvent.QueueResumed
            else -> throw IllegalStateException("無法解析 Event：$element")
        }
    }
    val obj = element.jsonObject
    val (tag, payload) = obj.entries.first()
    return when (tag) {
        "DevicesChanged" -> CoreEvent.DevicesChanged(payload.jsonArray.map(::parseDevice))
        "TaskQueued" -> CoreEvent.TaskQueued(parseTask(payload))
        "TaskStarted" -> CoreEvent.TaskStarted(payload.jsonObject.getValue("id").jsonPrimitive.long)
        "TaskProgress" -> {
            val p = payload.jsonObject
            CoreEvent.TaskProgress(
                id = p.getValue("id").jsonPrimitive.long,
                transferred = p.getValue("transferred").jsonPrimitive.long,
                total = p["total"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull,
            )
        }
        "TaskFinished" -> CoreEvent.TaskFinished(payload.jsonObject.getValue("id").jsonPrimitive.long)
        "TaskFailed" -> {
            val p = payload.jsonObject
            CoreEvent.TaskFailed(
                id = p.getValue("id").jsonPrimitive.long,
                message = p.getValue("message").jsonPrimitive.content,
            )
        }
        "TaskCancelled" -> CoreEvent.TaskCancelled(payload.jsonObject.getValue("id").jsonPrimitive.long)
        else -> throw IllegalStateException("無法解析 Event：$element")
    }
}

// ---------------------------------------------------------------------------
// Client
// ---------------------------------------------------------------------------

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

    suspend fun enqueueCopy(src: Location, dstDir: Location): Result<List<Long>> =
        execute(
            buildJsonObject {
                put("EnqueueCopy", buildJsonObject {
                    put("src", src.toJson())
                    put("dst_dir", dstDir.toJson())
                })
            }
        )

    suspend fun enqueueMove(src: Location, dstDir: Location): Result<List<Long>> =
        execute(
            buildJsonObject {
                put("EnqueueMove", buildJsonObject {
                    put("src", src.toJson())
                    put("dst_dir", dstDir.toJson())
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
