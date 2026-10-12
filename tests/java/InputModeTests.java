import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Looper;
import android.view.InputDevice;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Pure classification and observer lifecycle tests; no device compatibility claim. */
public final class InputModeTests {
    private static Class<?> observer, descriptor, listener;
    private static Constructor<?> describe;
    private static Method classify;
    private static int scenarios;

    public static void main(String[] args) throws Exception {
        try {
            observer = Class.forName("dev.loopy.desktop.InputDevices");
            descriptor = Class.forName("dev.loopy.desktop.InputDevices$DeviceInfo");
            listener = Class.forName("dev.loopy.desktop.InputDevices$Listener");
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("input mode policy and observer are not implemented", missing);
        }
        describe = descriptor.getConstructor(int.class, String.class, int.class, int.class, boolean.class, boolean.class);
        classify = observer.getMethod("classify", Collection.class);
        defaultTablet();
        characterKeyboard();
        keyboardAndPointer();
        touchpadHybrid();
        excludeVirtualAndDisabled();
        excludeGenericSources();
        pointerAlone();
        immutableInventory();
        duplicateDeviceId();
        initiallyConnectedKeyboard();
        observerChangesAndRemoval();
        sameModeInventoryChange();
        observerCloses();
        absentService();
        sameIdKeyboardDisabled();
        sameIdPointerSourceLost();
        capturedMouseKeepsHardwareCapabilities();
        mouseCaptureExcludesRawTouchpads();
        System.out.println("PASS input modes: " + scenarios + " scenarios (host policy/lifecycle fixtures)");
    }

