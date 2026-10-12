package dev.loopy.desktop;

import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Bounds each guest job while preserving Unicode and the whole admitted paste. */
final class ImeInputPolicy {
    private static final int CHUNK_BYTES = 4096, JSON_BYTES = 12000, TOTAL_BYTES = 65536;
    private static final Set<String> WINDOWS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "fullscreen", "floating", "focus-left", "focus-right", "focus-next", "focus-prev",
        "focus-up", "focus-down", "resize-grow-width", "resize-shrink-width",
        "resize-grow-height", "resize-shrink-height", "close",
        "scale-100", "scale-125", "scale-150", "scale-175", "scale-200")));

    static List<String> chunks(String text) {
        if (text == null) throw new IllegalArgumentException("Missing input text");
        List<String> result = new ArrayList<>();
        int start = 0, bytes = 0, escaped = 0, total = 0;
        for (int offset = 0; offset < text.length();) {
            int code = text.codePointAt(offset);
            if (code == 0 || code >= 0xd800 && code <= 0xdfff)
                throw new IllegalArgumentException("Invalid input Unicode");
            int size = code < 0x80 ? 1 : code < 0x800 ? 2 : code < 0x10000 ? 3 : 4;
            int jsonSize = code < 32 ? 6 : code == '"' || code == '\\' || code == '/' ? 2 : size;
            total += size;
            if (total > TOTAL_BYTES) throw new IllegalArgumentException("Input exceeds total limit");
            if (bytes + size > CHUNK_BYTES || escaped + jsonSize > JSON_BYTES) {
                result.add(text.substring(start, offset)); start = offset; bytes = escaped = 0;
            }
            bytes += size; escaped += jsonSize;
            offset += Character.charCount(code);
        }
        result.add(text.substring(start));
        return result;
    }

    static boolean window(String operation) { return operation != null && WINDOWS.contains(operation); }
    static String key(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_ENTER: return "Return";
            case KeyEvent.KEYCODE_DEL: return "BackSpace";
            case KeyEvent.KEYCODE_FORWARD_DEL: return "Delete";
            case KeyEvent.KEYCODE_TAB: return "Tab";
            case KeyEvent.KEYCODE_ESCAPE: return "Escape";
            case KeyEvent.KEYCODE_DPAD_UP: return "Up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "Down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "Left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "Right";
            case KeyEvent.KEYCODE_MOVE_HOME: return "Home";
            case KeyEvent.KEYCODE_MOVE_END: return "End";
            case KeyEvent.KEYCODE_PAGE_UP: return "Prior";
            case KeyEvent.KEYCODE_PAGE_DOWN: return "Next";
            default: return null;
        }
    }
}
