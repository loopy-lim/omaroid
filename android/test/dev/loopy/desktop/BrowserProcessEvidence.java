package dev.loopy.desktop;

import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Records Android's inherited policy; this is not a Linux browser sandbox claim. */
final class BrowserProcessEvidence {
    static JSONObject awaitWorkers(int browserPid) throws Exception {
        String parent = TextFiles.readString(Paths.get("/proc", Integer.toString(browserPid), "status"));
        requireAppUid(parent);
        int parentFilters = field(parent, "Seccomp_filters");
        require(field(parent, "Seccomp") == 2 && parentFilters >= 1,
            "Android browser seccomp policy unavailable");
        String context = TextFiles.readString(Paths.get("/proc/self/attr/current")).trim();
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            JSONArray found = workers(browserPid, parentFilters, context);
            if (found.length() > 0) return new JSONObject()
                .put("android_app_uid", android.os.Process.myUid())
                .put("instrumentation_selinux_context", context).put("parent_filters", parentFilters)
                .put("linux_browser_sandbox_requested", false).put("workers", found);
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Linux WebKit web process absent");
    }
    private static JSONArray workers(int ancestor, int parentFilters, String context) throws Exception {
        JSONArray result = new JSONArray();
        try (Stream<Path> entries = Files.list(Paths.get("/proc"))) {
            for (Path process : (Iterable<Path>) entries::iterator) {
                if (!process.getFileName().toString().matches("[0-9]+")) continue;
                String status, command, workerContext;
                try {
                    status = TextFiles.readString(process.resolve("status"));
                    if (field(status, "Uid") != android.os.Process.myUid()) continue;
                    command = new String(Files.readAllBytes(process.resolve("cmdline")), StandardCharsets.UTF_8);
                    if (!command.contains("WebKitWebProcess") || !descendsFrom(status, ancestor)) continue;
                } catch (java.io.IOException vanished) { continue; }
                // Android may deny reading a peer's SELinux label even at the same UID.
                try { workerContext = TextFiles.readString(process.resolve("attr/current")).trim(); }
                catch (java.io.IOException restricted) { workerContext = null; }
                requireAppUid(status);
                int filters = field(status, "Seccomp_filters");
                require(field(status, "Seccomp") == 2 && filters >= parentFilters,
                    "WebKit worker lost Android base seccomp policy");
                if (workerContext != null) require(workerContext.equals(context), "WebKit worker changed Android SELinux domain");
                result.put(new JSONObject().put("pid", Integer.parseInt(process.getFileName().toString()))
                    .put("parent_pid", field(status, "PPid")).put("seccomp", field(status, "Seccomp"))
                    .put("seccomp_filters", filters).put("additional_filters", filters > parentFilters)
                    .put("no_new_privs", field(status, "NoNewPrivs"))
                    .put("selinux_context", workerContext == null ? JSONObject.NULL : workerContext)
                    .put("selinux_label_readable", workerContext != null));
            }
        }
        return result;
    }
    private static void requireAppUid(String status) {
        for (String line : status.split("\n")) {
            if (!line.startsWith("Uid:")) continue;
            String[] values = line.substring(4).trim().split("\\s+");
            require(values.length == 4, "Linux UID fields unavailable");
            for (String value : values) require(Integer.parseInt(value) == android.os.Process.myUid(),
                "Linux browser is not running at the ordinary Android app UID");
            return;
        }
        throw new AssertionError("Linux UID fields missing");
    }
    private static boolean descendsFrom(String status, int ancestor) {
        for (int depth = 0; depth < 32; depth++) {
            int parent = field(status, "PPid");
            if (parent == ancestor) return true;
            if (parent <= 1) return false;
            try { status = TextFiles.readString(Paths.get("/proc", Integer.toString(parent), "status")); }
            catch (java.io.IOException vanished) { return false; }
        }
        return false;
    }
    private static int field(String status, String name) {
        for (String line : status.split("\n")) {
            if (line.startsWith(name + ":")) return Integer.parseInt(line.substring(name.length() + 1).trim().split("\\s+")[0]);
        }
        return -1;
    }
    private BrowserProcessEvidence() { }
}
