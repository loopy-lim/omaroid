package android.view;

import android.os.IBinder;

/** Android16 ABI declaration only. Never package this class or execute its bodies. */
public final class InputWindowHandle {
    public int displayId;
    public int ownerUid;
    public int ownerPid;
    public int layoutParamsType;
    public int inputConfig;
    public IBinder getWindowToken() { throw new AssertionError("compile-only"); }
}
