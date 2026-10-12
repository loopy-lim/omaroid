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

/** Native product menu, original Omarchy, real Foot input; no policy or focus overrides. */
public final class OmarchyProductEntryProbe extends Instrumentation {
    private MainActivity activity;
    private Path files, ipc;
    private String id;
    private final JSONObject report = new JSONObject();
    private final JSONArray events = new JSONArray();

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments); id = arguments.getString("probe_id");
        if (id == null || !id.matches("product-entry-[0-9]{2}")) throw new IllegalArgumentException("owned probe id");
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
                .put("hardware_gpu", false).put("process_policy_changed", false);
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
            final Path[] shellReady = {null};
            await(() -> {
                try (java.util.stream.Stream<Path> entries = Files.list(ipc)) {
                    shellReady[0] = entries.filter(path -> path.getFileName().toString().startsWith("shell-ready-" + token + "-"))
                        .findFirst().orElse(null);
                    return shellReady[0] != null;
                } catch (Exception failure) { return false; }
            }, 45000);
            JSONObject foot = process(Integer.parseInt(Files.readString(shellReady[0]).trim()), "foot");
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
            SurfacePixels.saveFailureImage(activity.terminalSurface(), files.resolve(id + "-surface.png").toFile());
            phase("default-policy-session-observation");
            JSONArray samples = new JSONArray(); long observing = SystemClock.elapsedRealtime();
            while (SystemClock.elapsedRealtime() - observing < 45000) {
                require(activity.omarchyDesktop() && activity.activeFullSurface(), "same Omarchy stays active");
                for (JSONObject owned : List.of(foot, worker, compositor)) {
                    JSONObject actual = process(owned.getInt("pid"), owned.getString("comm"));
                    require(actual.getString("start_ticks").equals(owned.getString("start_ticks")), "same Linux process stays live");
                }
                samples.put(new JSONObject().put("elapsed_ms", SystemClock.elapsedRealtime() - observing)
                    .put("frames", NativeBridge.frameCount()).put("foot_pid", foot.getInt("pid")));
                report.put("observation", samples); save(); SystemClock.sleep(3000);
            }
            phase("return-to-sway-through-native-menu");
            click("메뉴", 10000); click("Linux 데스크톱 선택", 10000);
            click("기본 데스크톱 · Sway", 10000); click("열기", 10000);
            await(() -> !activity.omarchyDesktop() && activity.activeFullSurface()
                && !activity.desktopSessionToken().equals(token)
                && Files.isRegularFile(ipc.resolve("ready-" + activity.desktopSessionToken())), 60000);
            report.put("sway_token", activity.desktopSessionToken());
            require(Files.readString(files.resolve("linux-home/keep-user-profile")).equals(publicHome), "original public HOME preserved");
            require(Files.readString(keeper).equals(omarchyHome), "Omarchy HOME preserved on switch");
            report.put("both_homes_preserved", true).put("status", "passed");
        } catch (Throwable failure) {
            try { report.put("status", "failed").put("error", failure.toString()); } catch (Exception ignored) { }
        } finally {
            try {
                if (activity != null) {
                    report.put("final_status_text", activity.terminalStatus()).put("final_native_diagnostics", NativeBridge.diagnostics());
                    report.put("final_session_token", activity.desktopSessionToken()).put("final_omarchy_profile", activity.omarchyDesktop())
                        .put("final_surface_active", activity.activeFullSurface());
                    if (report.optString("status").equals("failed") && activity.terminalSurface().hostRunning()) {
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
        return new JSONObject().put("pid", pid).put("comm", comm).put("uid", android.os.Process.myUid()).put("start_ticks", fields[19]);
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
