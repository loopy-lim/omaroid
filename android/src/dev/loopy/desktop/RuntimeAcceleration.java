package dev.loopy.desktop;

import java.util.Map;

/** Use the accelerated PRoot path only on the Android build verified in the real app context. */
final class RuntimeAcceleration {
    private static final String VERIFIED_BUILD =
        "Lenovo/TB522FU_PRC/TB522FU:16/BQ2A.250831.001/15.026.260825C:user/release-keys";

    static void configure(Map<String, String> environment, String fingerprint) {
        // Unknown kernels retain the compatibility path. An OTA needs another
        // app-context exec/fork/thread/Wayland verification before joining this list.
        if (VERIFIED_BUILD.equals(fingerprint)) environment.remove("PROOT_NO_SECCOMP");
        else environment.put("PROOT_NO_SECCOMP", "1");
        environment.put("PROOT_ASSUME_NEW_SECCOMP", "1");
    }

    private RuntimeAcceleration() { }
}
