package idv.neo.commander.model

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
