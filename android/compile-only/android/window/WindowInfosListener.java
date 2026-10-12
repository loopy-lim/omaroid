package android.window;

import android.util.Pair;
import android.util.Size;
import android.view.InputWindowHandle;

/** Android16 ABI declaration only. Runtime resolves the actual framework superclass. */
public abstract class WindowInfosListener {
    public WindowInfosListener() { throw new AssertionError("compile-only"); }
    public abstract void onWindowInfosChanged(InputWindowHandle[] windows, DisplayInfo[] displays);
    public Pair<InputWindowHandle[], DisplayInfo[]> register() { throw new AssertionError("compile-only"); }
    public void unregister() { throw new AssertionError("compile-only"); }
    public static final class DisplayInfo {
        public final int mDisplayId;
        public final Size mLogicalSize;
        private DisplayInfo() { throw new AssertionError("compile-only"); }
    }
}
