package idv.neo.commander

import java.io.File

/**
 * JNI bridge to commander-core (Rust crate `commander-jni`, cdylib
 * `commander_jni`). All payloads are JSON strings mirroring the Rust serde
 * shapes: `{"ok": <payload>}` or `{"error": "message"}`.
 */
object NativeCore {

    @Volatile
    private var loaded = false

    /** Load the native library, or throw with a message the UI can show. */
    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        val libName = System.mapLibraryName("commander_jni")
        // 啟動方式不同 working dir 就不同（專案根 / desktopApp / IDE），
        // 候選路徑把常見相對位置都列上；gradle run 會用系統屬性指定。
        val candidates = buildList {
            System.getProperty("commander.native.dir")?.let { add(File(it, libName)) }
            // 打包版（EXE/MSI）：DLL 在 app resources 目錄。
            System.getProperty("compose.application.resources.dir")?.let {
                add(File(it, libName))
                add(File(File(it, "common"), libName))
            }
            add(File("native", libName))
            add(File("desktopApp/build/native", libName))
            add(File("build/native", libName))
            add(File("../desktopApp/build/native", libName))
            add(File("target/release", libName))
            add(File("../target/release", libName))
            add(File("../../target/release", libName))
        }.distinctBy { it.absolutePath }
        val found = candidates.firstOrNull { it.isFile }
            ?: throw IllegalStateException(
                "找不到 native library $libName（找過：" +
                    candidates.joinToString { it.absolutePath } + "）。" +
                    "請先在專案根目錄跑 cargo build -p commander-jni --release，" +
                    "或用 gradle :desktopApp:run 啟動（會自動建置並載入）。"
            )
        try {
            System.load(found.absolutePath)
        } catch (e: Throwable) {
            throw IllegalStateException(
                "native library 載入失敗 ${found.absolutePath}：${e.message}", e
            )
        }
        loaded = true
    }

    external fun nativeCreate(): Long
    external fun nativeDestroy(handle: Long)
    external fun nativeExecute(handle: Long, commandJson: String): String
    external fun nativeListDir(handle: Long, locationJson: String): String
    external fun nativeDevices(handle: Long): String
    external fun nativeLocalRoots(handle: Long): String
    external fun nativeTasks(handle: Long): String

    /** Null on timeout (no event within [timeoutMs]). */
    external fun nativePollEvent(handle: Long, timeoutMs: Long): String?
}
