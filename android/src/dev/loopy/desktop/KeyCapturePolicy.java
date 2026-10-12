package dev.loopy.desktop;

import java.util.HashSet;
import java.util.Set;

/** Keep Android's stream well formed even when desktop focus changes during a chord. */
public final class KeyCapturePolicy {
    private final Set<Long> captured = new HashSet<>();
    public boolean capture(int device, int key, boolean down, boolean active, boolean handled) {
        long identity = ((long) device << 32) | (key & 0xffffffffL);
        if (!down) return captured.remove(identity);
        if (captured.contains(identity)) return true;
        if (!active || !handled) return false;
        captured.add(identity);
        return true;
    }
    public boolean held(int device, int key) {
        return captured.contains(((long) device << 32) | (key & 0xffffffffL));
    }
    public void clear() { captured.clear(); }
    public void clearDevice(int device) { captured.removeIf(identity -> (int) (identity >> 32) == device); }
}
