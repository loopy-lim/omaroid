package dev.loopy.desktop;

import android.content.Context;

/** Persisted handoff state boundary; all accessibility routing remains production code. */
final class NativeTermuxBridge {
    static boolean nativeOwner;
    static boolean nativeInputOwner(Context context) { return nativeOwner; }
}
