package dev.loopy.desktop;

import android.view.InputDevice;
import android.view.MotionEvent;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Mouse, direct touch and only touchpad contacts actually delivered by Android. */
final class PointerRouter {
    private static final int[] BUTTON_BITS = {MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_SECONDARY,
        MotionEvent.BUTTON_TERTIARY, MotionEvent.BUTTON_BACK, MotionEvent.BUTTON_FORWARD};
    private static final int BUTTON_MASK = MotionEvent.BUTTON_PRIMARY | MotionEvent.BUTTON_SECONDARY
        | MotionEvent.BUTTON_TERTIARY | MotionEvent.BUTTON_BACK | MotionEvent.BUTTON_FORWARD;
    interface Output {
        void pointer(float x, float y, int button, boolean pressed);
        void scroll(float x, float y, float horizontal, float vertical);
        void shortcut(KeyboardRouter.Shortcut action);
    }
    private final Set<Integer> buttons = new HashSet<>();
    private final Map<Integer, float[]> multiOrigins = new HashMap<>();
    private final InputSettings settings;
    private final Output output;
    private final GestureRecognizer gesture;
    private float x, y, touchStartX, touchStartY, previousTouchX, previousTouchY;
    private float firstTapX, firstTapY, multiStartX, multiStartY;
    private float maxX = Float.MAX_VALUE, maxY = Float.MAX_VALUE;
    private boolean bounded;
    private long touchDownTime, lastTapTime = -1000, multiDownTime;
    private boolean captured, touchpadDragging, touchpadContact, tapDragArmed;
    private int touchpadButtons, mouseButtons;
    private boolean touchMoved, multiMoved, suppressTap, physicalContact;
    private int multiMaxFingers;
    private boolean screenActive, screenDragging, screenMulti, screenMoved;
    private int screenPointer, screenButton, screenMaxFingers;
    private long screenDownTime;
    private float screenStartX, screenStartY, screenCenterX, screenCenterY;
    private final Map<Integer, float[]> screenOrigins = new HashMap<>();

    PointerRouter(InputSettings settings, Output output) {
        this.settings = settings; this.output = output;
        gesture = new GestureRecognizer(new GestureRecognizer.Output() {
            public void scroll(float horizontal, float vertical) {
                PointerRouter.this.scroll(horizontal / 10f, vertical / 10f);
            }
            public void shortcut(KeyboardRouter.Shortcut action) { output.shortcut(action); }
        });
    }

    void setPointerCaptured(boolean value) {
        // A queued accessibility mouse UP may be discarded after capture is granted.
        // End its old button/contact stream once; retain keyboard holds and new drags.
        if (value && !captured) release();
        captured = value;
    }
    void viewport(int width, int height) {
        if (width <= 0 || height <= 0) return;
        bounded = true; maxX = width - 1; maxY = height - 1;
        clampPosition();
    }
    private void clampPosition() {
        if (!bounded) return;
        x = Math.max(0, Math.min(maxX, x)); y = Math.max(0, Math.min(maxY, y));
    }
    boolean advanceMomentum() { return gesture.advance(); }

