package dev.loopy.desktop;

import android.view.KeyEvent;
import android.view.InputDevice;
import java.util.HashMap;
import java.util.Map;

/** Routes focused hardware keys; never relies on Android delivering global shortcuts. */
final class KeyboardRouter {
    enum Shortcut { LAUNCHER, APP_SWITCHER, APP_SWITCHER_PREVIOUS, WORKSPACE_NEXT, WORKSPACE_PREV, LANGUAGE_SWITCH, SETTINGS, OVERVIEW, TERMINAL,
        WORKSPACE_SELECT_1, WORKSPACE_SELECT_2, WORKSPACE_SELECT_3, WORKSPACE_SELECT_4, WORKSPACE_SELECT_5,
        WORKSPACE_SELECT_6, WORKSPACE_SELECT_7, WORKSPACE_SELECT_8, WORKSPACE_SELECT_9, WORKSPACE_SELECT_10,
        WORKSPACE_MOVE_1, WORKSPACE_MOVE_2, WORKSPACE_MOVE_3, WORKSPACE_MOVE_4, WORKSPACE_MOVE_5,
        WORKSPACE_MOVE_6, WORKSPACE_MOVE_7, WORKSPACE_MOVE_8, WORKSPACE_MOVE_9, WORKSPACE_MOVE_10,
        EDIT_COPY, EDIT_PASTE, EDIT_PASTE_PLAIN, EDIT_CUT, EDIT_SELECT_ALL, EDIT_UNDO, EDIT_REDO,
        EDIT_FIND, EDIT_FIND_NEXT, EDIT_FIND_PREV, EDIT_LOCATION, EDIT_SAVE, EDIT_SAVE_AS,
        EDIT_OPEN, EDIT_NEW, EDIT_NEW_WINDOW, EDIT_NEW_TAB, EDIT_REOPEN_TAB, EDIT_RELOAD,
        EDIT_PRINT, EDIT_CLOSE, EDIT_QUIT, EDIT_MINIMIZE, EDIT_DOCSTART, EDIT_DOCEND,
        EDIT_LINESTART, EDIT_LINEEND, EDIT_WORDLEFT, EDIT_WORDRIGHT, EDIT_DELETEWORD,
        EDIT_DELETELINE, EDIT_ZOOM_IN, EDIT_ZOOM_OUT, EDIT_ZOOM_RESET,
        EDIT_SELECT_DOCSTART, EDIT_SELECT_DOCEND, EDIT_SELECT_LINESTART, EDIT_SELECT_LINEEND,
        EDIT_SELECT_WORDLEFT, EDIT_SELECT_WORDRIGHT }
    interface Output { void key(int code, boolean pressed); void shortcut(Shortcut action); }

    private static final int CONSUMED = -1;
    private final Map<Long, Integer> held = new HashMap<>();
    private final Map<Integer, Integer> counts = new HashMap<>();
    private final InputSettings settings;
    private final Output output;
    private int capsHolds;
    private long capsDownTime;
    private boolean capsUsed;

    KeyboardRouter(InputSettings settings, Output output) { this.settings = settings; this.output = output; }

