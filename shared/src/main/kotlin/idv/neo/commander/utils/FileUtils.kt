package idv.neo.commander.utils

import idv.neo.commander.model.Endpoint
import idv.neo.commander.model.FileEntryUi
import idv.neo.commander.model.Location
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

/**
 * 本機磁碟清單直接由 Kotlin 列（Windows: C:\ D:\ …），不依賴 native：
 * native/ADB 沒起來時本機瀏覽照樣可用，跟 Total Commander 一樣先顯示
 * 本機磁碟。Unix 的 listRoots 只有 /，補上 home 在前面。
 */
fun kotlinLocalRoots(): List<String> {
    val roots = File.listRoots().map { it.path }
    if (Location.isWindows) {
        return roots.ifEmpty { listOf("C:\\") }
    }
    val home = System.getProperty("user.home")?.takeIf { it.isNotEmpty() }
    return (listOfNotNull(home) + roots).distinct().ifEmpty { listOf("/") }
}

/** native 不可用時的本機目錄列表 fallback（java.io.File 直接列）。 */
fun kotlinListLocalDir(path: String): List<FileEntryUi> {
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
fun kotlinCopyLocal(src: File, dstDir: File, move: Boolean, dstName: String? = null) {
    if (!src.exists()) throw IllegalStateException("來源不存在：${src.path}")
    if (!dstDir.isDirectory) throw IllegalStateException("目的不是資料夾：${dstDir.path}")
    val dst = File(dstDir, dstName ?: src.name)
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

fun copyRecursivelyLocal(src: File, dst: File) {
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

/** TC 路徑列形式：e:\新增資料夾 (3)\*.*，ADB 用 \\serial\path\*.*。 */
fun tcPath(location: Location): String = when (val e = location.endpoint) {
    Endpoint.Local -> location.path.trimEnd('\\', '/') + "\\"
    is Endpoint.Adb -> "\\\\" + e.serial + location.path.replace('/', '\\') + "\\"
}

fun tcPathMask(location: Location): String = tcPath(location) + "*.*"

/** 磁碟根目錄短名：C:\ -> C:，/ -> /，home 路徑 -> ~。 */
fun rootLabel(root: String): String = when {
    root.length >= 2 && root[1] == ':' -> root.substring(0, 2)
    root == "/" -> "/"
    else -> "~"
}

/** 千分位整數（TC Size/空間欄）。 */
fun grouped(value: Long): String =
    value.toString().reversed().chunked(3).joinToString(",").reversed()

/** TC Size 欄：資料夾 <DIR>，檔案千分位 bytes。 */
fun formatSize(entry: FileEntryUi): String =
    if (entry.isDir) "<DIR>" else grouped(entry.size)

fun formatDate(modified: Long?): String =
    modified?.let { SimpleDateFormat("yyyy/MM/dd HH:mm").format(Date(it * 1000)) } ?: ""

/** Ext 欄：副檔名拆出來（資料夾與 dotfile 無副檔名）。 */
fun splitExt(entry: FileEntryUi): Pair<String, String> {
    if (entry.isDir) return entry.name to ""
    val idx = entry.name.lastIndexOf('.')
    return if (idx > 0) {
        entry.name.substring(0, idx) to entry.name.substring(idx + 1)
    } else {
        entry.name to ""
    }
}

/** Attr 欄：本機 d/r/h 簡化，ADB ---。 */
fun attrText(location: Location, entry: FileEntryUi): String {
    if (location.endpoint !is Endpoint.Local) return "---"
    val file = File(location.path, entry.name)
    val attrs = buildString {
        if (entry.isDir) append('d')
        if (file.exists() && !file.canWrite()) append('r')
        if (entry.isHidden) append('h')
    }
    return attrs.ifEmpty { "---" }
}

/** TC BTM 速度欄：KB/秒為主，大流量自動升 MB/秒。 */
fun formatSpeed(bytesPerSec: Double): String = when {
    bytesPerSec <= 0 -> "— KB/秒"
    bytesPerSec < 1024 * 1024 -> "${grouped((bytesPerSec / 1024).toLong())} KB/秒"
    else -> "%.1f MB/秒".format(bytesPerSec / 1024 / 1024)
}

/** TC BTM 剩餘時間：mm:ss，超過一小時 h:mm:ss。 */
fun formatEta(seconds: Long): String {
    if (seconds < 0) return "--:--"
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val sec = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec)
    else "%02d:%02d".format(m, sec)
}

/**
 * TC 檔案類型過濾遮罩（*.txt;*.jpg、*.*）：分號分隔、大小寫不敏感。
 * 資料夾一律通過（遮罩只篩檔案，與 TC 對頂層項目的行為一致；
 * 資料夾內部檔案目前不逐一篩選）。
 */
fun matchesMask(name: String, isDir: Boolean, mask: String): Boolean {
    if (isDir) return true
    val patterns = mask.split(';').map { it.trim() }.filter { it.isNotEmpty() }
    if (patterns.isEmpty()) return true
    return patterns.any { pattern ->
        val regex = pattern
            .replace(".", "\\.")
            .replace("*", ".*")
            .replace("?", ".")
        Regex("^$regex$", RegexOption.IGNORE_CASE).matches(name)
    }
}

/**
 * 覆蓋對話框「附加」：本機檔案內容附加到目的檔案尾端（不覆蓋）。
 * 只支援本機對本機；移動時附加完刪來源。
 */
fun kotlinAppendLocal(src: File, dst: File, move: Boolean) {
    if (!src.isFile) throw IllegalStateException("附加只支援檔案：${src.path}")
    if (!dst.isFile) throw IllegalStateException("目的不是檔案：${dst.path}")
    if (src.canonicalFile == dst.canonicalFile) {
        throw IllegalStateException("來源與目的相同：${src.path}")
    }
    src.inputStream().use { input ->
        java.io.FileOutputStream(dst, true).use { output -> input.copyTo(output) }
    }
    if (move && !src.delete()) {
        throw IllegalStateException("已附加到 ${dst.path}，但刪除來源失敗：${src.path}")
    }
}
