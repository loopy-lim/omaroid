package dev.loopy.desktop;

import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.TimeUnit;

/** Owns one fixed child and its control pipe. No PID-only signals, arbitrary commands or file logs. */
final class AndroidInsideOwnedChild {
    interface Admission { void check() throws Exception; }
    interface Completion { void changed(); }
    private final String session, sourceDir;
    private final int appUid;
    private final long generation;
    private final Admission admission;
    private final Completion completion;
    private final AndroidInsideChildProtocol.Tracker tracker;
    private final AndroidInsideChildDiagnostic.Scanner diagnostic = new AndroidInsideChildDiagnostic.Scanner();
    private volatile java.lang.Process process;
    private volatile boolean stopRequested, stdoutDone, stderrDone, refused;
    private boolean started;

    AndroidInsideOwnedChild(String session, int appUid, String sourceDir, long generation,
            Admission admission, Completion completion) {
        this.session = session; this.appUid = appUid; this.sourceDir = sourceDir;
        this.generation = generation; this.admission = admission; this.completion = completion;
        tracker = new AndroidInsideChildProtocol.Tracker(generation);
    }
    synchronized void start() {
        if (started) throw new IllegalStateException("inside-child-started"); started = true;
        Thread worker = new Thread(this::run, "inside-owned-child"); worker.setDaemon(true); worker.start();
    }
    void requestStop() { stopRequested = true; tracker.stopping(); }
    AndroidInsideHostRpc.Reply snapshot() {
        String state; int pid; long birth; boolean cleanup;
        synchronized (tracker) {
            state = refused && process == null ? "REFUSED" : tracker.state().name();
            pid = tracker.pid(); birth = tracker.birth(); cleanup = tracker.cleanup();
        }
        if (state.equals("READY")) {
            try {
                if (!process.isAlive() || AndroidInsideShell.birth(pid, 2000) != birth)
                    state = "CLEANUP_PENDING";
            } catch (Exception unavailable) { state = "CLEANUP_PENDING"; }
        }
        return new AndroidInsideHostRpc.Reply(state, pid, birth, generation, cleanup);
    }
    boolean cleanup() { return tracker.cleanup(); }
    AndroidInsideChildDiagnostic.Snapshot diagnostics() {
        synchronized (tracker) {
            int pid = tracker.pid(); long birth = tracker.birth();
            return pid == 0 ? AndroidInsideChildDiagnostic.unavailable(generation)
                : new AndroidInsideChildDiagnostic.Snapshot(true, pid, birth, generation, diagnostic.first());
        }
    }

