package dev.loopy.desktop;

import java.io.IOException;
import java.nio.file.Path;

/** Publishes the first Omarchy HOME or missing default artwork without replacement. */
final class HomeFilePublisher {
    static { System.loadLibrary("loopy_files"); }
    static boolean publish(Path staging, Path home) throws IOException {
        int result = moveNoReplace(staging.toAbsolutePath().toString(), home.toAbsolutePath().toString());
        if (result < 0) throw new IOException("Omarchy HOME publication failed (errno " + -result + ")");
        return result == 0;
    }
    static boolean publishArtwork(Path staging, Path target) throws IOException {
        int result = moveArtworkNoReplace(staging.toAbsolutePath().toString(), target.toAbsolutePath().toString());
        if (result < 0) throw new IOException("Omarchy artwork publication failed (errno " + -result + ")");
        return result == 0;
    }
    private static native int moveNoReplace(String staging, String home);
    private static native int moveArtworkNoReplace(String staging, String target);
    private HomeFilePublisher() { }
}
