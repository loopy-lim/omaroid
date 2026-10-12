package dev.loopy.desktop;

import android.app.Activity;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/** Keeps the desktop on the full tablet screen; Android Back restores its controls. */
final class DesktopChrome {
    private final Activity activity;
    private final View controls;
    private final View status;
    private final View touchMenu;
    private boolean fullscreen;

    DesktopChrome(Activity activity, View controls, View status, View touchMenu) {
        this.activity = activity;
        this.controls = controls;
        this.status = status;
        this.touchMenu = touchMenu;
    }
    boolean fullscreen() { return fullscreen; }
    void fullscreen(boolean value) {
        if (fullscreen == value) return;
        fullscreen = value;
        controls.setVisibility(value ? View.GONE : View.VISIBLE);
        status.setVisibility(value ? View.GONE : View.VISIBLE);
        touchMenu.setVisibility(value ? View.VISIBLE : View.GONE);
        applySystemBars();
    }
    /** Android may restore its bars while another app or a system dialog owns focus. */
    void restoreOnFocus() {
        if (fullscreen) applySystemBars();
    }
    private void applySystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController insets = activity.getWindow().getInsetsController();
            if (insets != null) {
                if (fullscreen) {
                    insets.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    insets.hide(WindowInsets.Type.systemBars());
                } else insets.show(WindowInsets.Type.systemBars());
            }
        } else {
            activity.getWindow().getDecorView().setSystemUiVisibility(fullscreen
                ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                : View.SYSTEM_UI_FLAG_VISIBLE);
        }
        activity.getWindow().getDecorView().requestApplyInsets();
    }
}
