package idv.neo.commander.model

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
