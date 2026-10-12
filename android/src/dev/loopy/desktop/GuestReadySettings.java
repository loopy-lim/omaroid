package dev.loopy.desktop;

import android.os.Handler;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reapplies a requested setting once the current guest action worker owns a new compositor. */
final class GuestReadySettings<T> implements AutoCloseable {
    private static final int LIMIT = 1024;
    private static final String SPACE = "[ \\t\\r\\n]*";
    // Exact, typed four-field record emitted by session_actions.py; extras and duplicate keys fail closed.
    private static final Pattern RECORD = Pattern.compile("\\{" + SPACE
        + "\"token\"" + SPACE + ":" + SPACE + "\"([A-Za-z0-9-]{1,64})\"" + SPACE + "," + SPACE
        + "\"signature\"" + SPACE + ":" + SPACE + "\"([0-9a-f]{7,64}_[0-9]{1,20}_[0-9]{1,20})\"" + SPACE + "," + SPACE
        + "\"pid\"" + SPACE + ":" + SPACE + "([1-9][0-9]{0,9})" + SPACE + "," + SPACE
        + "\"uid\"" + SPACE + ":" + SPACE + "(0|[1-9][0-9]{0,9})" + SPACE + "\\}" + SPACE);
    private final Path directory;
    private final Handler main;
    private final BiPredicate<T, String> apply;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "Loopy-guest-settings"); thread.setDaemon(true); return thread;
    });
    private ScheduledFuture<?> polling;
    private T owner;
    private String token, desired, delivered;
    private long generation;
    private boolean pending, closed;

    GuestReadySettings(Path directory, Handler main, BiPredicate<T, String> apply) {
        this.directory = directory; this.main = main; this.apply = apply;
        worker.setRemoveOnCancelPolicy(true);
    }

    synchronized void session(T nextOwner, String value) {
        if (closed) return;
        String next = nextOwner != null && value != null && value.matches("[A-Za-z0-9-]{1,64}") ? value : null;
        if (owner == nextOwner && Objects.equals(next, token)) return;
        if (!Objects.equals(next, token)) delivered = null;
        token = next; owner = next == null ? null : nextOwner; generation++;
        if (polling != null) { polling.cancel(false); polling = null; }
        if (token != null) {
            T currentOwner = owner; String current = token; long version = generation;
            polling = worker.scheduleWithFixedDelay(() -> poll(currentOwner, current, version), 0, 250, TimeUnit.MILLISECONDS);
        }
    }

    synchronized void scale(String value) {
        if (!closed && value != null && value.matches("scale-(100|125|150|175|200)")) desired = value;
    }

    private void poll(T currentOwner, String current, long version) {
        synchronized (this) { if (!current(currentOwner, current, version) || pending || desired == null) return; }
        String signature = read(directory.resolve("actions-" + current + ".ready.json"), current);
        synchronized (this) {
            if (!current(currentOwner, current, version) || pending || signature == null || signature.equals(delivered)) return;
            pending = true;
            if (!main.post(() -> deliver(currentOwner, current, version, signature))) pending = false;
        }
    }

    private synchronized void deliver(T currentOwner, String current, long version, String signature) {
        pending = false; // A single UI slot remains occupied until even a retired callback runs.
        if (!current(currentOwner, current, version) || desired == null || signature.equals(delivered)) return;
        if (apply.test(currentOwner, desired)) delivered = signature;
    }

    private boolean current(T currentOwner, String current, long version) {
        return !closed && version == generation && currentOwner == owner && current.equals(token);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true; owner = null; token = null; desired = null; delivered = null; generation++;
        if (polling != null) { polling.cancel(false); polling = null; }
        worker.shutdownNow();
    }

    /** No-follow, nonblocking, private regular-file reads never consume an unbounded worker record. */
    static String read(Path path, String token) {
        if (token == null || !token.matches("[A-Za-z0-9-]{1,64}")) return null;
        FileDescriptor descriptor = null;
        try {
            int uid = Os.getuid();
            StructStat parent = Os.lstat(path.getParent().toString());
            if (!OsConstants.S_ISDIR(parent.st_mode) || !privateMode(parent, uid, 0700)) return null;
            descriptor = Os.open(path.toString(), OsConstants.O_RDONLY | OsConstants.O_NONBLOCK
                | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0);
            StructStat before = Os.fstat(descriptor);
            if (!OsConstants.S_ISREG(before.st_mode) || !privateMode(before, uid, 0600)
                || before.st_size < 1 || before.st_size > LIMIT) return null;
            byte[] bytes = new byte[LIMIT + 1]; int size = 0;
            while (size < bytes.length) {
                int count = Os.read(descriptor, bytes, size, bytes.length - size);
                if (count <= 0) break;
                size += count;
            }
            StructStat after = Os.fstat(descriptor);
            if (size > LIMIT || size != before.st_size || !sameStat(before, after)
                || !sameStat(after, Os.lstat(path.toString()))
                || !sameIdentity(parent, Os.lstat(path.getParent().toString()))) return null;
            for (int i = 0; i < size; i++) if (bytes[i] < 0) return null;
            Matcher match = RECORD.matcher(new String(bytes, 0, size, StandardCharsets.US_ASCII));
            if (!match.matches() || !token.equals(match.group(1))) return null;
            if (Integer.parseInt(match.group(3)) <= 0 || Integer.parseInt(match.group(4)) != uid) return null;
            return match.group(2); // Signature is opaque: its random suffix is never interpreted as a PID.
        } catch (ErrnoException | InterruptedIOException | SecurityException | NumberFormatException ignored) {
            return null;
        } finally {
            if (descriptor != null) try { Os.close(descriptor); } catch (ErrnoException ignored) { }
        }
    }

    private static boolean privateMode(StructStat value, int uid, int mode) {
        return value.st_uid == uid && (value.st_mode & 07777) == mode;
    }
    private static boolean sameIdentity(StructStat first, StructStat second) {
        return first.st_dev == second.st_dev && first.st_ino == second.st_ino
            && first.st_mode == second.st_mode && first.st_uid == second.st_uid;
    }
    private static boolean sameStat(StructStat first, StructStat second) {
        return sameIdentity(first, second) && first.st_size == second.st_size
            && first.st_mtim.tv_sec == second.st_mtim.tv_sec && first.st_mtim.tv_nsec == second.st_mtim.tv_nsec
            && first.st_ctim.tv_sec == second.st_ctim.tv_sec && first.st_ctim.tv_nsec == second.st_ctim.tv_nsec;
    }
}
