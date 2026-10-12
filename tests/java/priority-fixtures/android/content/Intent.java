package android.content;

public final class Intent {
    public static final int FLAG_ACTIVITY_NEW_TASK = 0x10000000, FLAG_ACTIVITY_REORDER_TO_FRONT = 0x20000;
    public final Class<?> target;
    public final java.util.Map<String, String> extras = new java.util.HashMap<>();
    public Intent(Context context, Class<?> target) { this.target = target; }
    public Intent addFlags(int flags) { return this; }
    public Intent putExtra(String name, String value) { extras.put(name, value); return this; }
}
