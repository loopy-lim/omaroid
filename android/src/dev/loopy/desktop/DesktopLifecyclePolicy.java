package dev.loopy.desktop;

/** Failure recovery belongs to an explicit user action; readiness belongs to the live token. */
public final class DesktopLifecyclePolicy {
    private boolean presentationRetryRequired;

    public static boolean recoveryNeeded(boolean running, boolean needsRestart, boolean stopping) {
        return !running && needsRestart && !stopping;
    }
    public boolean mayAttach() { return !presentationRetryRequired; }
    public void retryPresentation() { presentationRetryRequired = false; }

    public boolean canEnterFullscreen(boolean running, boolean needsRestart, boolean stopping,
            boolean attached, String connectedToken, String currentToken, boolean readyMarker) {
        return mayAttach() && running && !needsRestart && !stopping && attached && readyMarker
            && connectedToken != null && !connectedToken.isEmpty() && connectedToken.equals(currentToken);
    }

    public String observeSurfaceFailure(boolean running, boolean stopping, boolean attached, String diagnostics) {
        if (!running || stopping || attached || diagnostics == null || !diagnostics.startsWith("running:")
                || !diagnostics.contains("output=headless")) return "";
        String field = " surfaceError=";
        int start = diagnostics.indexOf(field);
        if (start < 0) return "";
        start += field.length();
        int end = diagnostics.indexOf(" clipboard=", start);
        if (end < 0) end = diagnostics.length();
        String error = diagnostics.substring(start, end).trim();
        if (!error.isEmpty()) presentationRetryRequired = true;
        return error;
    }
}
