package dev.loopy.desktop;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Production router traces; output records the evdev boundary consumed by Wayland. */
public final class WaylandInputKeysTests {
    private static final List<String> keys = new ArrayList<>(), buttons = new ArrayList<>();
    private static final TerminalInput.Output output = new TerminalInput.Output() {
        public void key(int code, boolean down) { keys.add(code + ":" + down); }
        public void pointer(float x, float y, int button, boolean down) {
            if (button != 0) buttons.add(button + ":" + down);
        }
        public void scroll(float x, float y, float horizontal, float vertical) { }
    };
    public static void main(String[] args) {
        switch (args[0]) {
            case "mouse-down-up": mouseDownUp(); break;
            case "mouse-button": mouseButtonEvents(); break;
            case "mouse-release": mouseRelease(); break;
            case "physical-escape": physicalEscape(); break;
            case "mouse-key": mouseSynthesizedKeys(); break;
            case "keypad-fallback": keypadFallback(); break;
            case "keypad-physical": keypadPhysical(); break;
            default: throw new AssertionError(args[0]);
        }
    }
    private static TerminalInput input() {
        return new TerminalInput(InputSettings.defaults(), output, ignored -> { });
    }
    private static MotionEvent mouse(int action, int state, int actionButton) {
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(); p.id = 0; p.toolType = 3;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords(); c.x = 50; c.y = 40;
        return MotionEvent.obtain(10, 11, action, 1, new MotionEvent.PointerProperties[]{p},
            new MotionEvent.PointerCoords[]{c}, 0, state, 1, 1, 5, 0, InputDevice.SOURCE_MOUSE, 0)
            .withActionButton(actionButton);
    }
    private static void mouseDownUp() {
        TerminalInput input = input();
        for (int[] pair : new int[][]{{1,272},{2,273},{4,274},{8,275},{16,276}}) {
            buttons.clear();
            check(input.motion(mouse(0, pair[0], 0)), "mouse down rejected: " + pair[0]);
            check(input.motion(mouse(1, 0, 0)), "mouse up rejected");
            expect(buttons, pair[1] + ":true", pair[1] + ":false");
        }
    }
    private static void mouseButtonEvents() {
        TerminalInput input = input();
        check(input.motion(mouse(0, 8, 0)), "back down rejected");
        check(input.motion(mouse(11, 8, 8)), "back button press rejected");
        check(input.motion(mouse(11, 24, 16)), "forward button press rejected");
        check(input.motion(mouse(12, 16, 8)), "back button release rejected");
        check(input.motion(mouse(12, 0, 16)), "forward button release rejected");
        input.motion(mouse(1, 0, 0));
        expect(buttons, "275:true", "276:true", "275:false", "276:false");
    }
    private static void mouseRelease() {
        for (int[] pair : new int[][]{{8,275},{16,276}}) {
            buttons.clear(); TerminalInput input = input();
            check(input.motion(mouse(11, pair[0], pair[0])), "extra press rejected");
            input.release(); input.release();
            input.motion(mouse(12, 0, pair[0]));
            expect(buttons, pair[1] + ":true", pair[1] + ":false");
            buttons.clear();
            input.motion(mouse(0, pair[0], 0)); input.motion(mouse(3, 0, 0));
            expect(buttons, pair[1] + ":true", pair[1] + ":false");
        }
    }
    private static KeyEvent key(int action, int code, int scan, int repeat) {
        return new KeyEvent(10, 11, action, code, repeat, 0, 5, scan, 0, InputDevice.SOURCE_KEYBOARD);
    }
    private static void mouseSynthesizedKeys() {
        TerminalInput input = input();
        for (int source : new int[]{InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_MOUSE_RELATIVE}) {
            for (int code : new int[]{KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_FORWARD}) {
                check(input.key(new KeyEvent(10,11,0,code,0,0,5,0,0,source)),
                    "mouse side key leaked to Android: " + code);
                check(input.key(new KeyEvent(10,12,0,code,1,0,5,0,0,source)), "mouse key repeat leaked");
                check(keys.isEmpty(), "mouse side key produced duplicate evdev keyboard input: " + keys);
                check(input.key(new KeyEvent(10,14,1,code,0,0,5,0,0,source)), "mouse side key up leaked");
            }
        }
        check(!input.key(key(0, KeyEvent.KEYCODE_BACK,158,0)), "ordinary Android Back was stolen");
        check(!input.key(key(1, KeyEvent.KEYCODE_BACK,158,0)), "ordinary Android Back UP was stolen");
        input.release();
        check(keys.isEmpty(), "mouse key pair emitted evdev keys");
    }
    private static void physicalEscape() {
        TerminalInput input = input();
        // TB522FU: raw KEY_ESC becomes Android BACK but retains physical scan 1.
        check(input.key(key(0, KeyEvent.KEYCODE_BACK,1,0)), "physical Escape leaked to Android Back");
        check(input.key(key(0, KeyEvent.KEYCODE_BACK,1,1)), "physical Escape repeat leaked");
        check(input.key(key(1, KeyEvent.KEYCODE_BACK,0,0)), "physical Escape release was lost");
        expect(keys, "1:true", "1:false"); keys.clear();
        for (int action : new int[]{0,1}) {
            check(!input.key(key(action, KeyEvent.KEYCODE_BACK,158,0)), "real Back scan was stolen");
            check(!input.key(new KeyEvent(10,11,action,KeyEvent.KEYCODE_BACK,0,0,-1,1,0,InputDevice.SOURCE_KEYBOARD)), "virtual navigation was stolen");
            check(!input.key(new KeyEvent(10,11,action,KeyEvent.KEYCODE_BACK,0,0,5,1,0,InputDevice.SOURCE_TOUCHSCREEN)), "touch navigation was stolen");
        }
        check(keys.isEmpty(), "navigation produced a Linux key");
        input.key(key(0,KeyEvent.KEYCODE_BACK,1,0));input.release();input.release();
        input.key(key(1,KeyEvent.KEYCODE_BACK,1,0));expect(keys,"1:true","1:false");
    }
    private static void keypadFallback() {
        TerminalInput input = input();
        // Android codes and Linux input-event-codes are independently specified values.
        for (int[] pair : new int[][]{{143,69},{144,82},{145,79},{146,80},{147,81},
                {148,75},{149,76},{150,77},{151,71},{152,72},{153,73},{154,98},
                {155,55},{156,74},{157,78},{158,83},{159,121},{160,96},{161,117}}) {
            keys.clear();
            check(input.key(key(0, pair[0], 0, 0)), "keypad fallback rejected: " + pair[0]);
            check(input.key(key(0, pair[0], 0, 1)), "keypad repeat rejected");
            check(input.key(key(1, pair[0], 0, 0)), "keypad up rejected");
            expect(keys, pair[1] + ":true", pair[1] + ":false");
        }
    }
    private static void keypadPhysical() {
        TerminalInput input = input();
        check(input.key(key(0, 145, 80, 0)), "physical keypad scan rejected");
        check(input.key(key(1, 145, 0, 0)), "keypad up without scan rejected");
        expect(keys, "80:true", "80:false");
        keys.clear();
        input.key(key(0, 143, 0, 0)); input.release();
        input.key(key(1, 143, 0, 0));
        expect(keys, "69:true", "69:false");
    }
    private static void expect(List<String> actual, String... wanted) {
        check(actual.equals(Arrays.asList(wanted)), "evdev trace " + actual + ", wanted " + Arrays.toString(wanted));
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
