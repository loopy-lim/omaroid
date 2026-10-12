package dev.loopy.desktop;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;
import android.view.MotionEvent;

/** Framework focus/chrome state supplied to the production service. */
public final class MainActivity extends Context {
    public boolean fullSurface;
    public int keyEvents;
    public int priorityRefreshes;
    public int motionEvents;
    public int modeSelections;
    private final DesktopSurface surface = new DesktopSurface();
    public boolean activeFullSurface() { return fullSurface; }
    public boolean routeCapturedKey(KeyEvent event) { keyEvents++; return true; }
    public void routeCapturedMotion(MotionEvent event) { motionEvents++; }
    public DesktopSurface terminalSurface() { return surface; }
    public void refreshInputPriority() { priorityRefreshes++; }
    public void chooseMode(ModePolicy.Choice choice) { modeSelections++; }
    public SharedPreferences getSharedPreferences(String name, int mode) { return null; }
}
