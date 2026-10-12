package dev.loopy.desktop;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Guest display choices. Android lifecycle code does not contain shell policy. */
public enum DisplayProfile {
    TERMINAL("터미널", "/usr/bin/foot", "-o", "csd.preferred=none", "/bin/sh", "-c",
        "printf 'Loopy Desktop — Linux aarch64\\n'; exec /bin/sh"),
    DESKTOP("데스크톱", "/usr/local/bin/loopy-desktop"),
    OMARCHY("Omarchy");

    public final String label;
    public final List<String> command;
    public boolean isDesktop() { return this != TERMINAL; }
    DisplayProfile(String label, String... command) {
        this.label = label;
        this.command = Collections.unmodifiableList(Arrays.asList(command));
    }
}
