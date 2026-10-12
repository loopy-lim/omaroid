package dev.loopy.desktop;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.Arrays;

/** Exercise production relative motion through TerminalInput to its JNI boundary. */
public final class PointerBatchTests {
    public static void main(String[] args) {
        NativeBridge.clear();
        switch (args[0]) {
            case "xy": relativeCoordinates(); break;
            case "relative": relativeAxes(); break;
            case "absolute": absoluteCoordinates(); break;
            case "edges": reversesAtEdges(); break;
            case "held": heldInputRemainsBalanced(); break;
            default: throw new AssertionError("unknown case");
        }
        System.out.println("PASS pointer batch " + args[0]);
    }
    private static TerminalInput input(float speed) {
        TerminalInput input = new TerminalInput(new InputSettings(InputSettings.Modifier.CTRL_ALT, false, 1, speed),
            new TerminalInput.Output() {
                public void key(int code, boolean pressed) { NativeBridge.key(code, pressed); }
                public void pointer(float x, float y, int button, boolean pressed) {
                    NativeBridge.pointer(x, y, button, pressed, 0);
                }
                public void scroll(float x, float y, float h, float v) { NativeBridge.scroll(x, y, h, v); }
            }, action -> { });
        input.viewport(1000, 800);
        input.motion(event(InputDevice.SOURCE_MOUSE, MotionEvent.ACTION_HOVER_MOVE, point(100, 80)));
        NativeBridge.clear();
        return input;
    }
    private static void relativeCoordinates() {
        TerminalInput input = input(2);
        MotionEvent event = batch(InputDevice.SOURCE_MOUSE_RELATIVE,
            point(3, -2), point(4, 6), point(-2, 1));
        require(input.motion(event), "captured mouse batch rejected");
        require(NativeBridge.pointers.equals(Arrays.asList("110.0:90.0:0:false:0.0")),
            "relative X/Y history was dropped: " + NativeBridge.pointers);
    }
    private static void relativeAxes() {
        TerminalInput input = input(2);
        input.setPointerCaptured(true);
        require(input.motion(batch(InputDevice.SOURCE_MOUSE,
            delta(3, -2), delta(4, 6), delta(-2, 1))), "relative-axis batch rejected");
        require(NativeBridge.pointers.equals(Arrays.asList("110.0:90.0:0:false:0.0")),
            "RELATIVE_X/Y history was dropped or absolute coordinates added: " + NativeBridge.pointers);
    }
    private static void absoluteCoordinates() {
        TerminalInput input = input(2);
        input.motion(batch(InputDevice.SOURCE_MOUSE, point(3, 2), point(4, 6), point(12, 9)));
        require(NativeBridge.pointers.equals(Arrays.asList("12.0:9.0:0:false:0.0")),
            "absolute samples must keep the latest position without summing or scaling");
    }
    private static void reversesAtEdges() {
        TerminalInput input = input(1);
        input.viewport(110, 100);
        input.motion(batch(InputDevice.SOURCE_MOUSE_RELATIVE, point(20, 30), point(-5, -7)));
        require(NativeBridge.pointers.equals(Arrays.asList("104.0:92.0:0:false:0.0")),
            "batched edge reversal differs from chronological unbatched samples: " + NativeBridge.pointers);
    }
    private static void heldInputRemainsBalanced() {
        TerminalInput input = input(1);
        input.setPointerCaptured(true);
        input.key(key(KeyEvent.ACTION_DOWN));
        input.motion(event(InputDevice.SOURCE_MOUSE_RELATIVE, MotionEvent.ACTION_DOWN, point(0, 0)));
        input.motion(batch(InputDevice.SOURCE_MOUSE_RELATIVE, point(3, -2), point(4, 6), point(-2, 1)));
        input.release(); input.release();
        input.key(key(KeyEvent.ACTION_UP));
        input.motion(event(InputDevice.SOURCE_MOUSE_RELATIVE, MotionEvent.ACTION_UP, point(0, 0)));
        require(NativeBridge.keys.equals(Arrays.asList("29:true", "29:false")), "modifier hold/release was unbalanced");
        require(NativeBridge.pointers.equals(Arrays.asList("100.0:80.0:272:true:0.0",
            "105.0:85.0:0:false:0.0", "105.0:85.0:272:false:0.0")),
            "button hold/release or batched drag position was wrong: " + NativeBridge.pointers);
    }
    private static KeyEvent key(int action) {
        return new KeyEvent(1, 1, action, KeyEvent.KEYCODE_CTRL_LEFT, 0, 0x1000,
            5, 29, 0, InputDevice.SOURCE_KEYBOARD);
    }
    private static MotionEvent.PointerCoords point(float x, float y) {
        MotionEvent.PointerCoords point = new MotionEvent.PointerCoords(); point.x = x; point.y = y; return point;
    }
    private static MotionEvent.PointerCoords delta(float x, float y) {
        MotionEvent.PointerCoords point = point(900, 700);
        point.setAxisValue(MotionEvent.AXIS_RELATIVE_X, x);
        point.setAxisValue(MotionEvent.AXIS_RELATIVE_Y, y); return point;
    }
    private static MotionEvent event(int source, int action, MotionEvent.PointerCoords point) {
        MotionEvent.PointerProperties property = new MotionEvent.PointerProperties();
        property.id = 0; property.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        return MotionEvent.obtain(1, 1, action, 1, new MotionEvent.PointerProperties[]{property},
            new MotionEvent.PointerCoords[]{point}, 0, 0, 1, 1, 5, 0, source, 0);
    }
    private static MotionEvent batch(int source, MotionEvent.PointerCoords... points) {
        MotionEvent event = event(source, MotionEvent.ACTION_MOVE, points[0]);
        for (int i = 1; i < points.length; i++) event.addBatch(i + 1, new MotionEvent.PointerCoords[]{points[i]}, 0);
        return event;
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
