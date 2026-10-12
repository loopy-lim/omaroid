package dev.loopy.desktop;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** Native product menu, original Omarchy, real Foot input; explicitly records finite policy comparisons. */
public final class OmarchyProductWatchdogProbe extends Instrumentation {
    private MainActivity activity;
    private Path files, ipc;
    private String id;
    private int finiteProcessLimit;
    private final JSONObject report = new JSONObject();
    private final JSONArray events = new JSONArray();

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments); id = arguments.getString("probe_id");
        if (id == null || !id.matches("product-watchdog-[0-9]{2}")) throw new IllegalArgumentException("owned probe id");
        finiteProcessLimit = Integer.parseInt(arguments.getString("finite_process_limit", "0"));
        if (finiteProcessLimit != 0 && finiteProcessLimit != 128) throw new IllegalArgumentException("finite comparison only");
        start();
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            require(getTargetContext().getPackageName().equals("dev.loopy.desktop"), "actual product package");
            files = getTargetContext().getFilesDir().toPath(); ipc = files.resolve("wayland");
            require(!Files.exists(files.resolve(id + "-report.json")), "fresh report id required");
            report.put("app_uid", android.os.Process.myUid()).put("pid", android.os.Process.myPid())
                .put("events", events).put("synthetic_android_input", true).put("physical_device", false)
                .put("hardware_gpu", false).put("process_policy_changed", finiteProcessLimit != 0)
                .put("finite_process_limit_during_probe", finiteProcessLimit)
                .put("default_process_policy_tested", finiteProcessLimit == 0);
            String publicHome = Files.readString(files.resolve("linux-home/keep-user-profile"));
            phase("open-native-product");
            activity = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            click("메뉴", 30000); click("Linux 데스크톱 선택", 10000);
            click("Omarchy · Hyprland", 10000); click("열기", 10000);
            long start = SystemClock.elapsedRealtime(); phase("await-original-omarchy");
            await(() -> activity.omarchyDesktop() && activity.activeFullSurface()
                && !activity.desktopSessionToken().isEmpty()
                && Files.isRegularFile(ipc.resolve("ready-" + activity.desktopSessionToken())), 120000);
            String token = activity.desktopSessionToken();
            report.put("omarchy_token", token).put("entry_ready_ms", SystemClock.elapsedRealtime() - start);
            JSONObject ready = new JSONObject(Files.readString(ipc.resolve("actions-" + token + ".ready.json")));
            require(ready.getString("token").equals(token) && ready.getInt("uid") == android.os.Process.myUid(),
                "current production worker successfully queried genuine Hyprland");
            JSONObject worker = process(ready.getInt("pid"), "python");
            JSONObject compositor = currentCompositor(token);
            JSONObject watchdog = watchdog(compositor);
            report.put("watchdog", watchdog);
            require(activity.terminalSurface().getWidth() > 1000, "actual tablet-sized Android Surface");
            report.put("production_worker", ready).put("hyprland", compositor)
                .put("surface_width", activity.terminalSurface().getWidth())
                .put("surface_height", activity.terminalSurface().getHeight()).put("frames_on_entry", NativeBridge.frameCount());
            Path keeper = files.resolve("omarchy-home/keep-product-entry");
            if (!Files.exists(keeper)) Files.writeString(keeper, "KEEP_OMARCHY_PUBLIC_PROFILE");
            String omarchyHome = Files.readString(keeper);
            phase("launch-foot-through-native-menu");
            click("메뉴", 10000); click("앱", 10000); click("터미널", 10000);
            long launched = SystemClock.elapsedRealtime();
            final JSONObject[] readyFoot = {null};
            await(() -> {
                try (java.util.stream.Stream<Path> entries = Files.list(ipc)) {
                    for (Path path : (Iterable<Path>) entries::iterator) {
                        if (!path.getFileName().toString().startsWith("shell-ready-" + token + "-")) continue;
                        String pid = Files.readString(path).trim();
                        if (!pid.matches("[1-9][0-9]{0,8}")) continue;
                        readyFoot[0] = process(Integer.parseInt(pid), "foot");
                        return true;
                    }
                    return false;
                } catch (Exception failure) { return false; }
            }, 45000);
            JSONObject foot = readyFoot[0];
            report.put("foot", foot);
            report.put("first_zle_ready_ms", SystemClock.elapsedRealtime() - launched);
            await(activity::hasWindowFocus, 3000);
            runOnMainSync(() -> {
                try {
                    android.view.View focused = activity.getCurrentFocus();
                    report.put("focus_before_typing", new JSONObject().put("window", activity.hasWindowFocus())
                        .put("surface", activity.terminalSurface().hasFocus()).put("active_full_surface", activity.activeFullSurface())
                        .put("view_class", focused == null ? "none" : focused.getClass().getName())
                        .put("view_text", focused instanceof android.widget.TextView ? ((android.widget.TextView) focused).getText() : ""));
                } catch (Exception failure) { throw new RuntimeException(failure); }
            });
            save();
            String witness = id + "-input.txt"; require(!Files.exists(ipc.resolve(witness)), "fresh input witness");
            phase("synthetic-keyboard-command");
            text("printf OMARCHY_PRODUCT_INPUT_OK > /run/loopy/" + witness + "\n");
            await(() -> {
                try { return Files.readString(ipc.resolve(witness)).equals("OMARCHY_PRODUCT_INPUT_OK"); }
                catch (Exception absent) { return false; }
            }, 15000);
            report.put("keyboard_command_witness", Files.readString(ipc.resolve(witness)));
            phase(finiteProcessLimit == 0 ? "default-policy-session-observation" : "finite-policy-session-observation");
            JSONArray samples = new JSONArray(); long observing = SystemClock.elapsedRealtime();
            while (SystemClock.elapsedRealtime() - observing < 45000) {
                require(activity.omarchyDesktop() && activity.activeFullSurface(), "same Omarchy stays active");
                for (JSONObject owned : List.of(foot, worker, compositor, watchdog)) {
                    JSONObject actual = process(owned.getInt("pid"), owned.getString("comm"));
                    require(actual.getString("start_ticks").equals(owned.getString("start_ticks")), "same Linux process stays live");
                }
                samples.put(new JSONObject().put("elapsed_ms", SystemClock.elapsedRealtime() - observing)
                    .put("frames", NativeBridge.frameCount()).put("foot_pid", foot.getInt("pid")));
                report.put("observation", samples); save(); SystemClock.sleep(3000);
            }
            crashRecovery(compositor, watchdog, worker, token);
            phase("return-to-sway-through-native-menu");
            click("메뉴", 10000); click("Linux 데스크톱 선택", 10000);
            click("기본 데스크톱 · Sway", 10000); click("열기", 10000);
            await(() -> !activity.omarchyDesktop() && activity.activeFullSurface()
                && !activity.desktopSessionToken().equals(token)
                && Files.isRegularFile(ipc.resolve("ready-" + activity.desktopSessionToken())), 60000);
            report.put("sway_token", activity.desktopSessionToken());
            require(gone(watchdog) && gone(compositor) && gone(report.getJSONObject("recovered_compositor")),
                "profile switch collected the original watchdog and both compositor generations");
            report.put("watchdog_and_compositors_collected", true);
            require(Files.readString(files.resolve("linux-home/keep-user-profile")).equals(publicHome), "original public HOME preserved");
            require(Files.readString(keeper).equals(omarchyHome), "Omarchy HOME preserved on switch");
            report.put("both_homes_preserved", true);
            phase("verify-original-recovery-dialog");
            require(report.optBoolean("original_recovery_dialog_mapped"), "original recovery dialog must map after crash");
            report.put("status", "passed");
        } catch (Throwable failure) {
            try { report.put("status", "failed").put("error", failure.toString()); } catch (Exception ignored) { }
        } finally {
            try {
                if (activity != null) {
                    report.put("final_status_text", activity.terminalStatus()).put("final_native_diagnostics", NativeBridge.diagnostics());
                    report.put("final_session_token", activity.desktopSessionToken()).put("final_omarchy_profile", activity.omarchyDesktop())
                        .put("final_surface_active", activity.activeFullSurface());
                    if (report.optString("status").equals("failed") && activity.terminalSurface().hostRunning()
                            && !report.optString("phase").equals("verify-original-recovery-dialog")) {
                        try { SurfacePixels.saveFailureImage(activity.terminalSurface(), files.resolve(id + "-surface.png").toFile()); }
                        catch (Throwable unavailable) { report.put("failure_surface_unavailable", unavailable.toString()); }
                    }
                    runOnMainSync(activity::stopTerminal);
                    long end = SystemClock.elapsedRealtime() + 15000;
                    while (!NativeBridge.diagnostics().equals("stopped") && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100);
                    report.put("owned_guest_stopped", NativeBridge.diagnostics().equals("stopped"));
                    runOnMainSync(activity::finish);
                }
                save(); result.putString("report", report.toString());
            } catch (Throwable error) { result.putString("write_error", error.toString()); }
        }
        finish(report.optString("status").equals("passed") ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private java.util.List<String> arguments(int pid) throws Exception {
        return java.util.Arrays.asList(new String(Files.readAllBytes(Path.of("/proc", Integer.toString(pid), "cmdline")),
            StandardCharsets.UTF_8).split("\u0000"));
    }
    private JSONObject watchdog(JSONObject compositor) throws Exception {
        int pid = compositor.getInt("pid");
        List<String> args = arguments(pid);
        int index = args.indexOf("--watchdog-fd");
        require(index >= 0 && index + 1 < args.size(), "actual compositor uses the original watchdog descriptor");
        JSONObject owner = process(compositor.getInt("parent"), "start-hyprland");
        List<String> launcher = arguments(owner.getInt("pid"));
        require(launcher.contains("--path") && launcher.contains("/usr/bin/Hyprland"), "watchdog selects the bound compositor");
        require(Files.readString(Path.of("/proc", Integer.toString(pid), "maps"))
            .contains("Hyprland-1c61c2910a7fe92cd716c58cb57b3cc7d67c1b181040138ea30d2f041038ddfc"), "patched compositor identity");
        Path pipe = Files.readSymbolicLink(Path.of("/proc", Integer.toString(pid), "fd", args.get(index + 1)));
        require(pipe.toString().startsWith("pipe:["), "live original watchdog pipe");
        boolean shared = false;
        try (java.util.stream.Stream<Path> entries = Files.list(Path.of("/proc", Integer.toString(owner.getInt("pid")), "fd"))) {
            for (Path path : (Iterable<Path>) entries::iterator) {
                try { if (Files.readSymbolicLink(path).equals(pipe)) shared = true; }
                catch (java.nio.file.NoSuchFileException closed) { }
            }
        }
        require(shared, "same watchdog pipe is owned by the live parent");
        return owner.put("shared_compositor_pipe", true);
    }
    private boolean gone(JSONObject owned) {
        try {
            JSONObject live = process(owned.getInt("pid"), owned.getString("comm"));
            return !live.getString("start_ticks").equals(owned.getString("start_ticks"));
        } catch (Exception | AssertionError absent) { return true; }
    }
    private void crashRecovery(JSONObject compositor, JSONObject original, JSONObject worker, String token) throws Exception {
        startRecoveryObserver(compositor, token);
        phase("owned-compositor-crash-recovery");
        JSONObject before = currentCompositor(token);
        require(before.getInt("pid") == compositor.getInt("pid")
            && before.getString("start_ticks").equals(compositor.getString("start_ticks")), "same owned compositor before signal");
        long frames = NativeBridge.frameCount();
        android.os.Process.sendSignal(before.getInt("pid"), 9);
        final JSONObject[] recovered = {null};
        final long[] sampleAt = {0};
        JSONArray samples = new JSONArray(); report.put("recovery_observations", samples);
        await(() -> {
            JSONObject sample = new JSONObject();
            try {
                JSONObject next = currentCompositor(token);
                sample.put("compositor", next).put("frames", NativeBridge.frameCount())
                    .put("arguments", new JSONArray(arguments(next.getInt("pid"))));
                if (next.getInt("pid") == before.getInt("pid") || !arguments(next.getInt("pid")).contains("--safe-mode")) return false;
                JSONObject owner = watchdog(next);
                sample.put("watchdog", owner);
                if (owner.getInt("pid") != original.getInt("pid")
                    || !owner.getString("start_ticks").equals(original.getString("start_ticks"))) return false;
                recovered[0] = next;
                return true;
            } catch (Exception | AssertionError notReady) {
                try { sample.put("not_ready", notReady.toString()); } catch (Exception ignored) { }
                return false;
            } finally {
                long now = SystemClock.elapsedRealtime();
                if (now - sampleAt[0] >= 1000) {
                    sampleAt[0] = now; samples.put(sample);
                    try { save(); } catch (Exception ignored) { }
                }
            }
        }, 45000);
        report.put("recovered_compositor", recovered[0]).put("same_watchdog_restarted_safe_mode", true)
            .put("frames_before_signal", frames);
        SystemClock.sleep(3000);
        report.put("old_action_worker_live_after_crash", !gone(worker))
            .put("old_action_ready_record_after_crash", Files.exists(ipc.resolve("actions-" + token + ".ready.json")));
        require(gone(worker), "old input worker retires on compositor loss");
        require(!Files.exists(ipc.resolve("actions-" + token + ".ready.json")), "old readiness retires before safe mode");
        save();
        originalDialog(recovered[0]);
        await(() -> NativeBridge.frameCount() > frames, 15000);
        report.put("frames_advanced_after_signal", true).put("frames_after_recovery", NativeBridge.frameCount());
        report.put("full_surface_after_recovery", activity.activeFullSurface());
        save();
        phase("await-original-load-config-and-new-worker");
        runOnMainSync(() -> {
            try {
                int[] origin = new int[2]; activity.terminalSurface().getLocationOnScreen(origin);
                report.put("recovery_surface_origin", new JSONArray().put(origin[0]).put(origin[1]));
            } catch (Exception failure) { throw new RuntimeException(failure); }
        });
        save();
        SurfacePixels.saveFailureImage(activity.terminalSurface(), files.resolve(id + "-recovery-dialog.png").toFile());
        clickOriginalLoadConfig();
        await(() -> {
            try {
                JSONObject next = new JSONObject(Files.readString(ipc.resolve("actions-" + token + ".ready.json")));
                if (next.getInt("pid") == worker.getInt("pid")) return false;
                process(next.getInt("pid"), "python");
                report.put("replacement_action_worker", next);
                return true;
            } catch (Exception | AssertionError notReady) { return false; }
        }, 90000);
        // Observe independent recovery facts first; full-screen return remains
        // mandatory for product acceptance and must not hide toolkit evidence.
        await(activity::activeFullSurface, 10000);
        phase("verify-input-after-original-config-reload");
        click("메뉴", 10000); click("앱", 10000); click("터미널", 10000);
        await(() -> {
            try (java.util.stream.Stream<Path> entries = Files.list(ipc)) {
                for (Path path : (Iterable<Path>) entries::iterator) {
                    if (!path.getFileName().toString().startsWith("shell-ready-" + token + "-")) continue;
                    try { process(Integer.parseInt(Files.readString(path).trim()), "foot"); return true; }
                    catch (Exception | AssertionError stale) { }
                }
            } catch (Exception notReady) { }
            return false;
        }, 45000);
        String witness = id + "-recovered-input.txt";
        require(!Files.exists(ipc.resolve(witness)), "fresh recovery input witness");
        text("printf OMARCHY_RECOVERY_INPUT_OK > /run/loopy/" + witness + "\n");
        await(() -> {
            try { return Files.readString(ipc.resolve(witness)).equals("OMARCHY_RECOVERY_INPUT_OK"); }
            catch (Exception absent) { return false; }
        }, 15000);
        report.put("recovered_keyboard_command_witness", Files.readString(ipc.resolve(witness)));
    }
    private void clickOriginalLoadConfig() throws Exception {
        JSONObject observed = report.getJSONObject("same_tree_recovery_observation");
        JSONArray clients = observed.getJSONArray("clients"); JSONObject dialog = null;
        for (int i = 0; i < clients.length(); i++) {
            JSONObject candidate = clients.getJSONObject(i);
            if (candidate.optString("class").equals("hyprland-dialog") && candidate.optBoolean("mapped")) dialog = candidate;
        }
        require(dialog != null, "original recovery dialog remains the click target");
        JSONObject monitor = observed.getJSONArray("monitors").getJSONObject(0);
        require(monitor.getInt("width") == 1920 && monitor.getInt("height") == 1200 && monitor.getDouble("scale") == 2,
            "owned recovery fixture uses the inspected 1920x1200 layout");
        require(dialog.getJSONArray("size").getInt(0) == 550, "original recovery button layout width");
        JSONArray at = dialog.getJSONArray("at"), size = dialog.getJSONArray("size");
        // The original Android dialog's Load config button was inspected at
        // logical x=85 and 20px above the bottom in watchdog-08/surface.png.
        float x = (at.getInt(0) - monitor.getInt("x") + 85) * 2;
        float y = (at.getInt(1) - monitor.getInt("y") + size.getInt(1) - 20) * 2;
        require(x > 0 && x < 1920 && y > 0 && y < 1200, "bounded original recovery button");
        android.view.MotionEvent.PointerProperties property = new android.view.MotionEvent.PointerProperties();
        property.id = 0; property.toolType = android.view.MotionEvent.TOOL_TYPE_MOUSE;
        android.view.MotionEvent.PointerCoords coords = new android.view.MotionEvent.PointerCoords(); coords.x = x; coords.y = y;
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP}) {
            android.view.MotionEvent event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1,
                new android.view.MotionEvent.PointerProperties[]{property}, new android.view.MotionEvent.PointerCoords[]{coords},
                0, action == android.view.MotionEvent.ACTION_DOWN ? android.view.MotionEvent.BUTTON_PRIMARY : 0,
                1, 1, 0, 0, android.view.InputDevice.SOURCE_MOUSE, 0);
            try { sendPointerSync(event); } finally { event.recycle(); }
            SystemClock.sleep(80);
        }
        events.put(new JSONObject().put("original_dialog_click", "Load config").put("x", x).put("y", y)
            .put("input_source", "synthetic Android mouse").put("elapsed_ms", SystemClock.elapsedRealtime())); save();
    }
    private void startRecoveryObserver(JSONObject compositor, String token) throws Exception {
        phase("start-same-tree-read-only-observer");
        Path script = ipc.resolve(id + "-observer.py");
        try (java.io.InputStream source = getContext().getAssets().open("recovery_observer.py")) {
            Files.copy(source, script);
        }
        // Replace this fixture's shell so the oracle adds no persistent child.
        text("exec /usr/bin/python -B /run/loopy/" + script.getFileName() + " " + id + " " + compositor.getInt("pid") + "\n");
        Path ready = ipc.resolve(id + "-observer-started.json");
        await(() -> Files.isRegularFile(ready), 15000);
        JSONObject started = new JSONObject(Files.readString(ready));
        require(started.getString("token").equals(token) && started.getInt("old_pid") == compositor.getInt("pid"),
            "observer queried the actual owned compositor inside its PRoot tree");
        report.put("same_tree_observer", started); save();
    }
    private void originalDialog(JSONObject compositor) throws Exception {
        Path result = ipc.resolve(id + "-observer-result.json");
        await(() -> Files.isRegularFile(result), 95000);
        JSONObject observed = new JSONObject(Files.readString(result));
        report.put("same_tree_recovery_observation", observed); save();
        require(observed.getString("status").equals("passed") && observed.getInt("pid") == compositor.getInt("pid"),
            "same-tree observer confirms original dialog on the replacement compositor");
            JSONArray windows = observed.getJSONArray("clients"); boolean mapped = false;
            for (int i = 0; i < windows.length(); i++) {
                JSONObject window = windows.getJSONObject(i);
                if (window.optString("class").equals("hyprland-dialog") && window.optBoolean("mapped")) {
                    process(window.getInt("pid"), "hyprland-dialog");
                    String maps = Files.readString(Path.of("/proc", Integer.toString(window.getInt("pid")), "maps"));
                    require(maps.contains("Hyprtoolkit-2599af0dac9d026d327aacbc594c5ae692cab324ff7092e86480b8772aa43eb9"),
                        "original dialog loaded the byte-verified SHM toolkit");
                    report.put("dialog_loaded_verified_toolkit", true); mapped = true;
                }
            }
            report.put("recovery_clients", windows).put("original_recovery_dialog_mapped", mapped);
    }
    private JSONObject process(int pid, String expected) throws Exception {
        Path path = Path.of("/proc", Integer.toString(pid));
        String comm = Files.readString(path.resolve("comm")).trim();
        require(comm.equals(expected) || (expected.equals("python") && comm.matches("python3\\.[0-9]+")), "expected live Linux process " + expected);
        for (String line : Files.readString(path.resolve("status")).split("\n")) {
            if (line.startsWith("Uid:")) for (String uid : line.substring(4).trim().split("\\s+"))
                require(Integer.parseInt(uid) == android.os.Process.myUid(), "ordinary product UID");
        }
        String stat = Files.readString(path.resolve("stat"));
        String[] fields = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
        require(!fields[0].equals("Z") && !fields[0].equals("X"), "live Linux process");
        return new JSONObject().put("pid", pid).put("comm", comm).put("uid", android.os.Process.myUid()).put("start_ticks", fields[19]).put("parent", Integer.parseInt(fields[1]));
    }
    private JSONObject currentCompositor(String token) throws Exception {
        try (java.util.stream.Stream<Path> entries = Files.list(Path.of("/proc"))) {
            for (Path path : (Iterable<Path>) entries::iterator) {
                if (!path.getFileName().toString().matches("[0-9]+")) continue;
                try {
                    if (!Files.readString(path.resolve("comm")).trim().equals("Hyprland")) continue;
                    JSONObject candidate = process(Integer.parseInt(path.getFileName().toString()), "Hyprland");
                    String environment = new String(Files.readAllBytes(path.resolve("environ")), StandardCharsets.UTF_8);
                    for (String value : environment.split("\u0000")) if (value.equals("LOOPY_SESSION=" + token)) return candidate;
                } catch (java.io.IOException inaccessible) { }
            }
        }
        throw new AssertionError("current session ordinary-UID Hyprland process");
    }
    private void await(BooleanSupplier condition, long timeout) throws Exception {
        long end = SystemClock.elapsedRealtime() + timeout;
        do { dismissStartup(); if (condition.getAsBoolean()) return; SystemClock.sleep(100); }
        while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("timed out in " + report.optString("phase") + ": " + activity.terminalStatus());
    }
    private void click(String label, long timeout) throws Exception {
        long end = SystemClock.elapsedRealtime() + timeout;
        do {
            dismissStartup();
            if (clickNow(label, "dev.loopy.desktop")) {
                events.put(new JSONObject().put("native_ui_click", label).put("elapsed_ms", SystemClock.elapsedRealtime()));
                save(); SystemClock.sleep(200); return;
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError("visible product control missing: " + label);
    }
    private boolean clickNow(String label, String owner) {
        getUiAutomation().clearCache(); AccessibilityNodeInfo root = getUiAutomation().getRootInActiveWindow();
        if (root == null) return false;
        try {
            if (!owner.equals(String.valueOf(root.getPackageName()))) return false;
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(label);
            try {
                for (AccessibilityNodeInfo text : nodes) {
                    if (!label.equals(String.valueOf(text.getText())) || !text.isVisibleToUser()) continue;
                    AccessibilityNodeInfo current = AccessibilityNodeInfo.obtain(text);
                    while (current != null) {
                        boolean clicked = current.isVisibleToUser() && current.isEnabled() && current.isClickable()
                            && current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                        AccessibilityNodeInfo parent = clicked ? null : current.getParent(); current.recycle();
                        if (clicked) return true;
                        current = parent;
                    }
                }
            } finally { for (AccessibilityNodeInfo node : nodes) node.recycle(); }
        } finally { root.recycle(); }
        return false;
    }
    private void dismissStartup() {
        clickNow("완료", "dev.loopy.desktop"); clickNow("Got it", "com.android.systemui");
    }
    private void text(String value) {
        KeyEvent[] keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(value.toCharArray());
        require(keys != null, "ASCII keyboard mapping available");
        for (KeyEvent key : keys) { sendKeySync(key); SystemClock.sleep(12); }
    }
    private void phase(String value) throws Exception { report.put("phase", value); save(); }
    private void save() throws Exception {
        if (files != null) Files.writeString(files.resolve(id + "-report.json"), report.toString(2));
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
