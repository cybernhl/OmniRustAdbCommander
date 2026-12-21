package idv.neo.commander.client

import idv.neo.commander.model.CoreEvent
import idv.neo.commander.model.DeviceInfoUi
import idv.neo.commander.model.Endpoint
import idv.neo.commander.model.FileEntryUi
import idv.neo.commander.model.Location
import idv.neo.commander.model.TaskKindUi
import idv.neo.commander.model.TaskStatusUi
import idv.neo.commander.model.TaskUi
import kotlinx.serialization.json.Json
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
// JSON 解析（手寫，externally tagged enum 不靠 @Serializable 猜）
// ---------------------------------------------------------------------------

private val json = Json { ignoreUnknownKeys = true }

fun unwrapOk(raw: String): JsonElement {
    val root = json.parseToJsonElement(raw).jsonObject
    root["error"]?.let { throw IllegalStateException(it.jsonPrimitive.content) }
    return root["ok"] ?: throw IllegalStateException("core 回傳缺少 ok：$raw")
}

fun parseEndpoint(element: JsonElement): Endpoint = when {
    element is JsonPrimitive && element.content == "Local" -> Endpoint.Local
    element is JsonObject -> Endpoint.Adb(
        element.getValue("Adb").jsonObject.getValue("serial").jsonPrimitive.content
    )
    else -> throw IllegalStateException("無法解析 Endpoint：$element")
}

fun parseLocation(element: JsonElement): Location {
    val obj = element.jsonObject
    return Location(
        endpoint = parseEndpoint(obj.getValue("endpoint")),
        path = obj.getValue("path").jsonPrimitive.content,
    )
}

fun Location.toJson(): JsonObject = buildJsonObject {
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

fun parseFileEntry(element: JsonElement): FileEntryUi {
    val obj = element.jsonObject
    return FileEntryUi(
        name = obj.getValue("name").jsonPrimitive.content,
        size = obj.getValue("size").jsonPrimitive.long,
        modified = obj["modified"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull,
        isDir = obj.getValue("is_dir").jsonPrimitive.content.toBoolean(),
        isHidden = obj.getValue("is_hidden").jsonPrimitive.content.toBoolean(),
    )
}

fun parseDevice(element: JsonElement): DeviceInfoUi {
    val obj = element.jsonObject
    return DeviceInfoUi(
        serial = obj.getValue("serial").jsonPrimitive.content,
        state = obj.getValue("state").jsonPrimitive.content,
    )
}

fun parseTaskKind(element: JsonElement): TaskKindUi {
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

fun parseTaskStatus(element: JsonElement): TaskStatusUi = when {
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

fun parseTask(element: JsonElement): TaskUi {
    val obj = element.jsonObject
    return TaskUi(
        id = obj.getValue("id").jsonPrimitive.long,
        kind = parseTaskKind(obj.getValue("kind")),
        status = parseTaskStatus(obj.getValue("status")),
        transferred = obj.getValue("transferred").jsonPrimitive.long,
        total = obj["total"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull,
    )
}

fun parseEvent(element: JsonElement): CoreEvent {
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
