package dev.loopy.desktop;

/** Keep a 4K tablet readable without making the nested compositor paint 10MP per frame. */
final class DesktopViewportPolicy {
    static int[] fit(int width, int height, boolean original) {
        width = Math.max(1, width); height = Math.max(1, height);
        if (original) return new int[]{width, height};
        double divisor = Math.max(1, Math.max(Math.max(width, height) / 1920.0,
            Math.min(width, height) / 1280.0));
        return new int[]{Math.max(1, (int) Math.round(width / divisor)),
            Math.max(1, (int) Math.round(height / divisor))};
    }
}
