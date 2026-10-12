package dev.loopy.desktop;

import android.content.Context;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Observes own-UID processes; cancellation must also collect a setsid guest child. */
final class ProcessTests {
    private final Context context;
    final org.json.JSONObject evidence = new org.json.JSONObject();
    ProcessTests(Context context) { this.context = context; }

    void closeReapsDetachedGuestAndPreservesOtherSession() throws Exception {
        Set<Integer> baseline = ownPids();
        ExecutorService threads = Executors.newFixedThreadPool(2);
        RuntimeSession stopped = new RuntimeSession(context);
        RuntimeSession other = new RuntimeSession(context);
        try {
            Future<RuntimeResult> job = threads.submit(() -> stopped.run(Arrays.asList("/bin/sh", "-c",
                "setsid /bin/sleep 30 & /bin/sleep 30; wait"), 10000));
            long deadline = SystemClock.elapsedRealtime() + 3000;
            Set<Integer> observed = new HashSet<>();
            while (SystemClock.elapsedRealtime() < deadline) {
                observed = ownPids(); observed.removeAll(baseline);
                if (observed.size() >= 5) break;
                SystemClock.sleep(30);
            }
            require(observed.size() >= 5, "cannot observe owned supervisor/tracer/shell/guest children");
            Set<Integer> owned = observed;
            Future<RuntimeResult> independent = threads.submit(() -> other.run(Arrays.asList("/bin/sh", "-c",
                "sleep 2; printf unrelated-ok"), 7000));
            stopped.close();
            RuntimeResult cancelled = job.get(6, TimeUnit.SECONDS);
            require(cancelled.exitCode != 0, "close reported normal success");
            RuntimeResult surviving = independent.get(8, TimeUnit.SECONDS);
            require(surviving.exitCode == 0 && surviving.stdout.equals("unrelated-ok"), "close killed unrelated session");
            deadline = SystemClock.elapsedRealtime() + 3000;
            while (SystemClock.elapsedRealtime() < deadline && overlaps(ownPids(), owned)) SystemClock.sleep(30);
            require(!overlaps(ownPids(), owned), "owned detached guest processes remain after close");
            evidence.put("cancelled_processes_observed", owned.size());
            evidence.put("remaining_owned_processes", 0);
            evidence.put("other_session_output", surviving.stdout);
            boolean refused = false;
            try { stopped.run(Arrays.asList("/bin/true"), 1000); }
            catch (IllegalStateException expected) { refused = true; }
            require(refused, "closed session accepted another process");
        } finally {
            stopped.close(); other.close(); threads.shutdownNow();
        }
    }

    void noGuestProcessesRemainAfterUiTests() throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        Set<Integer> own;
        do {
            own = ownPids(); own.remove(android.os.Process.myPid());
            if (own.isEmpty()) { evidence.put("final_guest_processes", 0); return; }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("guest processes remain after Activity cleanup: " + own);
    }

    private static Set<Integer> ownPids() throws Exception {
        Set<Integer> found = new HashSet<>();
        try (java.nio.file.DirectoryStream<Path> entries = Files.newDirectoryStream(Paths.get("/proc"))) {
            for (Path entry : entries) {
                if (!entry.getFileName().toString().matches("[0-9]+")) continue;
                try {
                    String status = new String(Files.readAllBytes(entry.resolve("status")), StandardCharsets.UTF_8);
                    for (String line : status.split("\n")) {
                        if (line.startsWith("Uid:") && Integer.parseInt(line.trim().split("\\s+")[1]) == android.os.Process.myUid()) {
                            found.add(Integer.parseInt(entry.getFileName().toString())); break;
                        }
                    }
                } catch (java.io.IOException disappearedOrDenied) { }
            }
        }
        require(found.contains(android.os.Process.myPid()), "own /proc visibility unavailable");
        return found;
    }
    private static boolean overlaps(Set<Integer> a, Set<Integer> b) { for (int pid : b) if (a.contains(pid)) return true; return false; }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
