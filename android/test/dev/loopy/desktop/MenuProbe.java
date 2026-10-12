package dev.loopy.desktop;

import android.content.Context;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

/** Test-only proof that a live wmenu belongs to this desktop session. */
final class MenuProbe {
    private static final String PROCESS_SCRIPT =
        "found=0; total=0; shown=0; for p in /proc/[0-9]*; do "
        + "read name 2>/dev/null < \"$p/comm\" || continue; [ \"$name\" = wmenu ] || continue; "
        + "read pid comm state ppid rest 2>/dev/null < \"$p/stat\" || continue; "
        + "total=$((total+1)); scope=-1; "
        + "if [ -r \"$p/environ\" ]; then "
        + "if tr '\\000' '\\n' < \"$p/environ\" 2>/dev/null | grep -Fqx \"LOOPY_SESSION=$1\"; "
        + "then scope=1; else scope=0; fi; fi; "
        + "if [ \"$scope\" = 1 ] && [ \"$state\" != Z ] && [ \"$state\" != X ]; then found=1; fi; "
        + "if [ \"$shown\" -lt 12 ]; then read wchan < \"$p/wchan\" 2>/dev/null || wchan=unknown; "
        + "printf 'P\\t%s\\t%s\\t%s\\t%s\\t%s\\n' \"$pid\" \"$state\" \"$ppid\" \"$scope\" \"$wchan\"; "
        + "shown=$((shown+1)); fi; done; printf 'S\\t%s\\t%s\\n' \"$found\" \"$total\"";

    static final class Snapshot {
        final boolean currentLive;
        final JSONObject metadata;
        Snapshot(boolean currentLive, JSONObject metadata) {
            this.currentLive = currentLive; this.metadata = metadata;
        }
    }

    static Snapshot inspect(Context context, String token) throws Exception {
        if (token == null || !token.matches("[0-9a-fA-F-]{36}"))
            throw new IllegalArgumentException("desktop session token unavailable");
        RuntimeResult result;
        try (RuntimeSession session = new RuntimeSession(context)) {
            result = session.run(Arrays.asList("/bin/sh", "-c", PROCESS_SCRIPT, "loopy-menu-probe", token), 15000);
        }
        if (result.timedOut || result.exitCode != 0)
            throw new AssertionError("could not inspect wmenu process state: " + result.stderr);
        JSONArray processes = new JSONArray();
        boolean live = false;
        int total = -1;
        for (String line : result.stdout.split("\\R")) {
            String[] fields = line.split("\\t", -1);
            if (fields.length == 6 && fields[0].equals("P")) {
                JSONObject process = new JSONObject();
                process.put("pid", Integer.parseInt(fields[1]));
                process.put("state", fields[2]);
                process.put("ppid", Integer.parseInt(fields[3]));
                process.put("current_session", fields[4].equals("1"));
                process.put("scope_known", !fields[4].equals("-1"));
                process.put("wchan", fields[5]);
                processes.put(process);
            } else if (fields.length == 3 && fields[0].equals("S")) {
                live = fields[1].equals("1"); total = Integer.parseInt(fields[2]);
            }
        }
        if (total < 0) throw new AssertionError("wmenu process probe did not complete");
        JSONObject metadata = new JSONObject();
        metadata.put("current_live", live);
        metadata.put("total_wmenu", total);
        metadata.put("processes", processes);
        metadata.put("truncated", total > processes.length());
        Path error = context.getFilesDir().toPath().resolve("wayland/error-" + token + ".log");
        if (Files.isRegularFile(error) && Files.size(error) <= 2048) {
            String value = new String(Files.readAllBytes(error), java.nio.charset.StandardCharsets.UTF_8).trim();
            metadata.put("session_error", value.matches("Desktop command failed: [A-Za-z]+(?: \\(exit [0-9]+\\))?")
                ? value : "unexpected error format redacted");
        } else metadata.put("session_error", "none");
        return new Snapshot(live, metadata);
    }
}
