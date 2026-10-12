package dev.loopy.desktop;

import android.view.KeyEvent;
import android.view.MotionEvent;

/** Focused Android events routed to the Linux desktop. */
final class TerminalInput {
    interface Output {
        void key(int evdevCode, boolean pressed);
        void pointer(float x, float y, int button, boolean pressed);
        void scroll(float x, float y, float horizontal, float vertical);
    }
    interface Shortcuts { void onShortcut(KeyboardRouter.Shortcut action); }

    /** Android delivery is runtime-dependent; global keys require accessibility filtering. */
    static final class Capabilities {
        final boolean globalMeta;
        final boolean accessibilityTouchpadMotion;
        final boolean rawTouchpadContacts;
        final boolean focusedKeyboard = true;
        final boolean focusedPointer = true;
        Capabilities(boolean globalMeta, boolean accessibilityTouchpadMotion, boolean rawTouchpadContacts) {
            this.globalMeta = globalMeta;
            this.accessibilityTouchpadMotion = accessibilityTouchpadMotion;
            this.rawTouchpadContacts = rawTouchpadContacts;
        }
    }

    private static final Output NATIVE = new Output() {
        public void key(int code, boolean pressed) { NativeBridge.key(code, pressed); }
        public void pointer(float x, float y, int button, boolean pressed) {
            NativeBridge.pointer(x, y, button, pressed, 0);
        }
        public void scroll(float x, float y, float horizontal, float vertical) {
            NativeBridge.scroll(x, y, horizontal, vertical);
        }
    };

    private final KeyboardRouter keyboard;
    private final PointerRouter pointer;
    private boolean accessibilityKeys, accessibilityTouchpad, sawRawTouchpadContacts;
    private float coordinateScaleX = 1, coordinateScaleY = 1;

    TerminalInput() { this(InputSettings.defaults(), NATIVE, action -> { }); }

    TerminalInput(InputSettings settings, Output output, Shortcuts shortcuts) {
        if (settings == null || output == null || shortcuts == null) throw new IllegalArgumentException("input dependency is null");
        keyboard = new KeyboardRouter(settings, new KeyboardRouter.Output() {
            public void key(int code, boolean pressed) { output.key(code, pressed); }
            public void shortcut(KeyboardRouter.Shortcut action) { shortcuts.onShortcut(action); }
        });
        pointer = new PointerRouter(settings, new PointerRouter.Output() {
            public void pointer(float x, float y, int button, boolean pressed) {
                output.pointer(x * coordinateScaleX, y * coordinateScaleY, button, pressed);
            }
            public void scroll(float x, float y, float horizontal, float vertical) {
                output.scroll(x * coordinateScaleX, y * coordinateScaleY,
                    horizontal * coordinateScaleX, vertical * coordinateScaleY);
            }
            public void shortcut(KeyboardRouter.Shortcut action) { shortcuts.onShortcut(action); }
        });
    }

    boolean key(KeyEvent event) { return keyboard.key(event); }
    boolean touch(MotionEvent event) {
        if (classifiedScroll(event)) return pointer.motion(event);
        if (event.isFromSource(android.view.InputDevice.SOURCE_TOUCHPAD) && event.getPointerCount() >= 2)
            sawRawTouchpadContacts = true;
        return pointer.touch(event);
    }
    boolean motion(MotionEvent event) {
        // SOURCE_TOUCHPAD is POSITION, so Android can deliver contacts through
        // generic or captured motion instead of View.onTouchEvent.
        int action = event.getActionMasked();
        boolean contact = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP
            || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_CANCEL
            || action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP;
        if (event.isFromSource(android.view.InputDevice.SOURCE_TOUCHPAD) && contact && !classifiedScroll(event))
            return touch(event);
        return pointer.motion(event);
    }
    private static boolean classifiedScroll(MotionEvent event) {
        return android.os.Build.VERSION.SDK_INT >= 34
            && event.getClassification() == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE;
    }
    boolean navigationHeld() { return keyboard.navigationHeld(); }
    void setPointerCaptured(boolean value) { pointer.setPointerCaptured(value); }
    void viewport(int width, int height) { viewport(width, height, width, height); }
    void viewport(int viewWidth, int viewHeight, int bufferWidth, int bufferHeight) {
        coordinateScaleX = viewWidth > 1 && bufferWidth > 0 ? (bufferWidth - 1f) / (viewWidth - 1f) : 1;
        coordinateScaleY = viewHeight > 1 && bufferHeight > 0 ? (bufferHeight - 1f) / (viewHeight - 1f) : 1;
        pointer.viewport(viewWidth, viewHeight);
    }
    boolean advanceGestureMomentum() { return pointer.advanceMomentum(); }
    void setAccessibilityDelivery(boolean keyFilterActive, boolean touchpadMotionActive) {
        accessibilityKeys = keyFilterActive;
        accessibilityTouchpad = touchpadMotionActive;
    }
    Capabilities capabilities() {
        return new Capabilities(accessibilityKeys, accessibilityTouchpad, sawRawTouchpadContacts);
    }
    void release() { keyboard.release(); pointer.release(); }
    void releasePointer() { pointer.release(); }
    void releaseDevice(int deviceId) { keyboard.releaseDevice(deviceId); }
}
