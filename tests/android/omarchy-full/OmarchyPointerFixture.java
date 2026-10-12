package dev.loopy.desktop;

import android.view.InputDevice;
import android.view.MotionEvent;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real Android MotionEvent → production PointerRouter → native Wayland; synthetic hardware sequence. */
final class OmarchyPointerFixture {
    static JSONArray click() throws Exception {
        JSONArray buttons = new JSONArray();
        PointerRouter router = new PointerRouter(InputSettings.defaults(), new PointerRouter.Output() {
            public void pointer(float x, float y, int button, boolean pressed) {
                NativeBridge.pointer(x, y, button, pressed, 0);
                if (button == 0) return;
                try { buttons.put(new JSONObject().put("x", x).put("y", y).put("button", button).put("pressed", pressed)); }
                catch (org.json.JSONException failure) { throw new AssertionError(failure); }
            }
            public void scroll(float x, float y, float horizontal, float vertical) { throw new AssertionError("no scroll in mechanical click fixture"); }
            public void shortcut(KeyboardRouter.Shortcut action) { throw new AssertionError("no gesture shortcut in mechanical click fixture"); }
        });
        router.viewport(640, 360); long now = android.os.SystemClock.uptimeMillis();
        try (Event mouse = new Event(now, now, MotionEvent.ACTION_HOVER_MOVE, InputDevice.SOURCE_MOUSE, 320, 180, 0)) {
            if (!router.motion(mouse.value)) throw new AssertionError("actual Android mouse anchor event");
        }
        try (Event down = new Event(now + 10, now + 10, MotionEvent.ACTION_DOWN, InputDevice.SOURCE_TOUCHPAD, 40, 50, MotionEvent.BUTTON_PRIMARY)) {
            if (!router.touch(down.value)) throw new AssertionError("actual Android touchpad mechanical button state");
        }
        try (Event up = new Event(now + 10, now + 20, MotionEvent.ACTION_UP, InputDevice.SOURCE_TOUCHPAD, 40, 50, 0)) {
            if (!router.touch(up.value)) throw new AssertionError("actual Android touchpad release");
        }
        router.release();
        if (buttons.length() != 2) throw new AssertionError("exactly one mechanical click without duplicate tap: " + buttons);
        for (int i = 0; i < 2; i++) {
            JSONObject event = buttons.getJSONObject(i);
            if (event.getDouble("x") != 320 || event.getDouble("y") != 180 || event.getInt("button") != 272
                    || event.getBoolean("pressed") != (i == 0)) throw new AssertionError("mechanical button retains cursor and balanced release: " + buttons);
        }
        return buttons;
    }
    private static final class Event implements AutoCloseable {
        final MotionEvent value;
        Event(long down, long time, int action, int source, float x, float y, int buttons) {
            MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties(); properties.id = 0;
            properties.toolType = source == InputDevice.SOURCE_MOUSE ? MotionEvent.TOOL_TYPE_MOUSE : MotionEvent.TOOL_TYPE_FINGER;
            MotionEvent.PointerCoords coordinates = new MotionEvent.PointerCoords(); coordinates.x = x; coordinates.y = y;
            coordinates.pressure = action == MotionEvent.ACTION_UP ? 0 : 1; coordinates.size = 1;
            value = MotionEvent.obtain(down, time, action, 1, new MotionEvent.PointerProperties[]{properties},
                new MotionEvent.PointerCoords[]{coordinates}, 0, buttons, 1, 1, 0, 0, source, 0);
        }
        public void close() { value.recycle(); }
    }
}
