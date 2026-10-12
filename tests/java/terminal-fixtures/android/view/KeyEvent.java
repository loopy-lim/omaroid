package android.view;

/** Public Android event constructor/getters with API 36 constant values. */
public final class KeyEvent {
    public static final int ACTION_DOWN = 0, ACTION_UP = 1, ACTION_MULTIPLE = 2;
    public static final int KEYCODE_UNKNOWN = 0, KEYCODE_HOME = 3, KEYCODE_BACK = 4;
    public static final int KEYCODE_LANGUAGE_SWITCH = 204;
    public static final int KEYCODE_0 = 7, KEYCODE_1 = 8, KEYCODE_2 = 9,
        KEYCODE_3 = 10, KEYCODE_4 = 11, KEYCODE_5 = 12, KEYCODE_6 = 13,
        KEYCODE_7 = 14, KEYCODE_8 = 15, KEYCODE_9 = 16;
    public static final int KEYCODE_DPAD_UP = 19, KEYCODE_DPAD_DOWN = 20,
        KEYCODE_DPAD_LEFT = 21, KEYCODE_DPAD_RIGHT = 22;
    public static final int KEYCODE_VOLUME_UP = 24, KEYCODE_VOLUME_DOWN = 25,
        KEYCODE_POWER = 26;
    public static final int KEYCODE_A = 29, KEYCODE_B = 30, KEYCODE_C = 31,
        KEYCODE_D = 32, KEYCODE_E = 33, KEYCODE_F = 34, KEYCODE_G = 35,
        KEYCODE_H = 36, KEYCODE_I = 37, KEYCODE_J = 38, KEYCODE_K = 39,
        KEYCODE_L = 40, KEYCODE_M = 41, KEYCODE_N = 42, KEYCODE_O = 43,
        KEYCODE_P = 44, KEYCODE_Q = 45, KEYCODE_R = 46, KEYCODE_S = 47,
        KEYCODE_T = 48, KEYCODE_U = 49, KEYCODE_V = 50, KEYCODE_W = 51,
        KEYCODE_X = 52, KEYCODE_Y = 53, KEYCODE_Z = 54;
    public static final int KEYCODE_COMMA = 55, KEYCODE_PERIOD = 56,
        KEYCODE_ALT_LEFT = 57, KEYCODE_ALT_RIGHT = 58, KEYCODE_SHIFT_LEFT = 59,
        KEYCODE_SHIFT_RIGHT = 60, KEYCODE_TAB = 61, KEYCODE_SPACE = 62,
        KEYCODE_ENTER = 66, KEYCODE_DEL = 67, KEYCODE_GRAVE = 68,
        KEYCODE_MINUS = 69, KEYCODE_EQUALS = 70, KEYCODE_LEFT_BRACKET = 71,
        KEYCODE_RIGHT_BRACKET = 72, KEYCODE_BACKSLASH = 73, KEYCODE_SEMICOLON = 74,
        KEYCODE_APOSTROPHE = 75, KEYCODE_SLASH = 76, KEYCODE_PLUS = 81;
    public static final int KEYCODE_PAGE_UP = 92, KEYCODE_PAGE_DOWN = 93,
        KEYCODE_ESCAPE = 111, KEYCODE_FORWARD_DEL = 112, KEYCODE_CTRL_LEFT = 113,
        KEYCODE_CTRL_RIGHT = 114, KEYCODE_CAPS_LOCK = 115,
        KEYCODE_META_LEFT = 117, KEYCODE_META_RIGHT = 118,
        KEYCODE_MOVE_HOME = 122, KEYCODE_MOVE_END = 123, KEYCODE_INSERT = 124, KEYCODE_FORWARD = 125;
    public static final int KEYCODE_F1 = 131, KEYCODE_F2 = 132, KEYCODE_F3 = 133,
        KEYCODE_F4 = 134, KEYCODE_F5 = 135, KEYCODE_F6 = 136, KEYCODE_F7 = 137,
        KEYCODE_F8 = 138, KEYCODE_F9 = 139, KEYCODE_F10 = 140, KEYCODE_F11 = 141,
        KEYCODE_F12 = 142, KEYCODE_NUM_LOCK = 143, KEYCODE_NUMPAD_0 = 144,
        KEYCODE_NUMPAD_1 = 145, KEYCODE_NUMPAD_2 = 146, KEYCODE_NUMPAD_3 = 147,
        KEYCODE_NUMPAD_4 = 148, KEYCODE_NUMPAD_5 = 149, KEYCODE_NUMPAD_6 = 150,
        KEYCODE_NUMPAD_7 = 151, KEYCODE_NUMPAD_8 = 152, KEYCODE_NUMPAD_9 = 153,
        KEYCODE_NUMPAD_DIVIDE = 154, KEYCODE_NUMPAD_MULTIPLY = 155,
        KEYCODE_NUMPAD_SUBTRACT = 156, KEYCODE_NUMPAD_ADD = 157,
        KEYCODE_NUMPAD_DOT = 158, KEYCODE_NUMPAD_COMMA = 159,
        KEYCODE_NUMPAD_ENTER = 160, KEYCODE_NUMPAD_EQUALS = 161;

    private final int action, keyCode, repeat, deviceId, scanCode, source;
    private final long eventTime;
    public KeyEvent(long downTime, long eventTime, int action, int code, int repeat,
            int metaState, int deviceId, int scanCode, int flags, int source) {
        this.action = action; this.keyCode = code; this.repeat = repeat;
        this.deviceId = deviceId; this.scanCode = scanCode; this.eventTime = eventTime;
        this.source = source;
    }
    public int getAction() { return action; }
    public int getKeyCode() { return keyCode; }
    public int getRepeatCount() { return repeat; }
    public int getDeviceId() { return deviceId; }
    public InputDevice getDevice() { return InputDevice.getDevice(deviceId); }
    public int getScanCode() { return scanCode; }
    public long getEventTime() { return eventTime; }
    public boolean isFromSource(int candidate) { return (source & candidate) == candidate; }
    public boolean isSystem() {
        return keyCode == KEYCODE_HOME || keyCode == KEYCODE_BACK || keyCode == KEYCODE_POWER
            || keyCode == KEYCODE_VOLUME_UP || keyCode == KEYCODE_VOLUME_DOWN;
    }
}
