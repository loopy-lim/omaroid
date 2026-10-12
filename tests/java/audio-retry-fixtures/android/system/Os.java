package android.system;

import java.io.FileDescriptor;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Real owned FIFO metadata; simulated nonblocking PCM fd has no sound samples. */
public class Os {
    private static final Map<FileDescriptor, Path> descriptors = new ConcurrentHashMap<>();
    public static int ownedUid() {
        try { return ((Number) Files.getAttribute(Path.of(System.getProperty("user.home")), "unix:uid")).intValue(); }
        catch (Exception failure) { throw new AssertionError(failure); }
    }
    public static void mkfifo(String name, int mode) throws Exception {
        java.lang.Process process = new ProcessBuilder("/usr/bin/mkfifo", "-m", "600", name).redirectErrorStream(true).start();
        process.getInputStream().readAllBytes();
        if (process.waitFor() != 0) throw new java.io.IOException("Fixture FIFO already exists");
    }
    public static FileDescriptor open(String name, int flags, int mode) throws Exception {
        Path path = Path.of(name); Files.readAttributes(path, "unix:mode,uid,dev,ino", LinkOption.NOFOLLOW_LINKS);
        FileDescriptor descriptor = new FileDescriptor(); descriptors.put(descriptor, path); return descriptor;
    }
    public static StructStat stat(String name) throws Exception { return metadata(Path.of(name)); }
    public static StructStat lstat(String name) throws Exception { return metadata(Path.of(name)); }
    public static StructStat fstat(FileDescriptor descriptor) throws Exception { return metadata(descriptors.get(descriptor)); }
    private static StructStat metadata(Path path) throws Exception {
        Map<String, Object> fields = Files.readAttributes(path, "unix:mode,uid,dev,ino", LinkOption.NOFOLLOW_LINKS);
        StructStat value = new StructStat(); value.st_mode = ((Number) fields.get("mode")).intValue();
        value.st_uid = ((Number) fields.get("uid")).intValue(); value.st_dev = ((Number) fields.get("dev")).longValue();
        value.st_ino = ((Number) fields.get("ino")).longValue(); return value;
    }
    public static int poll(StructPollfd[] values, int timeout) throws Exception {
        Thread.sleep(Math.min(timeout, 10)); for (StructPollfd value : values) value.revents = 0; return 0;
    }
    public static int read(FileDescriptor descriptor, byte[] bytes, int offset, int count) { return 0; }
    public static void close(FileDescriptor descriptor) { descriptors.remove(descriptor); }
}
