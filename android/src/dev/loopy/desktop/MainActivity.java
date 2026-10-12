package dev.loopy.desktop;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashSet;
import java.util.Set;

/** Product entry point: the desktop session survives Android navigation and screen recreation. */
public final class MainActivity extends Activity {
    private final Handler main = new Handler();
    private final HangulComposer hangul = new HangulComposer();
    private final Set<Long> textKeys = new HashSet<>();
    private final EmergencyExitPolicy emergency = new EmergencyExitPolicy();
    private final DesktopLifecyclePolicy lifecycle = new DesktopLifecyclePolicy();
    private final AutoDockPolicy automaticDock = new AutoDockPolicy();
    private TextView status, title;
    private DesktopSurface desktop;
    private DesktopSessionService session;
    private DisplayProfile profile = DisplayProfile.DESKTOP;
    private boolean requested = true, bound, foreground, korean, fullscreenRequested = true;
    private boolean displayAttached;
    private boolean inputSuspended;
    private long unpinRequest;
    private InputDevices devices;
    private InputDevices.Snapshot previousDevices;
    private ClipboardBridge terminalClipboard;
    private DesktopClipboardBridge desktopClipboard;
    private DesktopChrome chrome;
    private DesktopCommands commands;
    private AndroidApps apps;
    private DesktopMenus menus;
    private DesktopPermissions permissions;
    private LinuxFocus linuxFocus;
    private TerminalInput input;
    private String connectedToken = "";
    private ModePolicy.Choice choice;
    private boolean explicitProfile;
    private String pendingAction;
    private final TerminalController.Listener updates = text -> {
        if (session != null && session.running()) {
            profile = session.profile();
            desktop.setImeKeyListener(profile.isDesktop() ? this::imeKey : null);
            connectSession(); updateInputPriority();
        }
        status.setText(text);
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            session = ((DesktopSessionService.LocalBinder) binder).service();
            if (!explicitProfile && session.running()) profile = session.profile();
            desktop.setImeKeyListener(profile.isDesktop() ? MainActivity.this::imeKey : null);
            if (explicitProfile) session.restart(profile);
            displayAttached = false;
            session.addListener(updates); desktop.connect(session); resumeDisplay();
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            displayAttached = false; session = null; desktop.stopHost(); updateInputPriority(); showError("Linux 세션 연결이 종료되었습니다.");
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        profile = DesktopPreferences.profile(this);
        pendingAction = getIntent().getStringExtra("desktop_action");
        choice = DesktopPreferences.mode(this);
        korean = DesktopPreferences.korean(this);
        requested = choice != ModePolicy.Choice.TABLET;
        if (state != null) {
            inputSuspended = state.getBoolean("input-suspended", false);
            fullscreenRequested = state.getBoolean("fullscreen-requested", true);
            requested = state.getBoolean("display-requested", requested);
        }
        InputPriorityService.shortcutsSuspended(inputSuspended);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff16191f);
        LinearLayout bar = new LinearLayout(this); bar.setPadding(dp(16), dp(8), dp(16), dp(8));
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        title = new TextView(this); title.setText("Loopy Desktop"); title.setTextSize(17); title.setTextColor(0xffe2e6ed);
        title.setSingleLine(true); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        button(bar, "데스크톱", this::openDesktop);
        button(bar, "메뉴", () -> menus.controls());
        root.addView(bar);
        status = new TextView(this); status.setTextSize(12); status.setTextColor(0xffb0b9c7);
        status.setPadding(dp(16), 0, dp(16), dp(8)); status.setText("Wayland 데스크톱을 준비하고 있습니다…"); root.addView(status);
        desktop = new DesktopSurface(this, new DesktopSurface.Listener() {
            public void available() { if (foreground && requested) resumeDisplay(); }
            public void lost() { displayAttached = false; InputPriorityService.owner(MainActivity.this, false); if (input != null) input.setAccessibilityDelivery(false, false); }
        });
        android.widget.FrameLayout display = new android.widget.FrameLayout(this);
        display.addView(desktop, new android.widget.FrameLayout.LayoutParams(-1, -1));
        Button touchMenu = new Button(this); touchMenu.setText("메뉴"); touchMenu.setContentDescription("데스크톱 제어 메뉴 열기");
        touchMenu.setOnClickListener(view -> menus.controls()); touchMenu.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams menuPosition = new android.widget.FrameLayout.LayoutParams(dp(64), dp(48),
            android.view.Gravity.BOTTOM | android.view.Gravity.END);
        menuPosition.setMargins(dp(8), dp(8), dp(8), dp(8)); display.addView(touchMenu, menuPosition);
        DesktopInsets.install(root, touchMenu, menuPosition, dp(8));
        root.addView(display, new LinearLayout.LayoutParams(-1, 0, 1)); setContentView(root);
        chrome = new DesktopChrome(this, bar, status, touchMenu);
        linuxFocus = new LinuxFocus(this, this::showFocusError);
        commands = DesktopCommands.observingGuestErrors(this, this::showOperationError); apps = new AndroidApps(this, this::showOperationError, () -> DesktopInsideControls.show(this));
        permissions = new DesktopPermissions(this);
        menus = new DesktopMenus(this, commands, apps, permissions);
        terminalClipboard = new ClipboardBridge(this); desktopClipboard = new DesktopClipboardBridge(this);
        applyInputSettings(InputSettings.load(this));
        desktop.setKeyRouter(this::routeKey);
        desktop.setTextListener(text -> { hangul.commit(); return !inputSuspended && commands.input(text, 0); });
        desktop.setImeKeyListener(this::imeKey);
        devices = new InputDevices(this, snapshot -> {
            InputDevices.releaseLostInput(previousDevices, snapshot, id -> {
                desktop.releaseDevice(id);
                textKeys.removeIf(key -> (int) (key >> 32) == id);
            }, desktop::releasePointerInput);
            boolean wasDocked = previousDevices != null && (previousDevices.hasKeyboard || previousDevices.hasPointer);
            previousDevices = snapshot;
            AutoDockPolicy.Transition transition = automaticDock.observe(choice, snapshot.hasKeyboard, snapshot.hasPointer);
            if (transition == AutoDockPolicy.Transition.ENTER) openDesktop();
            else if (transition == AutoDockPolicy.Transition.LEAVE) {
                if (linuxFocus.active()) { updateInputPriority(); updateTitle(); return; }
                requested = false; fullscreenRequested = false; displayAttached = false;
                desktop.stopHost(); setFullscreen(false);
                if (wasDocked && foreground) apps.tablet();
            }
            updateInputPriority(); updateTitle(); permissions.offer(snapshot);
        });
        // Physical Lenovo Esc can arrive as BACK/scan 1. Legacy dispatch lets
        // KeyboardRouter consume it before Back navigation; gesture Back still
        // reaches onBackPressed. Predictive Back bypasses that key decision.
        Intent service = new Intent(this, DesktopSessionService.class);
        startForegroundService(service); bound = bindService(service, connection, BIND_AUTO_CREATE);
        root.requestApplyInsets(); main.post(poll);
    }
    public void openDesktop() {
        desktop.resumePointerOwnership(); fullscreenRequested = true;
        openDisplay(session != null && session.running() && session.profile().isDesktop() ? session.profile() : DesktopPreferences.profile(this));
    }
    void chooseDesktop(DisplayProfile next) { fullscreenRequested = true; openDisplay(next); }
    boolean omarchyDesktop() { return profile == DisplayProfile.OMARCHY; }
    public void openTerminal() { fullscreenRequested = false; openDisplay(DisplayProfile.TERMINAL); }
    private void openDisplay(DisplayProfile next) {
        inputSuspended = false;
        InputPriorityService.shortcutsSuspended(false);
        lifecycle.retryPresentation();
        displayAttached = false;
        if (next == DisplayProfile.TERMINAL) setFullscreen(false);
        profile = next; requested = true; explicitProfile = true;
        desktop.setImeKeyListener(next.isDesktop() ? this::imeKey : null);
        if (session != null) { session.restart(next); connectedToken = ""; }
        resumeDisplay(true);
    }
    private void resumeDisplay() { resumeDisplay(false); }
    private void resumeDisplay(boolean explicitRetry) {
        if (!foreground || !requested || session == null) return;
        if (DesktopLifecyclePolicy.recoveryNeeded(session.running(), session.needsRestart(), session.stopping())) {
            showError(session.status() + " · 데스크톱 버튼으로 다시 시작할 수 있습니다.");
            return;
        }
        if (session.stopping()) { setFullscreen(false); return; }
        if (!lifecycle.mayAttach()) return;
        if (session.running() && session.profile() != profile) return;
        if (!explicitRetry) {
            String error = lifecycle.observeSurfaceFailure(session.running(), session.stopping(), desktop.hostRunning(), NativeBridge.diagnostics());
            if (!error.isEmpty()) {
                displayAttached = false;
                desktop.suspendPointerOwnership(); desktop.stopHost();
                showError("화면 표시 오류: " + error + " · 데스크톱 버튼으로 다시 연결할 수 있습니다.");
                return;
            }
            // Native output can fail just before its diagnostics are published. Preserve
            // that failure instead of replacing the window and clearing its error.
            if (displayAttached && !desktop.hostRunning()) return;
        }
        try {
            session.start(profile);
            if (session.running()) displayAttached = desktop.startHost();
            connectSession(); updateInputPriority();
        } catch (Exception error) { showError("시작 오류: " + error.getMessage()); }
    }
    private void connectSession() {
        String token = session == null ? "" : session.desktopToken();
        if (session != null) session.reconcileInside();
        if (token.equals(connectedToken)) { applyPendingAction(); return; }
        displayAttached = false; // A replacement host needs its own Surface attachment.
        connectedToken = token; commands.session(token, omarchyDesktop()); desktopClipboard.session(token); apps.session(token);
        if (!token.isEmpty()) {
            if (profile == DisplayProfile.DESKTOP) {
                commands.modifier(InputSettings.load(this).modifier.name());
                commands.theme(getPreferences(0).getString("theme", "slate"));
            }
            commands.language(korean);
            commands.window("scale-" + displayScale());
        }
        applyPendingAction();
    }
    private void applyPendingAction() {
        if (connectedToken.isEmpty() || pendingAction == null) return;
        String action = pendingAction; pendingAction = null;
        if (action.equals("launcher") || action.equals("overview")) commands.launch(action);
        else if (action.equals("settings")) menus.settings();
        else if (action.matches("workspace:[1-9]")) commands.workspace(action.substring(10));
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent); setIntent(intent);
        pendingAction = intent.getStringExtra("desktop_action");
        if (pendingAction != null && (pendingAction.equals("launcher") || pendingAction.equals("overview")
            || pendingAction.equals("settings") || pendingAction.matches("workspace:[1-9]"))) {
            inputSuspended = false; InputPriorityService.shortcutsSuspended(false);
            requested = true; profile = session != null && session.running() ? session.profile() : DesktopPreferences.profile(this);
            fullscreenRequested = true; resumeDisplay();
        }
    }
    private final Runnable poll = new Runnable() {
        public void run() {
            if (foreground && requested) {
                resumeDisplay();
                if (profile.isDesktop() && session != null && lifecycle.canEnterFullscreen(
                    session.running(), session.needsRestart(), session.stopping(), desktop.hostRunning(),
                    connectedToken, session.desktopToken(), !connectedToken.isEmpty()
                    && new java.io.File(getFilesDir(), "wayland/ready-" + connectedToken).isFile())) {
                    boolean entering = fullscreenRequested && !chrome.fullscreen();
                    setFullscreen(fullscreenRequested);
                    if (entering) desktop.requestFocus();
                }
            }
            if (linuxFocus != null) linuxFocus.poll(activeFullSurface());
            main.postDelayed(this, 250);
        }
    };
    public void stopTerminal() {
        afterUnpin(this::stopAfterUnpin);
    }
    private void stopAfterUnpin() {
        displayAttached = false;
        requested = false; desktop.stopHost(); updateInputPriority();
        if (session != null) session.stopSession();
        connectedToken = ""; commands.session(null); desktopClipboard.session(null); apps.session(null);
        setFullscreen(false); status.setText("Linux 세션 종료를 확인하는 중…");
    }
    public void chooseMode(ModePolicy.Choice value) {
        if (value == ModePolicy.Choice.TABLET) afterUnpin(() -> applyMode(value));
        else applyMode(value);
    }
    private void applyMode(ModePolicy.Choice value) {
        choice = value; DesktopPreferences.mode(this, value);
        boolean docked = previousDevices != null && new ModePolicy(choice).desktop(previousDevices.hasKeyboard, previousDevices.hasPointer);
        if (choice == ModePolicy.Choice.DESKTOP || docked) openDesktop();
        else { displayAttached = false; requested = false; desktop.stopHost(); updateInputPriority(); setFullscreen(false); apps.tablet(); }
        updateTitle();
    }
    ModePolicy.Choice modeChoice() { return choice; }
    void applyInputSettings(InputSettings settings) {
        input = new TerminalInput(settings, new TerminalInput.Output() {
            public void key(int code, boolean pressed) { NativeBridge.key(code, pressed); }
            public void pointer(float x, float y, int button, boolean pressed) { NativeBridge.pointer(x, y, button, pressed, 0); }
            public void scroll(float x, float y, float horizontal, float vertical) { NativeBridge.scroll(x, y, horizontal, vertical); }
        }, this::shortcut);
        desktop.setInput(input); updateInputPriority();
    }
    private void shortcut(KeyboardRouter.Shortcut action) {
        hangul.commit();
        if (action.name().startsWith("WORKSPACE_SELECT_")) {
            commands.workspace(action.name().substring("WORKSPACE_SELECT_".length())); return;
        }
        if (action.name().startsWith("WORKSPACE_MOVE_")) {
            commands.moveWorkspace(action.name().substring("WORKSPACE_MOVE_".length())); return;
        }
        if (action.name().startsWith("EDIT_")) {
            commands.edit(action.name().substring(5).toLowerCase(java.util.Locale.ROOT)); return;
        }
        switch (action) {
            case TERMINAL: commands.launch("terminal"); break;
            case LAUNCHER: commands.launch("launcher"); break;
            case APP_SWITCHER: case APP_SWITCHER_PREVIOUS:
                if (profile == DisplayProfile.OMARCHY)
                    commands.window(action == KeyboardRouter.Shortcut.APP_SWITCHER ? "focus-next" : "focus-prev");
                else commands.launch("overview");
                break;
            case OVERVIEW: commands.launch("overview"); break;
            case WORKSPACE_NEXT: commands.workspace("next"); break;
            case WORKSPACE_PREV: commands.workspace("prev"); break;
            case LANGUAGE_SWITCH: korean = !korean; DesktopPreferences.korean(this, korean); commands.language(korean); updateTitle(); break;
            case SETTINGS: menus.settings(); break;
        }
    }
    public boolean routeCapturedKey(KeyEvent event) { return emergencyKey(event) || desktop != null && desktop.hasFocus() && routeKey(event); }
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return emergencyKey(event) || desktop != null && desktop.hasFocus() && desktop.routeKey(event) || super.dispatchKeyEvent(event);
    }
    private boolean routeKey(KeyEvent event) {
        if (emergencyKey(event)) return true;
        if (inputSuspended || !foreground || !requested || !desktop.hostRunning()) return false;
        long key = ((long) event.getDeviceId() << 32) | (event.getKeyCode() & 0xffffffffL);
        if (event.getAction() == KeyEvent.ACTION_UP && textKeys.remove(key)) return true;
        if (event.getAction() == KeyEvent.ACTION_DOWN && korean && profile.isDesktop() && !input.navigationHeld()
            && !event.isCtrlPressed() && !event.isAltPressed() && !event.isMetaPressed()) {
            int code = event.getKeyCode(); HangulComposer.Edit edit = null;
            if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
                char letter = (char) ('a' + code - KeyEvent.KEYCODE_A);
                edit = hangul.key(event.isShiftPressed() ? Character.toUpperCase(letter) : letter);
            } else if (code == KeyEvent.KEYCODE_DEL) edit = hangul.backspace();
            else if (code == KeyEvent.KEYCODE_SPACE) edit = hangul.key(' ');
            if (edit != null) { textKeys.add(key); commands.input(edit.text, edit.backspaces); return true; }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() != KeyEvent.KEYCODE_SHIFT_LEFT && event.getKeyCode() != KeyEvent.KEYCODE_SHIFT_RIGHT) hangul.commit();
        return input.key(event);
    }
    private boolean emergencyKey(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN && event.getAction() != KeyEvent.ACTION_UP) return false;
        boolean active = foreground && requested && desktop != null && desktop.hostRunning();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (!emergency.consume(event.getDeviceId(), event.getKeyCode(), down,
                active && event.isCtrlPressed(), active && event.isAltPressed())) return false;
        if (down && event.getRepeatCount() == 0) {
            desktop.suspendPointerOwnership(); desktop.releaseInput(); hangul.commit(); textKeys.clear();
            openControls();
            status.setText("입력을 반납하고 Android 화면 고정을 해제하고 있습니다…");
            afterUnpin(() -> status.setText("입력을 Android에 반납했습니다. 데스크톱 버튼으로 다시 시작할 수 있습니다."));
        }
        return true;
    }
    public void routeCapturedMotion(MotionEvent original) {
        if (!activeFullSurface()) return;
        hangul.commit();
        MotionEvent event = MotionEvent.obtain(original);
        try {
            if (event.isFromSource(InputDevice.SOURCE_MOUSE) || event.isFromSource(InputDevice.SOURCE_TOUCHPAD)) {
                int[] location = new int[2]; desktop.getLocationOnScreen(location); event.offsetLocation(-location[0], -location[1]);
            }
            int action = event.getActionMasked();
            boolean contacts = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP;
            if (event.isFromSource(InputDevice.SOURCE_TOUCHPAD) && contacts) desktop.onTouchEvent(event);
            else desktop.onGenericMotionEvent(event);
        } finally { event.recycle(); }
    }
    private void updateInputPriority() {
        boolean active = !inputSuspended && foreground && requested && desktop != null && desktop.hostRunning() && desktop.hasFocus() && hasWindowFocus();
        boolean mouse = false;
        if (previousDevices != null) for (InputDevices.DeviceInfo device : previousDevices.devices) {
            if (device.isHardwareMouse()) mouse = true;
        }
        if (desktop != null) desktop.updatePointerOwnership(activeFullSurface(), mouse);
        InputPriorityService.owner(this, active);
        if (input != null) input.setAccessibilityDelivery(active && InputPriorityService.enabled(), active && InputPriorityService.motionEnabled());
    }
    public void refreshInputPriority() { updateInputPriority(); }
    public boolean activeFullSurface() {
        return foreground && requested && profile.isDesktop() && desktop != null
            && desktop.hostRunning() && hasWindowFocus() && chrome != null && chrome.fullscreen();
    }
    private void setFullscreen(boolean value) {
        if (chrome.fullscreen() == value) return;
        if (!value) desktop.releaseInput();
        chrome.fullscreen(value); updateInputPriority();
    }
    private void updateTitle() {
        if (title == null) return;
        title.setText("Loopy Desktop · " + (korean ? "한" : "EN") + (choice == ModePolicy.Choice.AUTO ? " · 자동" : ""));
    }
    public void showError(String text) {
        if (linuxFocus != null) linuxFocus.release();
        showFocusError(text);
    }
    public void showOperationError(String text) {
        status.setText(text);
        if (chrome != null && chrome.fullscreen()) android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show();
    }
    private void showFocusError(String text) {
        openControls(); status.setText(text);
    }
    private void back() {
        if (linuxFocus.active()) { menus.controls(); return; }
        if (chrome.fullscreen()) openControls(); else apps.tablet();
    }
    @Override public void onBackPressed() { back(); }
    @Override protected void onResume() {
        super.onResume(); NativeTermuxBridge.nativeInputOwner(this, false);
        if (apps != null && !connectedToken.isEmpty()) apps.session(connectedToken);
        foreground = true; resumeDisplay(); if (permissions != null) permissions.resumed();
    }
    @Override protected void onStop() {
        displayAttached = false;
        foreground = false; InputPriorityService.owner(this, false);
        desktop.stopHost(); hangul.commit(); textKeys.clear(); emergency.clear();
        terminalClipboard.focus(false); desktopClipboard.focus(false); super.onStop();
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (terminalClipboard != null) terminalClipboard.focus(focus && profile == DisplayProfile.TERMINAL);
        if (desktopClipboard != null) desktopClipboard.focus(focus && profile.isDesktop());
        if (!focus && desktop != null) { desktop.releaseInput(); hangul.commit(); textKeys.clear(); }
        if (focus && chrome != null) chrome.restoreOnFocus();
        // Closing a native menu returns focus to its button unless we restore
        // the active Linux surface. Explicit control/emergency mode stays released.
        if (focus && !inputSuspended && activeFullSurface()) desktop.requestFocus();
        if (focus && desktop != null) getSystemService(InputMethodManager.class).restartInput(desktop);
        updateInputPriority();
        if (focus && permissions != null) permissions.resumed();
    }
    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null); InputPriorityService.owner(this, false); desktop.stopHost();
        if (session != null) session.removeListener(updates);
        if (bound) unbindService(connection);
        if (permissions != null) permissions.close();
        devices.close(); terminalClipboard.close(); desktopClipboard.close(); commands.close(); apps.close(); super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("input-suspended", inputSuspended);
        state.putBoolean("fullscreen-requested", fullscreenRequested);
        state.putBoolean("display-requested", requested);
        super.onSaveInstanceState(state);
    }
    public String desktopSessionToken() { return session == null ? "" : session.desktopToken(); }
    private boolean imeKey(int code) { return !inputSuspended && commands.imeKey(code); }
    public DesktopSurface terminalSurface() { return desktop; }
    public String terminalStatus() { return status.getText().toString(); }
    void openControls() {
        inputSuspended = true;
        InputPriorityService.shortcutsSuspended(true);
        desktop.suspendPointerOwnership(); fullscreenRequested = false; setFullscreen(false);
        updateInputPriority();
    }
    void requestLinuxFocus() {
        if (!desktop.hostRunning()) { showError("데스크톱이 준비된 뒤 Linux 전용 모드를 시작하세요."); return; }
        android.app.admin.DevicePolicyManager policy = getSystemService(android.app.admin.DevicePolicyManager.class);
        if ((policy == null || !policy.isLockTaskPermitted(getPackageName()))
            && android.provider.Settings.System.getInt(getContentResolver(), "lock_to_app_enabled", 0) == 0) {
            showOperationError("Android 보안 설정에서 ‘화면 고정’을 켠 뒤 다시 시작하세요. Linux 전용 메뉴에서 설정을 열 수 있습니다.");
            return;
        }
        openDesktop(); linuxFocus.request();
    }
    void screenPinSettings() {
        if (linuxFocus.active()) { showOperationError("먼저 Linux 화면 고정을 해제하세요."); return; }
        try { startActivity(new Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (RuntimeException failure) { showOperationError("Android 보안 설정에서 ‘화면 고정’을 찾아 켜세요."); }
    }
    boolean linuxFocusActive() { return linuxFocus != null && linuxFocus.active(); }
    String linuxFocusStatus() { return linuxFocus.status(); }
    int displayScale() { return getPreferences(0).getInt("display-scale", 100); }
    void displayScale(int value) {
        if (value != 100 && value != 125 && value != 150 && value != 175 && value != 200) return;
        getPreferences(0).edit().putInt("display-scale", value).apply();
        commands.window("scale-" + value);
    }
    void returnToAndroid() { chooseMode(ModePolicy.Choice.TABLET); }
    void afterUnpin(Runnable action) {
        long request = ++unpinRequest;
        if (linuxFocus == null || linuxFocus.release()) { action.run(); return; }
        awaitUnpin(request, android.os.SystemClock.elapsedRealtime() + 3000, action);
    }
    private void awaitUnpin(long request, long deadline, Runnable action) {
        main.postDelayed(() -> {
            if (request != unpinRequest || isDestroyed()) return;
            if (!linuxFocus.active()) action.run();
            else if (android.os.SystemClock.elapsedRealtime() >= deadline)
                showFocusError("화면 고정이 해제되지 않았습니다. Android의 해제 동작을 사용하거나 메뉴에서 다시 시도하세요.");
            else awaitUnpin(request, deadline, action);
        }, 50);
    }
    void toggleKeyboard() {
        toggleKeyboardWhenFocused(5);
    }
    private void toggleKeyboardWhenFocused(int retries) {
        if (!hasWindowFocus()) {
            if (retries > 0) main.postDelayed(() -> toggleKeyboardWhenFocused(retries - 1), 100);
            return;
        }
        hangul.commit();
        desktop.requestFocus();
        InputMethodManager methods = getSystemService(InputMethodManager.class);
        android.view.WindowInsets insets = desktop.getRootWindowInsets();
        android.graphics.Rect visible = new android.graphics.Rect(); desktop.getWindowVisibleDisplayFrame(visible);
        boolean shown = android.os.Build.VERSION.SDK_INT >= 30 && insets != null
            ? insets.isVisible(android.view.WindowInsets.Type.ime())
            : desktop.getRootView().getHeight() - visible.bottom > dp(160);
        if (shown) {
            methods.hideSoftInputFromWindow(desktop.getWindowToken(), 0);
        } else { methods.restartInput(desktop); methods.showSoftInput(desktop, 0); }
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void button(LinearLayout panel, String text, Runnable action) {
        Button button = new Button(this); button.setText(text); button.setOnClickListener(view -> action.run()); panel.addView(button);
    }
}
