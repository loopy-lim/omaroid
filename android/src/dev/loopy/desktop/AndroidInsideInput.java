package dev.loopy.desktop;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import dev.loopy.desktop.AndroidInsideProtocol.*;

/** Balanced input for one verified private task. Every injection uses its display and atomic target UID. */
final class AndroidInsideInput {
    interface Sender { boolean send(InputEvent event, int displayId, int targetUid) throws Exception; }
    private static final Map<Integer, Integer> KEYS = reverseKeys();
    private final AndroidInsideDisplay display;
    private final Sender sender;
    private final Map<Integer, Long> held = new LinkedHashMap<>();
    private final Map<Integer, Integer> repeats = new LinkedHashMap<>();
    private int buttons, x, y, locks;
    private long mouseDown;
    private boolean uncertain, retiring;

    static Map<Integer, Integer> reverseKeys() {
        TreeMap<Integer, Integer> result = new TreeMap<>();
        for (int android = 0; android <= KeyEvent.getMaxKeyCode(); android++) {
            int evdev = EvdevKeys.fromAndroid(android);
            if (evdev != 0) {
                Integer previous = result.put(evdev, android);
                if (previous != null && previous != android)
                    throw new IllegalStateException("inside-key-map-ambiguous");
            }
        }
        return Collections.unmodifiableMap(result);
    }
    static Set<Integer> keys() { return KEYS.keySet(); }
    AndroidInsideInput(AndroidInsideDisplay display) throws Exception {
        this(display, platformSender());
    }
    AndroidInsideInput(AndroidInsideDisplay display, Sender sender) {
        this.display = display; this.sender = sender;
    }
    private static Sender platformSender() throws Exception {
        Class<?> type = Class.forName("android.hardware.input.InputManagerGlobal");
        Object instance = type.getMethod("getInstance").invoke(null);
        Method inject = type.getMethod("injectInputEvent", InputEvent.class, int.class, int.class);
        Method setDisplay = InputEvent.class.getMethod("setDisplayId", int.class);
        // Resolve before HELLO/OPEN. Never substitute the two-argument unrestricted injection API.
        MotionEvent.class.getMethod("setActionButton", int.class);
        return (event, displayId, targetUid) -> {
            AndroidInsideDisplay.check(displayId > 0 && targetUid > 0 && targetUid != 2000 && targetUid < 100000,
                "inside-input-target");
            setDisplay.invoke(event, displayId);
            return (Boolean) inject.invoke(instance, event, 1, targetUid);
        };
    }
    static void checkApis() throws Exception { platformSender(); }
    void apply(Command command) throws Exception {
        switch (command.action) {
            case KEY: key(command.code, command.pressed, false); break;
            case KEY_REPEAT: key(command.code, true, true); break;
            case POINTER_MOVE:
                x = command.x; y = command.y;
                motion(buttons == 0 ? MotionEvent.ACTION_HOVER_MOVE : MotionEvent.ACTION_MOVE, 0, 0, 0); break;
            case POINTER_BUTTON: button(command.code, command.pressed, command.x, command.y); break;
            case SCROLL:
                x = command.x; y = command.y;
                // Wire values are GDK content direction: right/down positive. Android VSCROLL is up positive.
                motion(MotionEvent.ACTION_SCROLL, 0, command.scrollX / 120f, -command.scrollY / 120f); break;
            default: throw new Exception("inside-input-action");
        }
    }
    private void send(InputEvent event) throws Exception {
        TaskObservation before = retiring ? display.observeOwned() : display.observe();
        AndroidInsideDisplay.check(before.focused, "inside-input-focus");
        uncertain = true;
        AndroidInsideDisplay.check(sender.send(event, before.task.displayId, before.task.target.uid),
            "inside-input-rejected");
        TaskObservation after = retiring ? display.observeOwned() : display.observe();
        AndroidInsideDisplay.check(before.task.same(after.task) && after.focused, "inside-input-focus-changed");
        uncertain = false;
    }
    private void key(int evdev, boolean pressed, boolean repeat) throws Exception {
        Integer android = KEYS.get(evdev);
        AndroidInsideDisplay.check(android != null && (repeat ? held.containsKey(evdev)
            : pressed != held.containsKey(evdev)) && (!pressed || held.size() < 64 || repeat), "inside-key-state");
        long now = SystemClock.uptimeMillis();
        if (pressed && !repeat) {
            held.put(evdev, now); repeats.put(evdev, 0); // conservative obligation before possible DOWN
            if (evdev == 58) locks ^= KeyEvent.META_CAPS_LOCK_ON;
            if (evdev == 69) locks ^= KeyEvent.META_NUM_LOCK_ON;
        }
        int count = repeat ? repeats.get(evdev) + 1 : 0;
        AndroidInsideDisplay.check(count <= 1000000, "inside-key-repeat-limit");
        KeyEvent event = new KeyEvent(held.get(evdev), now,
            pressed ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, android, count, meta(evdev, pressed),
            -1, evdev, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD);
        send(event);
        if (!pressed) { held.remove(evdev); repeats.remove(evdev); }
        else repeats.put(evdev, count);
    }
    private int meta(int changed, boolean pressed) {
        int value = locks;
        for (int evdev : held.keySet()) {
            if (evdev == changed && !pressed) continue;
            switch (evdev) {
                case 42: value |= KeyEvent.META_SHIFT_LEFT_ON; break;
                case 54: value |= KeyEvent.META_SHIFT_RIGHT_ON; break;
                case 29: value |= KeyEvent.META_CTRL_LEFT_ON; break;
                case 97: value |= KeyEvent.META_CTRL_RIGHT_ON; break;
                case 56: value |= KeyEvent.META_ALT_LEFT_ON; break;
                case 100: value |= KeyEvent.META_ALT_RIGHT_ON; break;
                case 125: value |= KeyEvent.META_META_LEFT_ON; break;
                case 126: value |= KeyEvent.META_META_RIGHT_ON; break;
                default: break;
            }
        }
        return KeyEvent.normalizeMetaState(value);
    }
    static int buttonMask(int button) {
        switch (button) {
            case 1: return MotionEvent.BUTTON_PRIMARY;
            case 2: return MotionEvent.BUTTON_SECONDARY;
            case 3: return MotionEvent.BUTTON_TERTIARY;
            case 4: return MotionEvent.BUTTON_BACK;
            case 5: return MotionEvent.BUTTON_FORWARD;
            default: throw new IllegalArgumentException("inside-button-map");
        }
    }
    private void button(int logical, boolean pressed, int px, int py) throws Exception {
        int mask = buttonMask(logical);
        AndroidInsideDisplay.check(pressed != ((buttons & mask) != 0), "inside-button-state");
        x = px; y = py; long now = SystemClock.uptimeMillis();
        if (pressed) {
            boolean first = buttons == 0; buttons |= mask;
            if (first) { mouseDown = now; motion(MotionEvent.ACTION_DOWN, 0, 0, 0); }
            motion(MotionEvent.ACTION_BUTTON_PRESS, mask, 0, 0);
        } else {
            int previous = buttons; buttons &= ~mask;
            try {
                motion(MotionEvent.ACTION_BUTTON_RELEASE, mask, 0, 0);
                if (buttons == 0) motion(MotionEvent.ACTION_UP, 0, 0, 0);
            } catch (Exception failure) { buttons = previous; throw failure; }
        }
    }
    private void motion(int action, int actionButton, float scrollX, float scrollY) throws Exception {
        MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
        properties.id = 0; properties.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = x; coords.y = y; coords.pressure = buttons == 0 ? 0 : 1; coords.size = 1;
        coords.setAxisValue(MotionEvent.AXIS_HSCROLL, scrollX);
        coords.setAxisValue(MotionEvent.AXIS_VSCROLL, scrollY);
        long now = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(mouseDown == 0 ? now : mouseDown, now, action, 1,
            new MotionEvent.PointerProperties[] {properties}, new MotionEvent.PointerCoords[] {coords},
            meta(0, true), buttons, 1, 1, -1, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            if (actionButton != 0) MotionEvent.class.getMethod("setActionButton", int.class).invoke(event, actionButton);
            send(event);
        } finally { event.recycle(); }
    }
    /** Do not release against foreign/unfocused targets. False preserves the caller's cleanup failure. */
    boolean releaseAll() {
        if (held.isEmpty() && buttons == 0) return !uncertain;
        try {
            for (int evdev : new java.util.ArrayList<>(held.keySet())) key(evdev, false, false);
            for (int logical = 1; logical <= 5; logical++)
                if ((buttons & buttonMask(logical)) != 0) button(logical, false, x, y);
            return held.isEmpty() && buttons == 0 && !uncertain;
        } catch (Exception failure) { return false; }
    }
    boolean retireInputs() {
        retiring = true;
        try { return releaseAll(); } finally { retiring = false; }
    }
}
