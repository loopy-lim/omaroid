package dev.loopy.desktop;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.SharedPreferences;
import android.hardware.input.InputManager;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/** Execute the real accessibility source decision without an Android device or Binder. */
public final class MotionOwnershipTests {
    public static void main(String[] args) {
        InputPriorityService service = new InputPriorityService(); service.onServiceConnected();
        MainActivity activity = new MainActivity();
        InputPriorityService.owner(activity, true);
        require(service.getServiceInfo().getMotionEventSources() == 0,
            "visible Android controls must keep mouse/trackpad delivery");
        int updates = service.configurations;
        for (int i = 0; i < 20; i++) InputPriorityService.owner(activity, true);
        require(service.configurations == updates, "unchanged ownership must not reconfigure Binder every poll");
        require((service.getServiceInfo().flags & AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) != 0,
            "keyboard filtering must remain active while Android controls are visible");
        require(service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, 29)), "focused physical key down was lost");
        require(service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, 29)), "focused physical key up was lost");
        require(activity.keyEvents == 2, "keyboard events stopped reaching the desktop");
        service.preferences = new AutomaticPreferences();
        InputManager inventory = service.getSystemService(InputManager.class);
        inventory.add(new InputDevice(3, "composite keyboard/mouse", InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE,
            InputDevice.KEYBOARD_TYPE_ALPHABETIC, false, true));
        require(service.startedActivities == 1, "real automatic dock did not bring configured desktop forward");
        require(service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, 29)), "composite keyboard modifier DOWN lost");
        int beforeSourceChange = activity.keyEvents;
        inventory.change(new InputDevice(3, "captured composite keyboard/mouse", InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE_RELATIVE,
            InputDevice.KEYBOARD_TYPE_ALPHABETIC, false, true));
        require(service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, 29)),
            "capture descriptor change cleared the accessibility key pair before its UP");
        require(activity.keyEvents == beforeSourceChange + 1,
            "capture descriptor change prevented the held modifier UP from reaching Linux");
        require(service.startedActivities == 1, "capture descriptor change retriggered automatic dock");
        require(activity.terminalSurface().deviceReleases == 0, "capture source-only change released keyboard holds");
        InputDevice[] losses = {
            new InputDevice(3, "disabled composite", InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE_RELATIVE, 2, false, false),
            new InputDevice(3, "virtual composite", InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE_RELATIVE, 2, true, true),
            new InputDevice(3, "mouse without keyboard", InputDevice.SOURCE_MOUSE_RELATIVE, 0, false, true),
            new InputDevice(3, "non-alphabetic composite", InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE_RELATIVE, 1, false, true)
        };
        for (int i = 0; i < losses.length; i++) {
            inventory.change(new InputDevice(3, "physical composite", InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE_RELATIVE, 2, false, true));
            require(service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, 29)), "capability loss fixture modifier DOWN lost");
            int beforeLoss = activity.keyEvents;
            inventory.change(losses[i]);
            require(activity.terminalSurface().deviceReleases == i + 1,
                "keyboard capability loss must release guest holds before the Activity observer runs: " + losses[i].getName());
            require(!service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, 29)) && activity.keyEvents == beforeLoss,
                "keyboard capability loss retained a stale accessibility key pair: " + losses[i].getName());
        }
        int launchesBeforeUndock = service.startedActivities;
        inventory.remove(3);
        require(activity.modeSelections == 0 && service.startedActivities == launchesBeforeUndock,
            "service undock read the Activity's stale inventory instead of leaving transition handling to its observer");
        activity.fullSurface = true; InputPriorityService.owner(activity, true);
        require(service.getServiceInfo().getMotionEventSources() == InputDevice.SOURCE_TOUCHPAD,
            "normal mouse must reach the View so Android can resolve the hidden pointer icon");
        activity.terminalSurface().pointerCaptured = true;
        InputPriorityService.owner(activity, true);
        require(service.getServiceInfo().getMotionEventSources() == InputDevice.SOURCE_TOUCHPAD,
            "captured mouse must be delivered once through the focused View while raw touchpad stays accessible");
        service.onMotionEvent(motion(InputDevice.SOURCE_MOUSE));
        require(activity.motionEvents == 0, "in-flight absolute mouse event must not duplicate captured relative input");
        service.onMotionEvent(motion(InputDevice.SOURCE_TOUCHPAD));
        require(activity.motionEvents == 1, "mouse capture must retain raw touchpad accessibility delivery");
        activity.terminalSurface().pointerCaptured = false;
        InputPriorityService.owner(activity, true);
        updates = service.configurations;
        for (int i = 0; i < 20; i++) InputPriorityService.owner(activity, true);
        require(service.configurations == updates, "stable fullscreen must not reconfigure Binder every poll");
        activity.fullSurface = false; InputPriorityService.owner(activity, true);
        require(service.getServiceInfo().getMotionEventSources() == 0,
            "Back/error/terminal chrome must immediately return pointer ownership to Android");
        activity.fullSurface = true; InputPriorityService.owner(activity, true);
        InputPriorityService.owner(activity, false);
        require(service.getServiceInfo().getMotionEventSources() == 0, "focus loss must clear claimed motion sources");
        InputPriorityService.owner(activity, true);
        require(service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, 29)), "interrupt fixture key was not captured");
        int routed = activity.keyEvents;
        int interruptedReleases = activity.terminalSurface().inputReleases;
        service.onInterrupt();
        require(activity.terminalSurface().inputReleases == interruptedReleases + 1,
            "accessibility interruption must release guest input");
        require(service.getServiceInfo().getMotionEventSources() == 0 && !InputPriorityService.motionEnabled(),
            "accessibility interruption retained motion ownership");
        require(service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, 29)),
            "interruption must keep a captured key pair balanced for Android");
        require(!service.onKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, 30)) && activity.keyEvents == routed,
            "interruption must pass new keys to Android until the desktop reacquires ownership");
        InputPriorityService.owner(activity, true);
        int releases = activity.terminalSurface().inputReleases;
        int refreshes = activity.priorityRefreshes;
        service.onDestroy();
        require(activity.terminalSurface().inputReleases == releases + 1,
            "accessibility disconnect must release guest keys and pointer buttons");
        require(activity.priorityRefreshes == refreshes + 1 && !InputPriorityService.enabled(),
            "accessibility disconnect must refresh focused fallback delivery immediately");
        InputPriorityService reconnected = new InputPriorityService(); reconnected.onServiceConnected();
        require(activity.priorityRefreshes == refreshes + 2 && InputPriorityService.enabled(),
            "accessibility reconnection must refresh desktop delivery immediately");
        reconnected.onDestroy();
        System.out.println("PASS motion ownership: controls, fullscreen, keyboard pairs, focus loss, and stable polling");
    }
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static MotionEvent motion(int source) {
        MotionEvent.PointerProperties property = new MotionEvent.PointerProperties(); property.id = 0;
        return MotionEvent.obtain(0, 1, MotionEvent.ACTION_HOVER_MOVE, 1,
            new MotionEvent.PointerProperties[]{property}, new MotionEvent.PointerCoords[]{new MotionEvent.PointerCoords()},
            0, 0, 1, 1, 3, 0, source, 0);
    }
    private static final class AutomaticPreferences implements SharedPreferences {
        public String getString(String key, String fallback) { return key.equals("mode") ? "AUTO" : fallback; }
        public boolean getBoolean(String key, boolean fallback) { return fallback; }
        public float getFloat(String key, float fallback) { return fallback; }
        public Editor edit() { throw new UnsupportedOperationException("read-only fixture preferences"); }
    }
}
