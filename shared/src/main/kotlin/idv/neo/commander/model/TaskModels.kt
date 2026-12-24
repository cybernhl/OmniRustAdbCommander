package idv.neo.commander.model

sealed interface TaskKindUi {
    data class Copy(val src: Location, val dst: Location) : TaskKindUi
    data class Move(val src: Location, val dst: Location) : TaskKindUi
    data class Mkdir(val dst: Location) : TaskKindUi
    data class Delete(val target: Location) : TaskKindUi

    fun title(): String = when (this) {
        is Copy -> "copy: ${src.path.substringAfterLast('/').substringAfterLast('\\')} → ${dst.display()}"
        is Move -> "move: ${src.path.substringAfterLast('/').substringAfterLast('\\')} → ${dst.display()}"
        is Mkdir -> "mkdir: ${dst.display()}"
        is Delete -> "delete: ${target.display()}"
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
