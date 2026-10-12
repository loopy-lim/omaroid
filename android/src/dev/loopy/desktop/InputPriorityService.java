package dev.loopy.desktop;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.hardware.input.InputManager;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import java.lang.ref.WeakReference;

/** Visible desktop input ownership, plus selected shortcuts returning from Android apps. */
public final class InputPriorityService extends AccessibilityService {
    private static InputPriorityService connected;
    private static WeakReference<MainActivity> owner = new WeakReference<>(null);
    private static boolean shortcutsSuspended;
    private final KeyCapturePolicy keys = new KeyCapturePolicy();
    private InputManager devices;
    private boolean docked;
    private int configuredSources = -1;
    private final InputManager.InputDeviceListener changes = new InputManager.InputDeviceListener() {
        public void onInputDeviceAdded(int id) { dockChanged(); }
        public void onInputDeviceChanged(int id) {
            InputDevice value = devices == null ? null : devices.getInputDevice(id);
            // Capture can reconfigure a composite mouse while its physical keyboard stays.
            // Capability loss still clears filtered keys even without a visible Activity.
            if (value == null || !new InputDevices.DeviceInfo(id, value.getName(), value.getSources(),
                    value.getKeyboardType(), value.isVirtual(), value.isEnabled()).isHardwareKeyboard()) releaseDevice(id);
            dockChanged();
        }
        public void onInputDeviceRemoved(int id) { releaseDevice(id); dockChanged(); }
    };

    public static boolean enabled() {
        if (connected == null) return false;
        AccessibilityServiceInfo info = connected.getServiceInfo();
        return info != null && (info.flags & AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) != 0
            && (info.getCapabilities() & AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS) != 0;
    }
    public static boolean motionSupported() { return Build.VERSION.SDK_INT >= 34; }
    public static boolean motionEnabled() {
        return connected != null && motionSupported() && connected.configuredSources > 0;
    }

    public static void owner(MainActivity activity, boolean active) {
        owner = new WeakReference<>(active ? activity : null);
        if (connected != null) connected.updateSources();
    }
    static void shortcutsSuspended(boolean value) { shortcutsSuspended = value; }

