package dev.loopy.desktop;

import android.app.Activity;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

/** Request up to 144 Hz for this Surface, and report the actually selected rate. */
final class DesktopRefresh implements DisplayManager.DisplayListener {
    private final DesktopSurface view;
    private final DisplayManager displays;
    private boolean listening;
    private int requestedMode, previousMode;

    DesktopRefresh(DesktopSurface view) {
        this.view = view;
        displays = view.getContext().getSystemService(DisplayManager.class);
    }
    void start() {
        if (!listening && displays != null) {
            displays.registerDisplayListener(this, new Handler(Looper.getMainLooper()));
            listening = true;
        }
        apply();
    }
    void apply() {
        Display display = view.getDisplay();
        if (display == null || !view.hostRunning()) return;
        Display.Mode current = display.getMode(), best = current;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (mode.getPhysicalWidth() == current.getPhysicalWidth()
                    && mode.getPhysicalHeight() == current.getPhysicalHeight()
                    && mode.getRefreshRate() <= 144.1f
                    && (best.getRefreshRate() > 144.1f || mode.getRefreshRate() > best.getRefreshRate())) best = mode;
        }
        if (view.getContext() instanceof Activity && best.getRefreshRate() <= 144.1f) {
            Activity activity = (Activity) view.getContext();
            WindowManager.LayoutParams attributes = activity.getWindow().getAttributes();
            if (requestedMode == 0) previousMode = attributes.preferredDisplayModeId;
            requestedMode = best.getModeId();
            if (attributes.preferredDisplayModeId != requestedMode) {
                attributes.preferredDisplayModeId = requestedMode;
                activity.getWindow().setAttributes(attributes);
            }
        }
        Surface surface = view.getHolder().getSurface();
        if (Build.VERSION.SDK_INT >= 30 && surface.isValid()) {
            float requested = Math.min(144f, best.getRefreshRate());
            if (Build.VERSION.SDK_INT >= 31) surface.setFrameRate(requested,
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS);
            else surface.setFrameRate(requested, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
        }
        view.reportRefreshRate(Math.round(Math.min(144f, display.getRefreshRate()) * 1000));
    }
    void stop() {
        if (listening) { displays.unregisterDisplayListener(this); listening = false; }
        if (requestedMode != 0 && view.getContext() instanceof Activity) {
            Activity activity = (Activity) view.getContext();
            WindowManager.LayoutParams attributes = activity.getWindow().getAttributes();
            if (attributes.preferredDisplayModeId == requestedMode) {
                attributes.preferredDisplayModeId = previousMode;
                activity.getWindow().setAttributes(attributes);
            }
        }
        requestedMode = 0;
        Surface surface = view.getHolder().getSurface();
        if (Build.VERSION.SDK_INT >= 30 && surface.isValid())
            surface.setFrameRate(0, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
    }
    @Override public void onDisplayChanged(int id) {
        if (view.getDisplay() != null && id == view.getDisplay().getDisplayId()) apply();
    }
    @Override public void onDisplayAdded(int id) { }
    @Override public void onDisplayRemoved(int id) { }
}
