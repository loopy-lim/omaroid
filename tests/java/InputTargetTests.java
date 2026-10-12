package dev.loopy.desktop;

import android.content.SharedPreferences;
import android.hardware.input.InputManager;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/** Real accessibility dispatch must respect an explicit native desktop handoff. */
public final class InputTargetTests {
    private static final int CTRL_ALT = 0x1002;
    public static void main(String[] args) {
        switch (args[0]) {
            case "chords": nativeChordsPass(); break;
            case "dock": nativeDockDoesNotStealFocus(); break;
            case "emergency": nativeEmergencyIsBalanced(); break;
            case "late": lateBuiltinReleaseDoesNotLeak(); break;
            case "failed": failedReturnDoesNotConsumeEscape(); break;
            case "builtin": builtinShortcutsStillWork(); break;
            default: throw new AssertionError("unknown case");
        }
        System.out.println("PASS input target " + args[0]);
    }
    private static InputPriorityService service(boolean nativeOwner) {
        NativeTermuxBridge.nativeOwner = nativeOwner;
        DesktopSessionService.session = new DesktopSessionService();
        InputPriorityService.owner(null, false);
        InputPriorityService service = new InputPriorityService();
        service.preferences = new Preferences("CTRL_ALT");
        service.onServiceConnected(); return service;
    }
    private static void nativeChordsPass() {
        InputPriorityService service = service(true);
        for (String modifier : new String[]{"CTRL_ALT", "META", "ALT"}) {
            service.preferences = new Preferences(modifier);
            int meta = modifier.equals("META") ? 0x10000 : modifier.equals("ALT") ? 2 : CTRL_ALT;
            for (int code : new int[]{KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_COMMA,
                    KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_CTRL_LEFT,
                    KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_META_LEFT}) {
                require(!service.onKeyEvent(key(0, code, meta, 0, 3)), "native DOWN stolen: " + modifier + "/" + code);
                require(!service.onKeyEvent(key(1, code, meta, 0, 3)), "native UP stolen: " + modifier + "/" + code);
            }
        }
        require(service.startedActivities == 0, "native shortcuts brought builtin Sway forward");
        service.onDestroy();
    }
    private static void nativeDockDoesNotStealFocus() {
        InputPriorityService service = service(true);
        InputManager devices = service.getSystemService(InputManager.class);
        devices.add(keyboard());
        require(service.startedActivities == 0, "AUTO dock stole native desktop focus");
        NativeTermuxBridge.nativeOwner = false;
        devices.change(keyboard());
        require(service.startedActivities == 0, "handoff lost its latest dock snapshot");
        devices.remove(3); devices.add(keyboard());
        require(service.startedActivities == 1 && service.lastActivity.target == MainActivity.class,
            "explicit builtin return did not restore genuine AUTO redock");
        service.onDestroy();
    }
    private static void nativeEmergencyIsBalanced() {
        InputPriorityService service = service(true);
        DesktopSessionService.session = null; // Native return must work without any builtin Linux session.
        require(!service.onKeyEvent(key(0, KeyEvent.KEYCODE_CTRL_LEFT, 0x1000, 0, 3)), "Ctrl DOWN stolen");
        require(!service.onKeyEvent(key(0, KeyEvent.KEYCODE_ALT_LEFT, CTRL_ALT, 0, 3)), "Alt DOWN stolen");
        require(!service.onKeyEvent(key(0, KeyEvent.KEYCODE_ESCAPE, 2, 0, 3)), "Alt+Escape was treated as emergency");
        require(!service.onKeyEvent(key(1, KeyEvent.KEYCODE_ESCAPE, 2, 0, 3)), "unhandled Escape UP stolen");
        require(service.onKeyEvent(key(0, KeyEvent.KEYCODE_ESCAPE, CTRL_ALT, 0, 3)), "native emergency DOWN not handled");
        require(service.lastActivity.target == NativeDesktopActivity.class && service.lastActivity.extras.isEmpty(),
            "native emergency must open native controls without a builtin action");
        require(service.onKeyEvent(key(0, KeyEvent.KEYCODE_ESCAPE, CTRL_ALT, 1, 3)), "captured emergency repeat leaked");
        require(service.startedActivities == 1, "emergency repeat reopened controls");
        require(!service.onKeyEvent(key(1, KeyEvent.KEYCODE_ESCAPE, 0, 0, 9)), "other device release was consumed");
        require(service.onKeyEvent(key(1, KeyEvent.KEYCODE_ESCAPE, 0, 0, 3)), "emergency UP leaked into X11");
        require(!service.onKeyEvent(key(1, KeyEvent.KEYCODE_ESCAPE, 0, 0, 3)), "emergency UP consumed twice");
        require(!service.onKeyEvent(key(1, KeyEvent.KEYCODE_ALT_LEFT, 0x1000, 0, 3)), "Alt UP stolen");
        require(!service.onKeyEvent(key(1, KeyEvent.KEYCODE_CTRL_LEFT, 0, 0, 3)), "Ctrl UP stolen");
        require(NativeTermuxBridge.nativeOwner, "native controls return cleared native ownership");
        require(!service.onKeyEvent(key(0, KeyEvent.KEYCODE_ESCAPE, CTRL_ALT, 2, 3)), "orphan repeat launched emergency");
        require(service.startedActivities == 1, "orphan repeat reopened controls");
        service.onDestroy();
    }
    private static void lateBuiltinReleaseDoesNotLeak() {
        InputPriorityService service = service(false);
        MainActivity builtin = new MainActivity(); builtin.fullSurface = true;
        InputPriorityService.owner(builtin, true);
        require(service.onKeyEvent(key(0, 29, 0, 0, 3)), "fixture builtin DOWN not captured");
        NativeTermuxBridge.nativeOwner = true;
        InputPriorityService.refreshSources();
        require(service.getServiceInfo().getMotionEventSources() == 0, "stale builtin owner retained native pointer subscription");
        int count = builtin.keyEvents;
        require(!service.onKeyEvent(key(0, 30, 0, 0, 3)), "stale builtin owner stole native key");
        require(service.onKeyEvent(key(1, 29, 0, 0, 3)), "previous builtin DOWN leaked its UP into X11");
        require(!service.onKeyEvent(key(1, 29, 0, 0, 3)), "previous builtin UP consumed twice");
        require(builtin.keyEvents == count, "native key was routed back into builtin Linux");
        MotionEvent.PointerProperties property = new MotionEvent.PointerProperties(); property.id = 0;
        MotionEvent event = MotionEvent.obtain(0, 1, MotionEvent.ACTION_HOVER_MOVE, 1,
            new MotionEvent.PointerProperties[]{property}, new MotionEvent.PointerCoords[]{new MotionEvent.PointerCoords()},
            0, 0, 1, 1, 3, 0, InputDevice.SOURCE_MOUSE, 0);
        service.onMotionEvent(event);
        require(builtin.motionEvents == 0, "in-flight native mouse event reached stale builtin owner");
        service.onDestroy();
    }
    private static void failedReturnDoesNotConsumeEscape() {
        InputPriorityService service = service(true); service.failLaunch = true;
        require(!service.onKeyEvent(key(0, KeyEvent.KEYCODE_ESCAPE, CTRL_ALT, 0, 3)), "failed return swallowed Escape DOWN");
        require(!service.onKeyEvent(key(1, KeyEvent.KEYCODE_ESCAPE, 0, 0, 3)), "failed return swallowed Escape UP");
        require(service.startedActivities == 0 && NativeTermuxBridge.nativeOwner, "failed return changed the input owner");
        service.onDestroy();
    }
    private static void builtinShortcutsStillWork() {
        InputPriorityService service = service(false);
        require(service.onKeyEvent(key(0, KeyEvent.KEYCODE_SPACE, CTRL_ALT, 0, 3)), "builtin launcher DOWN lost");
        require(service.lastActivity.target == MainActivity.class
            && "launcher".equals(service.lastActivity.extras.get("desktop_action")), "builtin launcher intent changed");
        require(service.onKeyEvent(key(1, KeyEvent.KEYCODE_SPACE, 0, 0, 3)), "builtin launcher UP unbalanced");
        require(service.onKeyEvent(key(0, KeyEvent.KEYCODE_1, CTRL_ALT, 0, 3)), "builtin workspace DOWN lost");
        require("workspace:1".equals(service.lastActivity.extras.get("desktop_action")), "builtin workspace intent changed");
        require(service.onKeyEvent(key(1, KeyEvent.KEYCODE_1, 0, 0, 3)), "builtin workspace UP unbalanced");
        service.onDestroy();
    }
    private static KeyEvent key(int action, int code, int meta, int repeat, int device) {
        return new KeyEvent(action, code, meta, repeat, device);
    }
    private static InputDevice keyboard() { return new InputDevice(3, "keyboard", InputDevice.SOURCE_KEYBOARD, 2, false, true); }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static final class Preferences implements SharedPreferences {
        private final String modifier;
        Preferences(String value) { modifier = value; }
        public String getString(String key, String fallback) {
            return key.equals("mode") ? "AUTO" : key.equals("modifier") ? modifier : fallback;
        }
        public boolean getBoolean(String key, boolean fallback) { return fallback; }
        public float getFloat(String key, float fallback) { return fallback; }
        public Editor edit() { throw new UnsupportedOperationException("read-only settings fixture"); }
    }
}
