package dev.loopy.desktop;

import android.os.Build;
import android.view.View;
import android.view.WindowInsets;
import android.view.RoundedCorner;
import android.widget.FrameLayout;

/** Hardware corner/cutout safety belongs to the surface boundary, not to guest apps. */
final class DesktopInsets {
    static void install(View root, View menu, FrameLayout.LayoutParams position, int margin) {
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int left = insets.getSystemWindowInsetLeft(), right = insets.getSystemWindowInsetRight();
            int top = insets.getSystemWindowInsetTop(), bottom = insets.getSystemWindowInsetBottom();
            android.view.DisplayCutout cutout = insets.getDisplayCutout();
            if (cutout != null) {
                left = Math.max(left, cutout.getSafeInsetLeft()); right = Math.max(right, cutout.getSafeInsetRight());
                top = Math.max(top, cutout.getSafeInsetTop()); bottom = Math.max(bottom, cutout.getSafeInsetBottom());
            }
            if (Build.VERSION.SDK_INT >= 31) {
                int tl = radius(insets, RoundedCorner.POSITION_TOP_LEFT), tr = radius(insets, RoundedCorner.POSITION_TOP_RIGHT);
                int bl = radius(insets, RoundedCorner.POSITION_BOTTOM_LEFT), br = radius(insets, RoundedCorner.POSITION_BOTTOM_RIGHT);
                left = Math.max(left, Math.max(tl, bl)); right = Math.max(right, Math.max(tr, br));
                top = Math.max(top, Math.max(tl, tr)); bottom = Math.max(bottom, Math.max(bl, br));
            }
            view.setPadding(left, top, right, bottom);
            int safeLeft = 0, safeRight = 0, safeBottom = 0;
            if (Build.VERSION.SDK_INT >= 29) {
                android.graphics.Insets gestures = insets.getSystemGestureInsets(), mandatory = insets.getMandatorySystemGestureInsets();
                safeLeft = Math.max(gestures.left, mandatory.left); safeRight = Math.max(gestures.right, mandatory.right);
                safeBottom = Math.max(gestures.bottom, mandatory.bottom);
            }
            position.setMargins(margin + Math.max(0, safeLeft - left), margin,
                margin + Math.max(0, safeRight - right), margin + Math.max(0, safeBottom - bottom));
            menu.setLayoutParams(position);
            return insets.consumeSystemWindowInsets();
        });
    }
    private static int radius(WindowInsets insets, int position) {
        RoundedCorner corner = insets.getRoundedCorner(position);
        return corner == null ? 0 : corner.getRadius();
    }
}
