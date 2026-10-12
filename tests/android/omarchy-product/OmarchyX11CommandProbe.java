package dev.loopy.desktop;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.json.JSONObject;

/** Actual installed runtime, fixed public diagnostic script, no product mutation. */
public final class OmarchyX11CommandProbe extends Instrumentation {
    private String id, mode;
    private MainActivity activity;
    private final JSONObject report = new JSONObject();
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments); id = arguments.getString("probe_id"); mode = arguments.getString("mode", "commands");
        if (id == null || !id.matches("x11-[0-9]{2}")) throw new IllegalArgumentException("fresh owned probe");
        if (!mode.equals("commands") && !mode.equals("session")) throw new IllegalArgumentException("mode");
        start();
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        Path files = getTargetContext().getFilesDir().toPath();
        try {
            Path folder = files.resolve("wayland").resolve(id); Files.createDirectory(folder);
            try (java.io.InputStream input = getContext().getAssets().open("x11_diagnose.py")) {
                Files.copy(input, folder.resolve("diagnose.py"));
            }
            try (java.io.InputStream input = getContext().getAssets().open("tagged-sigsys-current")) {
                Path binary = folder.resolve("tagged-sigsys-current"); Files.copy(input, binary);
                if (!binary.toFile().setExecutable(true, true)) throw new AssertionError("owned regression executable");
            }
            if (mode.equals("session")) {
                session(folder);
            } else {
            OmarchyRuntimeCatalog catalog = OmarchyRuntimeCatalog.read(getTargetContext().getAssets().open("omarchy-runtime.properties"));
            try (RuntimeSession runtime = RuntimeSession.omarchy(getTargetContext(), catalog)) {
                RuntimeResult value = runtime.run(List.of("/usr/bin/python", "-B", "/run/loopy/" + id + "/diagnose.py",
                    "/run/loopy/" + id), 60000);
                report.put("uid", android.os.Process.myUid()).put("exit", value.exitCode).put("timed_out", value.timedOut)
                    .put("stdout", value.stdout).put("stderr", value.stderr).put("physical_device", false);
                if (Files.exists(folder.resolve("result.json"))) report.put("guest", new JSONObject(Files.readString(folder.resolve("result.json"))));
                if (value.exitCode != 0 || value.timedOut) throw new AssertionError("real X11 command probe failed");
            }
            }
            report.put("status", "passed");
        } catch (Throwable failure) {
            try { report.put("status", "failed").put("error", failure.toString()); } catch (Exception ignored) { }
        } finally {
            if (activity != null) {
                try {
                    report.put("final_status", activity.terminalStatus());
                    runOnMainSync(activity::stopTerminal);
                    long end = android.os.SystemClock.elapsedRealtime() + 15000;
                    while (!NativeBridge.diagnostics().equals("stopped") && android.os.SystemClock.elapsedRealtime() < end) android.os.SystemClock.sleep(100);
                    report.put("owned_guest_stopped", NativeBridge.diagnostics().equals("stopped"));
                    runOnMainSync(activity::finish);
                } catch (Exception failure) { result.putString("cleanup_error", failure.toString()); }
            }
            try { Files.writeString(files.resolve(id + "-report.json"), report.toString(2)); result.putString("report", report.toString()); }
            catch (Exception failure) { result.putString("write_error", failure.toString()); }
        }
        finish(report.optString("status").equals("passed") ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }

    private void session(Path folder) throws Exception {
        activity = (MainActivity) startActivitySync(new android.content.Intent(getTargetContext(), MainActivity.class)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        click("메뉴"); click("Linux 데스크톱 선택"); click("Omarchy · Hyprland"); click("열기");
        Path ipc = folder.getParent();
        await(() -> activity.omarchyDesktop() && activity.activeFullSurface()
            && Files.isRegularFile(ipc.resolve("ready-" + activity.desktopSessionToken())), 120000);
        String token = activity.desktopSessionToken();
        report.put("token", token).put("synthetic_android_input", true).put("physical_device", false)
            .put("finite_process_limit", 128);
        click("메뉴"); click("앱"); click("터미널");
        await(() -> {
            try (java.util.stream.Stream<Path> entries = Files.list(ipc)) {
                return entries.anyMatch(p -> {
                    try {
                        if (!p.getFileName().toString().startsWith("shell-ready-" + token + "-")) return false;
                        String pid = Files.readString(p).trim();
                        return pid.matches("[1-9][0-9]{0,8}") && Files.readString(Path.of("/proc", pid, "comm")).trim().equals("foot");
                    } catch (Exception absent) { return false; }
                });
            } catch (Exception absent) { return false; }
        }, 45000);
        text("exec /usr/bin/python -B /run/loopy/" + id + "/diagnose.py /run/loopy/" + id + " session\n");
        await(() -> Files.isRegularFile(folder.resolve("result.json")), 60000);
        JSONObject guest = new JSONObject(Files.readString(folder.resolve("result.json")));
        report.put("guest", guest);
        if (!guest.getString("status").equals("passed")) throw new AssertionError("actual same-tree Xwayland failed");
    }
    private void await(java.util.function.BooleanSupplier ready, long timeout) throws Exception {
        long end = android.os.SystemClock.elapsedRealtime() + timeout;
        do { dismissStartup(); if (ready.getAsBoolean()) return; android.os.SystemClock.sleep(100); }
        while (android.os.SystemClock.elapsedRealtime() < end);
        throw new AssertionError("owned X11 probe timeout: " + activity.terminalStatus());
    }
    private void click(String label) throws Exception {
        await(() -> clickNow(label, "dev.loopy.desktop"), 30000);
        android.os.SystemClock.sleep(200);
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
        if (keys == null) throw new AssertionError("ASCII keyboard mapping available");
        for (KeyEvent key : keys) { sendKeySync(key); SystemClock.sleep(12); }
    }
}