    boolean touch(MotionEvent event) {
        int action = event.getActionMasked();
        if (event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) return touchpad(event, action);
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) return motion(event);
        if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) return false;
        return touchscreen(event, action);
    }

    /** Direct fingers follow their screen position; indirect touchpad state stays separate. */
    private boolean touchscreen(MotionEvent event, int action) {
        if (action == MotionEvent.ACTION_DOWN) {
            cancelScreen();
            screenActive = true; screenPointer = event.getPointerId(0);
            screenDownTime = event.getEventTime(); screenStartX = event.getX(); screenStartY = event.getY();
            screenOrigins.put(screenPointer, new float[]{screenStartX, screenStartY});
            x = screenStartX; y = screenStartY; clampPosition();
            // Stylus/explicit secondary presses retain their button semantics.
            screenButton = (event.getButtonState() & MotionEvent.BUTTON_SECONDARY) != 0 ? 273 : 272;
            if (screenButton == 273) beginScreenDrag();
            gesture.cancel();
            return true;
        }
        if (!screenActive) return true; // Late UP/CANCEL after focus loss cannot click.
        if (action == MotionEvent.ACTION_CANCEL) {
            if (!screenMulti) { x = event.getX(); y = event.getY(); clampPosition(); }
            cancelScreen(); return true;
        }
        int count = event.getPointerCount() - (action == MotionEvent.ACTION_POINTER_UP ? 1 : 0);
        if (action == MotionEvent.ACTION_UP) count = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            int id = event.getPointerId(i);
            float[] origin = screenOrigins.get(id);
            if (origin == null) screenOrigins.put(id, new float[]{event.getX(i), event.getY(i)});
            else if (distanceSquared(event.getX(i), event.getY(i), origin[0], origin[1]) > 64f) screenMoved = true;
        }
        if (count >= 2) {
            float[] center = center(event, count, action);
            if (!screenMulti) {
                screenMulti = true;
                if (screenDragging) { releaseButton(screenButton); screenDragging = false; screenMoved = true; }
                screenCenterX = center[0]; screenCenterY = center[1];
            }
            screenMaxFingers = Math.max(screenMaxFingers, count);
            if (action == MotionEvent.ACTION_MOVE && screenMoved && screenMaxFingers == 2) {
                // Direct touchscreen scroll follows fingers, independent of wheel inversion.
                float dx = center[0] - screenCenterX, dy = center[1] - screenCenterY;
                if (dx != 0 || dy != 0) output.scroll(x, y, -dx * settings.scrollSpeed, -dy * settings.scrollSpeed);
            }
            screenCenterX = center[0]; screenCenterY = center[1];
            return true;
        }
        if (screenMulti) {
            if (action == MotionEvent.ACTION_POINTER_UP && screenMaxFingers == 2 && !screenMoved
                    && event.getEventTime() - screenDownTime <= 250 && !buttons.contains(273)) click(273);
            if (count == 0) cancelScreen();
            return true;
        }
        int index = 0;
        for (int i = 0; i < event.getPointerCount(); i++) if (event.getPointerId(i) == screenPointer) { index = i; break; }
        switch (action) {
            case MotionEvent.ACTION_MOVE:
                if (!screenDragging && distanceSquared(event.getX(index), event.getY(index), screenStartX, screenStartY) > 64f)
                    beginScreenDrag();
                if (screenDragging) {
                    x = event.getX(index); y = event.getY(index); clampPosition();
                    output.pointer(x, y, 0, false);
                }
                return true;
            case MotionEvent.ACTION_UP:
                x = event.getX(index); y = event.getY(index); clampPosition();
                if (!screenDragging && !buttons.contains(screenButton)) click(screenButton);
                cancelScreen(); return true;
            default: return true;
        }
    }
    private void beginScreenDrag() {
        if (!buttons.contains(screenButton)) { press(screenButton); screenDragging = true; }
    }
    private void cancelScreen() {
        if (screenDragging) releaseButton(screenButton);
        screenActive = screenDragging = screenMulti = screenMoved = false;
        screenMaxFingers = 0; screenOrigins.clear();
    }

    private boolean touchpad(MotionEvent event, int action) {
        // A touchpad may already be translated to mouse events by Android. This path
        // is entered only when it delivers contact actions, never for mouse hover/scroll.
        if (action == MotionEvent.ACTION_CANCEL) { release(); return true; }
        syncTouchpadButtons(event.getButtonState());
        int count = action == MotionEvent.ACTION_UP ? 0 : event.getPointerCount();
        if (action == MotionEvent.ACTION_POINTER_UP) count--;
        long now = event.getEventTime();
        if (count >= 2) {
            if (touchpadDragging) endTapDrag();
            if (multiMaxFingers == 0) {
                multiDownTime = touchpadContact ? touchDownTime : now;
                multiMoved = touchMoved;
                suppressTap = true; touchpadContact = false;
                lastTapTime = -1000;
                multiOrigins.clear();
                for (int i = 0; i < event.getPointerCount(); i++)
                    multiOrigins.put(event.getPointerId(i), new float[]{event.getX(i), event.getY(i)});
            }
            multiMaxFingers = Math.max(multiMaxFingers, count);
            markMultiMovement(event);
            float[] center = center(event, count, action);
            if (count == 2 && gesture.fingerCount() != 2) {
                multiStartX = center[0]; multiStartY = center[1];
                gesture.update(2, center[0], center[1], now);
            } else if (count == 2) {
                if (multiMoved) gesture.update(2, center[0], center[1], now);
            } else {
                gesture.update(count, center[0], center[1], now);
            }
            return true;
        }
        if (multiMaxFingers > 0) {
            markMultiMovement(event);
            if (multiMaxFingers == 2 && !multiMoved && !physicalContact && now - multiDownTime <= 250
                    && action == MotionEvent.ACTION_POINTER_UP) click(273);
            float[] center = center(event, count, action);
            gesture.update(count, center[0], center[1], now);
            if (count == 0) resetContact();
            return true;
        }
        if (count == 1) {
            float px = event.getX(), py = event.getY();
            if (action == MotionEvent.ACTION_DOWN || !touchpadContact) {
                touchpadContact = true; touchDownTime = now;
                touchStartX = previousTouchX = px; touchStartY = previousTouchY = py;
                tapDragArmed = now - lastTapTime <= 300
                    && distanceSquared(px, py, firstTapX, firstTapY) <= 64f;
                touchMoved = false;
                gesture.cancel(); gesture.update(1, px, py, now);
            } else {
                float dx = (px - previousTouchX) * settings.pointerSpeed;
                float dy = (py - previousTouchY) * settings.pointerSpeed;
                x += dx; y += dy;
                clampPosition();
                previousTouchX = px; previousTouchY = py;
                if (distanceSquared(px, py, touchStartX, touchStartY) > 64f) touchMoved = true;
                if (tapDragArmed && touchMoved && !suppressTap && !touchpadDragging) {
                    press(272); touchpadDragging = true;
                }
                output.pointer(x, y, 0, false);
            }
        } else {
            if (touchpadDragging) endTapDrag();
            else if (touchpadContact && !touchMoved && !suppressTap
                    && action == MotionEvent.ACTION_UP && now - touchDownTime <= 250) {
                click(272); lastTapTime = now;
                firstTapX = previousTouchX; firstTapY = previousTouchY;
            } else lastTapTime = -1000;
            resetContact(); gesture.update(0, 0, 0, now);
        }
        return true;
    }

    static float[] center(MotionEvent event, int count, int action) {
        if (count == 0) return new float[]{0, 0};
        float cx = 0, cy = 0;
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? event.getActionIndex() : -1;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == lifted) continue;
            cx += event.getX(i); cy += event.getY(i);
        }
        return new float[]{cx / count, cy / count};
    }
    private void markMultiMovement(MotionEvent event) {
        for (int i = 0; i < event.getPointerCount(); i++) {
            float[] origin = multiOrigins.get(event.getPointerId(i));
            if (origin != null && distanceSquared(event.getX(i), event.getY(i), origin[0], origin[1]) > 64f)
                multiMoved = true;
        }
    }
    private static float distanceSquared(float x, float y, float px, float py) {
        float dx = x - px, dy = y - py;
        return dx * dx + dy * dy;
    }
    private void click(int button) { press(button); releaseButton(button); }
    private void resetContact() {
        touchpadContact = touchpadDragging = tapDragArmed = touchMoved = multiMoved = suppressTap = physicalContact = false;
        multiMaxFingers = 0;
        multiOrigins.clear();
    }

    boolean motion(MotionEvent event) {
        boolean relativeMouse = event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE);
        boolean mouse = relativeMouse || event.isFromSource(InputDevice.SOURCE_MOUSE);
        boolean rawTouchpad = !mouse && event.isFromSource(InputDevice.SOURCE_TOUCHPAD);
        if (!mouse && !rawTouchpad) return false;
        int action = event.getActionMasked();
        if (relativeMouse) {
            // In pointer capture Android stores deltas in AXIS_X/Y, not RELATIVE_X/Y.
            relativeMotion(event, MotionEvent.AXIS_X, MotionEvent.AXIS_Y);
        } else if (captured && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE)) {
            relativeMotion(event, MotionEvent.AXIS_RELATIVE_X, MotionEvent.AXIS_RELATIVE_Y);
        } else if (!rawTouchpad) { x = event.getX(); y = event.getY(); }
        clampPosition();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                if (!mouse) return false;
                return pressMouseButtons(event.getButtonState());
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!mouse) return false;
                mouseButtons = touchpadButtons = 0;
                releaseButtons(); return true;
            case MotionEvent.ACTION_SCROLL:
                // The classified distance axes are display pixels. Swipe offsets are
                // touchpad-size fractions and must not replace the actual scroll distance.
                if (!scrollGesture(event)) {
                    scroll(-event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                        -event.getAxisValue(MotionEvent.AXIS_VSCROLL));
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (android.os.Build.VERSION.SDK_INT >= 34
                        && event.getClassification() == MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE) {
                    scrollGesture(event);
                    return true;
                }
                output.pointer(x, y, 0, false); return true;
            case MotionEvent.ACTION_HOVER_MOVE: output.pointer(x, y, 0, false); return true;
            case MotionEvent.ACTION_BUTTON_PRESS:
            case MotionEvent.ACTION_BUTTON_RELEASE:
                int button = mouseButton(event.getActionButton());
                if (button == 0) return false;
                if (rawTouchpad) {
                    int state = action == MotionEvent.ACTION_BUTTON_PRESS
                        ? event.getButtonState() | event.getActionButton()
                        : event.getButtonState() & ~event.getActionButton();
                    syncTouchpadButtons(state);
                    return true;
                }
                if (action == MotionEvent.ACTION_BUTTON_PRESS) {
                    mouseButtons |= event.getActionButton();
                    if (touchpadContact || multiMaxFingers > 0) suppressPhysicalTap();
                    press(button);
                } else {
                    mouseButtons &= ~event.getActionButton();
                    touchpadButtons &= ~event.getActionButton();
                    releaseButton(button);
                }
                return true;
            default: return false;
        }
    }

    private void relativeMotion(MotionEvent event, int axisX, int axisY) {
        // Relative samples report individual deltas, never an accumulated batch.
        // Clamp each sample so reversing at an edge matches separate callbacks.
        for (int i = 0; i <= event.getHistorySize(); i++) {
            x += (i == event.getHistorySize() ? event.getAxisValue(axisX)
                : event.getHistoricalAxisValue(axisX, i)) * settings.pointerSpeed;
            y += (i == event.getHistorySize() ? event.getAxisValue(axisY)
                : event.getHistoricalAxisValue(axisY, i)) * settings.pointerSpeed;
            clampPosition();
        }
    }

    private boolean scrollGesture(MotionEvent event) {
        if (android.os.Build.VERSION.SDK_INT < 34
                || event.getClassification() != MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE) return false;
        boolean moved = false;
        // Gesture distances are per sample. Android can batch several samples into
        // one event, so consuming only the newest one silently drops scroll motion.
        for (int i = 0; i <= event.getHistorySize(); i++) {
            float horizontal = i == event.getHistorySize()
                ? event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE)
                : event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_X_DISTANCE, i);
            float vertical = i == event.getHistorySize()
                ? event.getAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE)
                : event.getHistoricalAxisValue(MotionEvent.AXIS_GESTURE_SCROLL_Y_DISTANCE, i);
            if (horizontal != 0 || vertical != 0) { scrollPixels(horizontal, vertical); moved = true; }
        }
        return moved;
    }
    private void scroll(float horizontal, float vertical) {
        scrollPixels(horizontal * 10, vertical * 10);
    }
    private void scrollPixels(float horizontal, float vertical) {
        float direction = settings.naturalScroll ? -1 : 1;
        output.scroll(x, y, horizontal * settings.scrollSpeed * direction,
            vertical * settings.scrollSpeed * direction);
    }
    private void press(int button) { if (buttons.add(button)) output.pointer(x, y, button, true); }
    private void endTapDrag() {
        if (((touchpadButtons | mouseButtons) & MotionEvent.BUTTON_PRIMARY) == 0) releaseButton(272);
        touchpadDragging = false;
    }
    private void syncTouchpadButtons(int state) {
        int known = state & BUTTON_MASK;
        // Raw finger contacts may omit a held button reported on the mouse stream.
        if ((known | mouseButtons) != 0) suppressPhysicalTap();
        for (int bit : BUTTON_BITS) {
            if ((known & bit) != 0) press(mouseButton(bit));
            else if ((touchpadButtons & bit) != 0 && (mouseButtons & bit) == 0) releaseButton(mouseButton(bit));
        }
        touchpadButtons = known;
    }
    private void suppressPhysicalTap() {
        suppressTap = physicalContact = true; tapDragArmed = false; lastTapTime = -1000;
    }
    private boolean pressMouseButtons(int state) {
        int known = state & BUTTON_MASK;
        if (state == 0) known = MotionEvent.BUTTON_PRIMARY; // Android shell mouse taps omit buttonState.
        if (known == 0) return false;
        mouseButtons |= known;
        if (touchpadContact || multiMaxFingers > 0) suppressPhysicalTap();
        if ((known & MotionEvent.BUTTON_PRIMARY) != 0) press(272);
        if ((known & MotionEvent.BUTTON_SECONDARY) != 0) press(273);
        if ((known & MotionEvent.BUTTON_TERTIARY) != 0) press(274);
        if ((known & MotionEvent.BUTTON_BACK) != 0) press(275);
        if ((known & MotionEvent.BUTTON_FORWARD) != 0) press(276);
        return true;
    }
    private void releaseButton(int button) { if (buttons.remove(button)) output.pointer(x, y, button, false); }
    private void releaseButtons() {
        for (int button : buttons) output.pointer(x, y, button, false);
        buttons.clear();
    }
    void release() {
        releaseButtons(); mouseButtons = touchpadButtons = 0; cancelScreen(); resetContact();
        lastTapTime = -1000; gesture.cancel();
    }
    private static int mouseButton(int button) {
        switch (button) {
            case MotionEvent.BUTTON_PRIMARY: return 272;
            case MotionEvent.BUTTON_SECONDARY: return 273;
            case MotionEvent.BUTTON_TERTIARY: return 274;
            // Android merges Linux SIDE/BACK and EXTRA/FORWARD into these bits.
            // Use the conventional five-button SIDE/EXTRA codes for Wayland clients.
            case MotionEvent.BUTTON_BACK: return 275;
            case MotionEvent.BUTTON_FORWARD: return 276;
            default: return 0;
        }
    }
}
