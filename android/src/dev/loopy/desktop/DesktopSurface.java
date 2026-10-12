package dev.loopy.desktop;

import android.content.Context;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.io.File;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/** Owns an Android Surface lifecycle, independently of the guest process. */
public final class DesktopSurface extends SurfaceView implements SurfaceHolder.Callback {
    public interface Listener {
        void available();
        void lost();
    }
    private final Listener listener;
    private volatile boolean hostRunning;
    private TerminalInput input = new TerminalInput();
    private DesktopSessionService session;
    private long attachment;
    private Predicate<String> textListener;
    private IntPredicate imeKeyListener;
    private final ImeKeyRouter imeKeys = new ImeKeyRouter(code -> imeKeyListener != null && imeKeyListener.test(code));
    private Predicate<KeyEvent> keyRouter;
    private DesktopInputConnection connection;
    private boolean momentumPosted;
    private final InputOwnershipPolicy pointerOwnership = new InputOwnershipPolicy();
    private boolean pointerActive, hardwareMouse;
    private boolean systemCursorHidden;
    private int bufferWidth, bufferHeight;
    private int desiredWidth, desiredHeight;
    private long geometryGeneration;
    private Runnable geometryWork;
    private boolean originalResolution;
    private final DesktopRefresh refresh;

    public DesktopSurface(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        setFocusable(true);
        setFocusableInTouchMode(true);
        getHolder().addCallback(this);
        setContentDescription("Linux 데스크톱");
        originalResolution = context.getSharedPreferences("desktop-preferences", 0).getBoolean("original-resolution", false);
        refresh = new DesktopRefresh(this);
        if (android.os.Build.VERSION.SDK_INT >= 30) requestUnbufferedDispatch(
            android.view.InputDevice.SOURCE_CLASS_POINTER | android.view.InputDevice.SOURCE_CLASS_TRACKBALL
                | android.view.InputDevice.SOURCE_CLASS_POSITION);
    }

