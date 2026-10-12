package dev.loopy.desktop;

import android.app.AlertDialog;
import android.app.Activity;
import android.view.Window;
import android.view.ViewTreeObserver;
import android.view.ViewGroup;

/** Bound native control panels on a tablet while retaining platform fonts and hit targets. */
final class DesktopDialogs {
    static void fit(Activity activity, AlertDialog dialog, boolean scrollPanel) {
        Window window = dialog.getWindow();
        if (window == null) return;
        android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
        int width = metrics.widthPixels, height = metrics.heightPixels;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect bounds = activity.getWindowManager().getCurrentWindowMetrics().getBounds();
            width = bounds.width(); height = bounds.height();
        }
        int margin = Math.round(32 * metrics.density);
        int targetWidth = Math.min(Math.round(560 * metrics.density), Math.max(1, width - margin));
        int maximumHeight = Math.min(Math.round(720 * metrics.density), Math.max(1, height - margin * 2));
        window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (scrollPanel) {
            window.getDecorView().getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() {
                    window.getDecorView().getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    if (dialog.isShowing() && window.getDecorView().getHeight() > maximumHeight)
                        window.setLayout(targetWidth, maximumHeight);
                }
            });
        }
    }
}
