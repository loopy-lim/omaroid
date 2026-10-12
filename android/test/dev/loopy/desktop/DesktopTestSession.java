package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared real desktop harness for application and pointer workflows. */
final class DesktopTestSession implements AutoCloseable {
    final Instrumentation runner;
    final JSONObject evidence;
    final MainActivity activity;
    final String token;
    private final DesktopCommands commands;
    DesktopTestSession(Instrumentation runner, JSONObject evidence) throws Exception {
        this(runner, evidence, new Intent(runner.getTargetContext(), MainActivity.class));
    }
    DesktopTestSession(Instrumentation runner, JSONObject evidence, Intent entry) throws Exception {
        this.runner = runner; this.evidence = evidence;
        commands = new DesktopCommands(runner.getTargetContext(), message -> { throw new AssertionError(message); });
        activity = (MainActivity) runner.startActivitySync(entry.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        runner.runOnMainSync(activity::openDesktop);
        String current = "";
        try {
            long until = SystemClock.elapsedRealtime() + 60000;
            do {
                dismissStartupSetup();
                current = activity.desktopSessionToken();
                if (!current.isEmpty() && Files.isRegularFile(runner.getTargetContext().getFilesDir().toPath()
                        .resolve("wayland/ready-" + current)) && activity.activeFullSurface()) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            require(!current.isEmpty() && activity.activeFullSurface(), "desktop did not become ready: "
                + activity.terminalStatus() + "; windowFocus=" + activity.hasWindowFocus()
                + "; " + NativeBridge.diagnostics());
            token = current;
            commands.session(token);
            SurfacePixels.awaitDesktopInk(activity.terminalSurface());
            key(KeyEvent.KEYCODE_ESCAPE);
        } catch (Throwable failure) { close(); throw failure; }
    }
    private void dismissStartupSetup() throws Exception {
        if (activity.hasWindowFocus()) return;
        AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
        if (root == null) return;
        try {
            if (!runner.getTargetContext().getPackageName().equals(String.valueOf(root.getPackageName()))) return;
            List<AccessibilityNodeInfo> titles = root.findAccessibilityNodeInfosByText("실사용 준비 · 권한/진단");
            boolean setup = !titles.isEmpty();
            for (AccessibilityNodeInfo node : titles) node.recycle();
            if (!setup) return;
            List<AccessibilityNodeInfo> buttons = root.findAccessibilityNodeInfosByText("완료");
            try {
                for (AccessibilityNodeInfo node : buttons) {
                    if ("완료".equals(String.valueOf(node.getText())) && node.isClickable()
                            && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        evidence.put("startup_setup_closed_without_permission_grant", true);
                        return;
                    }
                }
            } finally { for (AccessibilityNodeInfo node : buttons) node.recycle(); }
        } finally { root.recycle(); }
    }
    void launch(String app) {
        commands.launch(app);
    }
    RuntimeResult guest(String... args) throws Exception {
        try (RuntimeSession runtime = new RuntimeSession(runner.getTargetContext())) {
            return runtime.run(Arrays.asList(args), 20000);
        }
    }
    String query(String type) throws Exception { return SwayProbe.query(runner.getTargetContext(), token, type, evidence); }
    long pixels(JSONObject window) throws Exception {
        JSONObject rect = window.getJSONObject("rect");
        return SurfacePixels.regionHash(activity.terminalSurface(), rect.getInt("x"), rect.getInt("y"),
            rect.getInt("width"), rect.getInt("height"));
    }
    JSONObject process(JSONObject window) throws Exception {
        int pid = window.getInt("pid");
        String status = TextFiles.readString(java.nio.file.Paths.get("/proc", Integer.toString(pid), "status"));
        String uidLine = Arrays.stream(status.split("\n")).filter(line -> line.startsWith("Uid:")).findFirst().orElse("");
        require(!uidLine.isEmpty(), "Linux GUI process UID is unavailable");
        String[] ids = uidLine.substring(4).trim().split("\\s+");
        for (String id : ids) require(Integer.parseInt(id) == android.os.Process.myUid(), "GUI escaped ordinary Android app UID");
        return new JSONObject().put("pid", pid).put("android_uid", android.os.Process.myUid()).put("uid_line", uidLine);
    }
    void sway(String command) throws Exception {
        RuntimeResult result = guest("/usr/bin/env", "SWAYSOCK=/run/loopy/sway-" + token + ".sock", "/usr/bin/swaymsg", "-r", command);
        require(result.exitCode == 0 && result.stdout.contains("\"success\": true"), "Sway command failed: " + result.stderr);
    }
    List<JSONObject> windows() throws Exception { return windows(new JSONObject(query("get_tree"))); }
    private List<JSONObject> windows(JSONObject node) throws Exception {
        List<JSONObject> result = new ArrayList<>();
        if (!node.optString("app_id").isEmpty()) result.add(node);
        for (String kind : new String[]{"nodes", "floating_nodes"}) {
            JSONArray children = node.optJSONArray(kind);
            if (children != null) for (int i = 0; i < children.length(); i++) result.addAll(windows(children.getJSONObject(i)));
        }
        return result;
    }
    JSONObject waitWindow(String app, String title, long timeout) throws Exception {
        long until = SystemClock.elapsedRealtime() + timeout;
        do {
            for (JSONObject window : windows()) {
                String actual = window.optString("app_id");
                boolean matches = actual.equalsIgnoreCase(app) || (app.equals("firefox") && actual.equalsIgnoreCase("firefox-esr"));
                if (matches && window.optBoolean("visible")
                        && (title == null || window.optString("name").contains(title))) return window;
            }
            SystemClock.sleep(150);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Linux GUI window absent: " + app + " / " + title + "; " + windows());
    }
    void key(int code) {
        runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_UP, code));
    }
    void chord(int modifier, int key, int meta) {
        long now = SystemClock.uptimeMillis();
        for (int[] pair : new int[][]{{0, modifier}, {0, key}, {1, key}, {1, modifier}}) {
            runner.sendKeySync(new KeyEvent(now, SystemClock.uptimeMillis(), pair[0], pair[1], 0,
                pair[0] == 1 && pair[1] == modifier ? 0 : meta));
        }
    }
    void text(String value) {
        KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(value.toCharArray());
        require(events != null, "ASCII keyboard mapping failed");
        for (KeyEvent event : events) { runner.sendKeySync(event); SystemClock.sleep(12); }
    }
    @Override public void close() {
        commands.close();
        runner.runOnMainSync(activity::stopTerminal);
        long until = SystemClock.elapsedRealtime() + 15000;
        while (!"stopped".equals(NativeBridge.diagnostics()) && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100);
        runner.runOnMainSync(activity::finish); runner.waitForIdleSync();
    }
    static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
