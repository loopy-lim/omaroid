package android.hardware.input;

import android.os.Handler;
import android.view.InputDevice;
import java.util.LinkedHashMap;
import java.util.Map;

/** Host fixture dispatches real observer callbacks after changing its inventory. */
public final class InputManager {
    public interface InputDeviceListener {
        void onInputDeviceAdded(int deviceId);
        void onInputDeviceChanged(int deviceId);
        void onInputDeviceRemoved(int deviceId);
    }
    private final Map<Integer, InputDevice> devices = new LinkedHashMap<>();
    private InputDeviceListener listener;
    public int registrations, unregistrations;
    public Handler callbackHandler;
    public InputDeviceListener lastRegisteredListener;
    public int[] getInputDeviceIds() {
        int[] ids = new int[devices.size()];
        int index = 0;
        for (int id : devices.keySet()) ids[index++] = id;
        return ids;
    }
    public InputDevice getInputDevice(int id) { return devices.get(id); }
    public void registerInputDeviceListener(InputDeviceListener value, Handler handler) {
        listener = value; lastRegisteredListener = value; callbackHandler = handler; registrations++;
    }
    public void unregisterInputDeviceListener(InputDeviceListener value) {
        if (listener == value) listener = null;
        unregistrations++;
    }
    public void add(InputDevice device) {
        devices.put(device.getId(), device);
        if (listener != null) listener.onInputDeviceAdded(device.getId());
    }
    public void change(InputDevice device) {
        devices.put(device.getId(), device);
        if (listener != null) listener.onInputDeviceChanged(device.getId());
    }
    public void remove(int id) {
        devices.remove(id);
        if (listener != null) listener.onInputDeviceRemoved(id);
    }
}