    public void connect(DesktopSessionService service) {
        if (session == service) return;
        stopHost(); session = service;
    }
    public void setInput(TerminalInput replacement) {
        releaseInput(); input = replacement;
        input.viewport(getWidth(), getHeight(), bufferWidth, bufferHeight);
    }
    public void originalResolution(boolean value) {
        originalResolution = value;
        getContext().getSharedPreferences("desktop-preferences", 0).edit().putBoolean("original-resolution", value).apply();
        resizeBuffer(getWidth(), getHeight());
    }
    public boolean originalResolution() { return originalResolution; }
    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight); resizeBuffer(width, height);
    }
    private void resizeBuffer(int width, int height) {
        if (width <= 0 || height <= 0) return;
        int[] size = DesktopViewportPolicy.fit(width, height, originalResolution);
        boolean changed = desiredWidth != size[0] || desiredHeight != size[1];
        desiredWidth = size[0]; desiredHeight = size[1];
        android.graphics.Rect actual = getHolder().getSurfaceFrame();
        bufferWidth = actual.width(); bufferHeight = actual.height();
        if (changed || bufferWidth != desiredWidth || bufferHeight != desiredHeight)
            getHolder().setFixedSize(desiredWidth, desiredHeight);
        // View coordinates can change even when the fitted buffer rounds to the same size.
        input.viewport(width, height, bufferWidth, bufferHeight);
    }
    private boolean geometryReady() {
        if (!getHolder().getSurface().isValid() || getWidth() <= 0 || getHeight() <= 0) return false;
        android.graphics.Rect actual = getHolder().getSurfaceFrame();
        return desiredWidth > 0 && desiredHeight > 0
            && actual.width() == desiredWidth && actual.height() == desiredHeight;
    }
    private void cancelGeometry() {
        geometryGeneration++;
        if (geometryWork != null) removeCallbacks(geometryWork);
        geometryWork = null;
    }
    private void synchronizeGeometry() {
        if (geometryWork != null) return;
        final long generation = geometryGeneration, token = attachment;
        geometryWork = new Runnable() {
            @Override public void run() {
                if (geometryWork != this) return;
                geometryWork = null;
                if (generation != geometryGeneration || token != attachment || !hasWindowFocus()) return;
                resizeBuffer(getWidth(), getHeight());
                if (geometryReady()) listener.available();
            }
        };
        requestLayout();
        postOnAnimation(geometryWork);
    }
    public void setTextListener(Predicate<String> listener) { textListener = listener; }
    public void setImeKeyListener(IntPredicate listener) { imeKeys.release(); imeKeyListener = listener; }
    public void setKeyRouter(Predicate<KeyEvent> router) { keyRouter = router; }

    public boolean startHost() {
        if (session != null && !session.attachmentActive(attachment)) { hostRunning = false; attachment = 0; }
        resizeBuffer(getWidth(), getHeight());
        if (!geometryReady()) return false;
        if (hostRunning) { refresh.apply(); return true; }
        File directory = new File(getContext().getFilesDir(), "wayland");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("Wayland directory unavailable");
        if (session != null) {
            attachment = session.attach(getHolder().getSurface(),Math.max(1, bufferWidth),Math.max(1, bufferHeight));
            hostRunning = attachment != 0;
        } else {
            hostRunning = NativeBridge.start(getHolder().getSurface(), new File(directory, "wayland-0").toString());
        }
        if (!hostRunning) throw new IllegalStateException(NativeBridge.diagnostics());
        requestFocus();
        restartIme();
        updatePointerOwnership(pointerActive, hardwareMouse);
        refresh.start();
        return true;
    }
    void reportRefreshRate(int millihz) {
        if (!hostRunning()) return;
        NativeBridge.setRefreshRate(session == null ? NativeBridge.surfaceToken() : attachment, millihz);
    }

    public void stopHost() {
        cancelGeometry();
        refresh.stop();
        releaseInput();
        if (session != null) { session.detach(attachment); attachment = 0; }
        else if (hostRunning) NativeBridge.stop();
        hostRunning = false;
        updatePointerOwnership(pointerActive, hardwareMouse);
    }
    public void releaseInput() {
        imeKeys.release();
        if (session == null || attachment == 0 || session.attachmentActive(attachment)) input.release();
        if (connection != null) connection.cancel();
        if (hasPointerCapture()) releasePointerCapture();
    }
    public void releaseDevice(int deviceId) {
        if (session == null || attachment == 0 || session.attachmentActive(attachment)) input.releaseDevice(deviceId);
    }
    public void releasePointerInput() {
        if (session == null || attachment == 0 || session.attachmentActive(attachment)) input.releasePointer();
        if (hasPointerCapture()) releasePointerCapture();
    }
    /** Fullscreen/focus alone cannot turn a raw touchpad into a captured mouse. */
    public void updatePointerOwnership(boolean active, boolean mouse) {
        pointerActive = active;
        hardwareMouse = mouse;
        boolean hide = active && hostRunning() && hasFocus() && hasWindowFocus();
        if (hide != systemCursorHidden) {
            systemCursorHidden = hide;
            setPointerIcon(android.view.PointerIcon.getSystemIcon(getContext(), hide
                ? android.view.PointerIcon.TYPE_NULL : android.view.PointerIcon.TYPE_DEFAULT));
        }
        applyPointerDecision(pointerOwnership.update(active, mouse,
            hostRunning() && hasFocus() && hasWindowFocus()));
    }
    public void suspendPointerOwnership() {
        applyPointerDecision(pointerOwnership.suspend());
        releaseInput();
    }
    public void resumePointerOwnership() {
        pointerOwnership.resume();
        updatePointerOwnership(pointerActive, hardwareMouse);
    }
    private void applyPointerDecision(int decision) {
        if (decision == InputOwnershipPolicy.REQUEST) requestPointerCapture();
        // releasePointerCapture also cancels a request which Android has not granted yet.
        else if (decision == InputOwnershipPolicy.RELEASE) releasePointerCapture();
    }
    private void restartIme() {
        if (hostRunning && hasFocus()) getContext().getSystemService(android.view.inputmethod.InputMethodManager.class).restartInput(this);
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) { restartIme(); synchronizeGeometry(); }
        else { cancelGeometry(); releaseInput(); }
        updatePointerOwnership(pointerActive, hardwareMouse);
    }
    @Override protected void onDetachedFromWindow() {
        cancelGeometry(); super.onDetachedFromWindow();
    }
    boolean routeKey(KeyEvent event) { return keyRouter != null ? keyRouter.test(event) : input.key(event); }
    @Override public boolean onKeyDown(int key, KeyEvent event) { return hostRunning() && routeKey(event) || super.onKeyDown(key, event); }
    @Override public boolean onKeyUp(int key, KeyEvent event) { return hostRunning() && routeKey(event) || super.onKeyUp(key, event); }
    @Override public boolean onKeyPreIme(int key, KeyEvent event) {
        // A hidden IME still receives physical keys before Activity.dispatchKeyEvent.
        // Route the focused desktop first; soft IME text uses InputConnection instead.
        return hostRunning() && hasFocus() && routeKey(event)
            || super.onKeyPreIme(key, event);
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!hostRunning()) return super.onTouchEvent(event);
        requestFocus(); boolean consumed = input.touch(event); scheduleMomentum(); return consumed;
    }
    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (!hostRunning()) return super.onGenericMotionEvent(event);
        boolean consumed = input.motion(event); scheduleMomentum();
        return consumed || super.onGenericMotionEvent(event);
    }
    @Override public boolean onCapturedPointerEvent(MotionEvent event) {
        if (!hostRunning() || !pointerActive || !hasFocus() || !hasWindowFocus()) {
            releasePointerCapture();
            return false;
        }
        input.setPointerCaptured(true);
        boolean consumed = input.motion(event); scheduleMomentum(); return consumed;
    }
    @Override public void onPointerCaptureChange(boolean captured) {
        super.onPointerCaptureChange(captured);
        input.setPointerCaptured(captured);
        pointerOwnership.captured(captured);
        // Android may acknowledge a queued request after fullscreen/focus has ended.
        updatePointerOwnership(pointerActive, hardwareMouse);
        InputPriorityService.refreshSources();
        // Capture belongs to the pointer; keyboard holds end on their own device
        // removal or actual focus/Surface loss, not on a mouse descriptor change.
        if (!captured) releasePointerInput();
    }
    private void scheduleMomentum() {
        if (momentumPosted) return;
        momentumPosted = true;
        postOnAnimation(() -> {
            momentumPosted = false;
            if (hostRunning() && hasFocus() && input.advanceGestureMomentum()) scheduleMomentum();
        });
    }
    @Override protected void onFocusChanged(boolean gain, int direction, android.graphics.Rect old) {
        if (!gain) releaseInput();
        super.onFocusChanged(gain, direction, old);
        if (gain) restartIme();
        updatePointerOwnership(pointerActive, hardwareMouse);
        if (getContext() instanceof MainActivity) ((MainActivity) getContext()).refreshInputPriority();
    }
    public boolean hostRunning() { return hostRunning && (session == null || session.attachmentActive(attachment)); }
    @Override public boolean onCheckIsTextEditor() { return true; }
    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        if (connection != null) connection.cancel();
        imeKeys.release();
        info.inputType = android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN;
        info.initialSelStart = info.initialSelEnd = 0;
        connection = new DesktopInputConnection(this);
        return connection;
    }
    boolean commitText(String text) {
        if (!hostRunning() || !hasFocus() || textListener == null) return false;
        return text.isEmpty() || textListener.test(text);
    }
    boolean imeEvent(KeyEvent event) {
        if (!hostRunning() || !hasFocus()) return false;
        return imeKeyListener != null ? imeKeys.route(event, this::routeKey) : routeKey(event);
    }
    boolean imeKey(int code) {
        boolean down = imeEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));
        boolean up = imeEvent(new KeyEvent(KeyEvent.ACTION_UP,code));
        return down && up;
    }
    @Override public void surfaceCreated(SurfaceHolder holder) {
        cancelGeometry(); resizeBuffer(getWidth(), getHeight());
        if (geometryReady()) listener.available();
    }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (holder != getHolder()) return;
        resizeBuffer(getWidth(), getHeight());
        if (geometryReady()) listener.available();
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { listener.lost(); stopHost(); }
}
