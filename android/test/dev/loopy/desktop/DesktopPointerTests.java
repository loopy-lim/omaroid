package dev.loopy.desktop;

import android.app.Instrumentation;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Synthetic Android framework delivery with actual GTK navigation and rendered browser scrolling. */
final class DesktopPointerTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    DesktopPointerTests(Instrumentation runner) { this.runner = runner; }

    void genericTouchpadTapNavigatesLinuxGui() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            desktop.launch("files");
            JSONObject files = desktop.waitWindow("thunar", "shared", 30000);
            int pid = files.getInt("pid");
            final int[] delivered = {0};
            // Android routes raw touchpad events to the captured callback while capture is
            // granted. This case deliberately verifies the separate generic-motion route.
            runner.runOnMainSync(() -> {
                desktop.activity.terminalSurface().suspendPointerOwnership();
                desktop.activity.terminalSurface().setOnGenericMotionListener((view, event) -> {
                    if (event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) delivered[0]++;
                    return false;
                });
            });
            waitCaptureReleased(desktop);
            evidence.put("raw_generic_capture_released", true);
            evidence.put("raw_tap_original_pid", pid);
            inject(MotionEvent.ACTION_HOVER_MOVE, InputDevice.SOURCE_MOUSE, new float[][]{{150, 100}});
            inject(MotionEvent.ACTION_DOWN, InputDevice.SOURCE_TOUCHPAD, new float[][]{{40, 50}});
            SystemClock.sleep(50);
            inject(MotionEvent.ACTION_UP, InputDevice.SOURCE_TOUCHPAD, new float[][]{{40, 50}});
            runner.waitForIdleSync();
            boolean captureAfterEvents = hasCapture(desktop);
            evidence.put("raw_generic_framework_events", delivered[0]);
            evidence.put("raw_generic_capture_after_events", captureAfterEvents);
            JSONObject home = desktop.waitWindow("thunar", "root", 10000);
            evidence.put("raw_tap_navigation", home);
            evidence.put("physical_input", false);
            require(!captureAfterEvents, "generic motion case unexpectedly reacquired pointer capture");
            require(home.getInt("pid") == pid, "raw touchpad tap navigated a different Thunar process");
            require(delivered[0] >= 2, "raw POSITION contacts did not traverse Android generic motion: " + delivered[0]);
        }
    }
    private void waitCaptureReleased(DesktopTestSession desktop) {
        long until = SystemClock.elapsedRealtime() + 10000;
        while (hasCapture(desktop) && SystemClock.elapsedRealtime() < until) SystemClock.sleep(40);
        require(!hasCapture(desktop), "generic motion case could not release Android pointer capture");
    }
    private boolean hasCapture(DesktopTestSession desktop) {
        final boolean[] captured = {false};
        runner.runOnMainSync(() -> captured[0] = desktop.activity.terminalSurface().hasPointerCapture());
        return captured[0];
    }
    void batchedCapturedMouseMovesLinuxPointer() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            desktop.launch("files");
            JSONObject files = desktop.waitWindow("thunar", "shared", 30000);
            int pid = files.getInt("pid");
            float speed = InputSettings.load(runner.getTargetContext()).pointerSpeed;
            // Start at a known clamped origin, without assuming a physical capture grant.
            captured(desktop, MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE,
                new float[][]{{-10000, -10000}});
            MotionEvent move = event(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE,
                new float[][]{{60 / speed, 40 / speed}});
            try {
                long now = move.getEventTime();
                for (float[] delta : new float[][]{{70 / speed, 50 / speed}, {20 / speed, 10 / speed}}) {
                    MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
                    coords.x = delta[0]; coords.y = delta[1];
                    move.addBatch(++now, new MotionEvent.PointerCoords[]{coords}, 0);
                }
                require(move.getHistorySize() == 2, "Android did not retain relative motion history");
                evidence.put("captured_mouse_history_samples", move.getHistorySize());
                runner.runOnMainSync(() -> require(desktop.activity.terminalSurface().onCapturedPointerEvent(move),
                    "batched captured mouse event not handled"));
            } finally { move.recycle(); }
            SystemClock.sleep(80);
            // All three samples reach the Home toolbar at (150,100). Latest-only input
            // reaches (20,10), so a successful same-process navigation witnesses the fix.
            captured(desktop, MotionEvent.ACTION_DOWN, InputDevice.SOURCE_MOUSE_RELATIVE, new float[][]{{0, 0}});
            captured(desktop, MotionEvent.ACTION_UP, InputDevice.SOURCE_MOUSE_RELATIVE, new float[][]{{0, 0}});
            JSONObject home = desktop.waitWindow("thunar", "root", 10000);
            require(home.getInt("pid") == pid, "batched mouse navigated a different Thunar process");
            evidence.put("captured_mouse_batch_navigation", home);
            evidence.put("captured_mouse_batch_target", "150,100");
            evidence.put("captured_mouse_batch_scope", "real Android MotionEvent.addBatch/public View callback; synthetic");
            evidence.put("physical_input", false);
        }
    }
    void capturedTouchpadScrollsLinuxBrowser() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence);
             BrowserFixture site = new BrowserFixture(runner.getTargetContext())) {
            desktop.launch("browser"); desktop.waitWindow("browser.py", null, 90000);
            desktop.chord(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_L, KeyEvent.META_CTRL_ON);
            desktop.text(site.url()); desktop.key(KeyEvent.KEYCODE_ENTER);
            site.await("ready", "ok", 30000);
            JSONObject browser = desktop.waitWindow("browser.py", "Loopy Browser Ready", 15000);
            long before = desktop.pixels(browser);
            // Real captured pointer source uses relative AXIS_X/Y; raw touchpad contacts
            // then reach the same focused view through its public captured-event callback.
            captured(desktop, MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, new float[][]{{800, 500}});
            captured(desktop, MotionEvent.ACTION_DOWN, InputDevice.SOURCE_TOUCHPAD, new float[][]{{100, 200}});
            captured(desktop, MotionEvent.ACTION_POINTER_DOWN | (1 << 8), InputDevice.SOURCE_TOUCHPAD,
                new float[][]{{100, 200}, {150, 200}});
            captured(desktop, MotionEvent.ACTION_MOVE, InputDevice.SOURCE_TOUCHPAD,
                new float[][]{{100, 300}, {150, 300}});
            captured(desktop, MotionEvent.ACTION_POINTER_UP | (1 << 8), InputDevice.SOURCE_TOUCHPAD,
                new float[][]{{100, 300}, {150, 300}});
            captured(desktop, MotionEvent.ACTION_UP, InputDevice.SOURCE_TOUCHPAD, new float[][]{{100, 300}});
            site.await("scroll", "ok", 10000);
            long until = SystemClock.elapsedRealtime() + 10000;
            while (desktop.pixels(browser) == before
                    && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100);
            require(desktop.pixels(browser) != before,
                "touchpad scroll did not change browser Surface");
            evidence.put("captured_touchpad_browser_scroll", true);
            evidence.put("capture_scope", "public View callback; synthetic, not physical capture grant");
        }
    }
    private void inject(int action, int source, float[][] positions) {
        MotionEvent event = event(action, source, positions);
        try { require(runner.getUiAutomation().injectInputEvent(event, true), "Android rejected synthetic motion"); }
        finally { event.recycle(); }
        SystemClock.sleep(40);
    }
    private void captured(DesktopTestSession desktop, int action, int source, float[][] positions) {
        MotionEvent event = event(action, source, positions);
        try { runner.runOnMainSync(() -> require(desktop.activity.terminalSurface().onCapturedPointerEvent(event),
            "captured pointer event not handled")); }
        finally { event.recycle(); }
        SystemClock.sleep(40);
    }
    private static MotionEvent event(int action, int source, float[][] positions) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[positions.length];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[positions.length];
        for (int i = 0; i < positions.length; i++) {
            properties[i] = new MotionEvent.PointerProperties(); properties[i].id = i;
            properties[i].toolType = source == InputDevice.SOURCE_TOUCHPAD ? MotionEvent.TOOL_TYPE_FINGER : MotionEvent.TOOL_TYPE_MOUSE;
            coords[i] = new MotionEvent.PointerCoords(); coords[i].x = positions[i][0]; coords[i].y = positions[i][1];
        }
        long now = SystemClock.uptimeMillis();
        return MotionEvent.obtain(now, now, action, positions.length, properties, coords, 0, 0, 1, 1, 0, 0, source, 0);
    }
}
