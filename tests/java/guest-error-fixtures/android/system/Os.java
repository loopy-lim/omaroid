package android.system;

import java.io.FileDescriptor;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Host syscall boundary fixture; production reader uses these exact Os APIs. */
public final class Os {
    private static final class OpenFile {
        final byte[] bytes;
        final StructStat stat;
        int offset, stats;
        OpenFile(byte[] bytes, StructStat stat) { this.bytes = bytes; this.stat = stat; }
    }
    private static final Map<FileDescriptor, OpenFile> files = new IdentityHashMap<>();
    public static volatile int opens, closes, reads, maxRead, flags;
    public static volatile boolean unstable, foreignFile;
    public static volatile CountDownLatch readEntered, continueRead;
    public static int getuid() {
        return (int)new com.sun.security.auth.module.UnixSystem().getUid();
    }
    public static StructStat lstat(String path) throws ErrnoException {
        try {
            Map<String, Object> data = Files.readAttributes(Paths.get(path), "unix:dev,ino,mode,size,uid,lastModifiedTime", LinkOption.NOFOLLOW_LINKS);
            int mode = ((Number)data.get("mode")).intValue(), uid = ((Number)data.get("uid")).intValue();
            return new StructStat(((Number)data.get("dev")).longValue(), ((Number)data.get("ino")).longValue(),
                mode, ((Number)data.get("size")).longValue(), ((FileTime)data.get("lastModifiedTime")).to(TimeUnit.NANOSECONDS),
                foreignFile && OsConstants.S_ISREG(mode) ? uid + 1 : uid);
        } catch (java.io.IOException error) { throw new ErrnoException("lstat", 2); }
    }
    public static synchronized FileDescriptor open(String path, int options, int mode) throws ErrnoException {
        opens++; flags = options;
        if ((options & (OsConstants.O_NONBLOCK | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC)) != 7)
            throw new AssertionError("unsafe open flags");
        Path file = Paths.get(path);
        if (Files.isSymbolicLink(file)) throw new ErrnoException("open", 40);
        try {
            StructStat stat = lstat(path); int type = stat.st_mode;
            byte[] bytes = OsConstants.S_ISREG(type) ? Files.readAllBytes(file) : new byte[0];
            FileDescriptor fd = new FileDescriptor(); files.put(fd, new OpenFile(bytes, stat)); return fd;
        } catch (java.io.IOException error) { throw new ErrnoException("open", 2); }
    }
    public static synchronized StructStat fstat(FileDescriptor fd) {
        OpenFile file = files.get(fd); if (file == null) throw new AssertionError("closed fd");
        if (unstable && file.stats++ > 0)
            return new StructStat(file.stat.st_dev, file.stat.st_ino, file.stat.st_mode, file.stat.st_size + 1, 0);
        return file.stat;
    }
    public static int read(FileDescriptor fd, byte[] out, int offset, int count) throws java.io.InterruptedIOException {
        CountDownLatch entered = readEntered, gate = continueRead;
        if (entered != null) entered.countDown();
        if (gate != null) try { if (!gate.await(3, TimeUnit.SECONDS)) throw new AssertionError("read gate timed out"); }
        catch (InterruptedException error) { throw new java.io.InterruptedIOException(); }
        synchronized (Os.class) {
            reads++; maxRead = Math.max(maxRead, count);
            OpenFile file = files.get(fd); if (file == null) throw new AssertionError("closed fd");
            int length = Math.min(count, file.bytes.length - file.offset);
            System.arraycopy(file.bytes, file.offset, out, offset, length); file.offset += length; return length;
        }
    }
    public static synchronized void close(FileDescriptor fd) throws ErrnoException {
        if (files.remove(fd) == null) throw new AssertionError("duplicate close"); closes++;
    }
    public static synchronized int live() { return files.size(); }
}