    private static Object device(int id, int sources, int keyboardType, boolean virtual, boolean enabled) throws Exception {
        return describe.newInstance(id, "device-" + id, sources, keyboardType, virtual, enabled);
    }
    private static Object snapshot(Object... devices) throws Exception {
        return classify.invoke(null, java.util.Arrays.asList(devices));
    }
    private static Object field(Object value, String name) throws Exception {
        return value.getClass().getField(name).get(value);
    }
    private static void expect(Object value, String mode, int keyboards, int pointers, int count) throws Exception {
        require(mode.equals(field(value, "mode").toString()), "mode should be " + mode);
        require((int) field(value, "keyboardCount") == keyboards, "keyboard count incorrect");
        require((int) field(value, "pointerCount") == pointers, "pointer count incorrect");
        require((int) field(value, "deviceCount") == count, "connected inventory count incorrect");
    }
    private static void defaultTablet() throws Exception {
        expect(snapshot(), "TABLET", 0, 0, 0); scenarios++;
    }
    private static void characterKeyboard() throws Exception {
        expect(snapshot(device(1, InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC, false, true)), "KEYBOARD", 1, 0, 1);
        scenarios++;
    }
    private static void keyboardAndPointer() throws Exception {
        Object keyboard = device(1, InputDevice.SOURCE_KEYBOARD, 2, false, true);
        Object mouse = device(2, InputDevice.SOURCE_MOUSE, 0, false, true);
        expect(snapshot(keyboard, mouse), "DESKTOP", 1, 1, 2); scenarios++;
    }
    private static void touchpadHybrid() throws Exception {
        expect(snapshot(device(1, InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_TOUCHPAD, 2, false, true)), "DESKTOP", 1, 1, 1);
        scenarios++;
    }
    private static void excludeVirtualAndDisabled() throws Exception {
        expect(snapshot(device(-1, InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE, 2, true, true),
            device(2, InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_TOUCHPAD, 2, false, false)), "TABLET", 0, 0, 2);
        scenarios++;
    }
    private static void excludeGenericSources() throws Exception {
        expect(snapshot(device(1, InputDevice.SOURCE_KEYBOARD, 1, false, true),
            device(2, InputDevice.SOURCE_TOUCHSCREEN, 0, false, true),
            device(3, 0x00000003, 2, false, true)), "TABLET", 0, 0, 3);
        scenarios++;
    }
    private static void pointerAlone() throws Exception {
        expect(snapshot(device(1, InputDevice.SOURCE_MOUSE, 0, false, true)), "TABLET", 0, 1, 1); scenarios++;
    }
    private static void immutableInventory() throws Exception {
        List<Object> original = new ArrayList<>();
        original.add(device(9, InputDevice.SOURCE_KEYBOARD, 2, false, true));
        Object saved = classify.invoke(null, original);
        original.clear();
        expect(saved, "KEYBOARD", 1, 0, 1);
        try { ((List<?>) field(saved, "devices")).clear(); throw new AssertionError("mutable devices list"); }
        catch (UnsupportedOperationException expected) { }
        try { ((List<?>) field(saved, "deviceIds")).clear(); throw new AssertionError("mutable device ID list"); }
        catch (UnsupportedOperationException expected) { }
        scenarios++;
    }
    private static void duplicateDeviceId() throws Exception {
        expect(snapshot(device(1, InputDevice.SOURCE_KEYBOARD, 2, false, true),
            device(1, InputDevice.SOURCE_KEYBOARD, 2, false, true)), "KEYBOARD", 1, 0, 1);
        scenarios++;
    }
    private static Object observe(InputManager manager, List<Object> received) throws Exception {
        Object callback = Proxy.newProxyInstance(listener.getClassLoader(), new Class<?>[]{listener}, (proxy, method, values) -> {
            if (method.getName().equals("onChanged")) received.add(values[0]);
            return null;
        });
        return observer.getConstructor(Context.class, listener).newInstance(new Context(manager), callback);
    }
    private static void initiallyConnectedKeyboard() throws Exception {
        InputManager manager = new InputManager();
        manager.add(new InputDevice(7, "already connected", InputDevice.SOURCE_KEYBOARD, 2, false, true));
        List<Object> received = new ArrayList<>();
        Object value = observe(manager, received);
        expect(received.get(0), "KEYBOARD", 1, 0, 1);
        require(field(((List<?>) field(received.get(0), "devices")).get(0), "name").equals("already connected"), "reported device name lost");
        observer.getMethod("close").invoke(value);
        scenarios++;
    }
    private static void observerChangesAndRemoval() throws Exception {
        InputManager manager = new InputManager();
        List<Object> received = new ArrayList<>();
        Object value = observe(manager, received);
        expect(received.get(0), "TABLET", 0, 0, 0);
        require(manager.callbackHandler.looper == Looper.getMainLooper(), "events must target main looper");
        manager.add(new InputDevice(7, "hardware keyboard", InputDevice.SOURCE_KEYBOARD, 2, false, true));
        expect(received.get(1), "KEYBOARD", 1, 0, 1);
        manager.change(new InputDevice(7, "keyboard touchpad", InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_TOUCHPAD, 2, false, true));
        expect(received.get(2), "DESKTOP", 1, 1, 1);
        manager.remove(7);
        expect(received.get(3), "TABLET", 0, 0, 0);
        require(((List<?>) field(received.get(2), "deviceIds")).contains(7), "old snapshot must preserve removed ID");
        require(((List<?>) field(received.get(3), "deviceIds")).isEmpty(), "new snapshot must remove ID");
        observer.getMethod("close").invoke(value);
        scenarios++;
    }
    private static void sameModeInventoryChange() throws Exception {
        InputManager manager = new InputManager();
        List<Object> received = new ArrayList<>();
        Object value = observe(manager, received);
        manager.add(new InputDevice(7, "first keyboard", InputDevice.SOURCE_KEYBOARD, 2, false, true));
        manager.add(new InputDevice(8, "second keyboard", InputDevice.SOURCE_KEYBOARD, 2, false, true));
        manager.remove(7);
        expect(received.get(2), "KEYBOARD", 2, 0, 2);
        expect(received.get(3), "KEYBOARD", 1, 0, 1);
        require(!((List<?>) field(received.get(3), "deviceIds")).contains(7), "same-mode removal was suppressed");
        observer.getMethod("close").invoke(value);
        scenarios++;
    }
    private static void observerCloses() throws Exception {
        InputManager manager = new InputManager();
        List<Object> received = new ArrayList<>();
        Object value = observe(manager, received);
        observer.getMethod("close").invoke(value);
        observer.getMethod("close").invoke(value);
        manager.add(new InputDevice(1, "keyboard", InputDevice.SOURCE_KEYBOARD, 2, false, true));
        observer.getMethod("refresh").invoke(value);
        manager.lastRegisteredListener.onInputDeviceChanged(1);
        require(manager.registrations == 1 && manager.unregistrations == 1, "close must unregister exactly once");
        require(received.size() == 1, "closed observer must not publish queued or new callbacks");
        scenarios++;
    }
    private static void absentService() throws Exception {
        List<Object> received = new ArrayList<>();
        Object value = observe(null, received);
        expect(received.get(0), "TABLET", 0, 0, 0);
        observer.getMethod("close").invoke(value);
        scenarios++;
    }
    private static boolean lostCapabilities(Object previous, Object current) throws Exception {
        try {
            Method lost = observer.getMethod("lostCapabilities", previous.getClass(), current.getClass());
            return (boolean) lost.invoke(null, previous, current);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("input capability loss policy is not implemented", missing);
        }
    }
    private static void sameIdKeyboardDisabled() throws Exception {
        Object previous = snapshot(device(7, InputDevice.SOURCE_KEYBOARD, 2, false, true),
            device(8, InputDevice.SOURCE_KEYBOARD, 2, false, false));
        Object current = snapshot(device(7, InputDevice.SOURCE_KEYBOARD, 2, false, false),
            device(8, InputDevice.SOURCE_KEYBOARD, 2, false, true));
        expect(previous, "KEYBOARD", 1, 0, 2);
        expect(current, "KEYBOARD", 1, 0, 2);
        require(field(previous, "deviceIds").equals(field(current, "deviceIds")), "fixture must preserve IDs");
        require(lostCapabilities(previous, current), "same-ID disabled keyboard must release its held keys even when another keyboard takes over");
        require(!lostCapabilities(previous, previous), "unchanged keyboard inventory must not release input");
        Object added = snapshot(device(7, InputDevice.SOURCE_KEYBOARD, 2, false, true),
            device(8, InputDevice.SOURCE_KEYBOARD, 2, false, true));
        require(!lostCapabilities(previous, added), "adding a keyboard must not release existing input");
        scenarios++;
    }
    private static void sameIdPointerSourceLost() throws Exception {
        Object previous = snapshot(device(7, InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_TOUCHPAD, 2, false, true),
            device(8, InputDevice.SOURCE_MOUSE, 0, false, true));
        Object current = snapshot(device(7, InputDevice.SOURCE_KEYBOARD, 2, false, true),
            device(8, InputDevice.SOURCE_MOUSE, 0, false, true));
        expect(previous, "DESKTOP", 1, 2, 2);
        expect(current, "DESKTOP", 1, 1, 2);
        require(field(previous, "deviceIds").equals(field(current, "deviceIds")), "fixture must preserve pointer ID");
        require(lostCapabilities(previous, current), "same-ID loss of pointer source must release held buttons");
        require(!lostCapabilities(current, previous), "restoring pointer source must not release input");
        scenarios++;
    }
    private static void capturedMouseKeepsHardwareCapabilities() throws Exception {
        Object mouse = device(8, InputDevice.SOURCE_MOUSE, 0, false, true);
        Object relative = device(8, InputDevice.SOURCE_MOUSE_RELATIVE, 0, false, true);
        expect(snapshot(relative), "TABLET", 0, 1, 1);
        Object keyboard = device(7, InputDevice.SOURCE_KEYBOARD, 2, false, true);
        expect(snapshot(keyboard, relative), "DESKTOP", 1, 1, 2);
        Object absoluteInventory = snapshot(keyboard, mouse), capturedInventory = snapshot(keyboard, relative);
        require(!lostCapabilities(absoluteInventory, capturedInventory), "capture source change was treated as mouse detach");
        require(!lostCapabilities(capturedInventory, absoluteInventory), "capture release was treated as mouse detach");
        expect(snapshot(device(8, InputDevice.SOURCE_MOUSE_RELATIVE, 0, true, true),
            device(9, InputDevice.SOURCE_MOUSE_RELATIVE, 0, false, false)), "TABLET", 0, 0, 2);
        scenarios++;
    }
    private static boolean mouseCapture(Object device) throws Exception {
        try { return (boolean) descriptor.getMethod("isHardwareMouse").invoke(device); }
        catch (NoSuchMethodException missing) { throw new AssertionError("capture-safe hardware mouse classification is missing", missing); }
    }
    private static void mouseCaptureExcludesRawTouchpads() throws Exception {
        require(mouseCapture(device(8, InputDevice.SOURCE_MOUSE, 0, false, true)), "absolute hardware mouse cannot capture");
        require(mouseCapture(device(8, InputDevice.SOURCE_MOUSE_RELATIVE, 0, false, true)), "captured hardware mouse lost eligibility");
        require(!mouseCapture(device(8, InputDevice.SOURCE_TOUCHPAD, 0, false, true)), "raw touchpad must not capture by default");
        require(!mouseCapture(device(8, InputDevice.SOURCE_MOUSE | InputDevice.SOURCE_TOUCHPAD, 0, false, true)), "hybrid raw touchpad must retain accessibility contacts");
        require(!mouseCapture(device(8, InputDevice.SOURCE_MOUSE_RELATIVE | InputDevice.SOURCE_TOUCHPAD, 0, false, true)), "relative hybrid touchpad must not acquire mouse capture");
        require(!mouseCapture(device(8, InputDevice.SOURCE_MOUSE_RELATIVE, 0, true, true)), "virtual mouse acquired capture");
        require(!mouseCapture(device(8, InputDevice.SOURCE_MOUSE_RELATIVE, 0, false, false)), "disabled mouse acquired capture");
        scenarios++;
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
