package dev.loopy.desktop;

import android.content.Context;
import android.os.SystemClock;
import java.util.Arrays;
import org.json.JSONObject;

/** Bounded, read-only inspection; VM IPC scheduling is not a latency acceptance test. */
final class SwayProbe {
    private SwayProbe() { }

    static String query(Context context, String token, String type, JSONObject evidence) throws Exception {
        if (!Arrays.asList("get_tree", "get_outputs", "get_workspaces").contains(type))
            throw new IllegalArgumentException("Only read-only Sway queries may retry");
        RuntimeResult result = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try (RuntimeSession session = new RuntimeSession(context)) {
                result = session.run(Arrays.asList("/usr/bin/env", "SWAYSOCK=/run/loopy/sway-" + token + ".sock",
                    "/usr/bin/swaymsg", "-r", "-t", type), 15000);
            }
            if (result.exitCode == 0) return result.stdout;
            if (!result.stderr.contains("Unable to receive IPC response")
                || !NativeBridge.diagnostics().startsWith("running:") || attempt == 3) break;
            evidence.put("ipc_receive_retries", evidence.optInt("ipc_receive_retries") + 1);
            SystemClock.sleep(150);
        }
        throw new AssertionError("Sway IPC failed: " + result.stderr + "; " + NativeBridge.diagnostics());
    }
}
