package dev.loopy.desktop;

import java.io.IOException;
import java.nio.file.Path;

/** Atomic no-replace publication at the kernel boundary; no additional Android permission. */
final class CacheFilePublisher {
    static { System.loadLibrary("loopy_files"); }
    static boolean publish(Path temporary, Path target) throws IOException {
        int result = moveNoReplace(temporary.toString(), target.toString());
        if (result == 0) return true;
        if (result == 1) return false;
        throw new IOException("Atomic completion cache publication failed: errno " + -result);
    }
    private static native int moveNoReplace(String temporary, String target);
    private CacheFilePublisher() { }
}
