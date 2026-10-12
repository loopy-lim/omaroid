package android.accessibilityservice;

/** Public key/motion configuration boundary, observed by the host regression. */
public final class AccessibilityServiceInfo {
    public static final int FLAG_REQUEST_FILTER_KEY_EVENTS = 32;
    public static final int CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS = 8;
    public int flags;
    private int sources;
    public int getCapabilities() { return CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS; }
    public void setMotionEventSources(int value) { sources = value; }
    public int getMotionEventSources() { return sources; }
}
