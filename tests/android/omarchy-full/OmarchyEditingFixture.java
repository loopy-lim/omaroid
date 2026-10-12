package dev.loopy.desktop;

import android.content.Context;
import android.view.InputDevice;
import android.view.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Actual Qt editable fields, nested Wayland clipboard and Unicode delivery. */
final class OmarchyEditingFixture {
    private static final String SEED = "한글 Loopy 🙂";
    static JSONObject verify(Context context, Path ipc, Path directory, String guestCase, String token,
            OmarchyControlFixture control, List<String> environment, android.view.Surface surface,
            boolean diagnosePanelEscape, JSONObject report) throws Exception {
        JSONObject owner = OmarchySemanticFixture.owner(context, ipc, token, control);
        Path qml = directory.resolve("editing"); Files.createDirectory(qml);
        try (java.io.InputStream source = context.getAssets().open("editing.qml")) { Files.copy(source, qml.resolve("shell.qml")); }
        List<String> launch = new ArrayList<>(environment);
        launch.addAll(List.of("LOOPY_EDIT_WITNESS=" + guestCase + "/editing/observed.json", "/usr/bin/quickshell",
            "-n", "-p", guestCase + "/editing"));
        int pid = control.spawn(launch);
        Path observed = qml.resolve("observed.json");
        report.put("worker_owner", owner).put("qt_client_pid", pid);
        List<String> errors = Collections.synchronizedList(new ArrayList<>());
        try (DesktopCommands commands = new DesktopCommands(context, errors::add)) {
            commands.session(token, true);
            KeyboardRouter router = new KeyboardRouter(new InputSettings(InputSettings.Modifier.CTRL_ALT, false, 1, 1, true),
                new KeyboardRouter.Output() {
                    public void key(int code, boolean down) { NativeBridge.key(code, down); }
                    public void shortcut(KeyboardRouter.Shortcut action) {
                        if (!action.name().startsWith("EDIT_")) throw new AssertionError("unexpected editing shortcut " + action);
                        commands.edit(action.name().substring(5).toLowerCase(java.util.Locale.ROOT));
                    }
                });
            try {
                waitState(observed, "selected", SEED);
                JSONObject target = mappedClient(control, pid);
                report.put("mapped_qt_client", target);
                JSONObject initial = new JSONObject(control.control(true, "activewindow"));
                boolean automatic = initial.optInt("pid") == pid && "Loopy owned editing fixture".equals(initial.optString("title"));
                report.put("automatic_window_focus", automatic);
                if (!automatic) {
                    JSONArray at = target.getJSONArray("at"), size = target.getJSONArray("size");
                    JSONObject monitor = monitor(control, target.getInt("monitor"));
                    report.put("qt_monitor", monitor);
                    double scale = monitor.getDouble("scale");
                    if (!(scale > 0 && scale <= 4) || monitor.optInt("transform") != 0)
                        throw new AssertionError("owned unrotated finite-scale output required for this pointer fixture");
                    float x = (float)((at.getDouble(0) + size.getDouble(0) / 2 - monitor.getDouble("x")) * scale);
                    float y = (float)((at.getDouble(1) + Math.min(16, size.getDouble(1) / 3) - monitor.getDouble("y")) * scale);
                    if (!(x > 0 && x < monitor.getDouble("width") && y > 0 && y < monitor.getDouble("height")))
                        throw new AssertionError("owned Qt pointer target must be within the actual physical output");
                    report.put("explicit_pointer_focus", new JSONObject().put("x", x).put("y", y));
                    JSONObject pointer = new JSONObject(); report.put("pointer_focus_observations", pointer);
                    pointer.put("layers", new JSONObject(control.control(true, "layers")));
                    pointer.put("warp_back_policy", control.control(true, "getoption", "cursor:warp_back_after_non_mouse_input"));
                    pointer.put("before_move", new JSONObject(control.control(true, "cursorpos")));
                    NativeBridge.pointer(x, y, 0, false, 0);
                    pointer.put("after_move", new JSONObject(control.control(true, "cursorpos")));
                    pointer.put("window_after_move", new JSONObject(control.control(true, "activewindow")));
                    try {
                        NativeBridge.pointer(x, y, 272, true, 0);
                        pointer.put("after_press", new JSONObject(control.control(true, "cursorpos")));
                        pointer.put("window_after_press", new JSONObject(control.control(true, "activewindow")));
                    } finally { NativeBridge.pointer(x, y, 272, false, 0); }
                    pointer.put("after_release", new JSONObject(control.control(true, "cursorpos")));
                    Path capture = directory.resolve("editing-focus.png");
                    OmarchySurfaceWitness.captureFocus(surface, capture);
                    report.put("owned_focus_surface_capture", capture.toString());
                }
                JSONArray focus = new JSONArray(); report.put("focus_observations", focus);
                long mappedUntil = android.os.SystemClock.elapsedRealtime() + 15000;
                JSONObject window;
                do {
                    window = new JSONObject(control.control(true, "activewindow"));
                    focus.put(new JSONObject().put("title", window.optString("title"))
                        .put("pid", window.optInt("pid")).put("mapped", window.optBoolean("mapped")));
                    if ("Loopy owned editing fixture".equals(window.optString("title")) && window.optInt("pid") == pid) break;
                    Thread.sleep(100);
                } while (android.os.SystemClock.elapsedRealtime() < mappedUntil);
                if (diagnosePanelEscape && window.optInt("pid") != pid
                        && control.layer("omarchy-keyboard-panel", true)) {
                    // Preserve the failed initial click. Test the normal Escape
                    // action explicitly; never force compositor focus through IPC.
                    JSONObject recovery = new JSONObject().put("initial_click_focused_qt", false)
                        .put("window_before_escape", window);
                    report.put("diagnostic_panel_escape", recovery);
                    try { NativeBridge.key(1, true); } finally { NativeBridge.key(1, false); }
                    long until = android.os.SystemClock.elapsedRealtime() + 5000;
                    while (control.layer("omarchy-keyboard-panel", true)
                            && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(40);
                    recovery.put("keyboard_panel_closed", !control.layer("omarchy-keyboard-panel", true));
                    JSONObject point = report.getJSONObject("explicit_pointer_focus");
                    float x = (float)point.getDouble("x"), y = (float)point.getDouble("y");
                    NativeBridge.pointer(x, y, 0, false, 0);
                    try { NativeBridge.pointer(x, y, 272, true, 0); }
                    finally { NativeBridge.pointer(x, y, 272, false, 0); }
                    until = android.os.SystemClock.elapsedRealtime() + 5000;
                    do {
                        window = new JSONObject(control.control(true, "activewindow"));
                        if (window.optInt("pid") == pid) break;
                        Thread.sleep(40);
                    } while (android.os.SystemClock.elapsedRealtime() < until);
                    recovery.put("window_after_escape_and_click", window)
                        .put("qt_focused_after_escape", window.optInt("pid") == pid);
                }
                if (diagnosePanelEscape && window.optInt("pid") != pid
                        && control.layer("omarchy-notifications", true)) {
                    // Compare after a normal original notification dismissal;
                    // retain both preceding failed clicks and never force focus.
                    JSONObject recovery = OmarchyShellFixture.dismissNotifications(control, environment);
                    report.put("diagnostic_notifications_dismiss", recovery);
                    recovery.put("window_before_dismiss_and_click", window);
                    JSONObject point = report.getJSONObject("explicit_pointer_focus");
                    float x = (float)point.getDouble("x"), y = (float)point.getDouble("y");
                    NativeBridge.pointer(x, y, 0, false, 0);
                    try { NativeBridge.pointer(x, y, 272, true, 0); }
                    finally { NativeBridge.pointer(x, y, 272, false, 0); }
                    long until = android.os.SystemClock.elapsedRealtime() + 5000;
                    do {
                        window = new JSONObject(control.control(true, "activewindow"));
                        if (window.optInt("pid") == pid) break;
                        Thread.sleep(40);
                    } while (android.os.SystemClock.elapsedRealtime() < until);
                    recovery.put("window_after_dismiss_and_click", window)
                        .put("qt_focused_after_dismiss", window.optInt("pid") == pid);
                }
                if (!"Loopy owned editing fixture".equals(window.optString("title")) || window.optInt("pid") != pid)
                    throw new AssertionError("only the mapped owned actual Qt client may receive these editing keys");
                report.put("actual_window", window);
                chord(router, KeyEvent.KEYCODE_C, 46, false);
                if (!commands.imeKey(KeyEvent.KEYCODE_TAB)) throw new AssertionError("semantic Qt field Tab rejected");
                waitState(observed, "receiverFocused", true);
                chord(router, KeyEvent.KEYCODE_V, 47, false);
                report.put("copy_paste", waitState(observed, "receiver", SEED));
                chord(router, KeyEvent.KEYCODE_A, 30, false);
                chord(router, KeyEvent.KEYCODE_X, 45, false);
                report.put("cut", waitState(observed, "receiver", ""));
                chord(router, KeyEvent.KEYCODE_Z, 44, false);
                report.put("undo", waitState(observed, "receiver", SEED));
                chord(router, KeyEvent.KEYCODE_Z, 44, true);
                report.put("redo", waitState(observed, "receiver", ""));
                chord(router, KeyEvent.KEYCODE_V, 47, false);
                waitState(observed, "receiver", SEED);
                if (!commands.input(" 입력", 0)) throw new AssertionError("bounded Unicode job rejected");
                report.put("unicode_text", waitState(observed, "receiver", SEED + " 입력"));
                if (!commands.input("중간🙂", 2)) throw new AssertionError("Unicode replacement job rejected");
                report.put("unicode_backspace", waitState(observed, "receiver", SEED + " 중간🙂"));
                chord(router, KeyEvent.KEYCODE_A, 30, false);
                chord(router, KeyEvent.KEYCODE_C, 46, false);
                if (!commands.imeKey(KeyEvent.KEYCODE_DEL)) throw new AssertionError("selected Qt text deletion rejected");
                report.put("delete_selected_after_unicode", waitState(observed, "receiver", ""));
                chord(router, KeyEvent.KEYCODE_V, 47, false);
                report.put("copy_paste_after_unicode", waitState(observed, "receiver", SEED + " 중간🙂"));
                chord(router, KeyEvent.KEYCODE_Q, 16, false);
                long until = android.os.SystemClock.elapsedRealtime() + 10000;
                while (!"loopy-owned-omarchy".equals(new JSONObject(control.control(true, "activewindow")).optString("class"))
                        && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(20);
                if (!"loopy-owned-omarchy".equals(new JSONObject(control.control(true, "activewindow")).optString("class")))
                    throw new AssertionError("native Qt close must return focus to the existing owned foot");
                report.put("focus_returned_to_foot", true);
                if (!errors.isEmpty() || Files.exists(ipc.resolve("error-" + token + ".log")))
                    throw new AssertionError("production editing queue failed: " + errors);
                report.put("keyboard_router", true).put("desktop_commands", true).put("physical_device", false);
                return report;
            } finally { router.release(); commands.session(null); }
        }
    }
    private static JSONObject waitState(Path path, String key, Object expected) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 15000;
        JSONObject value = new JSONObject();
        while (android.os.SystemClock.elapsedRealtime() < until) {
            if (Files.isRegularFile(path) && Files.size(path) <= 16384) {
                try { value = new JSONObject(Files.readString(path)); }
                catch (org.json.JSONException incomplete) { Thread.sleep(20); continue; }
                if (expected.equals(value.opt(key))) return value;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("owned Qt editing state " + key + " expected " + expected + ", observed " + value);
    }
    private static JSONObject mappedClient(OmarchyControlFixture control, int pid) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 15000;
        JSONArray clients = new JSONArray();
        do {
            clients = new JSONArray(control.control(true, "clients"));
            for (int i = 0; i < clients.length(); i++) {
                JSONObject window = clients.getJSONObject(i);
                if (window.optInt("pid") == pid && window.optBoolean("mapped")
                        && "Loopy owned editing fixture".equals(window.optString("title"))) return window;
            }
            Thread.sleep(100);
        } while (android.os.SystemClock.elapsedRealtime() < until);
        throw new AssertionError("owned Qt window must be mapped before pointer selection; clients=" + clients);
    }
    private static JSONObject monitor(OmarchyControlFixture control, int id) throws Exception {
        JSONArray monitors = new JSONArray(control.control(true, "monitors"));
        for (int i = 0; i < monitors.length(); i++) {
            JSONObject value = monitors.getJSONObject(i);
            if (value.getInt("id") == id) return value;
        }
        throw new AssertionError("owned Qt output metadata unavailable");
    }
    private static void key(KeyboardRouter router, int code, int scan, boolean down) {
        long now = android.os.SystemClock.uptimeMillis();
        if (!router.key(new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP,
                code, 0, 0, 0, scan, 0, InputDevice.SOURCE_KEYBOARD))) throw new AssertionError("synthetic Android editing key rejected");
    }
    private static void chord(KeyboardRouter router, int code, int scan, boolean shift) {
        key(router, KeyEvent.KEYCODE_ALT_LEFT, 56, true);
        if (shift) key(router, KeyEvent.KEYCODE_SHIFT_LEFT, 42, true);
        key(router, code, scan, true); key(router, code, scan, false);
        if (shift) key(router, KeyEvent.KEYCODE_SHIFT_LEFT, 42, false);
        key(router, KeyEvent.KEYCODE_ALT_LEFT, 56, false);
    }
    private OmarchyEditingFixture() { }
}
