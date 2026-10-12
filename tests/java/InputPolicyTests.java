package dev.loopy.desktop;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Host traces for shortcut ownership, touchpad intent and persisted preferences. */
public final class InputPolicyTests {
    private static final List<String> out = new ArrayList<>();
    private static final TerminalInput.Output OUTPUT = new TerminalInput.Output() {
        public void key(int code, boolean down) { out.add("key:" + code + ":" + down); }
        public void pointer(float x, float y, int button, boolean down) { out.add("pointer:" + button + ":" + down); }
        public void scroll(float x, float y, float h, float v) { out.add("scroll:" + h + ":" + v); }
    };
    private static int passed;

    public static void main(String[] args) {
        run("Caps tap and held navigation", InputPolicyTests::capsNavigation);
        run("Caps long hold does not switch language", InputPolicyTests::capsLongHold);
        run("mod shortcut and release", InputPolicyTests::modifierShortcut);
        run("horizontal natural scroll", InputPolicyTests::horizontalScroll);
        run("classified scroll uses display pixels without legacy duplicates", InputPolicyTests::classifiedSwipe);
        run("classified scroll preserves batched deltas", InputPolicyTests::batchedClassifiedSwipe);
        run("contact gestures and inertia", InputPolicyTests::touchpadGestures);
        run("one-finger move is not drag", InputPolicyTests::oneFingerMove);
        run("touchpad tap drag and cancel", InputPolicyTests::tapDragAndCancel);
        run("two-finger tap and pointer index", InputPolicyTests::twoFingerTap);
        run("physical touchpad button drags", InputPolicyTests::physicalTouchpadButton);
        run("two keyboards Caps and focus cancel", InputPolicyTests::twoCapsAndCancel);
        run("removed keyboard releases only its keys", InputPolicyTests::deviceRemoval);
        run("relative captured mouse", InputPolicyTests::relativePointer);
        run("raw touchpad generic delivery produces a tap", InputPolicyTests::genericTouchpadTap);
        run("raw touchpad captured delivery moves and taps the retained cursor", InputPolicyTests::capturedTouchpadTap);
        run("classified touchpad contacts stay scroll gestures", InputPolicyTests::genericTouchpadScroll);
        run("Android captured mouse uses relative X and Y", InputPolicyTests::androidCapturedMouse);
        run("capture handoff releases old buttons and preserves keyboard holds", InputPolicyTests::captureHandoff);
        run("pointer reverses immediately at edges and after resize", InputPolicyTests::pointerEdges);
        run("mouse touch down and up click", InputPolicyTests::mouseTouchClick);
        run("mouse button events do not duplicate touch click", InputPolicyTests::mouseButtonDedup);
        run("mouse cancel releases secondary hold", InputPolicyTests::mouseCancel);
        run("settings persistence and validation", InputPolicyTests::settings);
        System.out.println("InputPolicy: " + passed + " tests passed");
    }
    private static void run(String name, Runnable test) {
        out.clear(); test.run(); passed++; System.out.println("PASS " + name);
    }
    private static TerminalInput input(InputSettings settings) {
        return new TerminalInput(settings, OUTPUT, action -> out.add("action:" + action));
    }
    private static KeyEvent key(int action, int code, int scan) {
        return new KeyEvent(1, 1, action, code, 0, 0, 2, scan, 0, InputDevice.SOURCE_KEYBOARD);
    }
    private static KeyEvent timedKey(int action, int code, int scan, long time) {
        return new KeyEvent(1, time, action, code, 0, 0, 2, scan, 0, InputDevice.SOURCE_KEYBOARD);
    }
    private static void capsNavigation() {
        TerminalInput input = input(InputSettings.defaults());
        input.key(key(0, KeyEvent.KEYCODE_CAPS_LOCK, 58));
        check(input.navigationHeld(), "Caps state lost");
        input.key(key(1, KeyEvent.KEYCODE_CAPS_LOCK, 58));
        expect("action:LANGUAGE_SWITCH");
        out.clear();
        input.key(key(0, KeyEvent.KEYCODE_CAPS_LOCK, 58));
        input.key(key(0, KeyEvent.KEYCODE_H, 35));
        input.key(key(1, KeyEvent.KEYCODE_CAPS_LOCK, 58));
        input.key(key(1, KeyEvent.KEYCODE_H, 35));
        expect("key:105:true", "key:105:false");
    }
    private static void capsLongHold() {
        TerminalInput input = input(InputSettings.defaults());
        input.key(timedKey(0, KeyEvent.KEYCODE_CAPS_LOCK, 58, 100));
        input.key(timedKey(1, KeyEvent.KEYCODE_CAPS_LOCK, 58, 400));
        check(out.isEmpty(), "long Caps hold switched language: " + out);
        input.key(timedKey(0, KeyEvent.KEYCODE_CAPS_LOCK, 58, 500));
        input.key(timedKey(1, KeyEvent.KEYCODE_CAPS_LOCK, 58, 600));
        expect("action:LANGUAGE_SWITCH");
    }
    private static void modifierShortcut() {
        TerminalInput input = input(InputSettings.defaults());
        input.key(key(0, KeyEvent.KEYCODE_CTRL_LEFT, 29));
        input.key(key(0, KeyEvent.KEYCODE_ALT_LEFT, 56));
        input.key(key(0, KeyEvent.KEYCODE_SPACE, 57));
        input.key(key(0, KeyEvent.KEYCODE_SPACE, 57));
        input.key(key(1, KeyEvent.KEYCODE_SPACE, 57));
        input.release();
        expect("key:29:true", "key:56:true", "action:LAUNCHER", "key:29:false", "key:56:false");
    }
    private static void horizontalScroll() {
        TerminalInput input = input(new InputSettings(InputSettings.Modifier.CTRL_ALT, true, 2f, 1f));
        input.motion(motion(MotionEvent.ACTION_SCROLL, InputDevice.SOURCE_MOUSE, 10, 20,
            MotionEvent.AXIS_HSCROLL, 2, MotionEvent.AXIS_VSCROLL, -1));
        expect("scroll:40.0:-20.0");
    }
    private static void touchpadGestures() {
        TerminalInput input = input(InputSettings.defaults());
        input.touch(multi(MotionEvent.ACTION_DOWN, 0, new float[][]{{10, 10}}));
        input.touch(multi(MotionEvent.ACTION_POINTER_DOWN, 1, new float[][]{{10, 10}, {20, 10}}));
        input.touch(multi(MotionEvent.ACTION_MOVE, 17, new float[][]{{20, 20}, {30, 20}}));
        input.touch(multi(MotionEvent.ACTION_POINTER_UP, 18, new float[][]{{20, 20}, {30, 20}}));
        input.touch(multi(MotionEvent.ACTION_UP, 19, new float[][]{{20, 20}}));
        check(out.contains("scroll:10.0:10.0"), "two-finger scroll missing: " + out);
        check(input.advanceGestureMomentum(), "inertia missing");
        input.release();
        check(!input.advanceGestureMomentum(), "inertia not cancelled");
        out.clear();
        input.touch(multi(MotionEvent.ACTION_POINTER_DOWN, 1, new float[][]{{10, 10}, {20, 10}, {30, 10}}));
        input.touch(multi(MotionEvent.ACTION_MOVE, 17, new float[][]{{-100, 10}, {-90, 10}, {-80, 10}}));
        check(out.contains("action:WORKSPACE_NEXT"), "three-finger action missing: " + out);
    }
    private static void classifiedSwipe() {
        TerminalInput input = input(InputSettings.defaults());
        // Classified touchpad scroll arrives as mouse motion with distances in pixels.
        for (int action : new int[]{MotionEvent.ACTION_MOVE, MotionEvent.ACTION_SCROLL}) {
            MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(); p.id = 0;
            MotionEvent.PointerCoords c = new MotionEvent.PointerCoords(); c.x = 4; c.y = 8;
            c.setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, 12);
            c.setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, -8);
            c.setAxisValue(MotionEvent.AXIS_GESTURE_X_OFFSET, 0.05f);
            c.setAxisValue(MotionEvent.AXIS_GESTURE_Y_OFFSET, -0.03f);
            c.setAxisValue(MotionEvent.AXIS_HSCROLL, 2);
            c.setAxisValue(MotionEvent.AXIS_VSCROLL, -1);
            MotionEvent event = MotionEvent.obtain(0, 1, action, 1, new MotionEvent.PointerProperties[]{p},
                new MotionEvent.PointerCoords[]{c}, 0, 0, 1, 1, 1, 0, InputDevice.SOURCE_MOUSE, 0)
                .withClassification(MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE);
            out.clear(); input.motion(event); expect("scroll:12.0:-8.0");
        }
        out.clear();
        input.motion(motion(MotionEvent.ACTION_SCROLL, InputDevice.SOURCE_MOUSE, 4, 8,
            MotionEvent.AXIS_HSCROLL, 2, MotionEvent.AXIS_VSCROLL, -1)
            .withClassification(MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE));
        expect("scroll:-20.0:10.0"); // Legacy-only devices still use their delivered wheel axes.
    }
    private static void batchedClassifiedSwipe() {
        TerminalInput input = input(new InputSettings(InputSettings.Modifier.CTRL_ALT, true, 2f, 1f));
        MotionEvent event = motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE, 4, 8,
            MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, 4, MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, -2)
            .withClassification(MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE);
        MotionEvent.PointerCoords latest = new MotionEvent.PointerCoords(); latest.x = 4; latest.y = 8;
        latest.setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, 12);
        latest.setAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, -8);
        event.addBatch(2, new MotionEvent.PointerCoords[]{latest}, 0);
        input.motion(event);
        expect("scroll:-8.0:4.0", "scroll:-24.0:16.0");
    }
    private static void oneFingerMove() {
        TerminalInput input = input(InputSettings.defaults());
        input.touch(multi(MotionEvent.ACTION_DOWN, 0, new float[][]{{10, 10}}));
        input.touch(multi(MotionEvent.ACTION_MOVE, 20, new float[][]{{40, 10}}));
        input.touch(multi(MotionEvent.ACTION_UP, 30, new float[][]{{40, 10}}));
        check(out.equals(Arrays.asList("pointer:0:false")), "ordinary pointer move became drag or tap: " + out);
    }
    private static void tapDragAndCancel() {
        TerminalInput input = input(InputSettings.defaults());
        input.touch(multi(MotionEvent.ACTION_DOWN, 0, new float[][]{{10, 10}}));
        input.touch(multi(MotionEvent.ACTION_UP, 100, new float[][]{{10, 10}}));
        expect("pointer:272:true", "pointer:272:false");
        out.clear();
        input.touch(multi(MotionEvent.ACTION_DOWN, 200, new float[][]{{10, 10}}));
        input.touch(multi(MotionEvent.ACTION_MOVE, 220, new float[][]{{25, 10}}));
        input.touch(multi(MotionEvent.ACTION_UP, 230, new float[][]{{25, 10}}));
        expect("pointer:272:true", "pointer:0:false", "pointer:272:false");
        out.clear();
        input.touch(multi(MotionEvent.ACTION_DOWN, 300, new float[][]{{10, 10}}));
        input.touch(multi(MotionEvent.ACTION_CANCEL, 310, new float[][]{{10, 10}}));
        check(out.isEmpty(), "cancel synthesized a click: " + out);
    }
    private static void twoFingerTap() {
        TerminalInput input = input(InputSettings.defaults());
        input.touch(multi(MotionEvent.ACTION_DOWN, 0, new float[][]{{10, 10}}));
        input.touch(multi(MotionEvent.ACTION_POINTER_DOWN | (1 << 8), 10, new float[][]{{10, 10}, {20, 10}}));
        input.touch(multi(MotionEvent.ACTION_POINTER_UP | (0 << 8), 100, new float[][]{{10, 10}, {20, 10}}));
        input.touch(multi(MotionEvent.ACTION_UP, 110, new float[][]{{20, 10}}));
        expect("pointer:273:true", "pointer:273:false");
        MotionEvent liftMiddle = multi(MotionEvent.ACTION_POINTER_UP | (1 << 8), 100,
            new float[][]{{0, 0}, {40, 20}, {100, 0}});
        float[] center = PointerRouter.center(liftMiddle, 2, MotionEvent.ACTION_POINTER_UP);
        check(center[0] == 50 && center[1] == 0, "lifted middle pointer biased centroid");
    }
    private static void physicalTouchpadButton() {
        TerminalInput input = input(InputSettings.defaults());
        input.touch(multi(MotionEvent.ACTION_DOWN, 0, new float[][]{{10, 10}}, MotionEvent.BUTTON_PRIMARY));
        input.touch(multi(MotionEvent.ACTION_MOVE, 20, new float[][]{{40, 10}}, MotionEvent.BUTTON_PRIMARY));
        input.touch(multi(MotionEvent.ACTION_UP, 30, new float[][]{{40, 10}}, 0));
        expect("pointer:272:true", "pointer:0:false", "pointer:272:false");
    }
    private static void twoCapsAndCancel() {
        TerminalInput input = input(InputSettings.defaults());
        input.key(deviceKey(0, KeyEvent.KEYCODE_CAPS_LOCK, 58, 1));
        input.key(deviceKey(0, KeyEvent.KEYCODE_CAPS_LOCK, 58, 2));
        input.key(deviceKey(1, KeyEvent.KEYCODE_CAPS_LOCK, 58, 1));
        check(input.navigationHeld(), "second keyboard Caps lost");
        check(out.isEmpty(), "language switched before last release");
        input.key(deviceKey(1, KeyEvent.KEYCODE_CAPS_LOCK, 58, 2));
        expect("action:LANGUAGE_SWITCH");
        out.clear();
        input.key(key(0, KeyEvent.KEYCODE_CAPS_LOCK, 58));
        input.release();
        input.key(key(1, KeyEvent.KEYCODE_CAPS_LOCK, 58));
        check(out.isEmpty(), "cancel emitted a tap action");
    }
    private static void deviceRemoval() {
        TerminalInput input = input(InputSettings.defaults());
        input.key(deviceKey(0, KeyEvent.KEYCODE_A, 30, 1));
        input.key(deviceKey(0, KeyEvent.KEYCODE_A, 30, 2));
        input.key(deviceKey(0, KeyEvent.KEYCODE_B, 48, 1));
        input.releaseDevice(1);
        expect("key:30:true", "key:48:true", "key:48:false");
        input.key(deviceKey(1, KeyEvent.KEYCODE_A, 30, 1));
        expect("key:30:true", "key:48:true", "key:48:false");
        input.key(deviceKey(1, KeyEvent.KEYCODE_A, 30, 2));
        expect("key:30:true", "key:48:true", "key:48:false", "key:30:false");
    }
    private static void relativePointer() {
        List<String> positions = new ArrayList<>();
        TerminalInput.Output probe = new TerminalInput.Output() {
            public void key(int code, boolean down) { }
            public void pointer(float x, float y, int button, boolean down) { positions.add(x + ":" + y); }
            public void scroll(float x, float y, float h, float v) { }
        };
        TerminalInput input = new TerminalInput(InputSettings.defaults(), probe, action -> { });
        input.setPointerCaptured(true);
        input.motion(motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE, 999, 999,
            MotionEvent.AXIS_RELATIVE_X, 5, MotionEvent.AXIS_RELATIVE_Y, -3));
        check(positions.equals(Arrays.asList("5.0:-3.0")), "relative motion jumped to absolute coordinates: " + positions);
    }
    private static void mouseTouchClick() {
        TerminalInput input = input(InputSettings.defaults());
        check(input.touch(mouse(MotionEvent.ACTION_DOWN, 0, 0)), "mouse DOWN was not accepted");
        check(input.touch(mouse(MotionEvent.ACTION_UP, 0, 0)), "mouse UP was not accepted");
        expect("pointer:272:true", "pointer:272:false");
    }
    private static void genericTouchpadTap() {
        TerminalInput input = input(InputSettings.defaults());
        check(input.motion(multi(MotionEvent.ACTION_DOWN, 100, new float[][]{{60, 80}}, 0)), "generic touchpad DOWN lost");
        check(input.motion(multi(MotionEvent.ACTION_UP, 150, new float[][]{{60, 80}}, 0)), "generic touchpad UP lost");
        expect("pointer:272:true", "pointer:272:false");
    }
    private static void capturedTouchpadTap() {
        List<String> positions = new ArrayList<>();
        TerminalInput input = new TerminalInput(InputSettings.defaults(), new TerminalInput.Output() {
            public void key(int code, boolean down) { }
            public void pointer(float x, float y, int button, boolean down) {
                positions.add(x + ":" + y + ":" + button + ":" + down);
            }
            public void scroll(float x, float y, float h, float v) {
                throw new AssertionError("one-finger captured contact became scrolling");
            }
        }, action -> { throw new AssertionError("one-finger captured contact became a shortcut"); });
        input.setPointerCaptured(true);
        input.motion(motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, 150, 100, 9, 0, 10, 0));
        input.motion(multi(MotionEvent.ACTION_DOWN, 100, new float[][]{{40, 50}}, 0));
        input.motion(multi(MotionEvent.ACTION_MOVE, 120, new float[][]{{60, 60}}, 0));
        input.motion(multi(MotionEvent.ACTION_UP, 150, new float[][]{{60, 60}}, 0));
        input.motion(multi(MotionEvent.ACTION_DOWN, 400, new float[][]{{200, 300}}, 0));
        input.motion(multi(MotionEvent.ACTION_UP, 450, new float[][]{{200, 300}}, 0));
        check(positions.equals(Arrays.asList("150.0:100.0:0:false", "170.0:110.0:0:false",
            "170.0:110.0:272:true", "170.0:110.0:272:false")),
            "captured raw contacts changed retained cursor, dragged, or unbalanced tap: " + positions);
    }
    private static void genericTouchpadScroll() {
        TerminalInput input = input(InputSettings.defaults());
        MotionEvent event = motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_TOUCHPAD, 50, 60,
            MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, 20, MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, 40)
            .withClassification(MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE);
        check(input.touch(event), "classified touchpad contact lost");
        expect("scroll:20.0:40.0");
    }
    private static void androidCapturedMouse() {
        List<String> positions = new ArrayList<>();
        TerminalInput input = new TerminalInput(InputSettings.defaults(), new TerminalInput.Output() {
            public void key(int code, boolean down) { }
            public void pointer(float x, float y, int button, boolean down) { positions.add(x + ":" + y + ":" + button + ":" + down); }
            public void scroll(float x, float y, float h, float v) { }
        }, action -> { });
        input.setPointerCaptured(true);
        check(input.motion(motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, 5, -3, 9, 0, 10, 0)), "captured source rejected");
        check(input.motion(motion(MotionEvent.ACTION_DOWN, InputDevice.SOURCE_MOUSE_RELATIVE, 0, 0, 9, 0, 10, 0)), "captured click rejected");
        check(input.motion(motion(MotionEvent.ACTION_UP, InputDevice.SOURCE_MOUSE_RELATIVE, 0, 0, 9, 0, 10, 0)), "captured release rejected");
        check(positions.equals(Arrays.asList("5.0:-3.0:0:false", "5.0:-3.0:272:true", "5.0:-3.0:272:false")),
            "captured relative position or click changed: " + positions);
    }
    private static void captureHandoff() {
        TerminalInput input = input(InputSettings.defaults());
        check(input.key(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, 29)), "fixture modifier DOWN lost");
        input.motion(mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, 0));
        // Accessibility can queue the absolute UP before Android grants capture.
        // Its stale sample is then intentionally discarded by InputPriorityService.
        input.setPointerCaptured(true);
        expect("key:29:true", "pointer:272:true", "pointer:272:false");
        out.clear();
        input.motion(motion(MotionEvent.ACTION_DOWN, InputDevice.SOURCE_MOUSE_RELATIVE, 0, 0, 9, 0, 10, 0));
        input.setPointerCaptured(true); // Every captured View callback repeats this update.
        expect("pointer:272:true");
        input.motion(motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, 5, -3, 9, 0, 10, 0));
        input.motion(motion(MotionEvent.ACTION_UP, InputDevice.SOURCE_MOUSE_RELATIVE, 0, 0, 9, 0, 10, 0));
        check(input.key(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 29)), "capture handoff cleared keyboard modifier");
        expect("pointer:272:true", "pointer:0:false", "pointer:272:false", "key:29:false");
    }
    private static void mouseButtonDedup() {
        TerminalInput input = input(InputSettings.defaults());
        input.motion(mouse(MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY));
        input.motion(mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, 0));
        input.motion(mouse(MotionEvent.ACTION_BUTTON_RELEASE, 0, MotionEvent.BUTTON_PRIMARY));
        input.motion(mouse(MotionEvent.ACTION_UP, 0, 0));
        expect("pointer:272:true", "pointer:272:false");
        out.clear();
        input.motion(mouse(MotionEvent.ACTION_DOWN, 0, 0));
        input.motion(mouse(MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_PRIMARY));
        input.motion(mouse(MotionEvent.ACTION_UP, 0, 0));
        input.motion(mouse(MotionEvent.ACTION_BUTTON_RELEASE, 0, MotionEvent.BUTTON_PRIMARY));
        expect("pointer:272:true", "pointer:272:false");
    }
    private static void pointerEdges() {
        List<Float> positions = new ArrayList<>();
        TerminalInput input = new TerminalInput(InputSettings.defaults(), new TerminalInput.Output() {
            public void key(int code, boolean down) { }
            public void pointer(float x, float y, int button, boolean down) { positions.add(x); }
            public void scroll(float x, float y, float h, float v) { }
        }, action -> { });
        input.viewport(100, 100);
        input.motion(motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, 1000, 0, 9, 0, 10, 0));
        input.motion(motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, -10, 0, 9, 0, 10, 0));
        check(positions.equals(Arrays.asList(99f, 89f)), "captured overshoot stuck at edge: " + positions);
        positions.clear();
        input.touch(multi(MotionEvent.ACTION_DOWN, 0, new float[][]{{1000, 50}}));
        input.touch(multi(MotionEvent.ACTION_MOVE, 20, new float[][]{{0, 50}}));
        input.touch(multi(MotionEvent.ACTION_MOVE, 40, new float[][]{{10, 50}}));
        check(positions.equals(Arrays.asList(0f, 10f)), "raw contact overshoot stuck at edge: " + positions);
        input.release(); positions.clear();
        input.motion(motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, 80, 0, 9, 0, 10, 0));
        input.viewport(50, 50);
        input.motion(motion(MotionEvent.ACTION_MOVE, InputDevice.SOURCE_MOUSE_RELATIVE, -5, 0, 9, 0, 10, 0));
        check(positions.equals(Arrays.asList(90f, 44f)), "resize retained out-of-bounds cursor: " + positions);
    }
    private static void mouseCancel() {
        TerminalInput input = input(InputSettings.defaults());
        input.motion(mouse(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_SECONDARY, 0));
        input.motion(mouse(MotionEvent.ACTION_CANCEL, 0, 0));
        expect("pointer:273:true", "pointer:273:false");
        out.clear();
        // 8 is the supported back button; stylus-only bit 32 remains invalid for a mouse.
        check(!input.motion(mouse(MotionEvent.ACTION_DOWN, 32, 0)), "unsupported mouse button was claimed");
        check(out.isEmpty(), "unsupported button became a primary click: " + out);
    }
    private static MotionEvent mouse(int action, int state, int actionButton) {
        MotionEvent.PointerProperties property = new MotionEvent.PointerProperties(); property.id = 0;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords(); coords.x = 12; coords.y = 16;
        return MotionEvent.obtain(0, 1, action, 1, new MotionEvent.PointerProperties[]{property},
            new MotionEvent.PointerCoords[]{coords}, 0, state, 1, 1, 1, 0, InputDevice.SOURCE_MOUSE, 0)
            .withActionButton(actionButton);
    }
    private static void settings() {
        InputSettings invalid = new InputSettings(null, false, Float.NaN, 99);
        check(invalid.modifier == InputSettings.Modifier.CTRL_ALT && invalid.scrollSpeed == 1f
            && invalid.pointerSpeed == 1f, "invalid values escaped defaults");
        Store store = new Store();
        new InputSettings(InputSettings.Modifier.META, true, 1.5f, 0.5f).save(store);
        InputSettings loaded = InputSettings.load(store);
        check(loaded.modifier == InputSettings.Modifier.META && loaded.naturalScroll
            && loaded.scrollSpeed == 1.5f && loaded.pointerSpeed == 0.5f, "roundtrip failed");
        store.values.put("scroll-speed", "invalid");
        store.values.put("modifier", "invalid");
        loaded = InputSettings.load(store);
        check(loaded.modifier == InputSettings.Modifier.CTRL_ALT && loaded.scrollSpeed == 1f,
            "invalid stored values escaped defaults");
    }
    private static MotionEvent motion(int action, int source, float x, float y, int axisA, float a, int axisB, float b) {
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties(); p.id = 0;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords(); c.x = x; c.y = y;
        c.setAxisValue(axisA, a); c.setAxisValue(axisB, b);
        return MotionEvent.obtain(0, 1, action, 1, new MotionEvent.PointerProperties[]{p},
            new MotionEvent.PointerCoords[]{c}, 0, 0, 1, 1, 1, 0, source, 0);
    }
    private static KeyEvent deviceKey(int action, int code, int scan, int device) {
        return new KeyEvent(1, 1, action, code, 0, 0, device, scan, 0, InputDevice.SOURCE_KEYBOARD);
    }
    private static MotionEvent multi(int action, long time, float[][] positions) {
        return multi(action, time, positions, 0);
    }
    private static MotionEvent multi(int action, long time, float[][] positions, int buttons) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[positions.length];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[positions.length];
        for (int i = 0; i < positions.length; i++) {
            properties[i] = new MotionEvent.PointerProperties(); properties[i].id = i;
            coords[i] = new MotionEvent.PointerCoords(); coords[i].x = positions[i][0]; coords[i].y = positions[i][1];
        }
        return MotionEvent.obtain(0, time, action, positions.length, properties, coords,
            0, buttons, 1, 1, 1, 0, InputDevice.SOURCE_TOUCHPAD, 0);
    }
    private static void expect(String... expected) {
        check(out.equals(Arrays.asList(expected)), "trace " + out + " expected " + Arrays.asList(expected));
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static final class Store extends Context implements SharedPreferences, SharedPreferences.Editor {
        private final Map<String, Object> values = new HashMap<>();
        public SharedPreferences getSharedPreferences(String name, int mode) { return this; }
        public String getString(String key, String fallback) { return (String) values.getOrDefault(key, fallback); }
        public boolean getBoolean(String key, boolean fallback) { return (boolean) values.getOrDefault(key, fallback); }
        public float getFloat(String key, float fallback) { return (float) values.getOrDefault(key, fallback); }
        public Editor edit() { return this; }
        public Editor putString(String key, String value) { values.put(key, value); return this; }
        public Editor putBoolean(String key, boolean value) { values.put(key, value); return this; }
        public Editor putFloat(String key, float value) { values.put(key, value); return this; }
        public void apply() { }
    }
}
