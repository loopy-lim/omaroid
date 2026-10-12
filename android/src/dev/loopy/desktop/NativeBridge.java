package dev.loopy.desktop;

import android.view.Surface;

/** Narrow JNI boundary; protocol, FD and pixel ownership stay in the native host. */
public final class NativeBridge {
    static { System.loadLibrary("loopy_wayland"); }
    private NativeBridge() { }
    public static native boolean start(Surface surface, String socketPath);
    public static native boolean startHeadless(String socketPath, int width, int height);
    public static native long attachSurface(Surface surface);
    public static native void detachSurface(long attachmentToken);
    public static native long surfaceToken();
    public static native void setRefreshRate(long attachmentToken, int millihz);
    public static native void stop();
    public static native void key(int evdevCode, boolean pressed);
    public static native void pointer(double x, double y, int button, boolean pressed, double verticalScroll);
    public static native void scroll(double x, double y, double horizontal, double vertical);
    public static native long frameCount();
    public static native String diagnostics();
    public static native void setClipboard(String text);
    public static native String getClipboard();
    public static native long clipboardRevision();
}
