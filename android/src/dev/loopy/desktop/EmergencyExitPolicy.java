package dev.loopy.desktop;

import java.util.HashSet;
import java.util.Set;

/** Escape belongs to the emergency chord until its matching device releases it. */
final class EmergencyExitPolicy {
    private final Set<Integer> held = new HashSet<>();
    boolean consume(int device, int key, boolean down, boolean control, boolean alt) {
        if (key != 111) return false; // Android KEYCODE_ESCAPE, independent of framework for policy tests.
        if (!down) return held.remove(device);
        if (held.contains(device)) return true;
        if (!control || !alt) return false;
        held.add(device);
        return true;
    }
    void clear() { held.clear(); }
}
