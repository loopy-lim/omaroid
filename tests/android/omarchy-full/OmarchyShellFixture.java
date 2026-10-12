package dev.loopy.desktop;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Original pinned Quickshell in a new public HOME; never modifies the user's profile. */
final class OmarchyShellFixture {
    static List<String> prepare(Path root, Path directory, String guest, String signature, String innerDisplay, List<String> base) throws Exception {
        Path home = directory.resolve("shell-home"); Files.createDirectory(home);
        for (String name : List.of(".config", ".local/share", ".local/state/omarchy/current", "cache"))
            Files.createDirectories(home.resolve(name));
        Files.createSymbolicLink(home.resolve(".local/share/omarchy"), Path.of("/usr/share/omarchy"));
        Path theme = root.resolve("usr/share/omarchy/themes/tokyo-night");
        Path target = home.resolve(".local/state/omarchy/current/theme");
        try (java.util.stream.Stream<Path> entries = Files.walk(theme)) {
            for (Path entry : entries.collect(java.util.stream.Collectors.toList())) {
                Path destination = target.resolve(theme.relativize(entry));
                if (Files.isDirectory(entry)) Files.createDirectories(destination);
                else if (Files.isRegularFile(entry) && !Files.isSymbolicLink(entry)) Files.copy(entry, destination);
                else throw new AssertionError("public reference theme must contain regular files only");
            }
        }
        Files.writeString(home.resolve(".local/state/omarchy/current/theme.name"), "tokyo-night\n");
        Files.createSymbolicLink(home.resolve(".local/state/omarchy/current/background"),
            Path.of(guest + "/shell-home/.local/state/omarchy/current/theme/backgrounds/0-winding-road.webp"));
        List<String> env = new ArrayList<>(base);
        env.addAll(List.of("HOME=" + guest + "/shell-home", "XDG_CONFIG_HOME=" + guest + "/shell-home/.config",
            "XDG_CACHE_HOME=" + guest + "/shell-home/cache", "XDG_STATE_HOME=" + guest + "/shell-home/.local/state",
            "OMARCHY_PATH=/usr/share/omarchy", "HYPRLAND_INSTANCE_SIGNATURE=" + signature,
            "PATH=/usr/share/omarchy/bin:/usr/bin:/bin", "QT_QPA_PLATFORM=wayland", "WAYLAND_DISPLAY=" + innerDisplay));
        return env;
    }
    static List<String> launch(List<String> environment, String guest) {
        List<String> command = new ArrayList<>(environment);
        command.addAll(List.of("/usr/bin/bash", "-c", "exec /usr/bin/dbus-run-session -- /usr/bin/bash -c "
            + "'pipewire & for ((i=0;i<100;i++)); do [[ -S \"$XDG_RUNTIME_DIR/pipewire-0\" ]] && break; sleep .05; done; "
            + "wireplumber & exec quickshell -n -p /usr/share/omarchy/shell' >" + guest + "/quickshell.log 2>&1"));
        return command;
    }
    static JSONObject verify(OmarchyControlFixture ipc, List<String> env, JSONObject report) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 30000; RuntimeResult response = null;
        while (android.os.SystemClock.elapsedRealtime() < until) {
            response = call(ipc, env, "shell", "ping");
            if (response.exitCode == 0 && response.stdout.trim().equals("ok")) break;
            Thread.sleep(150);
        }
        if (response == null || response.exitCode != 0 || !response.stdout.trim().equals("ok"))
            throw new AssertionError("original Quickshell IPC ready: " + (response == null ? "process exited" : response.stdout + response.stderr));
        JSONArray plugins = new JSONArray(), ids = new JSONArray();
        until = android.os.SystemClock.elapsedRealtime() + 30000;
        while (android.os.SystemClock.elapsedRealtime() < until) {
            RuntimeResult listing = call(ipc, env, "shell", "listPlugins"); requireResult(listing);
            plugins = new JSONArray(listing.stdout);
            if (plugins.length() >= 38) break;
            Thread.sleep(150);
        }
        if (plugins.length() != 38) throw new AssertionError("all 38 original shell plugin registrations; actual=" + plugins.length());
        for (int i = 0; i < plugins.length(); i++) ids.put(plugins.getJSONObject(i).getString("id"));
        waitLayer(ipc, "omarchy-bar", true);
        report.put("ipc_ping", true).put("registered_plugin_count", plugins.length())
            .put("registered_plugin_ids", ids).put("bar_layer_mapped", true);
        RuntimeResult menu = call(ipc, env, "shell", "summon", "omarchy.menu", "{\"menu\":\"root\"}"); requireOk(menu);
        waitLayer(ipc, "omarchy-menu", true); report.put("menu_opened", true);
        requireResult(call(ipc, env, "shell", "hide", "omarchy.menu"));
        waitLayer(ipc, "omarchy-menu", false); report.put("menu_hidden", true);
        RuntimeResult osd = call(ipc, env, "shell", "summon", "omarchy.osd", "{\"message\":\"Loopy owned fixture\",\"duration\":0}"); requireOk(osd);
        waitLayer(ipc, "omarchy-osd", true); report.put("osd_opened", true);
        requireResult(call(ipc, env, "shell", "hide", "omarchy.osd"));
        waitLayer(ipc, "omarchy-osd", false); report.put("osd_hidden", true);
        requireOk(call(ipc, env, "shell", "ping"));
        return report.put("alive", true);
    }
    private static RuntimeResult call(OmarchyControlFixture ipc, List<String> env, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(env);
        command.addAll(List.of("/usr/bin/quickshell", "ipc", "-n", "-p", "/usr/share/omarchy/shell", "call", "--"));
        command.addAll(List.of(arguments)); return ipc.observeShell(command);
    }
    static JSONObject dismissNotifications(OmarchyControlFixture ipc, List<String> env) throws Exception {
        JSONObject result = new JSONObject().put("layer_before", ipc.layer("omarchy-notifications", true));
        RuntimeResult response = call(ipc, env, "notifications", "dismissAll");
        requireOk(response);
        long until = android.os.SystemClock.elapsedRealtime() + 5000;
        while (ipc.layer("omarchy-notifications", true) && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(60);
        if (ipc.layer("omarchy-notifications", true)) throw new AssertionError("dismissAll must unmap the original notification layer");
        return result.put("response", response.stdout.trim()).put("layer_after", false);
    }
    private static void requireResult(RuntimeResult result) {
        if (result.exitCode != 0 || result.timedOut || result.truncated)
            throw new AssertionError("actual original Quickshell IPC: " + result.stdout + result.stderr);
    }
    private static void requireOk(RuntimeResult result) {
        requireResult(result);
        if (!result.stdout.trim().equals("ok")) throw new AssertionError("original shell action accepted: " + result.stdout);
    }
    private static void waitLayer(OmarchyControlFixture ipc, String namespace, boolean visible) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 30000;
        while (!ipc.layer(namespace, visible) && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(60);
        if (!ipc.layer(namespace, visible)) throw new AssertionError("original shell layer " + namespace + " visible=" + visible
            + "; actual layers=" + ipc.control(true, "layers"));
    }
}
