package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real Sway IPC, injected Android events and Surface pixels are separate witnesses. */
final class DesktopTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    private boolean ready;
    private String token = "";
    private JSONArray startupKeys = new JSONArray();
    private MainActivity startupActivity;
    DesktopTests(Instrumentation runner) { this.runner = runner; }

    void desktopPackagesAvailable() throws Exception {
        RuntimeResult result = guest("/usr/bin/sway", "--version");
        require(result.exitCode == 0 && result.stdout.contains("sway version 1.10.1"),
            "real Sway desktop missing: " + result.stderr);
        evidence.put("sway_version", result.stdout.trim());
        RuntimeResult shm = guest("/bin/sh", "-c", "p=/dev/shm/loopy-" + System.nanoTime()
            + "; printf shm-ok > $p; cat $p; rm $p");
        require(shm.exitCode == 0 && shm.stdout.equals("shm-ok"), "guest shm allocator cannot write: " + shm.stderr);
        evidence.put("guest_shm_writable", true);
        RuntimeResult identity = guest("/usr/bin/python3", "-c", "import os; print(os.getuid()); print(os.geteuid())");
        String uid = Integer.toString(android.os.Process.myUid());
        require(identity.exitCode == 0 && identity.stdout.equals(uid + "\n" + uid + "\n"),
            "guest identity disagrees with Android runtime-file owner: " + identity.stdout + identity.stderr);
        evidence.put("guest_uid", android.os.Process.myUid());
    }

    void displaysRealWaylandDesktop() throws Exception {
        MainActivity activity = open();
        try {
            JSONArray outputs = queryArray("get_outputs");
            JSONObject output = outputs.getJSONObject(0);
            require(output.getBoolean("active"), "nested Sway output is inactive");
            waitOutputSize(activity.terminalSurface());
            List<JSONObject> windows = windows(queryObject("get_tree"));
            require(windows.size() >= 1, "requested Linux terminal did not map in Sway");
            evidence.put("output", output);
            evidence.put("surface_frames", NativeBridge.frameCount());
            long beforeText = SurfacePixels.textHash(activity.terminalSurface());
            long beforeFrames = NativeBridge.frameCount();
            String witness = "/tmp/loopy-surface-witness-" + System.nanoTime();
            sendText("for i in 1 2 3 4 5 6 7 8 9 10; do echo LOOPY-DESKTOP-PIXEL-WITNESS-$i; "
                + "done; printf witness-ok > " + witness + "\n");
            require(readFile(witness).equals("witness-ok"), "render witness command did not execute in foot");
            int ink = 0;
            long afterText = beforeText;
            long until = SystemClock.elapsedRealtime() + 5000;
            do {
                ink = SurfacePixels.desktopInkSamples(activity.terminalSurface());
                afterText = SurfacePixels.textHash(activity.terminalSurface());
                if (ink > 100 && afterText != beforeText && NativeBridge.frameCount() > beforeFrames) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            require(ink > 100 && afterText != beforeText && NativeBridge.frameCount() > beforeFrames,
                "foot command executed but rendered text did not reach Surface: ink=" + ink
                    + ", before=" + beforeText + ", after=" + afterText + "; " + NativeBridge.diagnostics());
            evidence.put("desktop_ink_samples", ink);
            evidence.put("surface_pixel_hash", afterText);
            evidence.put("render_witness_guest", "witness-ok");
            evidence.put("initial_windows", new JSONArray(windows));
            ready = true;
        } finally { finish(activity); }
    }

    void desktopKeyboardCreatesTiledWindows() throws Exception {
        require(ready, "blocked: desktop display prerequisite failed");
        MainActivity activity = open();
        try {
            long before = NativeBridge.frameCount();
            shortcut(KeyEvent.KEYCODE_ENTER, false);
            List<JSONObject> views = waitWindowCount(2);
            JSONObject first = views.get(0).getJSONObject("rect");
            JSONObject second = views.get(1).getJSONObject("rect");
            require(first.getInt("width") > 0 && second.getInt("width") > 0, "zero-sized real windows");
            boolean separate = first.getInt("x") + first.getInt("width") <= second.getInt("x")
                || second.getInt("x") + second.getInt("width") <= first.getInt("x")
                || first.getInt("y") + first.getInt("height") <= second.getInt("y")
                || second.getInt("y") + second.getInt("height") <= first.getInt("y");
            require(separate, "Sway did not tile the two real windows");
            require(NativeBridge.frameCount() > before, "tiling did not reach Android Surface");
            String file = "/tmp/loopy-desktop-keys-" + System.nanoTime();
            sendText("printf desktop-input-ok > " + file + "\n");
            require(readFile(file).equals("desktop-input-ok"), "injected Android keyboard did not reach nested terminal");
            evidence.put("tiled_windows", new JSONArray(views));
            evidence.put("injected_keyboard_guest_output", "desktop-input-ok");
        } finally { finish(activity); }
    }

    void desktopKeyboardSwitchesWorkspaces() throws Exception {
        require(ready, "blocked: desktop display prerequisite failed");
        MainActivity activity = open();
        try {
            long before = SurfacePixels.textHash(activity.terminalSurface());
            shortcut(KeyEvent.KEYCODE_2, false);
            waitWorkspace(2);
            SystemClock.sleep(150);
            long after = SurfacePixels.textHash(activity.terminalSurface());
            require(before != after, "workspace change did not reach displayed pixels");
            shortcut(KeyEvent.KEYCODE_ENTER, false);
            List<JSONObject> views = waitWindowCount(2);
            JSONObject tree = queryObject("get_tree");
            List<JSONObject> secondWorkspace = workspaceWindows(tree, 2);
            require(secondWorkspace.size() == 1 && secondWorkspace.get(0).getBoolean("visible"), "new terminal is not on workspace 2");
            shortcut(KeyEvent.KEYCODE_1, false);
            waitWorkspace(1);
            List<JSONObject> hidden = workspaceWindows(queryObject("get_tree"), 2);
            require(hidden.size() == 1 && !hidden.get(0).getBoolean("visible"), "workspace 2 window stayed visible after switching to 1");
            evidence.put("workspace_2_windows", new JSONArray(secondWorkspace));
            evidence.put("workspace_key_sequence", "Ctrl+Alt+2 → terminal on 2 → Ctrl+Alt+1");
            evidence.put("workspace_pixels_before", before);
            evidence.put("workspace_pixels_after", after);
        } finally { finish(activity); }
    }

    void desktopLauncherStartsEditor() throws Exception {
        require(ready, "blocked: desktop display prerequisite failed");
        MainActivity activity = open();
        try {
            waitWmenu(false, activity.terminalSurface(), 8000);
            long beforeLauncher = SurfacePixels.textHash(activity.terminalSurface());
            shortcut(KeyEvent.KEYCODE_SPACE, false);
            long launcher = waitWmenu(true, activity.terminalSurface(), 10000, beforeLauncher);
            sendText("Editor");
            runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
            runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
            long until = SystemClock.elapsedRealtime() + 10000;
            JSONObject editor = null;
            do {
                for (JSONObject node : windows(queryObject("get_tree"))) {
                    if (node.optString("app_id").toLowerCase(java.util.Locale.ROOT).contains("mousepad")) editor = node;
                }
                if (editor != null) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            require(editor != null, "Wayland launcher did not start real editor window");
            RuntimeResult process = guest("/bin/sh", "-c", "for p in /proc/[0-9]*; do [ \"$(cat $p/comm 2>/dev/null)\" = mousepad ] && printf 'mousepad PID=%s\\n' \"${p##*/}\"; done; true");
            require(process.exitCode == 0 && process.stdout.contains("mousepad PID="), "GUI editor process not running");
            EditorWorkflow.openWelcome(this, runner, activity.terminalSurface(), editor);
            evidence.put("launcher_pixel_hash", launcher);
            evidence.put("editor_window", editor);
            evidence.put("editor_process", process.stdout.trim());
        } finally { finish(activity); }
    }

    void desktopStopsWithoutGuestProcesses() throws Exception {
        require(ready, "blocked: desktop display prerequisite failed");
        MainActivity activity = open();
        try { runner.runOnMainSync(activity::stopTerminal); }
        finally { finish(activity); }
        new ProcessTests(runner.getTargetContext()).noGuestProcessesRemainAfterUiTests();
        evidence.put("final_guest_processes", 0);
    }

    void desktopResizesWithoutRestartingApps() throws Exception {
        require(ready, "blocked: desktop display prerequisite failed");
        MainActivity activity = open();
        android.view.ViewGroup.LayoutParams layout = activity.terminalSurface().getLayoutParams();
        int originalLayoutHeight = layout.height, originalHeight = activity.terminalSurface().getHeight();
        try {
            int pid = windows(queryObject("get_tree")).get(0).getInt("pid");
            String session = activity.desktopSessionToken();
            int height = originalHeight / 2;
            require(height > 0, "Android Surface is too small to resize");
            runner.runOnMainSync(() -> { layout.height = height; activity.terminalSurface().setLayoutParams(layout); });
            long layoutDeadline = SystemClock.elapsedRealtime() + 3000;
            while (activity.terminalSurface().getHeight() != height && SystemClock.elapsedRealtime() < layoutDeadline) SystemClock.sleep(50);
            require(activity.terminalSurface().getHeight() == height, "Android test resize did not change Surface height");
            waitOutputSize(activity.terminalSurface());
            require(windows(queryObject("get_tree")).get(0).getInt("pid") == pid, "resize restarted the Linux application");
            require(activity.desktopSessionToken().equals(session), "resize replaced the desktop session");
            evidence.put("resized_output", queryArray("get_outputs").getJSONObject(0).getJSONObject("rect"));
            runner.runOnMainSync(() -> { layout.height = originalLayoutHeight; activity.terminalSurface().setLayoutParams(layout); });
            layoutDeadline = SystemClock.elapsedRealtime() + 3000;
            while (activity.terminalSurface().getHeight() != originalHeight && SystemClock.elapsedRealtime() < layoutDeadline) SystemClock.sleep(50);
            require(activity.terminalSurface().getHeight() == originalHeight, "Android Surface height did not restore exactly");
            waitOutputSize(activity.terminalSurface());
            require(windows(queryObject("get_tree")).get(0).getInt("pid") == pid, "restoring size restarted the Linux application");
            require(activity.desktopSessionToken().equals(session), "restoring size replaced the desktop session");
            evidence.put("restored_output", queryArray("get_outputs").getJSONObject(0).getJSONObject("rect"));
        } finally {
            try { runner.runOnMainSync(() -> { layout.height = originalLayoutHeight; activity.terminalSurface().setLayoutParams(layout); }); }
            finally { finish(activity); }
        }
    }
    void desktopRapidSwitchKeepsNewSessionIpc() throws Exception {
        require(ready, "blocked: desktop display prerequisite failed");
        MainActivity activity = open();
        try {
            String previous = token;
            runner.runOnMainSync(() -> { activity.openTerminal(); activity.openDesktop(); });
            long until = SystemClock.elapsedRealtime() + 15000;
            do {
                token = activity.desktopSessionToken();
                if (!token.isEmpty() && !token.equals(previous) && Files.isRegularFile(ipc().resolve("ready-" + token))) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            require(!token.isEmpty() && !token.equals(previous), "replacement desktop reused its session token");
            require(Files.isRegularFile(ipc().resolve("ready-" + token)), "replacement desktop did not become ready");
            waitInitialLauncher();
            SurfacePixels.awaitDesktopInk(activity.terminalSurface());
            require(activity.hasWindowFocus() && activity.terminalSurface().hasFocus(),
                "replacement desktop lacks keyboard focus");
            shortcut(KeyEvent.KEYCODE_ENTER, false);
            waitWindowCount(1);
            SystemClock.sleep(300);
            require(queryArray("get_outputs").getJSONObject(0).getBoolean("active"), "old desktop cleanup removed new IPC socket");
            evidence.put("rapid_session_replacement", true);
        } finally { finish(activity); }
    }
    private void waitOutputSize(DesktopSurface view) throws Exception {
        long until = SystemClock.elapsedRealtime() + 5000;
        do {
            JSONObject size = queryArray("get_outputs").getJSONObject(0).getJSONObject("rect");
            if (size.getInt("width") == view.getWidth() && size.getInt("height") == view.getHeight()) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Sway output size did not follow Android Surface");
    }

    void desktopModifierEvidence() throws Exception {
        MainActivity activity = open();
        try {
            JSONArray received = new JSONArray();
            runner.runOnMainSync(() -> activity.terminalSurface().setOnKeyListener((view, key, event) -> {
                JSONObject value = new JSONObject();
                try { value.put("key", key); value.put("action", event.getAction()); value.put("meta", event.getMetaState()); }
                catch (Exception impossible) { throw new AssertionError(impossible); }
                received.put(value);
                return false;
            }));
            long now = SystemClock.uptimeMillis();
            int meta = KeyEvent.META_META_ON | KeyEvent.META_META_LEFT_ON;
            keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_META_LEFT, meta);
            keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_2, meta);
            keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_2, meta);
            keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_META_LEFT, 0);
            SystemClock.sleep(150);
            evidence.put("super_received_by_surface", new JSONArray(received.toString()));
            evidence.put("super_focus", activity.hasWindowFocus());
            runner.runOnMainSync(() -> activity.terminalSurface().requestFocus());
            int start = received.length();
            int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
            int altCtrl = ctrl | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
            keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrl);
            keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ALT_LEFT, altCtrl);
            keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_2, altCtrl);
            keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_2, altCtrl);
            keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ALT_LEFT, ctrl);
            keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0);
            require(received.length() > start, "fallback modifier chord did not reach Android Surface");
            evidence.put("modifier_received_by_surface", received);
        } finally { finish(activity); }
    }
    private void keyEvent(long down, int action, int key, int meta) {
        runner.sendKeySync(new KeyEvent(down, SystemClock.uptimeMillis(), action, key, 0, meta,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD));
    }

    private MainActivity open() throws Exception {
        Intent intent = new Intent(runner.getTargetContext(), MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.putExtra("desktop_preview", true);
        MainActivity activity = (MainActivity) runner.startActivitySync(intent);
        runner.runOnMainSync(activity::openDesktop);
        startupActivity = activity;
        startupKeys = new JSONArray();
        evidence.put("startup_key_delivery", startupKeys);
        runner.runOnMainSync(() -> activity.terminalSurface().setKeyRouter(event -> {
            boolean handled = activity.routeCapturedKey(event);
            recordStartupKey(event, handled);
            return handled;
        }));
        long until = SystemClock.elapsedRealtime() + 45000;
        try {
            while (SystemClock.elapsedRealtime() < until) {
                token = activity.desktopSessionToken(); // Service binding is asynchronous.
                if (!token.isEmpty() && activity.terminalSurface().hostRunning() && NativeBridge.frameCount() > 0
                    && Files.isRegularFile(ipc().resolve("ready-" + token))
                    && activity.hasWindowFocus()) {
                    waitInitialLauncher();
                    SurfacePixels.awaitDesktopInk(activity.terminalSurface());
                    require(activity.terminalSurface().hasFocus(), "desktop Surface lacks keyboard focus");
                    evidence.put("startup_focus_before_enter", focusState(activity));
                    runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
                    runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
                    runner.waitForIdleSync();
                    evidence.put("startup_focus_after_idle", focusState(activity));
                    waitWindowCount(1);
                    return activity;
                }
                SystemClock.sleep(100);
            }
            String[] status = new String[1];
            runner.runOnMainSync(() -> status[0] = activity.terminalStatus());
            throw new AssertionError("real desktop startup failed: " + status[0] + "; " + NativeBridge.diagnostics());
        } catch (Throwable failure) {
            evidence.put("startup_key_delivery", startupKeys);
            finish(activity);
            throw failure;
        }
    }
    private JSONObject focusState(MainActivity activity) throws org.json.JSONException {
        JSONObject state = new JSONObject();
        state.put("activity", activity.hasWindowFocus());
        state.put("surface", activity.terminalSurface().hasFocus());
        state.put("host", activity.terminalSurface().hostRunning());
        return state;
    }
    private void recordStartupKey(KeyEvent event, boolean handled) {
        int code = event.getKeyCode();
        if (startupKeys.length() >= 32 || code != KeyEvent.KEYCODE_ESCAPE
            && code != KeyEvent.KEYCODE_CTRL_LEFT && code != KeyEvent.KEYCODE_CTRL_RIGHT
            && code != KeyEvent.KEYCODE_ALT_LEFT && code != KeyEvent.KEYCODE_ALT_RIGHT
            && code != KeyEvent.KEYCODE_ENTER
            && !(code == KeyEvent.KEYCODE_SPACE && event.isCtrlPressed() && event.isAltPressed())) return;
        JSONObject record = new JSONObject();
        try {
            record.put("keycode", code); record.put("action", event.getAction());
            record.put("meta", event.getMetaState()); record.put("device", event.getDeviceId());
            record.put("handled", handled); startupKeys.put(record);
        } catch (org.json.JSONException invalid) { throw new AssertionError(invalid); }
    }
    private Path ipc() { return runner.getTargetContext().getFilesDir().toPath().resolve("wayland"); }
    private void waitInitialLauncher() throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        do {
            if (wmenuRunning()) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("initial Sway launcher did not start before Enter: "
            + MenuProbe.inspect(runner.getTargetContext(), token).metadata + "; " + NativeBridge.diagnostics());
    }
    private boolean wmenuRunning() throws Exception {
        return MenuProbe.inspect(runner.getTargetContext(), token).currentLive;
    }
    private long waitWmenu(boolean expected, DesktopSurface surface, long timeout) throws Exception {
        return waitWmenu(expected, surface, timeout, -1);
    }
    private long waitWmenu(boolean expected, DesktopSurface surface, long timeout, long before) throws Exception {
        long until = SystemClock.elapsedRealtime() + timeout;
        long beforeFrames = NativeBridge.frameCount();
        boolean running = false;
        int ink = 0;
        long current = -1;
        do {
            running = wmenuRunning();
            if (running == expected) {
                if (!expected) return SurfacePixels.textHash(surface);
                ink = SurfacePixels.desktopInkSamples(surface);
                current = SurfacePixels.textHash(surface);
                if (ink > 100 && current != before) return current;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        SurfacePixels.saveFailureImage(surface, runner.getTargetContext().getFilesDir().toPath().resolve("menu-open-failure.png").toFile());
        MenuProbe.Snapshot probe = MenuProbe.inspect(runner.getTargetContext(), token);
        evidence.put("menu_failure_probe", probe.metadata);
        throw new AssertionError("wmenu " + (expected ? "did not render after shortcut" : "did not close")
            + "; process=" + running + "; ink=" + ink + "; before=" + before + "; after=" + current
            + "; frames=" + beforeFrames + "→" + NativeBridge.frameCount()
            + "; probe=" + probe.metadata + "; native=" + NativeBridge.diagnostics() + "; keys=" + startupKeys);
    }
    private RuntimeResult guest(String... command) throws Exception {
        try (RuntimeSession session = new RuntimeSession(runner.getTargetContext())) {
            return session.run(Arrays.asList(command), 15000);
        }
    }
    private String query(String type) throws Exception {
        return SwayProbe.query(runner.getTargetContext(), token, type, evidence);
    }
    JSONObject queryObject(String type) throws Exception { return new JSONObject(query(type)); }
    private JSONArray queryArray(String type) throws Exception { return new JSONArray(query(type)); }
    List<JSONObject> windows(JSONObject tree) throws Exception {
        List<JSONObject> result = new ArrayList<>();
        if (!tree.isNull("app_id") && !tree.optString("app_id").isEmpty()) result.add(tree);
        for (String kind : new String[]{"nodes", "floating_nodes"}) {
            JSONArray children = tree.optJSONArray(kind);
            if (children == null) continue;
            for (int i = 0; i < children.length(); i++) result.addAll(windows(children.getJSONObject(i)));
        }
        return result;
    }
    private List<JSONObject> workspaceWindows(JSONObject tree, int number) throws Exception {
        if ("workspace".equals(tree.optString("type")) && tree.optInt("num") == number) return windows(tree);
        List<JSONObject> result = new ArrayList<>();
        JSONArray children = tree.optJSONArray("nodes");
        if (children != null) for (int i = 0; i < children.length(); i++) result.addAll(workspaceWindows(children.getJSONObject(i), number));
        return result;
    }
    private List<JSONObject> waitWindowCount(int count) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        List<JSONObject> result;
        do {
            result = windows(queryObject("get_tree"));
            if (result.size() >= count) return result;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        evidence.put("startup_key_delivery", startupKeys);
        throw new AssertionError("expected " + count + " real Wayland windows; got " + result.size()
            + "; native=" + NativeBridge.diagnostics() + "; keys=" + startupKeys
            + "; surfaceFocus=" + (startupActivity != null && startupActivity.terminalSurface().hasFocus())
            + "; activityFocus=" + (startupActivity != null && startupActivity.hasWindowFocus()));
    }
    private void waitWorkspace(int number) throws Exception {
        long until = SystemClock.elapsedRealtime() + 5000;
        do {
            JSONArray workspaces = queryArray("get_workspaces");
            for (int i = 0; i < workspaces.length(); i++) {
                JSONObject value = workspaces.getJSONObject(i);
                if (value.getBoolean("focused") && value.getInt("num") == number) return;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("OS shortcut did not switch to workspace " + number);
    }
    private void shortcut(int key, boolean shift) {
        long now = SystemClock.uptimeMillis();
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        int modifiers = ctrl | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrl);
        keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ALT_LEFT, modifiers);
        if (shift) {
            modifiers |= KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
            keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, modifiers);
        }
        keyEvent(now, KeyEvent.ACTION_DOWN, key, modifiers);
        keyEvent(now, KeyEvent.ACTION_UP, key, modifiers);
        if (shift) {
            modifiers &= ~(KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);
            keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, modifiers);
        }
        keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ALT_LEFT, ctrl);
        keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0);
    }
    void ctrlKey(int key) {
        long now = SystemClock.uptimeMillis();
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        keyEvent(now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrl);
        keyEvent(now, KeyEvent.ACTION_DOWN, key, ctrl);
        keyEvent(now, KeyEvent.ACTION_UP, key, ctrl);
        keyEvent(now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0);
    }
    void sendText(String text) {
        KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray());
        require(events != null, "Android could not map ASCII input");
        for (KeyEvent event : events) { runner.sendKeySync(event); SystemClock.sleep(3); }
    }
    private String readFile(String file) throws Exception {
        RuntimeResult result = guest("/bin/sh", "-c", "i=0; while [ ! -s " + file
            + " ] && [ $i -lt 30 ]; do sleep .1; i=$((i+1)); done; cat " + file);
        require(result.exitCode == 0, "nested terminal file missing: " + result.stderr);
        return result.stdout;
    }
    private void finish(MainActivity activity) {
        runner.runOnMainSync(activity::stopTerminal); // finish() intentionally preserves the product session.
        long until = SystemClock.elapsedRealtime() + 10000;
        while (!"stopped".equals(NativeBridge.diagnostics()) && SystemClock.elapsedRealtime() < until)
            SystemClock.sleep(50);
        runner.runOnMainSync(activity::finish);
        runner.waitForIdleSync();
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
