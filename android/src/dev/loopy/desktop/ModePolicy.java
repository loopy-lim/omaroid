package dev.loopy.desktop;

/** User choice has priority; either external input capability is enough to dock. */
public final class ModePolicy {
    public enum Choice { AUTO, TABLET, DESKTOP }
    public final Choice choice;
    public ModePolicy(Choice choice) {
        if (choice == null) throw new IllegalArgumentException("mode choice required");
        this.choice = choice;
    }
    public boolean desktop(boolean keyboard, boolean pointer) {
        return choice == Choice.DESKTOP || choice == Choice.AUTO && (keyboard || pointer);
    }
}
