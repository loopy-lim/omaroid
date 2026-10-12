package android.view;

/** Android API source masks used by the adapter; no device registry is needed. */
public final class InputDevice {
    public static final int SOURCE_KEYBOARD = 257;
    public static final int SOURCE_TOUCHSCREEN = 4098;
    public static final int SOURCE_MOUSE = 8194;
    public static final int SOURCE_MOUSE_RELATIVE = 131076;
    public static final int SOURCE_TOUCHPAD = 1048584;
    private final boolean virtual;
    public InputDevice(boolean virtual) { this.virtual = virtual; }
    public static InputDevice getDevice(int id) { return new InputDevice(id < 0); }
    public boolean isVirtual() { return virtual; }
}
