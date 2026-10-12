package dev.loopy.desktop;

import android.view.KeyEvent;
import android.view.InputDevice;
import android.view.MotionEvent;
import java.util.*;

/** Exercises the actual input boundary, including devices which disappear mid chord. */
public final class TabletFitTests {
    static final List<String> events = new ArrayList<>();
    static InputSettings mac() throws Exception {
        try { return InputSettings.class.getConstructor(InputSettings.Modifier.class, boolean.class,
            float.class, float.class, boolean.class).newInstance(InputSettings.Modifier.CTRL_ALT, false, 1f, 1f, true); }
        catch (NoSuchMethodException absent) { return InputSettings.defaults(); }
    }
    static TerminalInput input() throws Exception {
        return new TerminalInput(mac(), new TerminalInput.Output() {
            public void key(int code, boolean down) { events.add(code + ":" + down); }
            public void pointer(float x, float y, int button, boolean down) { events.add(x + ":" + y + ":" + button + ":" + down); }
            public void scroll(float x, float y, float h, float v) { events.add("scroll:" + h + ":" + v); }
        }, action -> events.add(action.name()));
    }
    static void key(TerminalInput input, int device, int code, int scan, boolean down) {
        check(input.key(new KeyEvent(0, 10, down ? 0 : 1, code, 0, 0, device, scan, 0, InputDevice.SOURCE_KEYBOARD)), "unhandled key");
    }
    static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message + " " + events); }
    static void zoom(int keyCode, int scan, boolean shift, String expected) throws Exception {
        TerminalInput input = input(); events.clear();
        key(input, 1, KeyEvent.KEYCODE_ALT_LEFT, 56, true);
        if (shift) key(input, 1, KeyEvent.KEYCODE_SHIFT_LEFT, 42, true);
        key(input, 1, keyCode, scan, true);
        key(input, 1, keyCode, scan, false);
        if (shift) key(input, 1, KeyEvent.KEYCODE_SHIFT_LEFT, 42, false);
        key(input, 1, KeyEvent.KEYCODE_ALT_LEFT, 56, false);
        check(events.equals(shift ? Arrays.asList("42:true", expected, "42:false") : Arrays.asList(expected)),
            "Alt zoom must be one semantic font action without raw chord/close/minimize");
        input.release();
        check(events.stream().noneMatch(value -> value.equals("EDIT_CLOSE") || value.equals("EDIT_MINIMIZE")),
            "font zoom changed the window lifecycle");
        events.clear();
        key(input, 1, KeyEvent.KEYCODE_A, 30, true);
        key(input, 1, KeyEvent.KEYCODE_A, 30, false);
        check(events.equals(Arrays.asList("30:true", "30:false")), "zoom left a modifier held");
    }
    public static void main(String[] args) throws Exception {
        TerminalInput input = input();
        if (args[0].equals("zoomMinus")) {
            zoom(KeyEvent.KEYCODE_MINUS, 12, false, "EDIT_ZOOM_OUT");
        } else if (args[0].equals("zoomEqualsShift")) {
            zoom(KeyEvent.KEYCODE_EQUALS, 13, true, "EDIT_ZOOM_IN");
        } else if (args[0].equals("zoomPlus")) {
            zoom(KeyEvent.KEYCODE_PLUS, 0, false, "EDIT_ZOOM_IN");
            zoom(KeyEvent.KEYCODE_PLUS, 13, false, "EDIT_ZOOM_IN");
        } else if (args[0].equals("zoomKeypadAdd")) {
            zoom(KeyEvent.KEYCODE_NUMPAD_ADD, 78, false, "EDIT_ZOOM_IN");
            zoom(KeyEvent.KEYCODE_NUMPAD_ADD, 0, false, "EDIT_ZOOM_IN");
        } else if (args[0].equals("zoomKeypadSubtract")) {
            zoom(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 74, false, "EDIT_ZOOM_OUT");
            zoom(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 0, false, "EDIT_ZOOM_OUT");
        } else if (args[0].equals("zoomPlain")) {
            events.clear();
            check(!input.key(new KeyEvent(0, 10, 0, KeyEvent.KEYCODE_PLUS, 0, 0, 1, 0, 0,
                InputDevice.SOURCE_KEYBOARD)), "plain scanless plus must not be guessed as unshifted equal");
            key(input, 1, KeyEvent.KEYCODE_NUMPAD_ADD, 0, true);
            key(input, 1, KeyEvent.KEYCODE_NUMPAD_ADD, 0, false);
            key(input, 1, KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 0, true);
            key(input, 1, KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 0, false);
            check(events.equals(Arrays.asList("78:true", "78:false", "74:true", "74:false")),
                "unmodified keypad arithmetic must retain native key pairs");
        } else if (args[0].equals("numbers")) {
            for (int modifier : new int[]{KeyEvent.KEYCODE_META_LEFT}) {
                for (boolean shift : new boolean[]{false, true}) {
                    for (int digit = 0; digit <= 9; digit++) {
                        events.clear();
                        int scan = modifier == KeyEvent.KEYCODE_ALT_LEFT ? 56 : 125;
                        key(input, 1, modifier, scan, true);
                        if (shift) key(input, 1, KeyEvent.KEYCODE_SHIFT_LEFT, 42, true);
                        int code = KeyEvent.KEYCODE_0 + digit;
                        key(input, 1, code, 0, true);
                        key(input, 1, code, 0, true);
                        key(input, 1, code, 0, false);
                        if (shift) key(input, 1, KeyEvent.KEYCODE_SHIFT_LEFT, 42, false);
                        key(input, 1, modifier, scan, false);
                        String expected = "WORKSPACE_" + (shift ? "MOVE_" : "SELECT_") + (digit == 0 ? 10 : digit);
                        check(events.contains(expected), "missing number shortcut: " + expected);
                        check(events.stream().filter(value -> value.equals(expected)).count() == 1, "workspace repeat leaked");
                        check(events.stream().noneMatch(value -> value.startsWith("29:")), "number leaked as application Ctrl chord");
                        input.release();
                    }
                }
            }
        } else if (args[0].equals("tmuxNumbers")) {
            for (int digit = 0; digit <= 9; digit++) {
                events.clear();
                key(input, 1, KeyEvent.KEYCODE_ALT_LEFT, 56, true);
                key(input, 1, KeyEvent.KEYCODE_0 + digit, 0, true);
                key(input, 1, KeyEvent.KEYCODE_0 + digit, 0, false);
                input.releaseDevice(1);
                int scan = digit == 0 ? 11 : digit + 1;
                check(events.equals(Arrays.asList("56:true", scan + ":true", scan + ":false", "56:false")), "Alt+number must reach tmux as native Alt chord");
            }
        } else if (args[0].equals("mac")) {
            key(input, 1, KeyEvent.KEYCODE_ALT_LEFT, 56, true);
            key(input, 1, KeyEvent.KEYCODE_C, 46, true);
            key(input, 1, KeyEvent.KEYCODE_C, 46, false);
            input.releaseDevice(1);
            check(events.equals(Arrays.asList("EDIT_COPY")), "physical Alt+C must copy without Alt/C reaching the app");
            events.clear();
            key(input, 1, KeyEvent.KEYCODE_META_LEFT, 125, true);
            key(input, 2, KeyEvent.KEYCODE_META_LEFT, 125, true);
            input.releaseDevice(1);
            check(events.equals(Arrays.asList("56:true")), "Option released while another keyboard still holds it");
            input.release();
            check(events.equals(Arrays.asList("56:true", "56:false")), "Option stuck after focus loss");
            events.clear();
            key(input, 1, KeyEvent.KEYCODE_SHIFT_LEFT, 42, true);
            key(input, 1, KeyEvent.KEYCODE_ALT_LEFT, 56, true);
            key(input, 1, KeyEvent.KEYCODE_Z, 44, true);
            key(input, 1, KeyEvent.KEYCODE_Z, 44, false);
            input.release();
            check(events.equals(Arrays.asList("42:true", "EDIT_REDO", "42:false")), "Shift+Cmd+Z must redo");
            events.clear();
            key(input, 1, KeyEvent.KEYCODE_CTRL_LEFT, 29, true);
            key(input, 1, KeyEvent.KEYCODE_C, 46, true);
            input.release();
            check(events.equals(Arrays.asList("29:true", "46:true", "29:false", "46:false")), "physical Ctrl+C must remain a native interrupt");
            events.clear();
            key(input, 1, KeyEvent.KEYCODE_ALT_LEFT, 56, true);
            key(input, 1, KeyEvent.KEYCODE_B, 48, true);
            input.release();
            check(events.equals(Arrays.asList("29:true", "48:true", "48:false", "29:false")), "app-defined Cmd+B must use Ctrl+B, not insert plain b");
            events.clear();
            key(input, 1, KeyEvent.KEYCODE_ALT_LEFT, 56, true);
            key(input, 1, KeyEvent.KEYCODE_SHIFT_LEFT, 42, true);
            key(input, 1, KeyEvent.KEYCODE_Z, 44, true);
            input.release();
            check(events.equals(Arrays.asList("42:true", "EDIT_REDO", "42:false")), "Cmd then Shift then Z must also redo");
        } else if (args[0].equals("switcher")) {
            for (boolean shift : new boolean[]{false, true}) {
                events.clear();
                key(input, 1, KeyEvent.KEYCODE_ALT_LEFT, 56, true);
                if (shift) key(input, 1, KeyEvent.KEYCODE_SHIFT_LEFT, 42, true);
                key(input, 1, KeyEvent.KEYCODE_TAB, 15, true);
                key(input, 1, KeyEvent.KEYCODE_TAB, 15, false);
                input.release();
                String expected = shift ? "APP_SWITCHER_PREVIOUS" : "APP_SWITCHER";
                check(events.contains(expected), "Alt+Tab direction lost");
                check(events.stream().noneMatch(e -> e.startsWith("15:") || e.startsWith("56:") || e.startsWith("125:")), "switcher leaked raw chord");
            }
        } else if (args[0].equals("caps")) {
            key(input, 1, KeyEvent.KEYCODE_CAPS_LOCK, 58, true);
            key(input, 1, KeyEvent.KEYCODE_1, 2, true);
            key(input, 1, KeyEvent.KEYCODE_1, 2, false);
            key(input, 1, KeyEvent.KEYCODE_D, 32, true);
            key(input, 1, KeyEvent.KEYCODE_D, 32, false);
            input.release();
            check(events.equals(Arrays.asList("59:true", "59:false", "WORKSPACE_PREV")), "current KeyBridge Caps+1/D profile missing");
            events.clear();
            key(input, 1, KeyEvent.KEYCODE_UNKNOWN, 184, true);
            key(input, 1, KeyEvent.KEYCODE_UNKNOWN, 184, false);
            check(events.equals(Arrays.asList("WORKSPACE_NEXT")), "already remapped F14 must not be mapped twice");
            events.clear();
            key(input, 1, KeyEvent.KEYCODE_LANGUAGE_SWITCH, 0, true);
            key(input, 1, KeyEvent.KEYCODE_LANGUAGE_SWITCH, 0, false);
            check(events.equals(Arrays.asList("LANGUAGE_SWITCH")), "KeyBridge language switch must reach Linux input");
        } else {
            try { TerminalInput.class.getDeclaredMethod("viewport", int.class, int.class, int.class, int.class)
                .invoke(input, 3840, 2560, 1920, 1280); }
            catch (NoSuchMethodException absent) { input.viewport(3840, 2560); }
            MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(); p.id = 0;
            MotionEvent.PointerCoords c = new MotionEvent.PointerCoords(); c.x = 3839; c.y = 2559;
            input.motion(MotionEvent.obtain(0, 1, MotionEvent.ACTION_HOVER_MOVE, 1,
                new MotionEvent.PointerProperties[]{p}, new MotionEvent.PointerCoords[]{c}, 0, 0, 1, 1, 1, 0, InputDevice.SOURCE_MOUSE, 0));
            check(events.equals(Arrays.asList("1919.0:1279.0:0:false")), "4K edge click must hit the same logical pixel");
            events.clear();
            input.viewport(3840, 2560);
            input.motion(MotionEvent.obtain(0, 1, MotionEvent.ACTION_HOVER_MOVE, 1,
                new MotionEvent.PointerProperties[]{p}, new MotionEvent.PointerCoords[]{c}, 0, 0, 1, 1, 1, 0, InputDevice.SOURCE_MOUSE, 0));
            check(events.equals(Arrays.asList("3839.0:2559.0:0:false")), "returning to original resolution retained scaled coordinates");
        }
        System.out.println("PASS " + args[0]);
    }
}
