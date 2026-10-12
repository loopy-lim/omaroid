package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.zip.CRC32;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Real RUN_COMMAND/app UID/X11, with synthetic cross-app Android input. */
final class NativeTermuxTests {
    private final Instrumentation runner;
    private NativeDesktopActivity activity;
    final JSONObject evidence = new JSONObject();
    NativeTermuxTests(Instrumentation runner) { this.runner = runner; }

    void nativeCommandStartsRealX11AndWindowManager() throws Exception {
        long started = SystemClock.elapsedRealtime();
        JSONObject first = command("start");
        evidence.put("native_start_to_verified_ms", SystemClock.elapsedRealtime() - started);
        require(first.getBoolean("xReady") && first.getBoolean("wmReady"), "native display/WM not ready");
        require(first.getInt("uid") != android.os.Process.myUid(), "native runtime ran in Loopy UID");
        JSONObject duplicate = command("start");
        require(first.getJSONObject("evidence").getString("token").equals(
            duplicate.getJSONObject("evidence").getString("token")), "duplicate start replaced native session");
        evidence.put("start", first); evidence.put("duplicate_start_same_token", true);
        display();
        JSONObject gui = moreWindows(0);
        evidence.put("initial_terminal_ready", gui);
        JSONObject profile = command("input");
        require("applied".equals(profile.getString("status")), "keyboard-first profile was not applied");
        evidence.put("input_profile_before_gui", profile);
        command("doctor");
        display();
        Bitmap pixels = screenshot();
        try {
            long hash = hash(pixels); require(hash != 0, "native screenshot is empty");
            File path = new File(runner.getTargetContext().getFilesDir(), "native-termux-screen.png");
            try (FileOutputStream out = new FileOutputStream(path)) { pixels.compress(Bitmap.CompressFormat.PNG, 100, out); }
            evidence.put("native_screen_crc32", hash);
            evidence.put("native_screen_size", pixels.getWidth() + "x" + pixels.getHeight());
            evidence.put("native_screen_file", path.getName());
        } finally { pixels.recycle(); }
        require(NativeTermuxBridge.nativeInputOwner(runner.getTargetContext()), "X11 handoff did not claim native input");
    }
    void nativeKeyboardCreatesWindowAndWritesFile() throws Exception {
        ensureStarted();
        JSONObject before = command("doctor").getJSONObject("evidence");
        display(); chord(KeyEvent.KEYCODE_ENTER);
        JSONObject after = moreWindows(before.getInt("windowCount"));
        require(after.getInt("windowCount") > before.getInt("windowCount"), "native shortcut did not create terminal");
        evidence.put("keyboard_ready_before_type", after);
        display();
        String name = "keyboard-witness-" + System.nanoTime();
        text("printf native-kbd-ok > \"$HOME/.local/share/loopy-native/" + name + "\""); key(KeyEvent.KEYCODE_ENTER);
        String actual = readOwnWitness(name, "native-kbd-ok");
        if (!actual.equals("native-kbd-ok")) {
            Bitmap failed = screenshot();
            try (FileOutputStream out = new FileOutputStream(new File(runner.getTargetContext().getFilesDir(), "native-keyboard-failure.png"))) {
                failed.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally { failed.recycle(); }
            evidence.put("keyboard_failure_screen", "native-keyboard-failure.png");
        }
        require(actual.equals("native-kbd-ok"), "cross-app keyboard did not write native shell witness: " + actual);
        evidence.put("keyboard_witness", actual); evidence.put("keyboard_window_count_before", before.getInt("windowCount"));
        evidence.put("keyboard_window_count_after", after.getInt("windowCount"));
        evidence.put("keyboard_native_pid", after.optInt("activeWindowPid"));
        evidence.put("witness_reader", "read-only UiAutomation shell run-as com.termux; writer is native terminal keyboard");
        evidence.put("physical_input", false);
    }
    void nativeUnicodeClipboardReachesTerminal() throws Exception {
        ensureStarted(); command("doctor");
        String name = "unicode-witness-" + System.nanoTime();
        String text = "printf '%s' '한글😀' > \"$HOME/.local/share/loopy-native/" + name + "\"";
        runner.runOnMainSync(() -> {
            android.content.ClipboardManager clipboard = activity.getSystemService(android.content.ClipboardManager.class);
            require(clipboard != null && activity.hasWindowFocus(), "native clipboard preparation has no focus");
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("native test witness", text));
        });
        display(); SystemClock.sleep(400);
        long now = SystemClock.uptimeMillis();
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        int meta = ctrl | KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        for (int[] pair : new int[][]{{0, KeyEvent.KEYCODE_CTRL_LEFT}, {0, KeyEvent.KEYCODE_SHIFT_LEFT}, {0, KeyEvent.KEYCODE_V},
                {1, KeyEvent.KEYCODE_V}, {1, KeyEvent.KEYCODE_SHIFT_LEFT}, {1, KeyEvent.KEYCODE_CTRL_LEFT}})
            injectKey(new KeyEvent(now, SystemClock.uptimeMillis(), pair[0], pair[1], 0,
                pair[1] == KeyEvent.KEYCODE_CTRL_LEFT ? (pair[0] == 0 ? ctrl : 0)
                    : pair[1] == KeyEvent.KEYCODE_SHIFT_LEFT && pair[0] == 1 ? ctrl : meta));
        SystemClock.sleep(200); key(KeyEvent.KEYCODE_ENTER);
        String actual = readOwnWitness(name, "한글😀");
        require(actual.equals("한글😀"), "Android/X11/UTF-8 terminal paste did not preserve Unicode");
        evidence.put("native_unicode_clipboard_witness", actual);
        evidence.put("unicode_scope", "Android clipboard→X11 selection→native terminal paste; not physical IME");
    }
    void nativeMouseFocusesTiledWindowAndScrolls() throws Exception {
        ensureStarted();
        display(); chord(KeyEvent.KEYCODE_1);
        int count = command("doctor").getJSONObject("evidence").getInt("windowCount");
        display(); chord(KeyEvent.KEYCODE_ENTER);
        JSONObject before = moreWindows(count);
        display();
        // New terminal occupies the right tile; clicking the first tile must change X11 focus.
        Rect view = displayBounds();
        float clickX = view.left + view.width() * .12f, clickY = view.top + view.height() * .25f;
        mouse(MotionEvent.ACTION_HOVER_MOVE, clickX, clickY, 0);
        mouse(MotionEvent.ACTION_DOWN, clickX, clickY, 0);
        mouse(MotionEvent.ACTION_UP, clickX, clickY, 0);
        SystemClock.sleep(200);
        JSONObject clicked = command("doctor").getJSONObject("evidence");
        require(before.getLong("activeWindowId") != clicked.getLong("activeWindowId"), "mouse click did not focus another i3 tile");
        display(); text("seq 1 250"); key(KeyEvent.KEYCODE_ENTER); SystemClock.sleep(700);
        // Keep the mouse cursor below the sampled text region during the wheel check.
        view = displayBounds(); // Synthetic keys do not create a physical keyboard configuration; IME may resize X11.
        evidence.put("mouse_x11_bounds_before_scroll", view.toShortString());
        float scrollX = view.left + view.width() * .12f, scrollY = view.top + view.height() * .8f;
        mouse(MotionEvent.ACTION_HOVER_MOVE, scrollX, scrollY, 0); SystemClock.sleep(200);
        long prior = screenHash(view);
        mouse(MotionEvent.ACTION_SCROLL, scrollX, scrollY, 6);
        long after = prior; long until = SystemClock.elapsedRealtime() + 6000;
        do { SystemClock.sleep(100); after = screenHash(view); } while (after == prior && SystemClock.elapsedRealtime() < until);
        if (prior == after) {
            Bitmap failed = screenshot();
            try (FileOutputStream out = new FileOutputStream(new File(runner.getTargetContext().getFilesDir(), "native-mouse-failure.png"))) {
                failed.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally { failed.recycle(); }
            evidence.put("mouse_failure_screen", "native-mouse-failure.png");
        }
        require(prior != after, "native mouse wheel did not change displayed terminal pixels; bounds=" + view);
        JSONObject scrolled = command("doctor").getJSONObject("evidence");
        require(clicked.getLong("activeWindowId") == scrolled.getLong("activeWindowId"), "scroll changed the active native window");
        evidence.put("mouse_focus_before", before); evidence.put("mouse_focus_after", clicked);
        evidence.put("scroll_pixels_before", prior); evidence.put("scroll_pixels_after", after);
        evidence.put("mouse_x11_bounds", view.toShortString());
        evidence.put("physical_input", false);
    }
    void nativeInputPresetRestoresAndReopensThroughControls() throws Exception {
        ensureStarted(); command("doctor"); display();
        command("restore"); // Release a profile selected by the first case before testing a fresh transaction.
        JSONObject applied = command("input");
        require(applied.getString("status").equals("applied"), "native input preset did not apply");
        String prior = NativeTermuxBridge.state(activity).getString("request", "");
        runner.runOnMainSync(() -> {
            android.view.View button = button(activity.findViewById(android.R.id.content), "X11 화면 열기");
            require(button != null && activity.hasWindowFocus(), "native reopen control unavailable"); button.performClick();
        });
        long until = SystemClock.elapsedRealtime() + NativeTermuxProtocol.TIMEOUT_MS + 3000;
        while (SystemClock.elapsedRealtime() < until) {
            String current = NativeTermuxBridge.state(activity).getString("request", "");
            String status = NativeTermuxBridge.state(activity).getString("status", "");
            if (!current.equals(prior) && status.equals("ready") && !activity.hasWindowFocus()) break;
            require(!status.equals("failed"), "native control doctor failed"); SystemClock.sleep(100);
        }
        require(!prior.equals(NativeTermuxBridge.state(activity).getString("request", ""))
            && "ready".equals(NativeTermuxBridge.state(activity).getString("status", "")) && !activity.hasWindowFocus(),
            "input preset left the product reopen control stuck");
        awaitDisplay(); // Observe the product button's handoff without reopening it ourselves.
        require(NativeTermuxBridge.nativeInputOwner(activity), "product reopen did not hand off native input");
        String name = "preset-witness-" + System.nanoTime(), payload = "aAaAaAaAaAaA";
        text("printf '%s' '" + payload + "' > \"$HOME/.local/share/loopy-native/" + name + "\"");
        key(KeyEvent.KEYCODE_ENTER);
        require(payload.equals(readOwnWitness(name, payload)), "keyboard-first profile changed rapid modifier text");
        evidence.put("input_profile_keyboard_witness", payload);
        JSONObject restored = command("restore");
        require(restored.getString("status").equals("restored"), "native input preset did not restore");
        String files = shell("run-as com.termux /system/bin/ls -1 files/home/.local/share/loopy-native");
        java.util.List<String> names = java.util.Arrays.asList(files.trim().split("\\r?\\n"));
        require(names.contains("runtime.py") && names.contains("installed.json") && !names.contains("input.json"),
            "native restore snapshot removal was not verified in readable owned directory");
        evidence.put("input_applied", applied); evidence.put("input_restored", restored);
        evidence.put("input_control_reopen_fresh_doctor", true);
    }
    private static android.view.View button(android.view.View view, String text) {
        if (view instanceof android.widget.Button && ((android.widget.Button) view).getText().toString().equals(text)) return view;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) { android.view.View found = button(group.getChildAt(i), text); if (found != null) return found; }
        }
        return null;
    }
    void nativeStopReapsOwnedSession() throws Exception {
        command("start"); // Cleanup must reach stop even if no GUI terminal could be prepared.
        JSONObject stop = command("stop"); require(stop.getString("status").equals("stopped"), "native stop rejected");
        JSONObject doctor = command("doctor"); require(doctor.getString("status").equals("stopped"), "native session survived stop");
        evidence.put("stop", stop); evidence.put("doctor_after_stop", doctor);
        runner.runOnMainSync(() -> NativeTermuxBridge.nativeInputOwner(activity, false));
        runner.runOnMainSync(activity::finish);
    }
    private void ensureStarted() throws Exception {
        command("start"); // Idempotent fresh validation; earlier test failures cannot reuse an old ready result.
        moreWindows(0); // A cold standalone case must not mistake the initial terminal for its shortcut-created window.
    }
    private void foreground() {
        if (activity == null) activity = (NativeDesktopActivity) runner.startActivitySync(new Intent(runner.getTargetContext(), NativeDesktopActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        else runner.runOnMainSync(() -> activity.startActivity(new Intent(activity, NativeDesktopActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP)));
        long until = SystemClock.elapsedRealtime() + 10000;
        while (!activity.hasWindowFocus() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50);
        require(activity.hasWindowFocus(), "native control Activity did not receive focus");
    }
    private JSONObject command(String action) throws Exception {
        foreground(); final String[] error = {""};
        runner.runOnMainSync(() -> error[0] = NativeTermuxBridge.run(activity, action));
        require(error[0].isEmpty(), "native command submission failed: " + error[0]);
        long until = SystemClock.elapsedRealtime() + NativeTermuxProtocol.TIMEOUT_MS + 3000;
        while ("pending".equals(NativeTermuxBridge.state(activity).getString("status", "")) && SystemClock.elapsedRealtime() < until) {
            runner.runOnMainSync(() -> NativeTermuxBridge.expire(activity)); SystemClock.sleep(100);
        }
        String status = NativeTermuxBridge.state(activity).getString("status", "");
        require(!status.equals("failed") && !status.equals("pending"), "native command failed: " + NativeTermuxBridge.state(activity).getString("message", ""));
        return new JSONObject(NativeTermuxBridge.state(activity).getString("report", ""));
    }
    private void display() throws Exception {
        final String[] error = {""}; runner.runOnMainSync(() -> error[0] = NativeTermuxBridge.openDisplay(activity));
        require(error[0].isEmpty(), error[0]);
        awaitDisplay();
    }
    private void awaitDisplay() throws Exception {
        android.accessibilityservice.AccessibilityServiceInfo info = runner.getUiAutomation().getServiceInfo();
        require(info != null, "native UI automation service unavailable");
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            | android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        runner.getUiAutomation().setServiceInfo(info);
        long until = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < until) {
            android.view.accessibility.AccessibilityNodeInfo root = displayRoot();
            if (root != null) {
                try {
                    boolean x11 = "com.termux.x11".equals(String.valueOf(root.getPackageName()));
                    java.util.List<android.view.accessibility.AccessibilityNodeInfo> stubs =
                        root.findAccessibilityNodeInfosByViewId("com.termux.x11:id/stub");
                    boolean disconnected = !stubs.isEmpty();
                    for (android.view.accessibility.AccessibilityNodeInfo node : stubs) node.recycle();
                    java.util.List<android.view.accessibility.AccessibilityNodeInfo> labels =
                        root.findAccessibilityNodeInfosByText("Not connected");
                    disconnected |= !labels.isEmpty();
                    for (android.view.accessibility.AccessibilityNodeInfo node : labels) node.recycle();
                    if (x11 && !disconnected && !activity.hasWindowFocus()) {
                        SystemClock.sleep(700); return;
                    }
                } finally { root.recycle(); }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("native X11 window did not gain focus and connect; complete first-open Android permission prompt");
    }
    private android.view.accessibility.AccessibilityNodeInfo displayRoot() {
        java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows = runner.getUiAutomation().getWindows();
        try {
            for (android.view.accessibility.AccessibilityWindowInfo window : windows) {
                if (window.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION || !window.isFocused()) continue;
                android.view.accessibility.AccessibilityNodeInfo root = window.getRoot();
                if (root != null && "com.termux.x11".equals(String.valueOf(root.getPackageName()))) return root;
                if (root != null) root.recycle();
            }
            return null;
        } finally { for (android.view.accessibility.AccessibilityWindowInfo window : windows) window.recycle(); }
    }
    private Rect displayBounds() {
        android.view.accessibility.AccessibilityNodeInfo root = displayRoot();
        require(root != null, "focused X11 application window unavailable");
        try {
            java.util.List<android.view.accessibility.AccessibilityNodeInfo> views =
                root.findAccessibilityNodeInfosByViewId("com.termux.x11:id/lorieView");
            try {
                require(views.size() == 1, "X11 display view unavailable");
                Rect bounds = new Rect(); views.get(0).getBoundsInScreen(bounds);
                // The Surface may extend behind IME and the extra-key bar; use only visible X11 pixels.
                java.util.List<android.view.accessibility.AccessibilityNodeInfo> bars =
                    root.findAccessibilityNodeInfosByViewId("com.termux.x11:id/terminal_toolbar_view_pager");
                for (android.view.accessibility.AccessibilityNodeInfo bar : bars) {
                    try {
                        Rect b = new Rect(); bar.getBoundsInScreen(b);
                        if (bar.isVisibleToUser() && b.width() >= bounds.width() * .8 && Rect.intersects(bounds, b)) {
                            if (b.top > bounds.top + bounds.height() / 2) bounds.bottom = Math.min(bounds.bottom, b.top);
                            else if (b.bottom < bounds.top + bounds.height() / 2) bounds.top = Math.max(bounds.top, b.bottom);
                        }
                    } finally { bar.recycle(); }
                }
                java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows = runner.getUiAutomation().getWindows();
                for (android.view.accessibility.AccessibilityWindowInfo window : windows) {
                    try {
                        if (window.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                        Rect ime = new Rect(); window.getBoundsInScreen(ime);
                        if (ime.width() >= bounds.width() * .8 && ime.top > bounds.top && Rect.intersects(bounds, ime))
                            bounds.bottom = Math.min(bounds.bottom, ime.top);
                    } finally { window.recycle(); }
                }
                require(bounds.width() > 100 && bounds.height() > 100, "X11 display view has no usable bounds");
                return bounds;
            } finally { for (android.view.accessibility.AccessibilityNodeInfo node : views) node.recycle(); }
        } finally { root.recycle(); }
    }
    private JSONObject moreWindows(int previous) throws Exception {
        long until = SystemClock.elapsedRealtime() + 12000;
        JSONObject current;
        do {
            SystemClock.sleep(300);
            current = command("doctor").getJSONObject("evidence");
            if (current.optInt("windowCount") > previous && current.optLong("activeWindowId") > 0
                && current.optBoolean("activeTerminalShellReady")) return current;
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("native shortcut did not create terminal; last evidence=" + current);
    }
    private void key(int code) {
        long now = SystemClock.uptimeMillis();
        injectKey(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        injectKey(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0));
    }
    private void chord(int code) {
        long now = SystemClock.uptimeMillis();
        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        int meta = ctrl | KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON;
        for (int[] pair : new int[][]{{0, KeyEvent.KEYCODE_CTRL_LEFT}, {0, KeyEvent.KEYCODE_ALT_LEFT}, {0, code},
                {1, code}, {1, KeyEvent.KEYCODE_ALT_LEFT}, {1, KeyEvent.KEYCODE_CTRL_LEFT}})
            injectKey(new KeyEvent(now, SystemClock.uptimeMillis(), pair[0], pair[1], 0,
                pair[1] == KeyEvent.KEYCODE_CTRL_LEFT ? (pair[0] == 0 ? ctrl : 0)
                    : pair[1] == KeyEvent.KEYCODE_ALT_LEFT && pair[0] == 1 ? ctrl : meta));
    }
    private void text(String value) {
        KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(value.toCharArray());
        require(events != null, "native keyboard mapping unavailable");
        for (KeyEvent event : events) {
            injectKey(KeyEvent.changeTimeRepeat(event, SystemClock.uptimeMillis(), event.getRepeatCount()));
            SystemClock.sleep(12);
        }
    }
    private void injectKey(KeyEvent event) {
        event.setSource(InputDevice.SOURCE_KEYBOARD);
        require(runner.getUiAutomation().injectInputEvent(event, true), "Android rejected native key: code="
            + event.getKeyCode() + " action=" + event.getAction() + " source=" + event.getSource()
            + " age=" + (SystemClock.uptimeMillis() - event.getEventTime()));
    }
    private void mouse(int action, float x, float y, float scroll) {
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(); p.id = 0; p.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords(); c.x = x; c.y = y; c.pressure = 1;
        c.setAxisValue(MotionEvent.AXIS_VSCROLL, scroll); long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(now, now, action, 1, new MotionEvent.PointerProperties[]{p},
            new MotionEvent.PointerCoords[]{c}, 0, action == MotionEvent.ACTION_DOWN ? MotionEvent.BUTTON_PRIMARY : 0,
            1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try { require(runner.getUiAutomation().injectInputEvent(event, true), "Android rejected native mouse"); }
        finally { event.recycle(); }
    }
    private String shell(String command) throws Exception {
        try (ParcelFileDescriptor fd = runner.getUiAutomation().executeShellCommand(command);
             InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(fd); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = in.read(buffer)) != -1) { require(out.size() + count < 1048576, "shell witness exceeds bound"); out.write(buffer, 0, count); }
            return out.toString("UTF-8");
        }
    }
    private String readOwnWitness(String name, String expected) throws Exception {
        String actual; long until = SystemClock.elapsedRealtime() + 10000;
        do {
            actual = shell("run-as com.termux /system/bin/cat files/home/.local/share/loopy-native/" + name);
            if (actual.equals(expected)) return actual;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        return actual;
    }
    private Bitmap screenshot() { Bitmap pixels = runner.getUiAutomation().takeScreenshot(); require(pixels != null, "native screenshot unavailable"); return pixels; }
    private long screenHash(Rect view) {
        Bitmap b = screenshot();
        try {
            require(new Rect(0, 0, b.getWidth(), b.getHeight()).contains(view), "X11 bounds lie outside screenshot");
            CRC32 crc = new CRC32();
            // Top of the first terminal tile excludes the cursor, clock, Android controls and i3 bar.
            for (int y = view.top + view.height() / 4; y < view.top + view.height() / 2; y += 3)
                for (int x = view.left + 3; x < view.left + view.width() / 12; x += 3) {
                    int pixel = b.getPixel(x, y); for (int shift = 0; shift < 32; shift += 8) crc.update(pixel >> shift);
                }
            return crc.getValue();
        } finally { b.recycle(); }
    }
    private static long hash(Bitmap bitmap) {
        CRC32 hash = new CRC32();
        for (int y = 0; y < bitmap.getHeight(); y += 5) for (int x = 0; x < bitmap.getWidth(); x += 5) {
            int pixel = bitmap.getPixel(x, y); for (int shift = 0; shift < 32; shift += 8) hash.update(pixel >> shift);
        }
        return hash.getValue();
    }
}
