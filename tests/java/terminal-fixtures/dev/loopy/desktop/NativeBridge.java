package dev.loopy.desktop;

import java.util.ArrayList;
import java.util.List;

/** JNI boundary recorder: tests execute the production adapter and inspect its output. */
final class NativeBridge {
    static final List<String> keys = new ArrayList<>();
    static final List<String> pointers = new ArrayList<>();
    static final List<String> scrolls = new ArrayList<>();
    static void clear() { keys.clear(); pointers.clear(); scrolls.clear(); }
    static void key(int code, boolean pressed) { keys.add(code + ":" + pressed); }
    static void pointer(float x, float y, int button, boolean pressed, float scroll) {
        pointers.add(x + ":" + y + ":" + button + ":" + pressed + ":" + scroll);
    }
    static void scroll(float x, float y, float horizontal, float vertical) {
        scrolls.add(x + ":" + y + ":" + horizontal + ":" + vertical);
    }
}
