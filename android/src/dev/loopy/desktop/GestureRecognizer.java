package dev.loopy.desktop;

/** Pure touchpad policy. Called only for actual multi-contact touchpad events. */
final class GestureRecognizer {
    interface Output { void scroll(float horizontal, float vertical); void shortcut(KeyboardRouter.Shortcut action); }
    private static final float SWIPE_DISTANCE = 90f;
    private final Output output;
    private int fingers;
    private float previousX, previousY, startX, startY, velocityX, velocityY;
    private long previousTime;
    private boolean completed;

    GestureRecognizer(Output output) { this.output = output; }

    void update(int count, float centerX, float centerY, long timeMs) {
        if (count != fingers) {
            if (fingers == 2 && count < 2) retainMomentum();
            else if (count >= 2) velocityX = velocityY = 0;
            fingers = count;
            previousX = startX = centerX;
            previousY = startY = centerY;
            previousTime = timeMs;
            completed = false;
            return;
        }
        if (count == 2) {
            float dx = centerX - previousX, dy = centerY - previousY;
            if (dx != 0 || dy != 0) output.scroll(dx, dy);
            long elapsed = Math.max(1, timeMs - previousTime);
            velocityX = dx * 16f / elapsed;
            velocityY = dy * 16f / elapsed;
        } else if (count >= 3 && !completed) {
            float dx = centerX - startX, dy = centerY - startY;
            if (Math.abs(dx) >= SWIPE_DISTANCE && Math.abs(dx) > Math.abs(dy)) {
                output.shortcut(dx > 0 ? KeyboardRouter.Shortcut.WORKSPACE_PREV : KeyboardRouter.Shortcut.WORKSPACE_NEXT);
                completed = true;
            } else if (Math.abs(dy) >= SWIPE_DISTANCE && Math.abs(dy) > Math.abs(dx)) {
                output.shortcut(KeyboardRouter.Shortcut.OVERVIEW);
                completed = true;
            }
        }
        previousX = centerX; previousY = centerY; previousTime = timeMs;
    }

    /** Frame-driven inertia; caller requests another frame while this returns true. */
    boolean advance() {
        if (fingers != 0) return false;
        velocityX *= 0.82f; velocityY *= 0.82f;
        if (Math.abs(velocityX) + Math.abs(velocityY) < 0.3f) {
            velocityX = velocityY = 0; return false;
        }
        output.scroll(velocityX, velocityY);
        return true;
    }

    int fingerCount() { return fingers; }
    void cancel() { fingers = 0; velocityX = velocityY = 0; completed = false; }
    private void retainMomentum() {
        if (Math.abs(velocityX) + Math.abs(velocityY) > 60f) {
            float scale = 60f / (Math.abs(velocityX) + Math.abs(velocityY));
            velocityX *= scale; velocityY *= scale;
        }
    }
}
