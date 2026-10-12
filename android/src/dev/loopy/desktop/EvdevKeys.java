package dev.loopy.desktop;

import android.view.KeyEvent;

/** US physical-key fallback for Android events that do not carry a Linux scan code. */
public final class EvdevKeys {
    private static final int[] LETTERS = {30,48,46,32,18,33,34,35,23,36,37,38,50,49,24,25,16,19,31,20,22,47,17,45,21,44};
    private static final int[] KEYPAD = {82,79,80,81,75,76,77,71,72,73};
    private EvdevKeys() { }
    public static int fromAndroid(int code) {
        if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) return LETTERS[code - KeyEvent.KEYCODE_A];
        if (code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9)
            return KEYPAD[code - KeyEvent.KEYCODE_NUMPAD_0];
        if (code == KeyEvent.KEYCODE_0) return 11;
        if (code >= KeyEvent.KEYCODE_1 && code <= KeyEvent.KEYCODE_9) return code - KeyEvent.KEYCODE_1 + 2;
        if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F10) return code - KeyEvent.KEYCODE_F1 + 59;
        switch (code) {
            case KeyEvent.KEYCODE_ENTER: return 28;
            case KeyEvent.KEYCODE_SPACE: return 57;
            case KeyEvent.KEYCODE_DEL: return 14;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 111;
            case KeyEvent.KEYCODE_TAB: return 15;
            case KeyEvent.KEYCODE_ESCAPE: return 1;
            case KeyEvent.KEYCODE_SHIFT_LEFT: return 42;
            case KeyEvent.KEYCODE_SHIFT_RIGHT: return 54;
            case KeyEvent.KEYCODE_CTRL_LEFT: return 29;
            case KeyEvent.KEYCODE_CTRL_RIGHT: return 97;
            case KeyEvent.KEYCODE_ALT_LEFT: return 56;
            case KeyEvent.KEYCODE_ALT_RIGHT: return 100;
            case KeyEvent.KEYCODE_META_LEFT: return 125;
            case KeyEvent.KEYCODE_META_RIGHT: return 126;
            case KeyEvent.KEYCODE_CAPS_LOCK: return 58;
            case KeyEvent.KEYCODE_NUM_LOCK: return 69;
            case KeyEvent.KEYCODE_NUMPAD_DIVIDE: return 98;
            case KeyEvent.KEYCODE_NUMPAD_MULTIPLY: return 55;
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return 74;
            case KeyEvent.KEYCODE_NUMPAD_ADD: return 78;
            case KeyEvent.KEYCODE_NUMPAD_DOT: return 83;
            case KeyEvent.KEYCODE_NUMPAD_COMMA: return 121;
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return 96;
            case KeyEvent.KEYCODE_NUMPAD_EQUALS: return 117;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 105;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 106;
            case KeyEvent.KEYCODE_DPAD_UP: return 103;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 108;
            case KeyEvent.KEYCODE_PAGE_UP: return 104;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 109;
            case KeyEvent.KEYCODE_MOVE_HOME: return 102;
            case KeyEvent.KEYCODE_MOVE_END: return 107;
            case KeyEvent.KEYCODE_INSERT: return 110;
            case KeyEvent.KEYCODE_MINUS: return 12;
            case KeyEvent.KEYCODE_EQUALS: return 13;
            case KeyEvent.KEYCODE_LEFT_BRACKET: return 26;
            case KeyEvent.KEYCODE_RIGHT_BRACKET: return 27;
            case KeyEvent.KEYCODE_BACKSLASH: return 43;
            case KeyEvent.KEYCODE_SEMICOLON: return 39;
            case KeyEvent.KEYCODE_APOSTROPHE: return 40;
            case KeyEvent.KEYCODE_GRAVE: return 41;
            case KeyEvent.KEYCODE_COMMA: return 51;
            case KeyEvent.KEYCODE_PERIOD: return 52;
            case KeyEvent.KEYCODE_SLASH: return 53;
            case KeyEvent.KEYCODE_F11: return 87;
            case KeyEvent.KEYCODE_F12: return 88;
            default: return 0;
        }
    }
}
