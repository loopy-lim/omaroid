package dev.loopy.desktop;

import android.content.Context;
import android.os.Process;
import java.util.Arrays;

/** Executed inside the target APK UID, never in adb shell. */
final class RuntimeTests {
    private final Context context;
    final org.json.JSONObject evidence = new org.json.JSONObject();

    RuntimeTests(Context context) { this.context = context; }

    void executesRealLinux() throws Exception {
        require(Process.myUid() != 0 && Process.myUid() != 2000, "test ran with elevated UID");
        try (RuntimeSession session = new RuntimeSession(context)) {
            RuntimeResult result = session.run(Arrays.asList("/bin/sh", "-c",
                "printf 'loopy-linux-ok\\n'; cat /etc/alpine-release; uname -m"), 10000);
            require(result.exitCode == 0, "guest failed: " + result.stderr);
            require(result.stdout.contains("loopy-linux-ok"), "guest command did not execute");
            require(result.stdout.contains("3.22.6"), "wrong Linux filesystem");
            require(result.stdout.contains("aarch64"), "wrong architecture");
            evidence.put("linux_output", result.stdout);
        }
    }

    void supportsGuestWorkingDirectory() throws Exception {
        try (RuntimeSession session = new RuntimeSession(context)) {
            RuntimeResult result = session.run(Arrays.asList("/bin/pwd", "-P"), 10000);
            evidence.put("cwd_output", result.stdout);
            require(result.exitCode == 0 && result.stdout.equals("/root\n"), "getcwd failed: " + result.stderr);
            RuntimeResult version = session.run(Arrays.asList("/usr/bin/foot", "--version"), 10000);
            evidence.put("terminal_version", version.stdout);
            require(version.exitCode == 0 && version.stdout.contains("1.22.3"), "terminal ELF failed: " + version.stderr);
        }
    }

    void preservesNonzeroExit() throws Exception {
        try (RuntimeSession session = new RuntimeSession(context)) {
            RuntimeResult result = session.run(Arrays.asList("/bin/sh", "-c", "printf guest-error >&2; exit 7"), 10000);
            require(result.exitCode == 7, "guest failure was reported as success");
            require(result.stderr.contains("guest-error"), "stderr lost");
        }
    }

    void timesOutAndCanRunAgain() throws Exception {
        try (RuntimeSession session = new RuntimeSession(context)) {
            long before = android.os.SystemClock.elapsedRealtime();
            RuntimeResult first = session.run(Arrays.asList("/bin/sh", "-c", "printf before-stop; sleep 30"), 700);
            require(first.timedOut, "timeout ignored");
            require(first.stdout.equals("before-stop"), "output before timeout lost");
            require(android.os.SystemClock.elapsedRealtime() - before < 6000, "timeout did not terminate guest");
            RuntimeResult second = session.run(Arrays.asList("/bin/sh", "-c", "printf restarted"), 10000);
            require(second.exitCode == 0 && second.stdout.equals("restarted"), "runtime cannot relaunch after timeout");
        }
    }

    void boundsOutputWithoutBlocking() throws Exception {
        try (RuntimeSession session = new RuntimeSession(context)) {
            RuntimeResult result = session.run(Arrays.asList("/bin/sh", "-c", "yes x | head -c 1500000"), 10000);
            require(result.exitCode == 0 && result.truncated, "large-output execution or limit failed");
            require(result.stdout.length() <= 1048576, "unbounded output");
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