    private void run() {
        java.lang.Process child = null; boolean controlClosed = false, outputStarted = false, errorStarted = false;
        try {
            if (stopRequested) { tracker.empty(); return; }
            admission.check();
            ProcessBuilder builder = new ProcessBuilder("/system/bin/app_process", "/system/bin",
                "dev.loopy.desktop.AndroidInsideShell", "--session", session, "--app-uid",
                Integer.toString(appUid), "--generation", Long.toString(generation), "--supervised");
            builder.environment().clear(); builder.environment().put("PATH", "/system/bin");
            builder.environment().put("CLASSPATH", sourceDir); builder.directory(new java.io.File("/system/bin"));
            String[][] roots = {{"ANDROID_ROOT", "/system"}, {"ANDROID_DATA", "/data"},
                {"ANDROID_ART_ROOT", "/apex/com.android.art"}, {"ANDROID_I18N_ROOT", "/apex/com.android.i18n"},
                {"ANDROID_TZDATA_ROOT", "/apex/com.android.tzdata"}};
            for (String[] root : roots) {
                if (!new java.io.File(root[1]).isDirectory()) throw new IllegalStateException("inside-child-runtime");
                builder.environment().put(root[0], root[1]);
            }
            for (String name : new String[] {"BOOTCLASSPATH", "DEX2OATBOOTCLASSPATH"}) {
                String value = System.getenv(name);
                for (String path : AndroidInsideChildProtocol.bootClasspath(value)) {
                    String canonical = new java.io.File(path).getCanonicalPath();
                    String normalized = canonical.replaceFirst(
                        "^(/apex/com\\.android\\.[a-z0-9.-]+)@[0-9]+/javalib/", "$1/javalib/");
                    StructStat info = Os.stat(path);
                    if (!normalized.equals(path) || !AndroidInsideChildProtocol.trustedBootFile(
                            info.st_uid, info.st_mode, OsConstants.S_ISREG(info.st_mode),
                            (Os.statvfs(path).f_flag & OsConstants.ST_RDONLY) != 0))
                        throw new IllegalStateException("inside-child-runtime");
                }
                builder.environment().put(name, value);
            }
            if (stopRequested) { tracker.empty(); return; }
            // Publication follows start immediately; failures after creation still retain this Process.
            child = builder.start(); process = child;
            final java.lang.Process owned = child;
            int pid = ownedPid(owned);
            long birth = AndroidInsideShell.birth(pid, 2000);
            tracker.spawned(pid, birth);
            drainThread(() -> stdout(owned.getInputStream()), "inside-child-stdout"); outputStarted = true;
            drainThread(() -> stderr(owned.getErrorStream()), "inside-child-stderr"); errorStarted = true;
            long startupDeadline = SystemClock.elapsedRealtime() + 10000, stopDeadline = 0;
            while (true) {
                if (tracker.state() == AndroidInsideChildProtocol.State.CLEANUP_PENDING) stopRequested = true;
                if (!stopRequested && tracker.state() == AndroidInsideChildProtocol.State.STARTING
                        && SystemClock.elapsedRealtime() >= startupDeadline) stopRequested = true;
                if (stopRequested && !controlClosed) {
                    tracker.stopping(); stopDeadline = SystemClock.elapsedRealtime() + 10000;
                    owned.getOutputStream().close(); controlClosed = true;
                }
                if (owned.waitFor(100, TimeUnit.MILLISECONDS)) {
                    // waitFor pins this retained Process; stdout must finish before acknowledging cleanup.
                    while (!stdoutDone || !stderrDone) SystemClock.sleep(10);
                    tracker.reaped(); return;
                }
                if (controlClosed && SystemClock.elapsedRealtime() >= stopDeadline) tracker.pending();
                completion.changed();
            }
        } catch (Exception failure) {
            if (child == null) { refused = true; tracker.empty(); }
            else {
                tracker.failed(); stopRequested = true;
                try { child.getOutputStream().close(); } catch (Exception unavailable) { }
                // Failed identity/stream setup cannot invent cleanup. Drain and reap without killing it.
                if (!outputStarted) drainThread(() -> discard(process.getInputStream(), true), "inside-child-refused-out");
                if (!errorStarted) drainThread(() -> discard(process.getErrorStream(), false), "inside-child-refused-err");
                try { child.waitFor(); tracker.reaped(); } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        } finally { completion.changed(); }
    }
    private static void drainThread(Runnable work, String name) {
        Thread thread = new Thread(work, name); thread.setDaemon(true); thread.start();
    }
    /** API36 has no public Process.pid(); read only the owned runtime Process object's final PID field. */
    private static int ownedPid(java.lang.Process owned) throws Exception {
        Class<?> type = owned.getClass();
        if (!type.getName().equals("java.lang.UNIXProcess") && !type.getName().equals("java.lang.ProcessImpl"))
            throw new IllegalStateException("inside-child-runtime");
        Field pid = type.getDeclaredField("pid");
        if (pid.getType() != int.class || !Modifier.isFinal(pid.getModifiers()))
            throw new IllegalStateException("inside-child-runtime");
        pid.setAccessible(true); int value = pid.getInt(owned);
        if (value <= 0) throw new IllegalStateException("inside-child-runtime"); return value;
    }
    private void stdout(InputStream input) {
        try (InputStream owned = input) {
            ByteArrayOutputStream line = new ByteArrayOutputStream(192); int packets = 0, value;
            while ((value = owned.read()) >= 0) {
                if (line.size() == 192 || packets == 2) throw new AndroidInsideChildProtocol.Refused();
                line.write(value);
                if (value == '\n') {
                    AndroidInsideChildProtocol.Line packet = AndroidInsideChildProtocol.parse(line.toByteArray());
                    line.reset(); packets++;
                    if (packet.kind == AndroidInsideChildProtocol.Kind.READY) {
                        boolean live = process.isAlive()
                            && AndroidInsideShell.birth(packet.pid, 2000) == tracker.birth();
                        tracker.ready(packet, live);
                    } else tracker.stopped(packet);
                    completion.changed();
                }
            }
            if (line.size() != 0) throw new AndroidInsideChildProtocol.Refused();
        } catch (Exception failure) { tracker.failed(); requestStop(); }
        finally { stdoutDone = true; completion.changed(); }
    }
    private void stderr(InputStream input) {
        try (InputStream owned = input) {
            byte[] bytes = new byte[4096]; int count;
            while ((count = owned.read(bytes)) >= 0) diagnostic.accept(bytes, 0, count);
        } catch (Exception unavailable) { tracker.failed(); requestStop(); }
        finally { diagnostic.finish(); stderrDone = true; completion.changed(); }
    }
    private void discard(InputStream input, boolean output) {
        try (InputStream owned = input) {
            byte[] bytes = new byte[4096]; while (owned.read(bytes) >= 0) { /* No retention or export. */ }
        } catch (Exception unavailable) { tracker.failed(); requestStop(); }
        finally { if (output) stdoutDone = true; else stderrDone = true; }
    }
}
