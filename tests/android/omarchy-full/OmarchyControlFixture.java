package dev.loopy.desktop;

import android.content.Context;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Actual guest IPC assertions; all control targets belong to this fixture's compositor. */
final class OmarchyControlFixture {
    private final String signature;
    private final String guestRuntime;
    private final Path directory;
    private final JSONArray timings = new JSONArray();
    OmarchyControlFixture(Context context, OmarchyRuntimeCatalog catalog, Path ipc, String guestRuntime) throws Exception {
        this.guestRuntime = guestRuntime;
        directory = ipc;
        Path ready = ipc.resolve("worker-ready.json");
        long until = android.os.SystemClock.elapsedRealtime() + 30000;
        while (!Files.isRegularFile(ready) && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(50);
        if (!Files.isRegularFile(ready)) throw new AssertionError("real Hyprland child control worker ready");
        JSONObject metadata = new JSONObject(Files.readString(ready)); signature = metadata.getString("signature");
        if (metadata.getInt("uid") != android.os.Process.myUid() || !metadata.getBoolean("control_socket")
                || !metadata.getBoolean("event_socket") || !signature.matches("[a-f0-9]{40}_[0-9]+_[0-9]+"))
            throw new AssertionError("actual same-UID guest control and event sockets");
    }
    String signature() { return signature; }
    RuntimeResult query(List<String> command) throws Exception {
        return submit(command, false, 10000);
    }
    RuntimeResult observeShell(List<String> command) throws Exception {
        return submit(command, false, 45000);
    }
    JSONArray timings() { return timings; }
    int spawn(List<String> command) throws Exception {
        RuntimeResult result = submit(command, true, 10000);
        if (result.exitCode != 0 || result.timedOut) throw new AssertionError("owned guest launch: " + result.stderr);
        return Integer.parseInt(result.stdout.trim());
    }
    private RuntimeResult submit(List<String> command, boolean spawn, int timeoutMs) throws Exception {
        String name = "query-" + java.util.UUID.randomUUID().toString();
        Path request = directory.resolve(name + ".json"), reply = directory.resolve(name + ".response");
        Path temporary = directory.resolve(name + ".new");
        Files.writeString(temporary, new JSONObject().put("command", new JSONArray(command))
            .put("spawn", spawn).put("timeout_ms", timeoutMs).toString());
        Files.move(temporary, request, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        long until = android.os.SystemClock.elapsedRealtime() + timeoutMs + 5000;
        while (!Files.isRegularFile(reply) && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(20);
        if (!Files.isRegularFile(reply)) throw new AssertionError("owned guest IPC response");
        JSONObject value = new JSONObject(Files.readString(reply));
        timings.put(new JSONObject().put("command", new JSONArray(command)).put("spawn", spawn)
            .put("elapsed_ms", value.getLong("elapsed_ms")).put("timed_out", value.getBoolean("timed_out")));
        Files.delete(request); Files.delete(reply);
        return new RuntimeResult(value.getInt("exit_code"), value.getString("stdout"), value.getString("stderr"),
            value.getBoolean("timed_out"), value.getBoolean("truncated"));
    }
    String control(boolean structured, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("/usr/bin/env", "XDG_RUNTIME_DIR=" + guestRuntime,
            "/usr/bin/hyprctl", "-i", signature));
        if (structured) command.add("-j");
        command.addAll(List.of(arguments)); RuntimeResult result = query(command);
        if (result.exitCode != 0 || result.timedOut || result.truncated)
            throw new AssertionError("actual owned Hyprland IPC: " + result.stdout + result.stderr);
        return result.stdout.trim();
    }
    int workspace() throws Exception { return new JSONObject(control(true, "activeworkspace")).getInt("id"); }
    int windowWorkspace() throws Exception {
        JSONArray clients = new JSONArray(control(true, "clients"));
        if (clients.length() != 1 || !"loopy-owned-omarchy".equals(clients.getJSONObject(0).getString("class")))
            throw new AssertionError("one owned foot window");
        return clients.getJSONObject(0).getJSONObject("workspace").getInt("id");
    }
    void chord(int number, boolean move) {
        NativeBridge.key(125, true);
        if (move) NativeBridge.key(42, true);
        int key = number == 10 ? 11 : number + 1;
        NativeBridge.key(key, true); NativeBridge.key(key, false);
        if (move) NativeBridge.key(42, false);
        NativeBridge.key(125, false);
    }
    JSONObject workspaces() throws Exception {
        JSONArray switches = new JSONArray(), moves = new JSONArray();
        for (int number = 1; number <= 10; number++) {
            chord(number, false); waitWorkspace(number); switches.put(workspace());
        }
        chord(1, false); waitWorkspace(1);
        for (int number = 2; number <= 10; number++) {
            int previous = windowWorkspace();
            chord(previous, false); waitWorkspace(previous); chord(number, true); waitWindow(number);
            if (workspace() != previous) throw new AssertionError("Meta+Shift+number must not follow moved window");
            moves.put(new JSONObject().put("destination", number).put("active_workspace", workspace()));
        }
        chord(10, false); waitWorkspace(10); chord(1, true); waitWindow(1);
        if (workspace() != 10) throw new AssertionError("Meta+Shift+1 must retain current workspace");
        moves.put(new JSONObject().put("destination", 1).put("active_workspace", workspace()));
        chord(1, false); waitWorkspace(1);
        return new JSONObject().put("synthetic_meta_switches", switches).put("synthetic_meta_shift_moves", moves);
    }
    private void waitWorkspace(int expected) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 3000;
        while (workspace() != expected && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        if (workspace() != expected) throw new AssertionError("synthetic Meta workspace " + expected);
    }
    private void waitWindow(int expected) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 3000;
        while (windowWorkspace() != expected && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        if (windowWorkspace() != expected) throw new AssertionError("synthetic Meta+Shift move " + expected);
    }
    boolean layer(String namespace, boolean visible) throws Exception {
        JSONObject layers = new JSONObject(control(true, "layers")); boolean showing = false, parked = false;
        for (java.util.Iterator<String> monitors = layers.keys(); monitors.hasNext();) {
            JSONObject levels = layers.getJSONObject(monitors.next()).getJSONObject("levels");
            for (java.util.Iterator<String> keys = levels.keys(); keys.hasNext();) {
                String key = keys.next(); JSONArray items = levels.getJSONArray(key);
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.getJSONObject(i);
                    if (!namespace.equals(item.optString("namespace"))) continue;
                    showing |= item.optInt("w") > 1 && item.optInt("h") > 1 && Integer.parseInt(key) >= 2;
                    parked |= item.optInt("w") == 1 && item.optInt("h") == 1 && Integer.parseInt(key) == 1;
                }
            }
        }
        return visible ? showing : parked && !showing;
    }
}
