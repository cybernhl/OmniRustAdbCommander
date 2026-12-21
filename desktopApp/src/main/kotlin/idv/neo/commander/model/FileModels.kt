package idv.neo.commander.model

data class FileEntryUi(
    val name: String,
    val size: Long,
    val modified: Long?,
    val isDir: Boolean,
    val isHidden: Boolean,
)

data class DeviceInfoUi(val serial: String, val state: String)
