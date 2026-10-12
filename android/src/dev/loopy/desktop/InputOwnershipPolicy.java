package dev.loopy.desktop;

/** Capture only the focused desktop's physical mouse; Android grants capture asynchronously. */
final class InputOwnershipPolicy {
    static final int NONE = 0, REQUEST = 1, RELEASE = 2;
    private boolean attempted, pending, captured, suspended;

    int update(boolean active, boolean hardwareMouse, boolean focused) {
        if (!active || !hardwareMouse || !focused || suspended) {
            boolean release = captured || pending;
            attempted = false;
            pending = false;
            return release ? RELEASE : NONE;
        }
        if (captured || attempted) return NONE;
        attempted = true;
        pending = true;
        return REQUEST;
    }

    void captured(boolean value) {
        if (captured && !value) attempted = false;
        captured = value;
        pending = false;
    }
    int suspend() {
        suspended = true;
        attempted = false;
        boolean release = captured || pending;
        pending = false;
        return release ? RELEASE : NONE;
    }
    void resume() { suspended = false; attempted = false; }
}
