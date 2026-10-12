package android.view;

public final class KeyEvent {
    public static final int ACTION_DOWN = 0, ACTION_UP = 1;
    public static final int KEYCODE_META_LEFT = 117, KEYCODE_META_RIGHT = 118,
        KEYCODE_SPACE = 62, KEYCODE_TAB = 61, KEYCODE_COMMA = 55, KEYCODE_1 = 8, KEYCODE_9 = 16,
        KEYCODE_ESCAPE = 111, KEYCODE_CTRL_LEFT = 113, KEYCODE_ALT_LEFT = 57;
    private final int action, code, meta, repeat, device;
    public KeyEvent(int action, int code) { this(action, code, 0, 0, 3); }
    public KeyEvent(int action, int code, int meta, int repeat, int device) {
        this.action = action; this.code = code; this.meta = meta; this.repeat = repeat; this.device = device;
    }
    public int getAction() { return action; }
    public int getKeyCode() { return code; }
    public int getDeviceId() { return device; }
    public int getRepeatCount() { return repeat; }
    public InputDevice getDevice() {
        return new InputDevice(device, "external keyboard", InputDevice.SOURCE_KEYBOARD,
            InputDevice.KEYBOARD_TYPE_ALPHABETIC, false, true);
    }
    public boolean isCtrlPressed() { return (meta & 0x1000) != 0; }
    public boolean isAltPressed() { return (meta & 2) != 0; }
    public boolean isMetaPressed() { return (meta & 0x10000) != 0; }
}
