package dev.loopy.desktop;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/** Public-API input inventory; OEM device reporting still requires physical-device testing. */
public final class InputDevices implements AutoCloseable {
    public enum Mode { TABLET, KEYBOARD, DESKTOP }

    public interface Listener { void onChanged(Snapshot snapshot); }

    /** Immutable observed facts; names and IDs are diagnostics, never classification heuristics. */
    public static final class DeviceInfo {
        public final int id, sources, keyboardType;
        public final String name;
        public final boolean virtual, enabled;

        public DeviceInfo(int id, String name, int sources, int keyboardType, boolean virtual, boolean enabled) {
            this.id = id;
            this.name = name == null ? "" : name;
            this.sources = sources;
            this.keyboardType = keyboardType;
            this.virtual = virtual;
            this.enabled = enabled;
        }

        private boolean source(int value) { return (sources & value) == value; }
        public boolean isHardwareKeyboard() {
            return enabled && !virtual && source(InputDevice.SOURCE_KEYBOARD)
                && keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC;
        }
        public boolean isHardwarePointer() {
            return enabled && !virtual && (source(InputDevice.SOURCE_MOUSE)
                || source(InputDevice.SOURCE_MOUSE_RELATIVE) || source(InputDevice.SOURCE_TOUCHPAD));
        }
        /** Captured mice can change source; raw touchpad hybrids retain their contact route. */
        public boolean isHardwareMouse() {
            return enabled && !virtual && !source(InputDevice.SOURCE_TOUCHPAD)
                && (source(InputDevice.SOURCE_MOUSE) || source(InputDevice.SOURCE_MOUSE_RELATIVE));
        }
    }

    /** deviceCount includes the full inventory; capability counts exclude virtual/disabled devices. */
    public static final class Snapshot {
        public final Mode mode;
        public final int deviceCount, keyboardCount, pointerCount;
        public final boolean hasKeyboard, hasPointer;
        public final List<DeviceInfo> devices;
        public final List<Integer> deviceIds;

        private Snapshot(Collection<DeviceInfo> inventory) {
            ArrayList<DeviceInfo> copy = new ArrayList<>(inventory);
            ArrayList<Integer> ids = new ArrayList<>();
            int keyboards = 0, pointers = 0;
            for (DeviceInfo device : copy) {
                ids.add(device.id);
                if (device.isHardwareKeyboard()) keyboards++;
                if (device.isHardwarePointer()) pointers++;
            }
            devices = Collections.unmodifiableList(copy);
            deviceIds = Collections.unmodifiableList(ids);
            deviceCount = copy.size();
            keyboardCount = keyboards;
            pointerCount = pointers;
            hasKeyboard = keyboards > 0;
            hasPointer = pointers > 0;
            mode = hasKeyboard ? (hasPointer ? Mode.DESKTOP : Mode.KEYBOARD) : Mode.TABLET;
        }
    }

    /** Pure policy, callable on the host without creating or querying an Android device. */
    public static Snapshot classify(Collection<DeviceInfo> inventory) {
        TreeMap<Integer, DeviceInfo> unique = new TreeMap<>();
        for (DeviceInfo device : inventory) if (device != null) unique.put(device.id, device);
        return new Snapshot(unique.values());
    }

    /** IDs/counts can stay unchanged when a device loses a capability or is disabled. */
    public static boolean lostCapabilities(Snapshot previous, Snapshot current) {
        for (DeviceInfo before : previous.devices) {
            if (!before.isHardwareKeyboard() && !before.isHardwarePointer()) continue;
            DeviceInfo after = null;
            for (DeviceInfo candidate : current.devices) {
                if (candidate.id == before.id) { after = candidate; break; }
            }
            if (after == null || (before.isHardwareKeyboard() && !after.isHardwareKeyboard())
                || (before.isHardwarePointer() && !after.isHardwarePointer())) return true;
        }
        return false;
    }

    /** Preserve other keyboards' holds when a mouse or one keyboard disconnects. */
    public static void releaseLostInput(Snapshot previous, Snapshot current,
            java.util.function.IntConsumer keyboardRelease, Runnable pointerRelease) {
        if (previous == null) return;
        boolean lostPointer = false;
        for (DeviceInfo before : previous.devices) {
            DeviceInfo after = null;
            for (DeviceInfo candidate : current.devices) {
                if (candidate.id == before.id) { after = candidate; break; }
            }
            if (before.isHardwareKeyboard() && (after == null || !after.isHardwareKeyboard()))
                keyboardRelease.accept(before.id);
            if (before.isHardwarePointer() && (after == null || !after.isHardwarePointer()))
                lostPointer = true;
        }
        if (lostPointer) pointerRelease.run();
    }

    private final Object state = new Object();
    private final InputManager manager;
    private final Handler handler;
    private final Listener listener;
    private volatile Snapshot current = classify(Collections.emptyList());
    private boolean closed, registered;
    private final InputManager.InputDeviceListener events = new InputManager.InputDeviceListener() {
        @Override public void onInputDeviceAdded(int deviceId) { refresh(); }
        @Override public void onInputDeviceChanged(int deviceId) { refresh(); }
        @Override public void onInputDeviceRemoved(int deviceId) { refresh(); }
    };

    /** Initial and subsequent notifications run on the main looper. */
    public InputDevices(Context context, Listener listener) {
        this.listener = Objects.requireNonNull(listener, "input listener required");
        Context application = Objects.requireNonNull(context, "context required").getApplicationContext();
        manager = (InputManager) (application == null ? context : application).getSystemService(Context.INPUT_SERVICE);
        handler = new Handler(Looper.getMainLooper());
        try {
            if (manager != null) {
                manager.registerInputDeviceListener(events, handler);
                registered = true;
            }
            refresh();
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public Snapshot current() { return current; }

    /** Refresh always publishes, including removals that leave the mode unchanged. */
    public void refresh() {
        synchronized (state) { if (closed) return; }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(this::refresh);
            return;
        }
        synchronized (state) {
            if (closed) return;
            ArrayList<DeviceInfo> inventory = new ArrayList<>();
            if (manager != null) {
                for (int id : manager.getInputDeviceIds()) {
                    InputDevice device = manager.getInputDevice(id);
                    // A device can disappear between enumeration and descriptor lookup.
                    if (device != null) inventory.add(new DeviceInfo(device.getId(), device.getName(),
                        device.getSources(), device.getKeyboardType(), device.isVirtual(), device.isEnabled()));
                }
            }
            current = classify(inventory);
            listener.onChanged(current);
        }
    }

    @Override public void close() {
        synchronized (state) {
            if (closed) return;
            closed = true;
            handler.removeCallbacksAndMessages(null);
            if (registered) {
                manager.unregisterInputDeviceListener(events);
                registered = false;
            }
        }
    }
}
