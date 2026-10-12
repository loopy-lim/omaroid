package dev.loopy.desktop;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntConsumer;

/** Removing a mouse must preserve a held key on a different physical device. */
public final class InputDetachTests {
    private static final List<String> trace = new ArrayList<>();
    private static final TerminalInput.Output output = new TerminalInput.Output() {
        public void key(int code, boolean down) { trace.add("key:" + code + ":" + down); }
        public void pointer(float x, float y, int button, boolean down) { if (button != 0) trace.add("button:" + button + ":" + down); }
        public void scroll(float x, float y, float h, float v) { }
    };
    private static InputDevices.DeviceInfo keyboard(int id, boolean enabled) {
        return new InputDevices.DeviceInfo(id, "keyboard", InputDevice.SOURCE_KEYBOARD, 2, false, enabled);
    }
    private static InputDevices.DeviceInfo mouse(int id, int source) {
        return new InputDevices.DeviceInfo(id, "mouse", source, 0, false, true);
    }
    private static InputDevices.Snapshot snapshot(InputDevices.DeviceInfo... devices) {
        return InputDevices.classify(Arrays.asList(devices));
    }
    private static void key(TerminalInput input, int device, boolean down) {
        input.key(new KeyEvent(1, 1, down ? 0 : 1, KeyEvent.KEYCODE_CTRL_LEFT, 0, 0,
            device, 29, 0, InputDevice.SOURCE_KEYBOARD));
    }
    private static void pointerRelease(TerminalInput input) {
        try {
            Method method = TerminalInput.class.getDeclaredMethod("releasePointer");
            method.setAccessible(true); method.invoke(input);
        } catch (ReflectiveOperationException error) { throw new AssertionError("pointer-only release is missing", error); }
    }
    private static void detach(InputDevices.Snapshot before, InputDevices.Snapshot after, TerminalInput input) throws Exception {
        Method method;
        try { method = InputDevices.class.getMethod("releaseLostInput", InputDevices.Snapshot.class,
            InputDevices.Snapshot.class, IntConsumer.class, Runnable.class); }
        catch (NoSuchMethodException error) { throw new AssertionError("device-scoped hotplug release is missing", error); }
        method.invoke(null, before, after, (IntConsumer) input::releaseDevice, (Runnable) () -> pointerRelease(input));
    }
    private static void check(boolean value, String why) { if (!value) throw new AssertionError(why + ": " + trace); }
    public static void main(String[] args) throws Exception {
        TerminalInput input = new TerminalInput(InputSettings.defaults(), output, action -> { });
        key(input, 10, true);
        if (args[0].equals("mouse")) {
            MotionEvent.PointerProperties property = new MotionEvent.PointerProperties(); property.id = 0; property.toolType = MotionEvent.TOOL_TYPE_MOUSE;
            MotionEvent.PointerCoords coord = new MotionEvent.PointerCoords(); coord.x = 50; coord.y = 60;
            MotionEvent down = MotionEvent.obtain(1, 1, MotionEvent.ACTION_DOWN, 1, new MotionEvent.PointerProperties[]{property},
                new MotionEvent.PointerCoords[]{coord}, 0, MotionEvent.BUTTON_PRIMARY, 1, 1, 20, 0, InputDevice.SOURCE_MOUSE, 0);
            input.motion(down); down.recycle();
            detach(snapshot(keyboard(10, true), mouse(20, InputDevice.SOURCE_MOUSE)), snapshot(keyboard(10, true)), input);
            check(trace.contains("button:272:false"), "removed mouse did not release its button");
            check(!trace.contains("key:29:false"), "removed mouse released another keyboard's Ctrl");
            key(input, 10, false);
            check(trace.get(trace.size() - 1).equals("key:29:false"), "physical keyboard release was lost");
        } else if (args[0].equals("keyboard")) {
            key(input, 11, true);
            detach(snapshot(keyboard(10, true), keyboard(11, true)), snapshot(keyboard(11, true)), input);
            check(!trace.contains("key:29:false"), "removing keyboard A released keyboard B's shared Ctrl");
            key(input, 11, false);
            check(trace.equals(Arrays.asList("key:29:true", "key:29:false")), "remaining keyboard stream became unbalanced");
        } else if (args[0].equals("capture")) {
            input.setPointerCaptured(true); pointerRelease(input); input.setPointerCaptured(false);
            check(!trace.contains("key:29:false"), "capture handoff released keyboard Ctrl");
            input.release(); check(trace.contains("key:29:false"), "full focus loss did not release keyboard");
        } else if (args[0].equals("descriptor")) {
            detach(snapshot(keyboard(10, true), mouse(20, InputDevice.SOURCE_MOUSE)),
                snapshot(keyboard(10, true), mouse(20, InputDevice.SOURCE_MOUSE_RELATIVE)), input);
            check(trace.equals(Arrays.asList("key:29:true")), "capture descriptor refresh reset held keyboard");
        } else if (args[0].equals("disabled")) {
            detach(snapshot(keyboard(10, true)), snapshot(keyboard(10, false)), input);
            check(trace.equals(Arrays.asList("key:29:true", "key:29:false")), "same-ID disabled keyboard retained its modifier");
        } else throw new AssertionError("unknown case");
    }
}
