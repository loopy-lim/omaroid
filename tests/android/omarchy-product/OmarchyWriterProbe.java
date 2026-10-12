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
public final class OmarchyWriterProbe extends Instrumentation {
    private String id, mode;
    private MainActivity activity;
    private boolean hadMacSetting, previousMacSetting, inputPreferenceChanged;
    private Path publicFolder;
    private int hostAction;
    private final JSONObject report = new JSONObject();
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments); id = arguments.getString("probe_id"); mode = arguments.getString("mode", "session");
        if (id == null || !id.matches("writer-[0-9]{2}")) throw new IllegalArgumentException("fresh owned probe");
        if (!mode.equals("commands") && !mode.equals("session") && !mode.equals("menu") && !mode.equals("menu-cold") && !mode.startsWith("menu-render")) throw new IllegalArgumentException("mode");
        start();
    }
    @Override public void onStart() {
        Bundle result = new Bundle();
        Path files = getTargetContext().getFilesDir().toPath();
        try {
            android.content.SharedPreferences preferences = getTargetContext().getSharedPreferences("input-settings", android.content.Context.MODE_PRIVATE);
            hadMacSetting = preferences.contains("mac-layout"); previousMacSetting = preferences.getBoolean("mac-layout", false);
            report.put("mac_layout_before", previousMacSetting).put("mac_layout_was_present", hadMacSetting);
            inputPreferenceChanged = true;
            if (!preferences.edit().putBoolean("mac-layout", true).commit()) throw new AssertionError("owned input preference setup");
            report.put("mac_layout_during", true);
            Path folder = files.resolve("wayland").resolve(id); Files.createDirectory(folder);
            publicFolder = folder;
            try (java.io.InputStream input = getContext().getAssets().open("writer_diagnose.py")) {
                Files.copy(input, folder.resolve("diagnose.py"));
            }
            session(folder);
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
            if (inputPreferenceChanged) {
            android.content.SharedPreferences preferences = getTargetContext().getSharedPreferences("input-settings", android.content.Context.MODE_PRIVATE);
            android.content.SharedPreferences.Editor restore = preferences.edit();
            if (hadMacSetting) restore.putBoolean("mac-layout", previousMacSetting); else restore.remove("mac-layout");
            boolean saved = restore.commit();
            try { report.put("mac_layout_restored", saved && preferences.contains("mac-layout") == hadMacSetting && preferences.getBoolean("mac-layout", false) == previousMacSetting); }
            catch (Exception ignored) { }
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
        text("exec /usr/bin/python -B /run/loopy/" + id + "/diagnose.py /run/loopy/" + id + " " + mode + "\n");
        if (mode.startsWith("menu")) {
            await(() -> Files.isRegularFile(folder.resolve("menu-ready.json")), 65000);
            chord(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_SPACE);
            report.put("launcher_shortcuts_sent", 1).put("shortcut_elapsed_ms", SystemClock.elapsedRealtime()); save();
            await(() -> Files.isRegularFile(folder.resolve("menu-visible.json")), 65000);
            SurfacePixels.saveFailureImage(activity.terminalSurface(), folder.resolve("menu-before-typing.png").toFile());
            text("LibreOffice Writer"); SystemClock.sleep(1500);
            SurfacePixels.saveFailureImage(activity.terminalSurface(), folder.resolve("menu.png").toFile());
            if (mode.startsWith("menu-render")) {
                report.put("phase", "await-render-diagnostics").put("diagnostic_only", true); save();
                await(() -> Files.isRegularFile(folder.resolve("render-done.json"))
                    || Files.isRegularFile(folder.resolve("result.json")), 180000);
                if (!Files.isRegularFile(folder.resolve("render-done.json"))) {
                    report.put("guest", new JSONObject(Files.readString(folder.resolve("result.json"))));
                    throw new AssertionError("Original render diagnostic failed; see guest report");
                }
                report.put("guest", new JSONObject(Files.readString(folder.resolve("render-done.json"))));
                return;
            }
            report.put("phase", "await-menu-target"); save();
            await(() -> Files.isRegularFile(folder.resolve("menu-target.json")), 90000);
            JSONObject target = new JSONObject(Files.readString(folder.resolve("menu-target.json")));
            if (!target.getString("action").equals("enter")) throw new AssertionError("Grounded original Writer row required");
            report.put("menu_target", target); chord(KeyEvent.KEYCODE_ENTER);
        }
        report.put("phase", "await-original-writer"); save();
        await(() -> Files.isRegularFile(folder.resolve("mapped.json")) || Files.isRegularFile(folder.resolve("result.json")), 195000);
        if (!Files.isRegularFile(folder.resolve("mapped.json"))) {
            report.put("guest", new JSONObject(Files.readString(folder.resolve("result.json"))));
            throw new AssertionError("Original Writer did not map");
        }
        report.put("mapping", new JSONObject(Files.readString(folder.resolve("mapped.json"))));
        // Window mapping can precede the genuine first-run dialog. The host grounds the
        // click/dismissal in these public pixels instead of treating a white pixel as readiness.
        SystemClock.sleep(1000);
        SurfacePixels.saveFailureImage(activity.terminalSurface(), folder.resolve("mapped.png").toFile());
        if (mode.startsWith("menu")) {
            JSONObject guest = new JSONObject(Files.readString(folder.resolve("result.json")));
            report.put("guest", guest);
            if (!guest.getString("status").equals("passed")) throw new AssertionError("actual original menu launch failed");
            closeWriter(guest);
            return;
        }
        report.put("phase", "await-input-target"); save();
        await(() -> Files.isRegularFile(folder.resolve("input-target.json")) || Files.isRegularFile(folder.resolve("result.json")), 90000);
        if (Files.isRegularFile(folder.resolve("result.json"))) {
            report.put("guest", new JSONObject(Files.readString(folder.resolve("result.json"))));
            throw new AssertionError("Original Writer ended before receiving input");
        }
        JSONObject target = new JSONObject(Files.readString(folder.resolve("input-target.json")));
        if (target.optBoolean("escape_before_input")) { chord(KeyEvent.KEYCODE_ESCAPE); SystemClock.sleep(1000); }
        org.json.JSONArray dismiss = target.optJSONArray("dismiss");
        if (dismiss != null) for (int i = 0; i < dismiss.length(); i++) {
            JSONObject point = dismiss.getJSONObject(i);
            mouse(point.getInt("x"), point.getInt("y")); SystemClock.sleep(600);
        }
        mouse(target.getInt("x"), target.getInt("y"));
        chord(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_A);
        SystemClock.sleep(500);
        text("OMARCHY_WRITER_ANDROID_INPUT_OK");
        chord(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_S);
        report.put("phase", "await-saved-document").put("input_target", target); save();
        await(() -> Files.isRegularFile(folder.resolve("result.json")), 125000);
        JSONObject guest = new JSONObject(Files.readString(folder.resolve("result.json")));
        report.put("guest", guest);
        if (!guest.getString("status").equals("passed")) throw new AssertionError("actual original Writer editing failed");
        closeWriter(guest);
    }
    private void closeWriter(JSONObject guest) throws Exception {
        report.put("phase", "await-normal-close"); save();
        // The desktop's Cmd+Q fallback closes one window. LibreOffice's own Ctrl+Q
        // exits all its documents through the application's normal save handling.
        chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Q);
        String pid = guest.getJSONObject("writer").getString("pid");
        await(() -> !Files.exists(Path.of("/proc", pid)), 120000);
        report.put("writer_closed_normally", true);
    }

    /** Bounded actions grounded by the host in public first-run/recovery dialog pixels. */
    private void hostAction() throws Exception {
        if (publicFolder == null || hostAction >= 16) return;
        Path next = publicFolder.resolve("host-action-" + (hostAction + 1) + ".json");
        if (!Files.isRegularFile(next)) return;
        JSONObject action = new JSONObject(Files.readString(next));
        hostAction++;
        if (action.has("click")) {
            JSONObject point = action.getJSONObject("click"); mouse(point.getInt("x"), point.getInt("y"));
        } else if (action.optString("key").equals("escape")) chord(KeyEvent.KEYCODE_ESCAPE);
        else if (action.optString("key").equals("enter")) chord(KeyEvent.KEYCODE_ENTER);
        else if (action.optString("key").equals("quit")) chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Q);
        else throw new AssertionError("Unsupported public dialog action");
        report.append("host_actions", action); save();
    }
    private void save() throws Exception {
        Files.writeString(getTargetContext().getFilesDir().toPath().resolve(id + "-progress.json"), report.toString(2));
    }
    private void chord(int... keys) {
        for (int key : keys) sendKeySync(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        for (int i = keys.length - 1; i >= 0; i--) sendKeySync(new KeyEvent(KeyEvent.ACTION_UP, keys[i]));
        SystemClock.sleep(300);
    }
    private void mouse(int x, int y) {
        if (x <= 0 || x >= 1920 || y <= 0 || y >= 1200) throw new AssertionError("owned screen click bounds");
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
    }
    private void await(java.util.function.BooleanSupplier ready, long timeout) throws Exception {
        long end = android.os.SystemClock.elapsedRealtime() + timeout;
        do { dismissStartup(); hostAction(); if (ready.getAsBoolean()) return; android.os.SystemClock.sleep(100); }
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
