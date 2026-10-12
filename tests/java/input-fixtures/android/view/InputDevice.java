package android.view;

/** Descriptor fixture; public constants match the Android SDK. */
public final class InputDevice {
    public static final int SOURCE_KEYBOARD = 0x00000101;
    public static final int SOURCE_MOUSE = 0x00002002;
    public static final int SOURCE_MOUSE_RELATIVE = 0x00020004;
    public static final int SOURCE_TOUCHPAD = 0x00100008;
    public static final int SOURCE_TOUCHSCREEN = 0x00001002;
    public static final int KEYBOARD_TYPE_NONE = 0;
    public static final int KEYBOARD_TYPE_NON_ALPHABETIC = 1;
    public static final int KEYBOARD_TYPE_ALPHABETIC = 2;
    private final int id, sources, keyboardType;
    private final String name;
    private final boolean virtual, enabled;
    public InputDevice(int id, String name, int sources, int keyboardType, boolean virtual, boolean enabled) {
        this.id = id; this.name = name; this.sources = sources; this.keyboardType = keyboardType;
        this.virtual = virtual; this.enabled = enabled;
    }
    public static InputDevice getDevice(int id) {
        return new InputDevice(id, "Key fixture", SOURCE_KEYBOARD, KEYBOARD_TYPE_ALPHABETIC, id < 0, true);
    }
    public int getId() { return id; }
    public String getName() { return name; }
    public int getSources() { return sources; }
    public int getKeyboardType() { return keyboardType; }
    public boolean isVirtual() { return virtual; }
    public boolean isEnabled() { return enabled; }
}