    @Override protected void onServiceConnected() {
        connected = this;
        devices = getSystemService(InputManager.class);
        if (devices != null) devices.registerInputDeviceListener(changes, new Handler(getMainLooper()));
        docked = hasDock();
        updateSources();
        MainActivity activity = owner.get();
        if (activity != null) activity.refreshInputPriority();
    }
    private void updateSources() {
        MainActivity activity = owner.get();
        int sources = 0;
        if (InputTargetPolicy.builtin(NativeTermuxBridge.nativeInputOwner(this))
                && motionSupported() && activity != null && activity.activeFullSurface()) {
            // Mouse events must reach the View, even without pointer capture, so
            // Android resolves TYPE_NULL instead of drawing a second cursor.
            // Raw touchpad contacts keep their independent accessibility route.
            sources = InputDevice.SOURCE_TOUCHPAD;
        }
        if (configuredSources == sources) return;
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return;
        info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        if (Build.VERSION.SDK_INT >= 34) {
            // Generic motion ownership removes events from Android views. Claim it
            // only while Linux fills the screen; visible Android controls keep delivery.
            // Never request touchscreen ownership: tablet touch stays with Android.
            info.setMotionEventSources(sources);
        }
        setServiceInfo(info);
        configuredSources = sources;
    }
    static void refreshSources() { if (connected != null) connected.updateSources(); }
    @Override protected boolean onKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN && event.getAction() != KeyEvent.ACTION_UP) return false;
        MainActivity activity = owner.get();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean held = keys.held(event.getDeviceId(), event.getKeyCode());
        InputDevice device = event.getDevice();
        // Soft IME text uses InputConnection. Do not steal its synthetic key stream.
        if (!held && (device == null || device.isVirtual())) return false;
        InputTargetPolicy.KeyTarget target = InputTargetPolicy.key(NativeTermuxBridge.nativeInputOwner(this),
            down && !held && event.getRepeatCount() == 0,
            event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE && event.isCtrlPressed() && event.isAltPressed());
        if (target != InputTargetPolicy.KeyTarget.BUILTIN) {
            if (target == InputTargetPolicy.KeyTarget.NATIVE_CONTROLS) {
                try {
                    startActivity(new android.content.Intent(this, NativeDesktopActivity.class)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                    return keys.capture(event.getDeviceId(), event.getKeyCode(), true, true, true);
                } catch (RuntimeException unavailable) { return false; }
            }
            // Consume only a key pair already captured before handoff. New native
            // modifiers/chords pass intact, and a retained Activity cannot route them.
            return keys.capture(event.getDeviceId(), event.getKeyCode(), down, false, false);
        }
        if (activity == null && down && !held && globalShortcut(event))
            return keys.capture(event.getDeviceId(), event.getKeyCode(), true, true, true);
        boolean handled = activity != null && (down || held) && activity.routeCapturedKey(event);
        return keys.capture(event.getDeviceId(), event.getKeyCode(), down, activity != null, handled);
    }
    @Override public void onMotionEvent(MotionEvent event) {
        if (!InputTargetPolicy.builtin(NativeTermuxBridge.nativeInputOwner(this))) return;
        MainActivity activity = owner.get();
        if (activity == null) return;
        // Ignore in-flight mouse samples from the previous source configuration.
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)
                || event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) return;
        activity.routeCapturedMotion(event);
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    private void releaseDevice(int id) {
        keys.clearDevice(id);
        MainActivity activity = owner.get();
        if (activity != null) activity.terminalSurface().releaseDevice(id);
    }
    private boolean hasDock() {
        if (devices == null) return false;
        for (int id : devices.getInputDeviceIds()) {
            InputDevice value = devices.getInputDevice(id);
            if (value == null) continue;
            InputDevices.DeviceInfo observed = new InputDevices.DeviceInfo(id, value.getName(), value.getSources(),
                value.getKeyboardType(), value.isVirtual(), value.isEnabled());
            if (observed.isHardwareKeyboard() || observed.isHardwarePointer()) return true;
        }
        return false;
    }
    private void dockChanged() {
        boolean current = hasDock(), previous = docked; docked = current;
        if (!InputTargetPolicy.builtin(NativeTermuxBridge.nativeInputOwner(this))) return;
        if (current == previous || DesktopPreferences.mode(this) != ModePolicy.Choice.AUTO) return;
        // The Activity's inventory listener owns undock/display intent. Its previous
        // snapshot may still be stale if this service receives the device callback first.
        if (!current) return;
        // An enabled AccessibilityService can bring its configured desktop forward.
        // A normal background Activity/foreground service cannot bypass Android's launch policy.
        startActivity(new android.content.Intent(this, MainActivity.class)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
    }
    private boolean globalShortcut(KeyEvent event) {
        if (shortcutsSuspended) return false;
        DesktopSessionService runtime = DesktopSessionService.current();
        if (runtime == null || !runtime.running() || !runtime.profile().isDesktop()
            || DesktopPreferences.mode(this) == ModePolicy.Choice.TABLET) return false;
        InputSettings.Modifier modifier = InputSettings.load(this).modifier;
        int key = event.getKeyCode();
        if (modifier == InputSettings.Modifier.META && (key == KeyEvent.KEYCODE_META_LEFT || key == KeyEvent.KEYCODE_META_RIGHT)) return true;
        boolean chord = modifier == InputSettings.Modifier.META ? event.isMetaPressed()
            : modifier == InputSettings.Modifier.ALT ? event.isAltPressed() : event.isCtrlPressed() && event.isAltPressed();
        if (!chord) return false;
        String action;
        if (key == KeyEvent.KEYCODE_SPACE) action = "launcher";
        else if (key == KeyEvent.KEYCODE_TAB) action = "overview";
        else if (key == KeyEvent.KEYCODE_COMMA) action = "settings";
        else if (key >= KeyEvent.KEYCODE_1 && key <= KeyEvent.KEYCODE_9) action = "workspace:" + (key - KeyEvent.KEYCODE_1 + 1);
        else return false;
        startActivity(new android.content.Intent(this, MainActivity.class).putExtra("desktop_action", action)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        return true;
    }
    @Override public void onInterrupt() {
        MainActivity activity = owner.get();
        if (activity != null) activity.terminalSurface().releaseInput();
        owner = new WeakReference<>(null);
        updateSources();
    }
    @Override public void onDestroy() {
        if (connected == this) connected = null;
        MainActivity activity = owner.get();
        if (activity != null) {
            activity.terminalSurface().releaseInput();
            activity.refreshInputPriority();
        }
        if (devices != null) devices.unregisterInputDeviceListener(changes);
        keys.clear();
        super.onDestroy();
    }
}
