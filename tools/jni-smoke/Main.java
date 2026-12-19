import idv.neo.commander.NativeCore;
import java.nio.file.*;
import java.util.Random;

public class Main {
    public static void main(String[] args) throws Exception {
        System.load(Path.of(args[0]).toAbsolutePath().toString());
        long handle = NativeCore.nativeCreate();
        if (handle == 0) throw new AssertionError("nativeCreate returned 0");

        Path srcDir = Files.createTempDirectory("jni-smoke-src");
        Path dstDir = Files.createTempDirectory("jni-smoke-dst");
        byte[] data = new byte[300_000];
        new Random(42).nextBytes(data);
        Path src = srcDir.resolve("big.bin");
        Files.write(src, data);

        String list = NativeCore.nativeListDir(handle,
            "{\"endpoint\":\"Local\",\"path\":\"" + srcDir + "\"}");
        System.out.println("listDir: " + list);
        if (!list.contains("big.bin")) throw new AssertionError("listDir missing big.bin");

        String cmd = "{\"EnqueueCopy\":{\"src\":{\"endpoint\":\"Local\",\"path\":\"" + src
            + "\"},\"dst_dir\":{\"endpoint\":\"Local\",\"path\":\"" + dstDir + "\"}}}";
        String reply = NativeCore.nativeExecute(handle, cmd);
        System.out.println("execute: " + reply);
        if (!reply.contains("\"ok\"")) throw new AssertionError("enqueue failed: " + reply);

        boolean finished = false;
        long deadline = System.currentTimeMillis() + 15_000;
        while (!finished && System.currentTimeMillis() < deadline) {
            String event = NativeCore.nativePollEvent(handle, 500);
            if (event == null) continue;
            System.out.println("event: " + event);
            if (event.contains("TaskFinished")) finished = true;
            if (event.contains("TaskFailed")) throw new AssertionError("task failed: " + event);
        }
        if (!finished) throw new AssertionError("task did not finish in time");
        byte[] copied = Files.readAllBytes(dstDir.resolve("big.bin"));
        if (!java.util.Arrays.equals(data, copied)) throw new AssertionError("copied bytes differ");
        System.out.println("tasks: " + NativeCore.nativeTasks(handle));
        NativeCore.nativeDestroy(handle);
        System.out.println("JNI_SMOKE_OK");
    }
}
