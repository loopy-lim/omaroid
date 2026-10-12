package dev.loopy.desktop;

import android.view.InputDevice;
import android.view.MotionEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Mechanical touchpad clicks coexist with a separate raw finger contact stream. */
public final class TouchpadButtonTests {
    private final List<String> trace = new ArrayList<>();
    private final TerminalInput input = new TerminalInput(InputSettings.defaults(), new TerminalInput.Output() {
        public void key(int code, boolean pressed) { }
        public void pointer(float x, float y, int button, boolean pressed) {
            trace.add(x + ":" + y + ":" + button + ":" + pressed);
        }
        public void scroll(float x, float y, float h, float v) { throw new AssertionError("click became scroll"); }
    }, action -> { throw new AssertionError("click became shortcut"); });

    private TouchpadButtonTests() {
        input.setPointerCaptured(true);
        input.motion(event(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, 150, 100, 0, 0, 0));
        trace.clear();
    }
    public static void main(String[] args) {
        for (boolean captured : new boolean[]{true, false}) {
            TouchpadButtonTests test = new TouchpadButtonTests();
            test.input.setPointerCaptured(captured);
            test.input.motion(contact(MotionEvent.ACTION_DOWN, 10, 0));
            test.input.motion(button(MotionEvent.ACTION_BUTTON_PRESS, 20, MotionEvent.BUTTON_PRIMARY));
            test.input.motion(button(MotionEvent.ACTION_BUTTON_RELEASE, 30, MotionEvent.BUTTON_PRIMARY));
            test.input.motion(contact(MotionEvent.ACTION_UP, 40, 0));
            test.expect("150.0:100.0:272:true", "150.0:100.0:272:false");
        }
        TouchpadButtonTests liftFirst = new TouchpadButtonTests();
        liftFirst.input.motion(contact(MotionEvent.ACTION_DOWN, 10, 0));
        liftFirst.input.motion(button(MotionEvent.ACTION_BUTTON_PRESS, 20, MotionEvent.BUTTON_PRIMARY));
        liftFirst.input.motion(contact(MotionEvent.ACTION_UP, 30, MotionEvent.BUTTON_PRIMARY));
        liftFirst.expect("150.0:100.0:272:true");
        liftFirst.input.motion(button(MotionEvent.ACTION_BUTTON_RELEASE, 40, MotionEvent.BUTTON_PRIMARY));
        liftFirst.expect("150.0:100.0:272:true", "150.0:100.0:272:false");

        TouchpadButtonTests contactButton = new TouchpadButtonTests();
        contactButton.input.motion(contact(MotionEvent.ACTION_DOWN, 10, MotionEvent.BUTTON_SECONDARY));
        contactButton.input.motion(contact(MotionEvent.ACTION_UP, 40, 0));
        contactButton.expect("150.0:100.0:273:true", "150.0:100.0:273:false");

        TouchpadButtonTests twoFingers = new TouchpadButtonTests();
        twoFingers.input.motion(contact(MotionEvent.ACTION_DOWN, 10, 0));
        twoFingers.input.motion(event(MotionEvent.ACTION_POINTER_DOWN | (1 << 8),
            InputDevice.SOURCE_TOUCHPAD, 40, 50, 20, MotionEvent.BUTTON_PRIMARY, 0, 2));
        twoFingers.input.motion(event(MotionEvent.ACTION_POINTER_UP | (1 << 8),
            InputDevice.SOURCE_TOUCHPAD, 40, 50, 30, 0, 0, 2));
        twoFingers.input.motion(contact(MotionEvent.ACTION_UP, 40, 0));
        twoFingers.expect("150.0:100.0:272:true", "150.0:100.0:272:false");
        // OEMs can report raw contacts and cursor buttons on different source masks.
        for (int source : new int[]{InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_MOUSE_RELATIVE}) {
            TouchpadButtonTests mixed = new TouchpadButtonTests();
            mixed.input.motion(contact(MotionEvent.ACTION_DOWN, 10, 0));
            mixed.input.motion(mouseButton(MotionEvent.ACTION_BUTTON_PRESS, 20, source));
            mixed.input.motion(mouseButton(MotionEvent.ACTION_BUTTON_RELEASE, 30, source));
            mixed.input.motion(contact(MotionEvent.ACTION_UP, 40, 0));
            mixed.expect("150.0:100.0:272:true", "150.0:100.0:272:false");

            TouchpadButtonTests held = new TouchpadButtonTests();
            held.input.motion(contact(MotionEvent.ACTION_DOWN, 10, 0));
            held.input.motion(mouseButton(MotionEvent.ACTION_BUTTON_PRESS, 20, source));
            held.input.motion(contact(MotionEvent.ACTION_UP, 30, 0));
            held.expect("150.0:100.0:272:true");
            held.input.motion(mouseButton(MotionEvent.ACTION_BUTTON_RELEASE, 40, source));
            held.expect("150.0:100.0:272:true", "150.0:100.0:272:false");

            TouchpadButtonTests recontact = new TouchpadButtonTests();
            recontact.input.motion(mouseButton(MotionEvent.ACTION_BUTTON_PRESS, 5, source));
            recontact.input.motion(contact(MotionEvent.ACTION_DOWN, 10, 0));
            recontact.input.motion(contact(MotionEvent.ACTION_UP, 20, 0));
            recontact.input.motion(contact(MotionEvent.ACTION_DOWN, 30, 0));
            recontact.input.motion(contact(MotionEvent.ACTION_UP, 40, 0));
            recontact.expect("150.0:100.0:272:true");
            recontact.input.motion(mouseButton(MotionEvent.ACTION_BUTTON_RELEASE, 50, source));
            recontact.expect("150.0:100.0:272:true", "150.0:100.0:272:false");
            recontact.input.motion(contact(MotionEvent.ACTION_DOWN, 60, 0));
            recontact.input.motion(contact(MotionEvent.ACTION_UP, 70, 0));
            recontact.expect("150.0:100.0:272:true", "150.0:100.0:272:false",
                "150.0:100.0:272:true", "150.0:100.0:272:false");

            TouchpadButtonTests drag = new TouchpadButtonTests();
            drag.input.motion(contact(MotionEvent.ACTION_DOWN, 10, 0));
            drag.input.motion(mouseButton(MotionEvent.ACTION_BUTTON_PRESS, 20, source));
            drag.input.motion(event(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_TOUCHPAD, 60, 60, 30, 0, 0));
            drag.expect("150.0:100.0:272:true", "170.0:110.0:0:false");
            drag.input.releasePointer();
            drag.expect("150.0:100.0:272:true", "170.0:110.0:0:false", "170.0:110.0:272:false");
            drag.input.motion(mouseButton(MotionEvent.ACTION_BUTTON_RELEASE, 40, source));
            drag.expect("150.0:100.0:272:true", "170.0:110.0:0:false", "170.0:110.0:272:false");

            TouchpadButtonTests tapDrag = new TouchpadButtonTests();
            tapDrag.input.motion(contact(MotionEvent.ACTION_DOWN, 10, 0));
            tapDrag.input.motion(contact(MotionEvent.ACTION_UP, 20, 0));
            tapDrag.input.motion(contact(MotionEvent.ACTION_DOWN, 30, 0));
            tapDrag.input.motion(event(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_TOUCHPAD, 60, 60, 40, 0, 0));
            tapDrag.input.motion(event(MotionEvent.ACTION_BUTTON_PRESS, source,
                source == InputDevice.SOURCE_MOUSE ? 170 : 0,
                source == InputDevice.SOURCE_MOUSE ? 110 : 0,
                50, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY));
            tapDrag.input.motion(contact(MotionEvent.ACTION_UP, 60, 0));
            tapDrag.expect("150.0:100.0:272:true", "150.0:100.0:272:false",
                "170.0:110.0:272:true", "170.0:110.0:0:false");
            tapDrag.input.releasePointer();
            tapDrag.expect("150.0:100.0:272:true", "150.0:100.0:272:false",
                "170.0:110.0:272:true", "170.0:110.0:0:false", "170.0:110.0:272:false");
        }
        System.out.println("TouchpadButton: retained cursor, single click, release ordering, secondary passed");
    }
    private void expect(String... expected) {
        if (!trace.equals(Arrays.asList(expected))) throw new AssertionError("physical click: " + trace
            + " expected " + Arrays.asList(expected));
    }
    private static MotionEvent contact(int action, long time, int state) {
        return event(action, InputDevice.SOURCE_TOUCHPAD, 40, 50, time, state, 0);
    }
    private static MotionEvent button(int action, long time, int button) {
        return event(action, InputDevice.SOURCE_TOUCHPAD, 40, 50, time,
            action == MotionEvent.ACTION_BUTTON_PRESS ? button : 0, button);
    }
    private static MotionEvent mouseButton(int action, long time, int source) {
        return event(action, source, source == InputDevice.SOURCE_MOUSE ? 150 : 0,
            source == InputDevice.SOURCE_MOUSE ? 100 : 0, time,
            action == MotionEvent.ACTION_BUTTON_PRESS ? MotionEvent.BUTTON_PRIMARY : 0,
            MotionEvent.BUTTON_PRIMARY);
    }
    private static MotionEvent event(int action, int source, float x, float y, long time, int state, int button) {
        return event(action, source, x, y, time, state, button, 1);
    }
    private static MotionEvent event(int action, int source, float x, float y, long time, int state, int button, int count) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coordinates = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            properties[i] = new MotionEvent.PointerProperties(); properties[i].id = i;
            coordinates[i] = new MotionEvent.PointerCoords(); coordinates[i].x = x + i * 20; coordinates[i].y = y;
        }
        return MotionEvent.obtain(0, time, action, count, properties, coordinates,
            0, state, 1, 1, 1, 0, source, 0).withActionButton(button);
    }
}
