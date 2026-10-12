package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** Acceptance uses a real terminal, Android events, clipboard and guest output. */
final class WaylandTests {
    private final Instrumentation runner;
    final org.json.JSONObject evidence = new org.json.JSONObject();
    private boolean graphicsReady;
    WaylandTests(Instrumentation runner) { this.runner = runner; }

    void displaysRealLinuxTerminal() throws Exception {
        MainActivity activity = open();
        try {
            evidence.put("surface_frames", NativeBridge.frameCount());
            evidence.put("native_status", NativeBridge.diagnostics());
            graphicsReady = true;
        } finally { finish(activity); }
    }

    void keyboardReachesGuest() throws Exception {
        require(graphicsReady, "blocked: terminal graphics prerequisite failed");
        MainActivity activity = open();
        try {
            String file = "/tmp/loopy-input-" + System.nanoTime() + ".txt";
            sendText(activity, "printf input-ok > " + file + "\n");
            require(readGuest(file).equals("input-ok"), "Android key events did not reach guest shell");
            evidence.put("keyboard_guest_output", "input-ok");
        } finally { finish(activity); }
    }

    void clipboardReachesLinuxAndAndroid() throws Exception {
        require(graphicsReady, "blocked: terminal graphics prerequisite failed");
        MainActivity activity = open();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData[] previous = new ClipData[1];
        runner.runOnMainSync(() -> previous[0] = clipboard.getPrimaryClip());
        try {
            String paste = "한글 clipboard 🙂\n";
            runner.runOnMainSync(() -> clipboard.setPrimaryClip(ClipData.newPlainText("VM test", paste)));
            waitUntil(() -> NativeBridge.getClipboard().equals(paste), 3000, "Android clipboard did not reach Wayland host");
            String file = "/tmp/loopy-clipboard-" + System.nanoTime() + ".txt";
            sendText(activity, "cat > " + file + "\n");
            SystemClock.sleep(150);
            shortcut(activity, KeyEvent.KEYCODE_V, true);
            SystemClock.sleep(200);
            shortcut(activity, KeyEvent.KEYCODE_D, false);
            require(readGuest(file).equals(paste), "real foot paste lost Unicode or fd data");
            String copied = "Linux → Android 🙂";
            String encoded = android.util.Base64.encodeToString(copied.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
            sendText(activity, "printf '\\033]52;c;" + encoded + "\\a'\n");
            waitUntil(() -> NativeBridge.getClipboard().equals(copied), 3000, "guest data source did not send selection");
            String[] androidText = new String[1];
            waitUntil(() -> {
                runner.runOnMainSync(() -> {
                    ClipData data = clipboard.getPrimaryClip();
                    androidText[0] = data == null ? "" : String.valueOf(data.getItemAt(0).getText());
                });
                return copied.equals(androidText[0]);
            }, 3000, "Linux clipboard did not reach Android");
            evidence.put("clipboard", "Android→foot paste→guest file; Linux OSC52→Wayland selection→Android; Korean+emoji");
            runner.runOnMainSync(clipboard::clearPrimaryClip);
            waitUntil(() -> NativeBridge.getClipboard().isEmpty(), 3000, "Android clipboard clear retained Linux text");
            evidence.put("clipboard_clear", true);
        } finally {
            runner.runOnMainSync(() -> {
                if (previous[0] == null) clipboard.clearPrimaryClip();
                else clipboard.setPrimaryClip(previous[0]);
            });
            finish(activity);
        }
    }

    void stopsAndReopensSurface() throws Exception {
        require(graphicsReady, "blocked: terminal graphics prerequisite failed");
        MainActivity activity = open();
        try {
            runner.runOnMainSync(activity::stopTerminal);
            waitUntil(() -> NativeBridge.diagnostics().equals("stopped"), 10000, "host did not stop");
            runner.runOnMainSync(activity::openTerminal);
            waitFrames(activity);
            String file = "/tmp/loopy-reopened-" + System.nanoTime() + ".txt";
            sendText(activity, "printf reopened > " + file + "\n");
            require(readGuest(file).equals("reopened"), "terminal failed after stop/reopen");
            evidence.put("reopen_guest_output", "reopened");
        } finally { finish(activity); }
    }

    void scrollChangesDisplayedTerminalPixels() throws Exception {
        require(graphicsReady, "blocked: terminal graphics prerequisite failed");
        MainActivity activity = open();
        try {
            String file = "/tmp/loopy-scroll-" + System.nanoTime() + ".txt";
            sendText(activity, "seq 1 150; printf ready > " + file + "\n");
            require(readGuest(file).equals("ready"), "terminal scroll data not generated");
            SystemClock.sleep(250);
            DesktopSurface view = activity.terminalSurface();
            long before = SurfacePixels.textHash(view);
            long frames = NativeBridge.frameCount();
            MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
            properties.id = 0; properties.toolType = MotionEvent.TOOL_TYPE_MOUSE;
            MotionEvent.PointerCoords coordinates = new MotionEvent.PointerCoords();
            coordinates.x = 100; coordinates.y = 100; coordinates.setAxisValue(MotionEvent.AXIS_VSCROLL, 8);
            long now = SystemClock.uptimeMillis();
            MotionEvent scroll = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
                new MotionEvent.PointerProperties[]{properties}, new MotionEvent.PointerCoords[]{coordinates},
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
            try { runner.runOnMainSync(() -> view.dispatchGenericMotionEvent(scroll)); }
            finally { scroll.recycle(); }
            waitUntil(() -> NativeBridge.frameCount() > frames, 3000, "scroll did not redraw terminal");
            long after = SurfacePixels.textHash(view);
            require(before != after, "scroll did not change displayed text pixels");
            evidence.put("scroll_pixels_before", before); evidence.put("scroll_pixels_after", after);
        } finally { finish(activity); }
    }

    void surfaceDestructionAndCreationRetainsTerminal() throws Exception {
        require(graphicsReady, "blocked: terminal graphics prerequisite failed");
        MainActivity activity = open();
        try {
            DesktopSurface view = activity.terminalSurface();
            String before = guestProcess("foot");
            require(!before.isEmpty(), "terminal process missing before Surface loss");
            runner.runOnMainSync(() -> view.setVisibility(android.view.View.GONE));
            waitUntil(() -> !view.hostRunning(), 3000, "Surface did not detach");
            require(NativeBridge.diagnostics().startsWith("running:"), "Surface loss killed session-owned host");
            runner.runOnMainSync(() -> view.setVisibility(android.view.View.VISIBLE));
            waitUntil(view::hostRunning, 3000, "new Surface did not attach host");
            waitFrames(activity);
            require(before.equals(guestProcess("foot")), "Surface recreation restarted the Linux terminal");
            String file = "/tmp/loopy-surface-" + System.nanoTime() + ".txt";
            sendText(activity, "printf surface-new > " + file + "\n");
            require(readGuest(file).equals("surface-new"), "new Surface did not own a live terminal");
            evidence.put("surface_recreation_guest_output", "surface-new");
            evidence.put("preserved_terminal_pid", before);
        } finally { finish(activity); }
    }

    void repeatedLaunchRestoresKeyboardFocus() throws Exception {
        require(graphicsReady, "blocked: terminal graphics prerequisite failed");
        MainActivity activity = open();
        try {
            runner.runOnMainSync(() -> {
                java.util.ArrayList<android.view.View> found = new java.util.ArrayList<>();
                activity.getWindow().getDecorView().findViewsWithText(found, "메뉴", android.view.View.FIND_VIEWS_WITH_TEXT);
                require(!found.isEmpty(), "toolbar control unavailable");
                android.view.View control = found.get(0);
                control.setFocusableInTouchMode(true);
                control.requestFocus();
                require(control.hasFocus(), "could not move focus to toolbar");
                activity.openTerminal();
                require(activity.terminalSurface().hasFocus(), "repeat launch kept keyboard focus on button");
            });
            String file = "/tmp/loopy-focus-" + System.nanoTime() + ".txt";
            sendText(activity, "printf focus-restored > " + file + "\n");
            require(readGuest(file).equals("focus-restored"), "keys not delivered after restoring focus");
            evidence.put("repeated_launch_focus", true);
        } finally { finish(activity); }
    }

    private MainActivity open() throws Exception {
        Intent intent = new Intent(runner.getTargetContext(), MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        MainActivity activity = (MainActivity) runner.startActivitySync(intent);
        runner.runOnMainSync(activity::openTerminal);
        try { waitFrames(activity); return activity; }
        catch (Throwable failure) { finish(activity); throw failure; }
    }

    private void waitFrames(MainActivity activity) throws Exception {
        try { waitUntil(() -> activity.terminalSurface().hostRunning() && NativeBridge.frameCount() > 0
            && activity.hasWindowFocus(), 15000, "no terminal Surface frame"); }
        catch (AssertionError error) {
            String[] status = new String[1];
            runner.runOnMainSync(() -> status[0] = activity.terminalStatus());
            throw new AssertionError(error.getMessage() + ": " + NativeBridge.diagnostics() + "; " + status[0]);
        }
    }

    private void sendText(MainActivity activity, String text) {
        KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray());
        require(events != null, "Android could not map test ASCII text");
        for (KeyEvent event : events) {
            runner.sendKeySync(event);
            SystemClock.sleep(3);
        }
    }

    private void shortcut(MainActivity activity, int letter, boolean shift) {
        int[] keys = shift ? new int[]{KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_SHIFT_LEFT, letter}
            : new int[]{KeyEvent.KEYCODE_CTRL_LEFT, letter};
        for (int key : keys) runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        for (int i = keys.length - 1; i >= 0; i--) runner.sendKeySync(new KeyEvent(KeyEvent.ACTION_UP, keys[i]));
    }

    private String readGuest(String file) throws Exception {
        try (RuntimeSession session = new RuntimeSession(runner.getTargetContext())) {
            RuntimeResult result = session.run(Arrays.asList("/bin/sh", "-c",
                "i=0; while [ ! -s '" + file + "' ] && [ $i -lt 30 ]; do sleep .1; i=$((i+1)); done; cat '" + file + "'"), 7000);
            require(result.exitCode == 0, "guest file missing: " + result.stderr);
            return result.stdout;
        }
    }

    private String guestProcess(String name) throws Exception {
        try (RuntimeSession session = new RuntimeSession(runner.getTargetContext())) {
            RuntimeResult result = session.run(Arrays.asList("/bin/sh", "-c",
                "for p in /proc/[0-9]*; do [ \"$(cat $p/comm 2>/dev/null)\" = " + name
                    + " ] && printf '%s\\n' \"${p##*/}\"; done; true"), 7000);
            require(result.exitCode == 0, "guest process query failed: " + result.stderr);
            return result.stdout.trim();
        }
    }
    private void finish(MainActivity activity) {
        runner.runOnMainSync(activity::stopTerminal);
        waitUntil(() -> NativeBridge.diagnostics().equals("stopped"), 10000, "session did not stop");
        runner.runOnMainSync(activity::finish); runner.waitForIdleSync();
    }
    private static void waitUntil(BooleanSupplier condition, long timeout, String message) {
        long end = SystemClock.elapsedRealtime() + timeout;
        do { if (condition.getAsBoolean()) return; SystemClock.sleep(50); } while (SystemClock.elapsedRealtime() < end);
        throw new AssertionError(message);
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
