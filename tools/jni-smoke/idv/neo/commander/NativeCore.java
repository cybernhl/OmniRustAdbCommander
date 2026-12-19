package idv.neo.commander;

/** Java mirror of the Kotlin NativeCore object, for CI smoke testing the
 *  JNI symbols without a Compose runtime. Method names/signatures must
 *  stay in sync with desktopApp NativeCore.kt. */
public final class NativeCore {
    public static native long nativeCreate();
    public static native void nativeDestroy(long handle);
    public static native String nativeExecute(long handle, String commandJson);
    public static native String nativeListDir(long handle, String locationJson);
    public static native String nativeDevices(long handle);
    public static native String nativeTasks(long handle);
    public static native String nativePollEvent(long handle, long timeoutMs);
}
