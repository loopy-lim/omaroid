package dev.loopy.desktop;

/** Explicit native handoff takes priority over retained builtin desktop ownership. */
final class InputTargetPolicy {
    enum KeyTarget { BUILTIN, ANDROID, NATIVE_CONTROLS }

    static boolean builtin(boolean nativeOwner) { return !nativeOwner; }

    static KeyTarget key(boolean nativeOwner, boolean freshDown, boolean emergencyChord) {
        if (!nativeOwner) return KeyTarget.BUILTIN;
        return freshDown && emergencyChord ? KeyTarget.NATIVE_CONTROLS : KeyTarget.ANDROID;
    }
}