    boolean key(KeyEvent event) {
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        long id = ((long) event.getDeviceId() << 32) | (event.getKeyCode() & 0xffffffffL);
        if (action == KeyEvent.ACTION_UP) {
            Integer mapped = held.remove(id);
            if (mapped == null) return false;
            if (event.getKeyCode() == KeyEvent.KEYCODE_CAPS_LOCK) {
                capsHolds--;
                long heldMillis = event.getEventTime() - capsDownTime;
                if (capsHolds == 0 && !capsUsed && heldMillis >= 0 && heldMillis <= 200)
                    output.shortcut(Shortcut.LANGUAGE_SWITCH);
            }
            if (mapped > 0) releaseCode(mapped);
            return true;
        }
        // Android also synthesizes BACK/FORWARD keys around a mouse button event.
        // PointerRouter supplies the guest button; consume its duplicate Android key pair.
        if ((event.isFromSource(InputDevice.SOURCE_MOUSE) || event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE))
                && (event.getKeyCode() == KeyEvent.KEYCODE_BACK || event.getKeyCode() == KeyEvent.KEYCODE_FORWARD)) {
            held.put(id, CONSUMED); return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_LANGUAGE_SWITCH) {
            if (!held.containsKey(id)) output.shortcut(Shortcut.LANGUAGE_SWITCH);
            held.put(id, CONSUMED); return true;
        }
        // Lenovo converts a physical KEY_ESC to Android BACK before delivery,
        // retaining scan 1. Keep its balanced pair in Linux; navigation gestures,
        // virtual IME events and the actual KEY_BACK scan remain Android-owned.
        boolean physicalEscape = physicalEscape(event);
        if (event.isSystem() && !systemModifier(event.getKeyCode()) && !physicalEscape) return false;
        if (held.containsKey(id)) {
            // Normal Linux keys repeat in the guest. Semantic navigation needs
            // Android's hardware repeat since its key pair was consumed here.
            if (settings.macLayout && held.get(id) == CONSUMED && event.getRepeatCount() > 0
                    && !numberKey(event.getKeyCode())) {
                Shortcut repeated = macShortcut(event.getKeyCode());
                if (repeated != null && repeatable(repeated)) output.shortcut(repeated);
            }
            return true;
        }
        int scan = event.getScanCode();
        int code = physicalEscape ? 1 : scan > 0 && scan <= 247 ? scan : EvdevKeys.fromAndroid(event.getKeyCode());
        // PLUS without a scan has no safe plain-key fallback: its Shift level
        // is unknown. Cmd+PLUS is already a semantic action, so consume only
        // that chord without inventing an unshifted equal key for other input.
        if (code == 0 && settings.macLayout && capsHolds == 0 && event.getKeyCode() == KeyEvent.KEYCODE_PLUS
                && (counts.containsKey(125) || counts.containsKey(126))) {
            output.shortcut(Shortcut.EDIT_ZOOM_IN); held.put(id, CONSUMED); return true;
        }
        if (code == 0) return false;
        if (settings.macLayout) {
            // The key nearest the space bar is Cmd; the former Super key is Option.
            if (code == 56) code = 125;
            else if (code == 100) code = 126;
            else if (code == 125) code = 56;
            else if (code == 126) code = 100;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_CAPS_LOCK) {
            if (capsHolds == 0) { capsUsed = false; capsDownTime = event.getEventTime(); }
            capsHolds++; held.put(id, CONSUMED); return true;
        }
        if (capsHolds > 0) {
            capsUsed = true;
            int navigation = navigation(code);
            if (navigation != 0) code = navigation;
            else if (code >= 2 && code <= 11) code = 59 + code - 2;
            else if (code == 12) code = 87;
            else if (code == 13) code = 88;
            else if (code == 32 || code == 33) {
                output.shortcut(code == 32 ? Shortcut.WORKSPACE_PREV : Shortcut.WORKSPACE_NEXT);
                held.put(id, CONSUMED); return true;
            }
        } else {
            if (settings.macLayout && numberKey(event.getKeyCode())
                    && (counts.containsKey(125) || counts.containsKey(126))
                    && !counts.containsKey(56) && !counts.containsKey(100)) {
                // Physical Alt occupies Cmd's position, but Alt+digits is the
                // user's tmux shortcut. Send native Alt, not an app Ctrl chord.
                pressCode(56); pressCode(code); releaseCode(code); releaseCode(56);
                held.put(id, CONSUMED); return true;
            }
            Shortcut shortcut = code == 183 ? Shortcut.WORKSPACE_PREV : code == 184 ? Shortcut.WORKSPACE_NEXT : null;
            if (shortcut == null) shortcut = numberedWorkspace(event.getKeyCode());
            if (shortcut == null && settings.macLayout) shortcut = macShortcut(event.getKeyCode());
            if (shortcut == null) shortcut = shortcut(event.getKeyCode());
            if (shortcut != null) {
                output.shortcut(shortcut); held.put(id, CONSUMED); return true;
            }
        }
        if (settings.macLayout && !evdevModifier(code)
                && (counts.containsKey(125) || counts.containsKey(126))) {
            // App-defined Cmd shortcuts (bold, bookmarks, numbered tabs, etc.)
            // use a balanced Ctrl chord without leaving a synthetic Ctrl held.
            pressCode(29); pressCode(code); releaseCode(code); releaseCode(29);
            held.put(id, CONSUMED); return true;
        }
        held.put(id, code);
        pressCode(code);
        return true;
    }

    private static boolean physicalEscape(KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK || event.getScanCode() != 1
                || !event.isFromSource(InputDevice.SOURCE_KEYBOARD)) return false;
        InputDevice device = event.getDevice();
        return device != null && !device.isVirtual();
    }

    private static boolean repeatable(Shortcut shortcut) {
        String name = shortcut.name();
        return name.startsWith("EDIT_SELECT_") || name.startsWith("EDIT_WORD") || name.startsWith("EDIT_LINE")
            || name.startsWith("EDIT_DOC") || name.startsWith("EDIT_DELETE") || name.startsWith("EDIT_ZOOM_")
            || shortcut == Shortcut.EDIT_UNDO || shortcut == Shortcut.EDIT_REDO;
    }
    private static boolean evdevModifier(int code) {
        return code == 29 || code == 97 || code == 42 || code == 54 || code == 56 || code == 100
            || code == 125 || code == 126;
    }

    private Shortcut numberedWorkspace(int key) {
        if (!numberKey(key)) return null;
        // The labelled Meta key retains workspace navigation after Alt/Meta swap.
        boolean macDesktopKey = settings.macLayout && (counts.containsKey(56) || counts.containsKey(100));
        if (!macDesktopKey && !modifierHeld()) return null;
        int number = key == KeyEvent.KEYCODE_0 ? 10 : key - KeyEvent.KEYCODE_0;
        boolean shift = counts.containsKey(42) || counts.containsKey(54);
        return Shortcut.valueOf((shift ? "WORKSPACE_MOVE_" : "WORKSPACE_SELECT_") + number);
    }

    private static boolean numberKey(int key) { return key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9; }

    private Shortcut macShortcut(int key) {
        boolean cmd = counts.containsKey(125) || counts.containsKey(126);
        boolean option = counts.containsKey(56) || counts.containsKey(100);
        boolean shift = counts.containsKey(42) || counts.containsKey(54);
        if (cmd) switch (key) {
            case KeyEvent.KEYCODE_C: return Shortcut.EDIT_COPY;
            case KeyEvent.KEYCODE_V: return shift ? Shortcut.EDIT_PASTE_PLAIN : Shortcut.EDIT_PASTE;
            case KeyEvent.KEYCODE_X: return Shortcut.EDIT_CUT;
            case KeyEvent.KEYCODE_A: return Shortcut.EDIT_SELECT_ALL;
            case KeyEvent.KEYCODE_Z: return shift ? Shortcut.EDIT_REDO : Shortcut.EDIT_UNDO;
            case KeyEvent.KEYCODE_F: return Shortcut.EDIT_FIND;
            case KeyEvent.KEYCODE_G: return shift ? Shortcut.EDIT_FIND_PREV : Shortcut.EDIT_FIND_NEXT;
            case KeyEvent.KEYCODE_L: return Shortcut.EDIT_LOCATION;
            case KeyEvent.KEYCODE_S: return shift ? Shortcut.EDIT_SAVE_AS : Shortcut.EDIT_SAVE;
            case KeyEvent.KEYCODE_O: return Shortcut.EDIT_OPEN;
            case KeyEvent.KEYCODE_N: return shift ? Shortcut.EDIT_NEW_WINDOW : Shortcut.EDIT_NEW;
            case KeyEvent.KEYCODE_T: return shift ? Shortcut.EDIT_REOPEN_TAB : Shortcut.EDIT_NEW_TAB;
            case KeyEvent.KEYCODE_R: return Shortcut.EDIT_RELOAD;
            case KeyEvent.KEYCODE_P: return Shortcut.EDIT_PRINT;
            case KeyEvent.KEYCODE_W: return Shortcut.EDIT_CLOSE;
            case KeyEvent.KEYCODE_Q: return Shortcut.EDIT_QUIT;
            case KeyEvent.KEYCODE_M: case KeyEvent.KEYCODE_H: return Shortcut.EDIT_MINIMIZE;
            case KeyEvent.KEYCODE_DPAD_UP: return shift ? Shortcut.EDIT_SELECT_DOCSTART : Shortcut.EDIT_DOCSTART;
            case KeyEvent.KEYCODE_DPAD_DOWN: return shift ? Shortcut.EDIT_SELECT_DOCEND : Shortcut.EDIT_DOCEND;
            case KeyEvent.KEYCODE_DPAD_LEFT: return shift ? Shortcut.EDIT_SELECT_LINESTART : Shortcut.EDIT_LINESTART;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return shift ? Shortcut.EDIT_SELECT_LINEEND : Shortcut.EDIT_LINEEND;
            case KeyEvent.KEYCODE_DEL: return Shortcut.EDIT_DELETELINE;
            case KeyEvent.KEYCODE_EQUALS: case KeyEvent.KEYCODE_PLUS:
            case KeyEvent.KEYCODE_NUMPAD_ADD: return Shortcut.EDIT_ZOOM_IN;
            case KeyEvent.KEYCODE_MINUS: case KeyEvent.KEYCODE_NUMPAD_SUBTRACT: return Shortcut.EDIT_ZOOM_OUT;
            case KeyEvent.KEYCODE_0: return Shortcut.EDIT_ZOOM_RESET;
            case KeyEvent.KEYCODE_ENTER: return Shortcut.TERMINAL;
            case KeyEvent.KEYCODE_SPACE: return Shortcut.LAUNCHER;
            case KeyEvent.KEYCODE_TAB: return shift ? Shortcut.APP_SWITCHER_PREVIOUS : Shortcut.APP_SWITCHER;
            case KeyEvent.KEYCODE_COMMA: return Shortcut.SETTINGS;
        }
        if (option && !cmd) switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return shift ? Shortcut.EDIT_SELECT_WORDLEFT : Shortcut.EDIT_WORDLEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return shift ? Shortcut.EDIT_SELECT_WORDRIGHT : Shortcut.EDIT_WORDRIGHT;
            case KeyEvent.KEYCODE_DEL: return Shortcut.EDIT_DELETEWORD;
        }
        return null;
    }

    private Shortcut shortcut(int keyCode) {
        if (!modifierHeld()) return null;
        switch (keyCode) {
            case KeyEvent.KEYCODE_SPACE: return Shortcut.LAUNCHER;
            case KeyEvent.KEYCODE_TAB: return counts.containsKey(42) || counts.containsKey(54)
                ? Shortcut.APP_SWITCHER_PREVIOUS : Shortcut.APP_SWITCHER;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return Shortcut.WORKSPACE_NEXT;
            case KeyEvent.KEYCODE_DPAD_LEFT: return Shortcut.WORKSPACE_PREV;
            case KeyEvent.KEYCODE_COMMA: return Shortcut.SETTINGS;
            default: return null;
        }
    }

    private boolean modifierHeld() {
        boolean ctrl = counts.containsKey(29) || counts.containsKey(97);
        boolean alt = counts.containsKey(56) || counts.containsKey(100);
        boolean meta = counts.containsKey(125) || counts.containsKey(126);
        switch (settings.modifier) {
            case META: return meta;
            case ALT: return alt;
            default: return ctrl && alt;
        }
    }

    boolean navigationHeld() { return capsHolds > 0; }

    private static boolean systemModifier(int code) {
        return code == KeyEvent.KEYCODE_CAPS_LOCK || code == KeyEvent.KEYCODE_META_LEFT
            || code == KeyEvent.KEYCODE_META_RIGHT || code == KeyEvent.KEYCODE_ALT_LEFT
            || code == KeyEvent.KEYCODE_ALT_RIGHT || code == KeyEvent.KEYCODE_CTRL_LEFT
            || code == KeyEvent.KEYCODE_CTRL_RIGHT;
    }

    private static int navigation(int code) {
        switch (code) {
            case 35: return 105; // H: left
            case 36: return 108; // J: down
            case 37: return 103; // K: up
            case 38: return 106; // L: right
            default: return 0;
        }
    }

    private void pressCode(int code) {
        int count = counts.containsKey(code) ? counts.get(code) : 0;
        counts.put(code, count + 1);
        if (count == 0 && !(settings.macLayout && (code == 125 || code == 126))) output.key(code, true);
    }
    private void releaseCode(int code) {
        int remaining = counts.get(code) - 1;
        if (remaining == 0) {
            counts.remove(code);
            if (!(settings.macLayout && (code == 125 || code == 126))) output.key(code, false);
        }
        else counts.put(code, remaining);
    }

    void release() {
        for (int code : new java.util.TreeSet<>(counts.keySet()))
            if (!(settings.macLayout && (code == 125 || code == 126))) output.key(code, false);
        held.clear(); counts.clear(); capsHolds = 0; capsUsed = true;
    }

    /** A removed keyboard may never send key-up; retain keys held by other devices. */
    void releaseDevice(int deviceId) {
        for (long id : new java.util.TreeSet<>(held.keySet())) {
            if ((int) (id >> 32) != deviceId) continue;
            int code = held.remove(id);
            if ((int) id == KeyEvent.KEYCODE_CAPS_LOCK) { capsHolds--; capsUsed = true; }
            if (code > 0) releaseCode(code);
        }
    }
}
