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
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Observes bounded, type-only failures from the current session's guest worker. */
final class GuestCommandErrors implements AutoCloseable {
    private static final int LIMIT = 2048;
    private static final String PREFIX = "Desktop command failed: ";
    private static final String MESSAGE = "Linux 명령 실행 실패 · 일부 입력이 적용됐을 수 있으니 현재 창을 확인하세요.";
    private static final Set<String> TYPES = new HashSet<>(Arrays.asList(
        "OSError", "BlockingIOError", "ChildProcessError", "ConnectionError", "BrokenPipeError",
        "ConnectionAbortedError", "ConnectionRefusedError", "ConnectionResetError", "FileExistsError",
        "FileNotFoundError", "InterruptedError", "IsADirectoryError", "NotADirectoryError", "PermissionError",
        "ProcessLookupError", "TimeoutError", "ValueError", "TypeError", "KeyError", "JSONDecodeError",
        "UnicodeError", "UnicodeDecodeError", "UnicodeEncodeError", "UnicodeTranslateError",
        "TimeoutExpired", "SubprocessError"));
    private static final Pattern EXIT = Pattern.compile("CalledProcessError \\(exit (-?(?:0|[1-9][0-9]{0,9}))\\)");
    private final Path directory;
    private final Handler main;
    private final Consumer<String> error;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(task, "Loopy-guest-errors"); thread.setDaemon(true); return thread;
    });
    private ScheduledFuture<?> polling;
    private String token;
    private long generation;
    private Snapshot delivered;
    private boolean pending, closed;

    GuestCommandErrors(Path directory, Handler main, Consumer<String> error) {
        this.directory = directory; this.main = main; this.error = error;
        worker.setRemoveOnCancelPolicy(true);
    }

    synchronized void session(String value) {
        String next = value != null && value.matches("[A-Za-z0-9-]{1,64}") ? value : null;
        if (closed || java.util.Objects.equals(next, token)) return;
        token = next; generation++; delivered = null;
        if (polling != null) { polling.cancel(false); polling = null; }
        if (token != null) {
            String current = token; long version = generation;
            polling = worker.scheduleWithFixedDelay(() -> poll(current, version), 0, 500, TimeUnit.MILLISECONDS);
        }
    }

    private void poll(String current, long version) {
        synchronized (this) { if (!current(current, version) || pending) return; }
        Snapshot value = read(directory.resolve("error-" + current + ".log"));
        synchronized (this) {
            if (!current(current, version) || pending || value == null || value.same(delivered)) return;
            pending = true;
            if (!main.post(() -> deliver(current, version, value))) pending = false;
        }
    }

    private synchronized void deliver(String current, long version, Snapshot value) {
        pending = false; // One shared UI slot survives token changes until this callback runs.
        if (!current(current, version)) return;
        delivered = value;
        // Session changes and close cannot interleave with the last guard and UI delivery.
        error.accept(MESSAGE);
    }

    private boolean current(String current, long version) {
        return !closed && version == generation && current.equals(token);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true; token = null; generation++; pending = false; delivered = null;
        if (polling != null) { polling.cancel(false); polling = null; }
        worker.shutdownNow();
    }

    /** Final-component NOFOLLOW and NONBLOCK prevent a replaced symlink/FIFO from blocking the worker. */
    static Snapshot read(Path path) {
        FileDescriptor descriptor = null;
        try {
            descriptor = Os.open(path.toString(), OsConstants.O_RDONLY | OsConstants.O_NONBLOCK
                | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0);
            StructStat before = Os.fstat(descriptor);
            if (!OsConstants.S_ISREG(before.st_mode) || before.st_size < 1 || before.st_size > LIMIT) return null;
            byte[] bytes = new byte[LIMIT + 1]; int size = 0;
            while (size < bytes.length) {
                int count = Os.read(descriptor, bytes, size, bytes.length - size);
                if (count <= 0) break;
                size += count;
            }
            StructStat after = Os.fstat(descriptor);
            if (size > LIMIT || size != before.st_size || !sameStat(before, after)) return null;
            for (int i = 0; i < size; i++) if (bytes[i] < 0) return null;
            String content = new String(bytes, 0, size, StandardCharsets.US_ASCII);
            return valid(content) ? new Snapshot(after, content) : null;
        } catch (ErrnoException | InterruptedIOException | SecurityException ignored) {
            return null;
        } finally {
            if (descriptor != null) try { Os.close(descriptor); } catch (ErrnoException ignored) { }
        }
    }

    private static boolean valid(String content) {
        if (!content.startsWith(PREFIX) || !content.endsWith("\n")) return false;
        String failure = content.substring(PREFIX.length(), content.length() - 1);
        if (TYPES.contains(failure)) return true;
        Matcher match = EXIT.matcher(failure);
        if (!match.matches()) return false;
        try { Integer.parseInt(match.group(1)); return true; }
        catch (NumberFormatException invalid) { return false; }
    }

    private static boolean sameStat(StructStat first, StructStat second) {
        return first.st_dev == second.st_dev && first.st_ino == second.st_ino && first.st_mode == second.st_mode
            && first.st_size == second.st_size && first.st_mtim.tv_sec == second.st_mtim.tv_sec
            && first.st_mtim.tv_nsec == second.st_mtim.tv_nsec && first.st_ctim.tv_sec == second.st_ctim.tv_sec
            && first.st_ctim.tv_nsec == second.st_ctim.tv_nsec;
    }

    private static final class Snapshot {
        final StructStat stat;
        final String content;
        Snapshot(StructStat stat, String content) { this.stat = stat; this.content = content; }
        boolean same(Snapshot other) { return other != null && sameStat(stat, other.stat) && content.equals(other.content); }
    }
}
