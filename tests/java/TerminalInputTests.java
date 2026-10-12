package dev.loopy.desktop;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Run with production TerminalInput/EvdevKeys and the isolated terminal fixtures. */
public final class TerminalInputTests {
    private static final List<String> failures = new ArrayList<>();
    public static void main(String[] arguments) {
        run("physical numpad scan", TerminalInputTests::physicalNumpadScan);
        run("unmapped physical scan", TerminalInputTests::unmappedPhysicalScan);
        run("scan overrides layout fallback", TerminalInputTests::scanOverridesFallback);
        run("repeat and release", TerminalInputTests::repeatAndRelease);
        run("two devices holding the same key", TerminalInputTests::twoDevicesSameKey);
        run("focus releases keys and buttons", TerminalInputTests::focusReleasesHeldInput);
        run("touch cancel releases button", TerminalInputTests::touchCancel);
        run("mouse scroll and source filtering", TerminalInputTests::mouseScroll);
        run("system keys remain unhandled", TerminalInputTests::systemKeysUnhandled);
        run("invalid scan and multiple actions", TerminalInputTests::invalidEvents);
        if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
        System.out.println("TerminalInput: 10 host adapter tests passed");
    }
    private static void run(String name, Runnable test) {
        NativeBridge.clear();
        try { test.run(); System.out.println("PASS " + name); }
        catch (AssertionError failure) {
            failures.add(name + ": " + failure.getMessage());
            System.out.println("FAIL " + name + ": " + failure.getMessage());
        }
    }
    private static void physicalNumpadScan() {
        TerminalInput input = new TerminalInput();
        check(input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_NUMPAD_1, 79, 5, 0)), "valid numpad down rejected");
        check(input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_NUMPAD_1, 79, 5, 0)), "valid numpad up rejected");
        keys("79:true", "79:false");
    }
    private static void unmappedPhysicalScan() {
        TerminalInput input = new TerminalInput();
        check(input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN, 79, 5, 0)), "unmapped valid scan rejected");
        check(input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_UNKNOWN, 0, 5, 0)), "held key up without scan rejected");
        keys("79:true", "79:false");
    }
    private static void scanOverridesFallback() {
        TerminalInput input = new TerminalInput();
        input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 48, 5, 0));
        input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 30, 5, 0));
        keys("48:true", "48:false"); // Release must use the original physical code.
    }
    private static void repeatAndRelease() {
        TerminalInput input = new TerminalInput();
        check(input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 5, 0)), "fallback down rejected");
        check(input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 0, 5, 1)), "repeat rejected");
        keys("30:true");
        check(input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, 5, 0)), "release rejected");
        input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 0, 5, 0));
        keys("30:true", "30:false");
    }
    private static void twoDevicesSameKey() {
        TerminalInput input = new TerminalInput();
        input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 30, 5, 0));
        input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 30, 9, 0));
        input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 30, 5, 0));
        keys("30:true");
        input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 30, 9, 0));
        keys("30:true", "30:false");
        input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 30, 9, 0));
        keys("30:true", "30:false", "30:true");
        input.release();
        keys("30:true", "30:false", "30:true", "30:false");
    }
    private static void focusReleasesHeldInput() {
        TerminalInput input = new TerminalInput();
        input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 30, 5, 0));
        input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 30, 9, 0));
        input.touch(touch(MotionEvent.ACTION_DOWN, 12, 34, 0));
        input.touch(touch(MotionEvent.ACTION_MOVE, 30, 50, 0));
        input.motion(pointer(MotionEvent.ACTION_DOWN, 21, 43, MotionEvent.BUTTON_SECONDARY, InputDevice.SOURCE_MOUSE));
        input.release();
        keys("30:true", "30:false");
        check(NativeBridge.pointers.size() == 5, "expected drag, mouse press and two focus releases: " + NativeBridge.pointers);
        check(NativeBridge.pointers.subList(0, 3).equals(Arrays.asList(
            "12.0:34.0:272:true:0.0", "30.0:50.0:0:false:0.0", "21.0:43.0:273:true:0.0")), "wrong button presses: " + NativeBridge.pointers);
        check(NativeBridge.pointers.contains("21.0:43.0:272:false:0.0"), "primary button left pressed");
        check(NativeBridge.pointers.contains("21.0:43.0:273:false:0.0"), "secondary button left pressed");
        input.release();
        input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 30, 5, 0));
        input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, 30, 9, 0));
        input.touch(touch(MotionEvent.ACTION_UP, 21, 43, 0));
        keys("30:true", "30:false");
        check(NativeBridge.pointers.size() == 5, "late releases repeated after focus loss");
        input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, 30, 5, 0));
        keys("30:true", "30:false", "30:true");
    }
    private static void touchCancel() {
        TerminalInput input = new TerminalInput();
        input.touch(touch(MotionEvent.ACTION_DOWN, 12, 34, 0));
        input.touch(touch(MotionEvent.ACTION_MOVE, 28, 50, 0));
        input.touch(touch(MotionEvent.ACTION_CANCEL, 31, 53, 0));
        input.touch(touch(MotionEvent.ACTION_UP, 31, 53, 0));
        pointers("12.0:34.0:272:true:0.0", "28.0:50.0:0:false:0.0", "31.0:53.0:272:false:0.0");
    }
    private static void mouseScroll() {
        TerminalInput input = new TerminalInput();
        MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
        properties.id = 0; properties.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coordinates = new MotionEvent.PointerCoords();
        coordinates.x = 20; coordinates.y = 30;
        coordinates.setAxisValue(MotionEvent.AXIS_VSCROLL, 2);
        MotionEvent scroll = MotionEvent.obtain(1, 1, MotionEvent.ACTION_SCROLL, 1,
            new MotionEvent.PointerProperties[]{properties}, new MotionEvent.PointerCoords[]{coordinates},
            0, 0, 1, 1, 5, 0, InputDevice.SOURCE_MOUSE, 0);
        check(input.motion(scroll), "mouse scroll rejected");
        check(!input.motion(touch(MotionEvent.ACTION_SCROLL, 20, 30, 0)), "touchscreen generic scroll accepted");
        check(NativeBridge.scrolls.equals(Arrays.asList("20.0:30.0:-0.0:-20.0")), "scroll output " + NativeBridge.scrolls);
        scroll.recycle();
    }
    private static void systemKeysUnhandled() {
        TerminalInput input = new TerminalInput();
        for (int code : new int[]{KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
                KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER}) {
            check(!input.key(key(KeyEvent.ACTION_DOWN, code, 158, 5, 0)), "system down consumed: " + code);
            check(!input.key(key(KeyEvent.ACTION_UP, code, 158, 5, 0)), "system up consumed: " + code);
        }
        keys();
    }
    private static void invalidEvents() {
        TerminalInput input = new TerminalInput();
        for (int scan : new int[]{-1, 0, 248})
            check(!input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_UNKNOWN, scan, 5, 0)), "invalid scan consumed: " + scan);
        check(!input.key(key(KeyEvent.ACTION_MULTIPLE, KeyEvent.KEYCODE_A, 30, 5, 0)), "multiple action consumed");
        keys();
    }
    private static KeyEvent key(int action, int code, int scan, int device, int repeat) {
        return new KeyEvent(1, 1, action, code, repeat, 0, device, scan, 0, InputDevice.SOURCE_KEYBOARD);
    }
    private static MotionEvent touch(int action, float x, float y, int buttons) {
        return pointer(action, x, y, buttons, InputDevice.SOURCE_TOUCHSCREEN);
    }
    private static MotionEvent pointer(int action, float x, float y, int buttons, int source) {
        MotionEvent.PointerProperties properties = new MotionEvent.PointerProperties();
        properties.id = 0;
        MotionEvent.PointerCoords coordinates = new MotionEvent.PointerCoords();
        coordinates.x = x; coordinates.y = y;
        return MotionEvent.obtain(1, 1, action, 1, new MotionEvent.PointerProperties[]{properties},
            new MotionEvent.PointerCoords[]{coordinates}, 0, buttons, 1, 1, 5, 0, source, 0);
    }
    private static void keys(String... expected) {
        check(NativeBridge.keys.equals(Arrays.asList(expected)), "key output " + NativeBridge.keys + " expected " + Arrays.asList(expected));
    }
    private static void pointers(String... expected) {
        check(NativeBridge.pointers.equals(Arrays.asList(expected)), "pointer output " + NativeBridge.pointers + " expected " + Arrays.asList(expected));
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
