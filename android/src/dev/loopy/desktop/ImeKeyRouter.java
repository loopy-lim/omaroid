package dev.loopy.desktop;

import android.view.KeyEvent;
import java.util.HashSet;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.Predicate;

/** Each admitted DOWN queues a complete guest pair; its Android UP is consumed once. */
final class ImeKeyRouter {
    private final IntPredicate send;
    private final Set<Long> held = new HashSet<>();
    ImeKeyRouter(IntPredicate send) { this.send = send; }
    boolean route(KeyEvent event, Predicate<KeyEvent> fallback) {
        // Rejection must not execute the same semantic key out of order via JNI.
        return ImeInputPolicy.key(event.getKeyCode()) != null ? key(event) : fallback.test(event);
    }
    boolean key(KeyEvent event) {
        long id = ((long) event.getDeviceId() << 32) | (event.getKeyCode() & 0xffffffffL);
        if (event.getAction() == KeyEvent.ACTION_UP) return held.remove(id);
        if (event.getAction() != KeyEvent.ACTION_DOWN || ImeInputPolicy.key(event.getKeyCode()) == null) return false;
        if (held.contains(id) && event.getRepeatCount() == 0) return true;
        if (!send.test(event.getKeyCode())) return false;
        held.add(id); return true;
    }
    void release() { held.clear(); }
}
